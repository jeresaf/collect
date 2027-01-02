package org.odk.collect.android.recordwork

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.PublicKey
import java.security.spec.X509EncodedKeySpec
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import java.util.Base64
import java.util.UUID

/**
 * Evidence-only verifier for the server's explicit authorization envelope.
 * Neither a valid signature nor a positive inspection permits answer access,
 * editor admission, finalization or submission. No production wiring.
 */
object ExplicitMappingAuthorizationVerifier {
    private val hash = Regex("[0-9a-f]{64}")
    private val keyPattern = Regex("[A-Za-z0-9_.:-]{1,64}")

    data class Identity(
        val grantId: String,
        val projectId: String,
        val workId: String,
        val recommendationId: String,
        val sourceSubmissionId: String,
        val targetFormVersionId: String,
        val originalReviewerId: String,
        val finalSignerId: String,
        val sourceInstanceId: String,
        val sourceXmlSha256: String,
        val sourceXFormSha256: String,
        val targetXFormSha256: String,
        val recommendationSha256: String,
        val signingKeyId: String,
        val issuedAt: Long,
        val notBefore: Long,
        val expiresAt: Long
    ) {
        init {
            require(ids().all(::validId) && originalReviewerId != finalSignerId)
            require(sourceInstanceId.startsWith("uuid:") && validId(sourceInstanceId.removePrefix("uuid:")))
            require(listOf(sourceXmlSha256, sourceXFormSha256, targetXFormSha256,
                recommendationSha256).all(hash::matches))
            require(keyPattern.matches(signingKeyId))
            require(issuedAt >= 0 && issuedAt <= Long.MAX_VALUE - 86400 &&
                notBefore >= issuedAt && expiresAt > notBefore && expiresAt <= issuedAt + 86400)
        }

        internal fun ids() = listOf(grantId, projectId, workId, recommendationId, sourceSubmissionId,
            targetFormVersionId, originalReviewerId, finalSignerId)
    }

    data class Scope(
        val identity: Identity,
        val manifest: ExplicitMappingManifest,
        val intendedActorId: String,
        val endorsementSha256: String,
        val consentEvidenceSha256: String,
        val consentExpiresAt: Long
    ) {
        init {
            require(validId(intendedActorId) && intendedActorId != identity.originalReviewerId &&
                intendedActorId != identity.finalSignerId)
            require(hash.matches(endorsementSha256) && hash.matches(consentEvidenceSha256) &&
                identity.expiresAt <= consentExpiresAt)
            require(manifest.workId == identity.workId &&
                manifest.sourceSubmissionId == identity.sourceSubmissionId &&
                manifest.targetFormVersionId == identity.targetFormVersionId &&
                manifest.sourceXFormSha256 == identity.sourceXFormSha256 &&
                manifest.targetXFormSha256 == identity.targetXFormSha256)
        }
    }

    data class Envelope(val scope: Scope, val signatureBase64Url: String) {
        init {
            require(signatureBase64Url.matches(Regex("[A-Za-z0-9_-]{86}")))
            val decoded = Base64.getUrlDecoder().decode(signatureBase64Url)
            require(decoded.size == 64 &&
                Base64.getUrlEncoder().withoutPadding().encodeToString(decoded) == signatureBase64Url)
        }
    }

    /** Fingerprint must come from independently authenticated current server evidence. */
    data class Expected(val canonicalSha256: String, val intendedActorId: String, val signingKeyId: String) {
        init {
            require(hash.matches(canonicalSha256) && validId(intendedActorId) &&
                keyPattern.matches(signingKeyId))
        }
    }

    fun interface CurrentVeto {
        fun isBlocked(grantId: String, keyId: String, consentEvidenceSha256: String): Boolean
    }

    data class Evidence(val state: String) {
        val canReadHistoricalAnswers: Boolean get() = false
        val canIssueGrant: Boolean get() = false
        val canTransfer: Boolean get() = false
        val canFinalize: Boolean get() = false
        val canUpload: Boolean get() = false
    }

    // Use the existing locked upstream BC library, not Android's globally
    // registered legacy BC/Keystore providers. Never register a global provider.
    private val ed25519Provider by lazy { BouncyCastleProvider() }
    private val spkiPrefix = byteArrayOf(
        0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00
    )

    private fun rawPublicKey(encoded: ByteArray): ByteArray? {
        if (encoded.size != spkiPrefix.size + 32 ||
            !encoded.copyOfRange(0, spkiPrefix.size).contentEquals(spkiPrefix)) return null
        return encoded.copyOfRange(spkiPrefix.size, encoded.size)
    }

