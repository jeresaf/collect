package org.odk.collect.android.recordwork

import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.PublicKey
import java.util.Base64
import java.util.UUID

/**
 * Separate, short-lived signature EVIDENCE for one candidate new image.
 * Expected must be independently derived from authenticated current parent
 * V2 scope, committed receipt, native revision and approval registry.
 * No historical transfer, issuer, trust activation, persistence or authority.
 */
internal object ExplicitNewImageApproval {
    private val hash = Regex("[0-9a-f]{64}")
    private val spkiPrefix = byteArrayOf(0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00)
    private const val VERIFIED = "VERIFIED_NEW_IMAGE_SIGNATURE_EVIDENCE_ONLY_NO_AUTHORITY"
    private const val BLOCKED = "BLOCKED_NEW_IMAGE_APPROVAL_EVIDENCE"

    data class Scope(
        val approvalId: UUID, val inventorySha256: String, val approvalEvidenceSha256: String,
        val policySha256: String, val signingKeySha256: String, val issuedAt: Long, val expiresAt: Long
    ) {
        init {
            require(approvalId != UUID(0, 0) &&
                listOf(inventorySha256, approvalEvidenceSha256, policySha256, signingKeySha256).all(hash::matches))
            require(approvalEvidenceSha256 != policySha256 && approvalEvidenceSha256 != inventorySha256)
            require(issuedAt >= 0 && issuedAt <= Long.MAX_VALUE - 120 &&
                expiresAt > issuedAt && expiresAt <= issuedAt + 120)
        }
    }

    data class Envelope(val scope: Scope, val signatureBase64Url: String) {
        init {
            require(Regex("[A-Za-z0-9_-]{86}").matches(signatureBase64Url))
            val bytes = Base64.getUrlDecoder().decode(signatureBase64Url)
            require(bytes.size == 64 &&
                Base64.getUrlEncoder().withoutPadding().encodeToString(bytes) == signatureBase64Url)
        }
    }

    data class Expected(
        val binding: ExplicitNewImageInventory.Binding, val path: String, val mime: String,
        val scopeSha256: String, val signingKeySha256: String, val parentSigningKeySha256: String,
        val parentNotBefore: Long, val parentExpiresAt: Long
    ) {
        init {
            require(listOf(scopeSha256, signingKeySha256, parentSigningKeySha256).all(hash::matches) &&
                signingKeySha256 != parentSigningKeySha256 && parentNotBefore >= 0 && parentExpiresAt > parentNotBefore)
        }
    }

    /** Must consult actual parent receipt and independent approval/key vetoes.
     * A test callback is not a production provider. */
    fun interface CurrentVeto {
        fun isBlocked(expectedBinding: ExplicitNewImageInventory.Binding, scope: Scope): Boolean
    }

    data class Evidence(val state: String) {
        val canReadHistoricalAnswers: Boolean get() = false
        val canTransfer: Boolean get() = false
        val canFinalize: Boolean get() = false
        val canUpload: Boolean get() = false
    }

