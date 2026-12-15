package org.odk.collect.android.recordwork

import org.javarosa.model.xform.XFormsModule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import java.util.Base64
import java.security.KeyPairGenerator
import java.security.Signature

class ExplicitMappingNativeScalarProbeTest {
    private fun id(n: Long) = UUID(0, n).toString()
    private fun form(type: String = "string") = """
        <h:html xmlns:h="http://www.w3.org/1999/xhtml" xmlns="http://www.w3.org/2002/xforms">
          <h:head><h:title>Projection fixture</h:title><model>
            <instance><data id="fixture"><renamed/></data></instance>
            <bind nodeset="/data/renamed" type="$type"/>
          </model></h:head>
          <h:body><input ref="/data/renamed"><label>Answer</label></input></h:body>
        </h:html>
    """.trimIndent()

    private fun scope(xml: String, type: ExplicitScalarType): ExplicitMappingAuthorizationVerifier.ConsentBoundScope {
        val targetHash = ExplicitMappingAuthorizationVerifier.sha256(xml.toByteArray(Charsets.UTF_8))
        val identity = ExplicitMappingAuthorizationVerifier.Identity(
            id(1), id(2), id(3), id(4), id(5), id(6), id(7), id(8), "uuid:" + id(10),
            "a".repeat(64), "b".repeat(64), targetHash, "d".repeat(64), "synthetic-key",
            1790000000, 1790000001, 1790000060)
        val manifest = ExplicitMappingManifest(id(3), id(5), id(6), "b".repeat(64), targetHash,
            listOf(ExplicitFieldRule("/data/former", "/data/renamed", type)))
        val mapping = ExplicitMappingAuthorizationVerifier.Scope(identity, manifest, id(9),
            "e".repeat(64), "f".repeat(64), 1790000120)
        return ExplicitMappingAuthorizationVerifier.ConsentBoundScope(mapping,
            ExplicitMappingAuthorizationVerifier.ConsentBinding("8".repeat(64), "7".repeat(64),
                "synthetic-verifier", 1789999990, 1790000090))
    }

    @Test fun acceptsExactNativeTextAndRejectsChangedTargetOrExtraAnswers() {
        XFormsModule().registerModule()
        val xml = form()
        val scope = scope(xml, ExplicitScalarType.TEXT)
        val values = mapOf("/data/renamed" to " synthetic text ")
        assertTrue(ExplicitMappingNativeScalarProbe.accepts(xml, scope, values))
        assertFalse(ExplicitMappingNativeScalarProbe.accepts(xml + " ", scope, values))
        assertFalse(ExplicitMappingNativeScalarProbe.accepts(xml, scope, emptyMap()))
        assertFalse(ExplicitMappingNativeScalarProbe.accepts(xml, scope, values + ("/data/secret" to "hidden")))
        assertFalse(ExplicitMappingNativeScalarProbe.accepts(xml, scope, mapOf("/data/renamed" to " ")))
    }

