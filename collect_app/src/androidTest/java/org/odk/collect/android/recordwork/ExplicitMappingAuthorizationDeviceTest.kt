package org.odk.collect.android.recordwork

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Base64
import java.util.UUID

/**
 * Fixed synthetic Ed25519 public key and signature generated independently
 * of both implementations. Exercises the real Android platform provider,
 * not a mocked or JVM-only cryptographic implementation. No private key
 * or production trust provisioning is present.
 */
@RunWith(AndroidJUnit4::class)
class ExplicitMappingAuthorizationDeviceTest {
    private fun id(value: Long) = UUID(0, value).toString()

    @Test
    fun platformVerifiesIndependentCanonicalSignatureWithoutGrantingRights() {
        val verifier = ExplicitMappingAuthorizationVerifier
        val identity = ExplicitMappingAuthorizationVerifier.Identity(
            id(1), id(2), id(3), id(4), id(5), id(6), id(7), id(8),
            "uuid:" + id(10), "a".repeat(64), "b".repeat(64), "c".repeat(64),
            "d".repeat(64), "synthetic-key", 1790000000, 1790000001, 1790000060
        )
        val manifest = ExplicitMappingManifest(
            id(3), id(5), id(6), "b".repeat(64), "c".repeat(64),
            listOf(ExplicitFieldRule("/data/former", "/data/renamed", ExplicitScalarType.TEXT))
        )
        val scope = ExplicitMappingAuthorizationVerifier.Scope(
            identity, manifest, id(9), "e".repeat(64), "f".repeat(64), 1790000120
        )
        val expected = ExplicitMappingAuthorizationVerifier.Expected(
            "3c258bd81c8eaa65293caaceb9d6a4de7123ee2f703c5176eee28076f97669ed",
            id(9), "synthetic-key"
        )
        val encodedKey = Base64.getDecoder().decode(
            "MCowBQYDK2VwAyEA614hrzmWkdAwPCMJljtXTr5aAETeZccGeP8Da5bAqAU="
        )
        val publicKey = requireNotNull(verifier.importPublicKey(encodedKey))
        assertNull(verifier.importPublicKey(encodedKey.copyOf(encodedKey.size - 1)))
        val wrongAlgorithm = encodedKey.copyOf().apply { this[8] = 0x71 }
        assertNull(verifier.importPublicKey(wrongAlgorithm))
        val envelope = ExplicitMappingAuthorizationVerifier.Envelope(
            scope,
            "fXtKUqlhvcFVJx2R5rG7z5VAc7rups1FnuY2Kwz3vXj3dsfDfOZmzNmx0rmGoFWP1NlihXelia6Npqj60NtoCg"
        )
        val bytes = verifier.canonicalBytes(scope)
        assertEquals(1074, bytes.size)
        assertEquals(expected.canonicalSha256, verifier.sha256(bytes))
        val evidence = verifier.inspect(envelope, publicKey, expected, 1790000002) { _, _, _ -> false }
        assertEquals("VERIFIED_EXPLICIT_SIGNATURE_ONLY_NO_OPERATIONAL_GRANT", evidence.state)
        assertFalse(evidence.canReadHistoricalAnswers)
        assertFalse(evidence.canIssueGrant)
        assertFalse(evidence.canTransfer)
        assertFalse(evidence.canFinalize)
        assertFalse(evidence.canUpload)
        val substituted = envelope.copy(scope = scope.copy(endorsementSha256 = "0".repeat(64)))
        assertEquals("BLOCKED_BAD_SIGNATURE", verifier.inspect(
            substituted, publicKey, expected, 1790000002
        ) { _, _, _ -> false }.state)
        assertEquals("BLOCKED_REVOKED_WITHDRAWN_OR_DENIED", verifier.inspect(
            envelope, publicKey, expected, 1790000002
        ) { _, _, _ -> true }.state)
        assertEquals("BLOCKED_NOT_YET_VALID_OR_EXPIRED", verifier.inspect(
            envelope, publicKey, expected, 1790000060
        ) { _, _, _ -> false }.state)
    }

    @Test
    fun platformVerifiesIndependentNewImageApprovalWithoutGrantingRights() {
        val key = requireNotNull(ExplicitMappingAuthorizationVerifier.importPublicKey(Base64.getDecoder().decode(
            "MCowBQYDK2VwAyEA11qYAYKxCrfVS/7TyWQHOg7hcvPapiMlrwIaaPcHURo="
        )))
        fun uuid(n: Long) = UUID(0, n)
        val b = ExplicitNewImageInventory.Binding(uuid(1),uuid(2),uuid(3),uuid(4),uuid(5),uuid(6),uuid(7),
            "uuid:" + uuid(8),"uuid:" + uuid(9),"a".repeat(64),"b".repeat(64),"c".repeat(64),"d".repeat(64))
        val keySha = "06e3fd8fda29bb60ab59557de61edb0aecdb231134be30e75b455f8e1b792fa9"
        val s = ExplicitNewImageApproval.Scope(UUID.fromString("00000000-0000-0000-0000-000000000012"),
            "f5958ab8ce69c438bb8950fd301e17319a46f87d0f414609c00521453e8aea89",
            "1".repeat(64),"2".repeat(64),keySha,1790000001,1790000060)
        val env = ExplicitNewImageApproval.Envelope(s,
            "0WrqBjJIo5ILjxlSe7xxnRYKxVRBhnJZJzLBfWEhLT9f1VB7TIvENoYm6AA0iX9DhxS05AsGs2KsR9SzjLPbAQ")
        val expected = ExplicitNewImageApproval.Expected(b,"/data/photo","image/png",
            "a99ec31f711d1981c2df67fe261fb374ae2d763041a76d240b229e7e42007415",
            keySha,"4".repeat(64),1790000000,1790000090)
        val png = byteArrayOf(0x89.toByte(),0x50,0x4e,0x47,0x0d,0x0a,0x1a,0x0a,1,2,3,4)
        var calls = 0
        val proof = ExplicitNewImageApproval.inspect(env,expected,key,1790000002,png) { binding, statement ->
            assertEquals(b,binding)
            assertEquals(s,statement)
            calls++
            false
        }
        assertEquals("VERIFIED_NEW_IMAGE_SIGNATURE_EVIDENCE_ONLY_NO_AUTHORITY",proof.state)
        assertEquals(2,calls)
        assertFalse(proof.canReadHistoricalAnswers || proof.canTransfer || proof.canFinalize || proof.canUpload)
        val blocked = "BLOCKED_NEW_IMAGE_APPROVAL_EVIDENCE"
        assertEquals(blocked,ExplicitNewImageApproval.inspect(env,expected,key,1790000002,
            png.copyOf().apply { this[11]=5 }) { _, _ -> false }.state)
        assertEquals(blocked,ExplicitNewImageApproval.inspect(env,expected,key,1790000060,png) { _, _ -> false }.state)
        assertEquals(blocked,ExplicitNewImageApproval.inspect(env,expected,key,1790000002,png) { _, _ -> true }.state)
        assertEquals(blocked,ExplicitNewImageApproval.inspect(env,expected.copy(binding=b.copy(receipt=uuid(10))),
            key,1790000002,png) { _, _ -> false }.state)
    }
}
