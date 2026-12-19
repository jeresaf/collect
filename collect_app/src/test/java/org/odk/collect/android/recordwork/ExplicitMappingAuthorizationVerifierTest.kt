package org.odk.collect.android.recordwork

import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExplicitMappingAuthorizationVerifierTest {
    private val verifier = ExplicitMappingAuthorizationVerifier
    private fun id(value: Long) = UUID(0, value).toString()
    private val identity = ExplicitMappingAuthorizationVerifier.Identity(
        id(1), id(2), id(3), id(4), id(5), id(6), id(7), id(8),
        "uuid:" + id(10), "a".repeat(64), "b".repeat(64), "c".repeat(64),
        "d".repeat(64), "synthetic-key", 1790000000, 1790000001, 1790000060
    )
    private fun manifest(source: String) = ExplicitMappingManifest(
        id(3), id(5), id(6), "b".repeat(64), "c".repeat(64),
        listOf(ExplicitFieldRule(source, "/data/renamed", ExplicitScalarType.TEXT))
    )
    private val scope = ExplicitMappingAuthorizationVerifier.Scope(
        identity, manifest("/data/former"), id(9), "e".repeat(64), "f".repeat(64), 1790000120
    )

    private val v2 = ExplicitMappingAuthorizationVerifier.ConsentBoundScope(scope,
        ExplicitMappingAuthorizationVerifier.ConsentBinding("8".repeat(64), "7".repeat(64),
            "synthetic-verifier", 1789999990, 1790000090))

    @Test fun consentBoundVectorMatchesBackendFraming() {
        val bytes = verifier.canonicalBytes(v2)
        assertEquals(1296, bytes.size)
        assertEquals("c0b7920296287c3847f8819675851aacfdcb9cb7ebce430a333c1f208693da6d",
            verifier.sha256(bytes))
    }

    @Test fun restrictedDeliveryVectorAndTampering() {
        val envelope = ExplicitMappingAuthorizationVerifier.ConsentBoundEnvelope(v2,
            Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(64)))
        val receipt = ExplicitMappingRestrictedDeliveryVerifier.Receipt(id(11), id(1), id(4), id(12))
        val answers = mapOf("/data/renamed" to " synthetic café ")
        val commitment = ExplicitMappingRestrictedDeliveryVerifier.commitment(envelope, receipt, answers)
        assertEquals("c29461bd87c55e3e898cb113f334c461c523e6c92923b842483a1924bbee9d6e", commitment)
        val frame = ExplicitMappingRestrictedDeliveryVerifier.wireFrame(envelope, receipt, answers)
        assertEquals(commitment, verifier.sha256(frame))
        assertEquals(answers, ExplicitMappingRestrictedDeliveryVerifier.decodeFrame(
            envelope, receipt, commitment, frame))
        fun reject(bytes: ByteArray) {
            // Even a recomputed synthetic hash cannot bypass structural checks.
            assertTrue(runCatching { ExplicitMappingRestrictedDeliveryVerifier.decodeFrame(
                envelope, receipt, verifier.sha256(bytes), bytes) }.isFailure)
        }
        reject(frame.copyOf(frame.size - 1))
        reject(frame + byteArrayOf(0))
        reject(frame.copyOf().also { it[0] = 0x7f })
        reject(frame.copyOf().also { it[it.lastIndex] = 0xff.toByte() })
        reject(ByteArray(2_097_153))
        assertTrue(runCatching { ExplicitMappingRestrictedDeliveryVerifier.decodeFrame(
            envelope, receipt.copy(requestId = id(13)), commitment, frame) }.isFailure)
        assertTrue(runCatching { ExplicitMappingRestrictedDeliveryVerifier.decodeFrame(
            envelope, receipt, "0".repeat(64), frame) }.isFailure)
        org.junit.Assert.assertNotEquals(commitment,
            ExplicitMappingRestrictedDeliveryVerifier.commitment(envelope, receipt.copy(requestId = id(13)), answers))
        org.junit.Assert.assertNotEquals(commitment,
            ExplicitMappingRestrictedDeliveryVerifier.commitment(envelope, receipt, mapOf("/data/renamed" to "changed")))
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            ExplicitMappingRestrictedDeliveryVerifier.commitment(envelope, receipt, answers + ("/data/extra" to "hidden"))
        }
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            ExplicitMappingRestrictedDeliveryVerifier.commitment(envelope, receipt.copy(grantId = id(14)), answers)
        }
        assertEquals("BLOCKED_RESTRICTED_DELIVERY_EVIDENCE",
            ExplicitMappingRestrictedDeliveryVerifier.inspect(envelope, receipt, answers, "", receipt,
                commitment, null, null, 1790000002, null).state)
    }

    @Test fun consentBoundSignatureRejectsSubstitutionTamperingAndVeto() {
        val keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
        fun sign(bytes: ByteArray): String {
            val signer = Signature.getInstance("Ed25519")
            signer.initSign(keys.private)
            signer.update(bytes)
            return Base64.getUrlEncoder().withoutPadding().encodeToString(signer.sign())
        }
        val envelope = ExplicitMappingAuthorizationVerifier.ConsentBoundEnvelope(v2,
            sign(verifier.canonicalBytes(v2)))
        val expected = ExplicitMappingAuthorizationVerifier.Expected(
            verifier.sha256(verifier.canonicalBytes(v2)), id(9), "synthetic-key")
        val allow = ExplicitMappingAuthorizationVerifier.ConsentBoundVeto { grant, key, consent ->
            assertEquals(id(1), grant)
            assertEquals("synthetic-key", key)
            assertEquals("7".repeat(64), consent)
            false
        }
        val evidence = verifier.inspectV2(envelope, keys.public, expected, 1790000002, allow)
        assertEquals("VERIFIED_CONSENT_BOUND_V2_EVIDENCE_ONLY_NO_OPERATIONAL_GRANT", evidence.state)
        assertFalse(evidence.canReadHistoricalAnswers)
        assertFalse(evidence.canTransfer)
        assertFalse(evidence.canUpload)
        val substitute = envelope.copy(signatureBase64Url = sign(verifier.canonicalBytes(scope)))
        assertEquals("BLOCKED_BAD_SIGNATURE", verifier.inspectV2(substitute,
            keys.public, expected, 1790000002, allow).state)
        val altered = v2.copy(consent = v2.consent.copy(verificationEvidenceSha256 = "6".repeat(64)))
        assertEquals("BLOCKED_BAD_SIGNATURE", verifier.inspectV2(envelope.copy(scope = altered),
            keys.public, expected, 1790000002, allow).state)
        assertEquals("BLOCKED_CONTEXT_OR_EVIDENCE_DRIFT", verifier.inspectV2(
            ExplicitMappingAuthorizationVerifier.ConsentBoundEnvelope(altered,
                sign(verifier.canonicalBytes(altered))), keys.public, expected, 1790000002, allow).state)
        assertEquals("BLOCKED_NOT_YET_VALID_OR_EXPIRED", verifier.inspectV2(envelope,
            keys.public, expected, 1790000060, allow).state)
        assertEquals("BLOCKED_REVOKED_WITHDRAWN_OR_DENIED", verifier.inspectV2(envelope,
            keys.public, expected, 1790000002) { _, _, _ -> true }.state)
        assertEquals("BLOCKED_VETO_UNAVAILABLE", verifier.inspectV2(envelope,
            keys.public, expected, 1790000002) { _, _, _ -> error("synthetic outage") }.state)
        assertEquals("BLOCKED_MISSING_VERIFICATION_CONTEXT", verifier.inspectV2(envelope,
            keys.public, expected, 1790000002, null).state)
    }

    @Test fun canonicalVectorMatchesBackendFraming() {
        val bytes = verifier.canonicalBytes(scope)
        assertEquals(1074, bytes.size)
        assertEquals("3c258bd81c8eaa65293caaceb9d6a4de7123ee2f703c5176eee28076f97669ed",
            verifier.sha256(bytes))
    }

    @Test fun validSignatureIsEvidenceOnlyAndChangedScopeFailsClosed() {
        val keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
        fun sign(value: ExplicitMappingAuthorizationVerifier.Scope): ExplicitMappingAuthorizationVerifier.Envelope {
            val signer = Signature.getInstance("Ed25519")
            signer.initSign(keys.private)
            signer.update(verifier.canonicalBytes(value))
            return ExplicitMappingAuthorizationVerifier.Envelope(value,
                Base64.getUrlEncoder().withoutPadding().encodeToString(signer.sign()))
        }
        val envelope = sign(scope)
        val expected = ExplicitMappingAuthorizationVerifier.Expected(
            verifier.sha256(verifier.canonicalBytes(scope)), id(9), "synthetic-key"
        )
        val allow = ExplicitMappingAuthorizationVerifier.CurrentVeto { _, _, _ -> false }
        val evidence = verifier.inspect(envelope, keys.public, expected, 1790000002, allow)
        assertEquals("VERIFIED_EXPLICIT_SIGNATURE_ONLY_NO_OPERATIONAL_GRANT", evidence.state)
        assertFalse(evidence.canReadHistoricalAnswers)
        assertFalse(evidence.canIssueGrant)
        assertFalse(evidence.canTransfer)
        assertFalse(evidence.canFinalize)
        assertFalse(evidence.canUpload)
        val changed = scope.copy(manifest = manifest("/data/substitute"))
        assertEquals("BLOCKED_BAD_SIGNATURE", verifier.inspect(envelope.copy(scope = changed),
            keys.public, expected, 1790000002, allow).state)
        assertEquals("BLOCKED_CONTEXT_OR_EVIDENCE_DRIFT", verifier.inspect(sign(changed),
            keys.public, expected, 1790000002, allow).state)
        assertEquals("BLOCKED_CONTEXT_OR_EVIDENCE_DRIFT", verifier.inspect(envelope,
            keys.public, expected.copy(intendedActorId = id(11)), 1790000002, allow).state)
        assertEquals("BLOCKED_NOT_YET_VALID_OR_EXPIRED", verifier.inspect(envelope,
            keys.public, expected, 1790000060, allow).state)
        assertEquals("BLOCKED_REVOKED_WITHDRAWN_OR_DENIED", verifier.inspect(envelope,
            keys.public, expected, 1790000002) { _, _, _ -> true }.state)
        assertEquals("BLOCKED_VETO_UNAVAILABLE", verifier.inspect(envelope,
            keys.public, expected, 1790000002) { _, _, _ -> error("synthetic unavailable") }.state)
        assertEquals("BLOCKED_MISSING_VERIFICATION_CONTEXT", verifier.inspect(envelope,
            keys.public, expected, 1790000002, null).state)
    }
}
