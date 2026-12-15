package org.odk.collect.android.recordwork

import java.io.ByteArrayOutputStream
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
        return verifier.sha256(bytes.toByteArray())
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
