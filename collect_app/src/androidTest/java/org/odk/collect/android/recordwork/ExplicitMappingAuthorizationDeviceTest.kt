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
}