    fun canonicalBytes(scope: Scope): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            for (field in listOf("DC_EXPLICIT_NEW_IMAGE_APPROVAL_V1", scope.approvalId.toString(),
                scope.inventorySha256, scope.approvalEvidenceSha256, scope.policySha256,
                scope.signingKeySha256, scope.issuedAt.toString(), scope.expiresAt.toString())) {
                val encoded = field.toByteArray(Charsets.US_ASCII)
                out.writeInt(encoded.size)
                out.write(encoded)
            }
        }
        return bytes.toByteArray()
    }

    fun inspect(
        envelope: Envelope?, expected: Expected?, trustedKey: PublicKey?, now: Long,
        actualImage: ByteArray, veto: CurrentVeto?
    ): Evidence = try {
        require(envelope != null && expected != null && trustedKey != null && veto != null)
        val scope = envelope.scope
        require(now >= scope.issuedAt && now < scope.expiresAt &&
            now >= expected.parentNotBefore && now < expected.parentExpiresAt &&
            scope.issuedAt >= expected.parentNotBefore && scope.expiresAt <= expected.parentExpiresAt)
        val canonical = canonicalBytes(scope)
        require(sha256(canonical) == expected.scopeSha256 && scope.signingKeySha256 == expected.signingKeySha256)
        val spki = requireNotNull(trustedKey.encoded).copyOf()
        require(spki.size == spkiPrefix.size + 32 &&
            spki.copyOfRange(0, spkiPrefix.size).contentEquals(spkiPrefix) &&
            sha256(spki) == expected.signingKeySha256)
        // Same upstream BC implementation as the qualified V2 verifier.
        // Never register or resolve legacy Android-global crypto providers.
        val verifier = Ed25519Signer()
        verifier.init(false, Ed25519PublicKeyParameters(spki.copyOfRange(spkiPrefix.size, spki.size), 0))
        verifier.update(canonical, 0, canonical.size)
        require(verifier.verifySignature(Base64.getUrlDecoder().decode(envelope.signatureBase64Url)))
        require(!veto.isBlocked(expected.binding, scope))
        val inventory = ExplicitNewImageInventory.compute(expected.binding, expected.path, expected.mime, actualImage)
        require(inventory.inventorySha256 == scope.inventorySha256)
        require(!veto.isBlocked(expected.binding, scope))
        Evidence(VERIFIED)
    } catch (_: Exception) {
        Evidence(BLOCKED)
    }

    /**
     * Separate native target + signature candidate. Mapped paths must come
     * from the independently authenticated parent V2 scalar manifest. Check
     * the same signed bytes and live vetoes again after native parsing.
     */
    fun inspectTarget(envelope: Envelope?, expected: Expected?, trustedKey: PublicKey?,
                      now: Long, actualImage: ByteArray, targetXForm: String,
                      manifestScalarPaths: Set<String>, veto: CurrentVeto?): Evidence {
        if (inspect(envelope,expected,trustedKey,now,actualImage,veto).state != VERIFIED)
            return Evidence(BLOCKED)
        val scope = expected ?: return Evidence(BLOCKED)
        if (!ExplicitNewImageTargetProbe.accepts(targetXForm,scope.binding.targetXFormSha256,
                scope.binding.target,scope.path,manifestScalarPaths.toSet()))
            return Evidence(BLOCKED)
        if (inspect(envelope,expected,trustedKey,now,actualImage,veto).state != VERIFIED)
            return Evidence(BLOCKED)
        return Evidence("VERIFIED_NEW_IMAGE_TARGET_AND_SIGNATURE_EVIDENCE_ONLY_NO_AUTHORITY")
    }

    /** Full content decode is separate from earlier framing evidence. */
    fun inspectDecodedTarget(envelope: Envelope?, expected: Expected?, trustedKey: PublicKey?,
                             now: Long, actualImage: ByteArray, targetXForm: String,
                             manifestScalarPaths: Set<String>, veto: CurrentVeto?): Evidence {
        if (actualImage.size !in 12..ExplicitNewImageContentProfile.MAX_BYTES) return Evidence(BLOCKED)
        val snapshot = actualImage.copyOf()
        return try {
            if (inspectTarget(envelope,expected,trustedKey,now,snapshot,targetXForm,manifestScalarPaths,veto).state !=
                "VERIFIED_NEW_IMAGE_TARGET_AND_SIGNATURE_EVIDENCE_ONLY_NO_AUTHORITY") return Evidence(BLOCKED)
            if (ExplicitNewImageContent.inspect(requireNotNull(expected).mime,snapshot) == null ||
                inspect(envelope,expected,trustedKey,now,snapshot,veto).state != VERIFIED) return Evidence(BLOCKED)
            Evidence("VERIFIED_NEW_IMAGE_DECODED_TARGET_SIGNATURE_EVIDENCE_ONLY_NO_AUTHORITY")
        } catch (_: Exception) {
            Evidence(BLOCKED)
        } finally {
            snapshot.fill(0)
        }
    }

    fun sha256(bytes: ByteArray): String = ExplicitMappingAuthorizationVerifier.sha256(bytes)
}
