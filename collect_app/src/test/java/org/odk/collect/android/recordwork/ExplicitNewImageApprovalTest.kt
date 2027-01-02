package org.odk.collect.android.recordwork

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64
import java.util.UUID

class ExplicitNewImageApprovalTest {
    private val keySha = "06e3fd8fda29bb60ab59557de61edb0aecdb231134be30e75b455f8e1b792fa9"
    private val scopeSha = "a99ec31f711d1981c2df67fe261fb374ae2d763041a76d240b229e7e42007415"
    private val signature = "0WrqBjJIo5ILjxlSe7xxnRYKxVRBhnJZJzLBfWEhLT9f1VB7TIvENoYm6AA0iX9DhxS05AsGs2KsR9SzjLPbAQ"
    private fun id(n: Long) = UUID(0, n)
    private fun png() = byteArrayOf(0x89.toByte(),0x50,0x4e,0x47,0x0d,0x0a,0x1a,0x0a,1,2,3,4)
    private fun binding() = ExplicitNewImageInventory.Binding(id(1),id(2),id(3),id(4),id(5),id(6),id(7),
        "uuid:" + id(8),"uuid:" + id(9),"a".repeat(64),"b".repeat(64),"c".repeat(64),"d".repeat(64))
    private fun scope() = ExplicitNewImageApproval.Scope(UUID.fromString("00000000-0000-0000-0000-000000000012"),
        "f5958ab8ce69c438bb8950fd301e17319a46f87d0f414609c00521453e8aea89",
        "1".repeat(64),"2".repeat(64),keySha,1790000001,1790000060)
    private fun expected() = ExplicitNewImageApproval.Expected(binding(),"/data/photo","image/png",
        scopeSha,keySha,"4".repeat(64),1790000000,1790000090)
    private fun key() = requireNotNull(ExplicitMappingAuthorizationVerifier.importPublicKey(Base64.getDecoder()
        .decode("MCowBQYDK2VwAyEA11qYAYKxCrfVS/7TyWQHOg7hcvPapiMlrwIaaPcHURo=")))

    @Test fun independentSignatureVectorAndVetoChecks() {
        val b = binding()
        val s = scope()
        val env = ExplicitNewImageApproval.Envelope(s, signature)
        assertEquals(scopeSha,ExplicitNewImageApproval.sha256(ExplicitNewImageApproval.canonicalBytes(s)))
        var calls = 0
        val proof = ExplicitNewImageApproval.inspect(env,expected(),key(),1790000002,png()) { bound, statement ->
            assertEquals(b,bound)
            assertEquals(s,statement)
            calls++
            false
        }
        assertEquals("VERIFIED_NEW_IMAGE_SIGNATURE_EVIDENCE_ONLY_NO_AUTHORITY",proof.state)
        assertEquals(2,calls)
        assertFalse(proof.canReadHistoricalAnswers || proof.canTransfer || proof.canFinalize || proof.canUpload)
        calls = 0
        assertEquals("BLOCKED_NEW_IMAGE_APPROVAL_EVIDENCE",
            ExplicitNewImageApproval.inspect(env,expected(),key(),1790000002,png()) { _, _ -> ++calls == 2 }.state)
        assertEquals(2,calls)
        assertEquals("BLOCKED_NEW_IMAGE_APPROVAL_EVIDENCE",
            ExplicitNewImageApproval.inspect(env,expected(),key(),1790000002,png()) { _, _ -> error("unavailable") }.state)
    }

    @Test fun inventoryScopeKeyAndTimingCannotBeSubstituted() {
        val s = scope()
        val env = ExplicitNewImageApproval.Envelope(s, signature)
        val expected = expected()
        val key = key()
        val live = ExplicitNewImageApproval.CurrentVeto { _, _ -> false }
        val blocked = "BLOCKED_NEW_IMAGE_APPROVAL_EVIDENCE"
        for (changed in listOf(expected.copy(binding=binding().copy(receipt=id(10))),
            expected.copy(binding=binding().copy(attempt=id(11))),
            expected.copy(binding=binding().copy(revisionSha256="e".repeat(64))),
            expected.copy(path="/data/other"),expected.copy(scopeSha256="f".repeat(64)),
            expected.copy(parentNotBefore=1790000002),expected.copy(parentExpiresAt=1790000050))) {
            assertEquals(blocked,ExplicitNewImageApproval.inspect(env,changed,key,1790000002,png(),live).state)
        }
        for (now in listOf(1790000000L,1790000060L,1790000090L))
            assertEquals(blocked,ExplicitNewImageApproval.inspect(env,expected,key,now,png(),live).state)
        val other = java.security.KeyPairGenerator.getInstance("Ed25519").generateKeyPair().public
        assertEquals(blocked,ExplicitNewImageApproval.inspect(env,expected,other,1790000002,png(),live).state)
        assertEquals(blocked,ExplicitNewImageApproval.inspect(env,expected,key,1790000002,png(),null).state)
        assertEquals(blocked,ExplicitNewImageApproval.inspect(env,expected,key,1790000002,png().apply { this[11]=5 },live).state)
        assertEquals(blocked,ExplicitNewImageApproval.inspect(env.copy(signatureBase64Url="1"+signature.substring(1)),
            expected,key,1790000002,png(),live).state)
        assertTrue(runCatching { expected.copy(parentSigningKeySha256=keySha) }.isFailure)
        assertTrue(runCatching { s.copy(issuedAt=1790000000,expiresAt=1790000121) }.isFailure)
    }
}