    /** Import authenticated external Ed25519 SPKI, never a Keystore handle. */
    fun importPublicKey(encoded: ByteArray): PublicKey? {
        if (rawPublicKey(encoded) == null) return null
        return try {
            KeyFactory.getInstance("Ed25519", ed25519Provider)
                .generatePublic(X509EncodedKeySpec(encoded))
        } catch (_: Exception) {
            null
        }
    }

    fun inspect(
        envelope: Envelope?,
        trustedKey: PublicKey?,
        expected: Expected?,
        nowEpochSecond: Long,
        veto: CurrentVeto?
    ): Evidence {
        if (envelope == null || trustedKey == null || expected == null || veto == null) {
            return Evidence("BLOCKED_MISSING_VERIFICATION_CONTEXT")
        }
        val scope = envelope.scope
        val identity = scope.identity
        val bytes = canonicalBytes(scope)
        try {
            val raw = trustedKey.encoded?.let(::rawPublicKey)
                ?: return Evidence("BLOCKED_UNTRUSTED_KEY_OR_SIGNATURE")
            val verifier = Ed25519Signer()
            verifier.init(false, Ed25519PublicKeyParameters(raw, 0))
            verifier.update(bytes, 0, bytes.size)
            if (!verifier.verifySignature(Base64.getUrlDecoder().decode(envelope.signatureBase64Url))) {
                return Evidence("BLOCKED_BAD_SIGNATURE")
            }
        } catch (_: Exception) {
            return Evidence("BLOCKED_UNTRUSTED_KEY_OR_SIGNATURE")
        }
        if (sha256(bytes) != expected.canonicalSha256 || scope.intendedActorId != expected.intendedActorId ||
            identity.signingKeyId != expected.signingKeyId) {
            return Evidence("BLOCKED_CONTEXT_OR_EVIDENCE_DRIFT")
        }
        if (nowEpochSecond < identity.notBefore || nowEpochSecond >= identity.expiresAt ||
            nowEpochSecond >= scope.consentExpiresAt) {
            return Evidence("BLOCKED_NOT_YET_VALID_OR_EXPIRED")
        }
        try {
            if (veto.isBlocked(identity.grantId, identity.signingKeyId, scope.consentEvidenceSha256)) {
                return Evidence("BLOCKED_REVOKED_WITHDRAWN_OR_DENIED")
            }
        } catch (_: Exception) {
            return Evidence("BLOCKED_VETO_UNAVAILABLE")
        }
        return Evidence("VERIFIED_EXPLICIT_SIGNATURE_ONLY_NO_OPERATIONAL_GRANT")
    }

    data class ConsentBinding(
        val subjectReferenceSha256: String,
        val verificationEvidenceSha256: String,
        val verifierReference: String,
        val verifiedAt: Long,
        val expiresAt: Long
    ) {
        init {
            require(hash.matches(subjectReferenceSha256) && hash.matches(verificationEvidenceSha256))
            require(verifierReference.matches(Regex("[A-Za-z0-9_.:-]{1,128}")))
            require(expiresAt > verifiedAt)
        }
    }

    data class ConsentBoundScope(val mapping: Scope, val consent: ConsentBinding) {
        init {
            require(consent.verificationEvidenceSha256 != mapping.consentEvidenceSha256)
            require(consent.verifiedAt <= mapping.identity.issuedAt &&
                consent.expiresAt <= mapping.consentExpiresAt &&
                mapping.identity.expiresAt <= consent.expiresAt)
        }
    }

    data class ConsentBoundEnvelope(val scope: ConsentBoundScope, val signatureBase64Url: String) {
        init {
            // Reuse the strict canonical signature encoding contract, not V1 verification.
            Envelope(scope.mapping, signatureBase64Url)
        }
    }

    fun interface ConsentBoundVeto {
        fun isBlocked(grantId: String, keyId: String, verificationEvidenceSha256: String): Boolean
    }

    fun canonicalBytes(scope: ConsentBoundScope): ByteArray {
        val result = ByteArrayOutputStream()
        DataOutputStream(result).use { out ->
            out.frame("DATA_COLLECTOR_EXPLICIT_CONSENT_BOUND_V2".toByteArray(Charsets.US_ASCII))
            out.frame(canonicalBytes(scope.mapping))
            out.frame(scope.consent.subjectReferenceSha256.toByteArray(Charsets.US_ASCII))
            out.frame(scope.consent.verificationEvidenceSha256.toByteArray(Charsets.US_ASCII))
            out.frame(scope.consent.verifierReference.toByteArray(Charsets.US_ASCII))
            out.writeLong(scope.consent.verifiedAt)
            out.writeLong(scope.consent.expiresAt)
        }
        return result.toByteArray()
    }

