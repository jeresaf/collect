package org.odk.collect.android.recordwork

import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.io.DataOutputStream
import java.security.PublicKey
import java.util.Base64
import java.util.UUID

/**
 * Inert delivery evidence only. The expected receipt and commitment must be
 * obtained independently from authenticated server state, never from the
 * delivered payload. A digest is not a signature or permission to read answers.
 * No persistence, logging, editor admission or operational authority.
 */
internal object ExplicitMappingRestrictedDeliveryVerifier {
    private val verifier = ExplicitMappingAuthorizationVerifier
    data class Receipt(val receiptId: String, val grantId: String, val recommendationId: String, val requestId: String) {
        init {
            require(listOf(receiptId, grantId, recommendationId, requestId).all {
                UUID.fromString(it).toString() == it && UUID.fromString(it) != UUID(0, 0)
            })
        }
    }

    data class Evidence(val state: String) {
        val canReadHistoricalAnswers: Boolean get() = false
        val canTransfer: Boolean get() = false
        val canFinalize: Boolean get() = false
        val canUpload: Boolean get() = false
    }

    internal fun commitment(
        envelope: ExplicitMappingAuthorizationVerifier.ConsentBoundEnvelope,
        receipt: Receipt,
        answers: Map<String, String>
    ): String {
        val frame = wireFrame(envelope, receipt, answers)
        return try { verifier.sha256(frame) } finally { frame.fill(0) }
    }

    private const val MAX_WIRE = 2_097_152

