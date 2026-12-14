package org.odk.collect.android.recordwork

import org.javarosa.model.xform.XFormsModule
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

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