    @Test fun signedReceiptBoundDeliveryValidatesNativeValuesButNeverGrantsAuthority() {
        XFormsModule().registerModule()
        val xml = form()
        val scope = scope(xml, ExplicitScalarType.TEXT)
        val verifier = ExplicitMappingAuthorizationVerifier
        val keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
        val canonical = verifier.canonicalBytes(scope)
        val signer = Signature.getInstance("Ed25519")
        signer.initSign(keys.private)
        signer.update(canonical)
        val envelope = ExplicitMappingAuthorizationVerifier.ConsentBoundEnvelope(scope,
            Base64.getUrlEncoder().withoutPadding().encodeToString(signer.sign()))
        val receipt = ExplicitMappingRestrictedDeliveryVerifier.Receipt(id(11), id(1), id(4), id(12))
        val answers = mapOf("/data/renamed" to " synthetic café ")
        val commitment = ExplicitMappingRestrictedDeliveryVerifier.commitment(envelope, receipt, answers)
        val expected = ExplicitMappingAuthorizationVerifier.Expected(verifier.sha256(canonical),
            id(9), "synthetic-key")
        val allow = ExplicitMappingAuthorizationVerifier.ConsentBoundVeto { _, _, _ -> false }
        val blocked = "BLOCKED_RESTRICTED_DELIVERY_EVIDENCE"
        fun inspect(values: Map<String, String> = answers, formXml: String = xml,
                    received: ExplicitMappingRestrictedDeliveryVerifier.Receipt = receipt,
                    now: Long = 1790000002,
                    veto: ExplicitMappingAuthorizationVerifier.ConsentBoundVeto? = allow) =
            ExplicitMappingRestrictedDeliveryVerifier.inspect(envelope, received, values, formXml,
                receipt, commitment, keys.public, expected, now, veto)
        val proof = inspect()
        assertEquals("VERIFIED_RESTRICTED_DELIVERY_EVIDENCE_ONLY_NO_OPERATIONAL_GRANT", proof.state)
        assertFalse(proof.canReadHistoricalAnswers)
        assertFalse(proof.canTransfer)
        assertFalse(proof.canFinalize)
        assertFalse(proof.canUpload)
        assertFalse(proof.toString().contains("synthetic café"))
        assertEquals(blocked, inspect(values = mapOf("/data/renamed" to "changed")).state)
        assertEquals(blocked, inspect(values = answers + ("/data/extra" to "hidden")).state)
        assertEquals(blocked, inspect(formXml = xml + " ").state)
        assertEquals(blocked, inspect(received = receipt.copy(requestId = id(13))).state)
        assertEquals(blocked, inspect(now = 1790000060).state)
        assertEquals(blocked, inspect(veto = null).state)
        var checks = 0
        assertEquals(blocked, inspect(veto = ExplicitMappingAuthorizationVerifier.ConsentBoundVeto { _, _, _ ->
            ++checks > 1
        }).state)
        assertEquals(2, checks)
    }

    @Test fun disposableImportPreservesTargetDefaultsAndDoesNotReusePartialState() {
        XFormsModule().registerModule()
        val xml = form()
            .replace("<renamed/>", "<renamed/><defaulted>target default</defaulted><unmapped/>")
            .replace("</model>", "<bind nodeset=\"/data/defaulted\" type=\"string\"/><bind nodeset=\"/data/unmapped\" type=\"string\"/></model>")
        val scope = scope(xml, ExplicitScalarType.TEXT)
        val first = requireNotNull(ExplicitMappingNativeScalarProbe.prepareDisposable(
            xml, scope, mapOf("/data/renamed" to " first answer ")))
        val root = first.mainInstance.root
        assertEquals(" first answer ", requireNotNull(root.getChild("renamed", 0)).value?.value)
        assertEquals("target default", requireNotNull(root.getChild("defaulted", 0)).value?.value)
        org.junit.Assert.assertNull(requireNotNull(root.getChild("unmapped", 0)).value)
        org.junit.Assert.assertNull(ExplicitMappingNativeScalarProbe.prepareDisposable(
            xml, scope, mapOf("/data/renamed" to "")))
        val second = requireNotNull(ExplicitMappingNativeScalarProbe.prepareDisposable(
            xml, scope, mapOf("/data/renamed" to "second answer")))
        org.junit.Assert.assertNotSame(first, second)
        assertEquals(" first answer ", requireNotNull(root.getChild("renamed", 0)).value?.value)
        assertEquals("second answer", requireNotNull(second.mainInstance.root.getChild("renamed", 0)).value?.value)
        assertEquals("target default", requireNotNull(second.mainInstance.root.getChild("defaulted", 0)).value?.value)
    }

    @Test fun rejectsTypeMismatchAndInvalidInteger() {
        XFormsModule().registerModule()
        val xml = form("int")
        val scope = scope(xml, ExplicitScalarType.INTEGER)
        assertTrue(ExplicitMappingNativeScalarProbe.accepts(xml, scope, mapOf("/data/renamed" to "42")))
        assertFalse(ExplicitMappingNativeScalarProbe.accepts(xml, scope, mapOf("/data/renamed" to "2147483648")))
        assertFalse(ExplicitMappingNativeScalarProbe.accepts(xml, scope(xml, ExplicitScalarType.TEXT),
            mapOf("/data/renamed" to "42")))
    }
}