    internal fun wireFrame(
        envelope: ExplicitMappingAuthorizationVerifier.ConsentBoundEnvelope,
        receipt: Receipt,
        answers: Map<String, String>
    ): ByteArray {
        val scope = envelope.scope.mapping
        require(receipt.grantId == scope.identity.grantId && receipt.recommendationId == scope.identity.recommendationId)
        require(answers.keys == scope.manifest.rules.map { it.targetPath }.toSet())
        require(answers.values.all { it.isNotBlank() && it.length <= 16_384 &&
            Charsets.UTF_8.newEncoder().canEncode(it) })
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.frame("DATA_COLLECTOR_RESTRICTED_DELIVERY_CANDIDATE_V1".toByteArray(Charsets.US_ASCII))
            out.frame(verifier.canonicalBytes(envelope.scope))
            out.frame(Base64.getUrlDecoder().decode(envelope.signatureBase64Url))
            out.frame(receipt.receiptId.toByteArray(Charsets.US_ASCII))
            out.frame(receipt.requestId.toByteArray(Charsets.US_ASCII))
            out.writeInt(scope.manifest.rules.size)
            for (rule in scope.manifest.rules) {
                out.frame(rule.targetPath.toByteArray(Charsets.US_ASCII))
                out.frame(rule.type.name.toByteArray(Charsets.US_ASCII))
                out.frame(answers.getValue(rule.targetPath).toByteArray(Charsets.UTF_8))
            }
        }
        require(bytes.size() <= MAX_WIRE)
        return bytes.toByteArray()
    }

    /**
     * Internal bounded decoder. An exact independently obtained commitment
     * and receipt are mandatory; payload bytes cannot supply their own trust.
     * This returns only a quarantined candidate, not permission to use it.
     */
    internal fun decodeFrame(
        envelope: ExplicitMappingAuthorizationVerifier.ConsentBoundEnvelope,
        expectedReceipt: Receipt,
        expectedCommitment: String,
        payload: ByteArray
    ): Map<String, String> {
        require(payload.size in 1..MAX_WIRE && expectedCommitment.matches(Regex("[0-9a-f]{64}")))
        val snapshot = payload.copyOf()
        try {
            require(MessageDigest.isEqual(verifier.sha256(snapshot).toByteArray(Charsets.US_ASCII),
                expectedCommitment.toByteArray(Charsets.US_ASCII)))
            val scope = envelope.scope.mapping
            require(expectedReceipt.grantId == scope.identity.grantId &&
                expectedReceipt.recommendationId == scope.identity.recommendationId)
            DataInputStream(ByteArrayInputStream(snapshot)).use { input ->
                fun frame(limit: Int): ByteArray {
                    val size = input.readInt()
                    require(size in 0..limit && size <= input.available())
                    return ByteArray(size).also { input.readFully(it) }
                }
                fun exact(expected: ByteArray) {
                    val actual = frame(expected.size)
                    try { require(MessageDigest.isEqual(actual, expected)) } finally { actual.fill(0) }
                }
                exact("DATA_COLLECTOR_RESTRICTED_DELIVERY_CANDIDATE_V1".toByteArray(Charsets.US_ASCII))
                exact(verifier.canonicalBytes(envelope.scope))
                exact(Base64.getUrlDecoder().decode(envelope.signatureBase64Url))
                exact(expectedReceipt.receiptId.toByteArray(Charsets.US_ASCII))
                exact(expectedReceipt.requestId.toByteArray(Charsets.US_ASCII))
                require(input.readInt() == scope.manifest.rules.size)
                val values = linkedMapOf<String, String>()
                for (rule in scope.manifest.rules) {
                    exact(rule.targetPath.toByteArray(Charsets.US_ASCII))
                    exact(rule.type.name.toByteArray(Charsets.US_ASCII))
                    val bytes = frame(49_152)
                    try {
                        val value = Charsets.UTF_8.newDecoder()
                            .onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT)
                            .decode(ByteBuffer.wrap(bytes)).toString()
                        require(value.isNotBlank() && value.length <= 16_384)
                        require(values.put(rule.targetPath, value) == null)
                    } finally { bytes.fill(0) }
                }
                require(input.read() == -1)
                return values.toMap()
            }
        } finally { snapshot.fill(0) }
    }

    fun inspectFrame(
        envelope: ExplicitMappingAuthorizationVerifier.ConsentBoundEnvelope,
        expectedReceipt: Receipt,
        expectedCommitment: String,
        payload: ByteArray,
        targetXForm: String,
        trustedKey: PublicKey?,
        expectedScope: ExplicitMappingAuthorizationVerifier.Expected?,
        nowEpochSecond: Long,
        veto: ExplicitMappingAuthorizationVerifier.ConsentBoundVeto?,
        binding: QuarantinedWorkDraft? = null
    ): Evidence = try {
        // Reject unauthorized scopes before decoding answer material.
        require(verifier.inspectV2(envelope, trustedKey, expectedScope, nowEpochSecond, veto).state ==
            "VERIFIED_CONSENT_BOUND_V2_EVIDENCE_ONLY_NO_OPERATIONAL_GRANT")
        val values = decodeFrame(envelope, expectedReceipt, expectedCommitment, payload)
        inspect(envelope, expectedReceipt, values, targetXForm, expectedReceipt, expectedCommitment,
            trustedKey, expectedScope, nowEpochSecond, veto, binding)
    } catch (_: Exception) {
        Evidence("BLOCKED_RESTRICTED_DELIVERY_EVIDENCE")
    }

    fun inspect(
        envelope: ExplicitMappingAuthorizationVerifier.ConsentBoundEnvelope,
        receipt: Receipt,
        answers: Map<String, String>,
        targetXForm: String,
        expectedReceipt: Receipt,
        expectedCommitment: String,
        trustedKey: PublicKey?,
        expectedScope: ExplicitMappingAuthorizationVerifier.Expected?,
        nowEpochSecond: Long,
        veto: ExplicitMappingAuthorizationVerifier.ConsentBoundVeto?,
        binding: QuarantinedWorkDraft? = null
    ): Evidence = try {
        val snapshot = answers.toMap()
        if (receipt != expectedReceipt || !expectedCommitment.matches(Regex("[0-9a-f]{64}")) ||
            verifier.inspectV2(envelope, trustedKey, expectedScope, nowEpochSecond, veto).state !=
            "VERIFIED_CONSENT_BOUND_V2_EVIDENCE_ONLY_NO_OPERATIONAL_GRANT" ||
            commitment(envelope, receipt, snapshot) != expectedCommitment ||
            ExplicitMappingNativeScalarProbe.prepareDisposable(targetXForm, envelope.scope, snapshot, binding) == null ||
            // Native validation may be slow. Recheck the independent veto before
            // returning evidence; this is still not an operational authorization.
            verifier.inspectV2(envelope, trustedKey, expectedScope, nowEpochSecond, veto).state !=
            "VERIFIED_CONSENT_BOUND_V2_EVIDENCE_ONLY_NO_OPERATIONAL_GRANT") {
            Evidence("BLOCKED_RESTRICTED_DELIVERY_EVIDENCE")
        } else {
            Evidence("VERIFIED_RESTRICTED_DELIVERY_EVIDENCE_ONLY_NO_OPERATIONAL_GRANT")
        }
    } catch (_: Exception) {
        Evidence("BLOCKED_RESTRICTED_DELIVERY_EVIDENCE")
    }

    private fun DataOutputStream.frame(bytes: ByteArray) {
        writeInt(bytes.size)
        write(bytes)
    }
}