    /**
     * V2 evidence only. Expected fingerprint and key must originate in
     * independently authenticated server state, not the received envelope.
     */
    fun inspectV2(
        envelope: ConsentBoundEnvelope?,
        trustedKey: PublicKey?,
        expected: Expected?,
        nowEpochSecond: Long,
        veto: ConsentBoundVeto?
    ): Evidence {
        if (envelope == null || trustedKey == null || expected == null || veto == null) {
            return Evidence("BLOCKED_MISSING_VERIFICATION_CONTEXT")
        }
        val scope = envelope.scope
        val identity = scope.mapping.identity
        val bytes = canonicalBytes(scope)
        try {
            val raw = trustedKey.encoded?.let(::rawPublicKey)
                ?: return Evidence("BLOCKED_UNTRUSTED_KEY_OR_SIGNATURE")
            val verifier = Ed25519Signer()
            verifier.init(false, Ed25519PublicKeyParameters(raw, 0))
            verifier.update(bytes, 0, bytes.size)
            if (!verifier.verifySignature(Base64.getUrlDecoder().decode(envelope.signatureBase64Url))) {
                return Evidence("BLOCKED_BAD_SIGNATURE")
            }
        } catch (_: Exception) {
            return Evidence("BLOCKED_UNTRUSTED_KEY_OR_SIGNATURE")
        }
        if (sha256(bytes) != expected.canonicalSha256 ||
            scope.mapping.intendedActorId != expected.intendedActorId ||
            identity.signingKeyId != expected.signingKeyId) {
            return Evidence("BLOCKED_CONTEXT_OR_EVIDENCE_DRIFT")
        }
        if (nowEpochSecond < identity.notBefore || nowEpochSecond >= identity.expiresAt ||
            nowEpochSecond < scope.consent.verifiedAt || nowEpochSecond >= scope.consent.expiresAt) {
            return Evidence("BLOCKED_NOT_YET_VALID_OR_EXPIRED")
        }
        try {
            if (veto.isBlocked(identity.grantId, identity.signingKeyId, scope.consent.verificationEvidenceSha256)) {
                return Evidence("BLOCKED_REVOKED_WITHDRAWN_OR_DENIED")
            }
        } catch (_: Exception) {
            return Evidence("BLOCKED_VETO_UNAVAILABLE")
        }
        return Evidence("VERIFIED_CONSENT_BOUND_V2_EVIDENCE_ONLY_NO_OPERATIONAL_GRANT")
    }

    fun canonicalBytes(scope: Scope): ByteArray {
        val identity = scope.identity
        val legacy = ByteArrayOutputStream()
        DataOutputStream(legacy).use { out ->
            out.frame("DATA_COLLECTOR_TYPED_MAPPING_GRANT_V1".toByteArray(Charsets.US_ASCII))
            identity.ids().forEach { out.uuid(it) }
            listOf(identity.sourceInstanceId, identity.sourceXmlSha256, identity.sourceXFormSha256,
                identity.targetXFormSha256, identity.recommendationSha256, identity.signingKeyId)
                .forEach { out.frame(it.toByteArray(Charsets.UTF_8)) }
            out.writeLong(identity.issuedAt)
            out.writeLong(identity.notBefore)
            out.writeLong(identity.expiresAt)
            out.writeInt(scope.manifest.rules.size)
            scope.manifest.rules.forEach { rule ->
                out.frame(rule.targetPath.toByteArray(Charsets.UTF_8))
                // Explicit stable wire numbers; do not depend on enum ordering.
                out.writeInt(when (rule.type) {
                    ExplicitScalarType.TEXT -> 0
                    ExplicitScalarType.INTEGER -> 1
                    ExplicitScalarType.DECIMAL -> 2
                    ExplicitScalarType.DATE -> 3
                })
            }
        }
        val result = ByteArrayOutputStream()
        DataOutputStream(result).use { out ->
            out.frame("DATA_COLLECTOR_EXPLICIT_AUTHORIZATION_V1".toByteArray(Charsets.US_ASCII))
            out.frame(legacy.toByteArray())
            out.frame(scope.manifest.canonicalBytes())
            out.uuid(scope.intendedActorId)
            out.frame(scope.endorsementSha256.toByteArray(Charsets.US_ASCII))
            out.frame(scope.consentEvidenceSha256.toByteArray(Charsets.US_ASCII))
            out.writeLong(scope.consentExpiresAt)
        }
        return result.toByteArray()
    }

    fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }

    private fun validId(value: String): Boolean = try {
        UUID.fromString(value).toString() == value && UUID.fromString(value) != UUID(0, 0)
    } catch (_: IllegalArgumentException) {
        false
    }

    private fun DataOutputStream.uuid(value: String) {
        val id = UUID.fromString(value)
        writeLong(id.mostSignificantBits)
        writeLong(id.leastSignificantBits)
    }

    private fun DataOutputStream.frame(bytes: ByteArray) {
        writeInt(bytes.size)
        write(bytes)
    }
}
