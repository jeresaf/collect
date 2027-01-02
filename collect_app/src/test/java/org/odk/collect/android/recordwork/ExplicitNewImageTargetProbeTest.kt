package org.odk.collect.android.recordwork

import org.javarosa.model.xform.XFormsModule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.UUID

class ExplicitNewImageTargetProbeTest {
    private val target = UUID(0,3)
    private val image = "/data/photo"
    private val scalars = setOf("/data/name")
    private val form = """
        <h:html xmlns:h="http://www.w3.org/1999/xhtml" xmlns="http://www.w3.org/2002/xforms">
          <h:head><h:title>New image candidate</h:title><model>
            <instance><data id="household" version="2"><meta><instanceID/><deprecatedID/></meta><name/><photo/></data></instance>
            <bind nodeset="/data/meta/instanceID" type="string"/>
            <bind nodeset="/data/meta/deprecatedID" type="string"/>
            <bind nodeset="/data/name" type="string"/>
            <bind nodeset="/data/photo" type="binary"/>
          </model></h:head>
          <h:body><input ref="/data/name"><label>Name</label></input>
            <upload ref="/data/photo" mediatype="image/*"><label>New photo</label></upload>
          </h:body>
        </h:html>
    """.trimIndent()
    @Before fun register() { XFormsModule().registerModule() }

    private fun hash(xml: String) = ExplicitNewImageApproval.sha256(xml.toByteArray(Charsets.UTF_8))
    private fun accepts(xml: String) = ExplicitNewImageTargetProbe.accepts(xml,hash(xml),target,image,scalars)

    @Test fun exactBlankNativeImageField() {
        assertTrue(accepts(form))
        assertFalse(ExplicitNewImageTargetProbe.accepts(form,"0".repeat(64),target,image,scalars))
        assertFalse(ExplicitNewImageTargetProbe.accepts(form,hash(form),target,image,setOf(image)))
        assertFalse(ExplicitNewImageTargetProbe.accepts(form,hash(form),target,"/data/other",scalars))
    }

    @Test fun nativeAndStaticTargetProfileRefuseUnsupportedVariantsEvenWithFreshHashes() {
        val upload = """<upload ref="/data/photo" mediatype="image/*"><label>New photo</label></upload>"""
        for (changed in listOf(
            form.replace("image/*","audio/*"),
            form.replace("""type="binary"""","""type="string""""),
            form.replace("<photo/>","<photo>old.jpg</photo>"),
            form.replace("<photo/>","<photo/><photo/>"),
            form.replace(upload,upload + upload),
            form.replace("""/data/photo" mediatype""","""/data/other" mediatype"""),
            form.replace("""type="binary"""","""type="binary" readonly="true()""""),
            form.replace("""type="string"/>""","""type="string" calculate="1"/>"""),
            form.replace("</model>","""<instance id="external" src="https://example.invalid/form"/></model>"""),
            form.replace(upload,"""<repeat nodeset="/data/photo">$upload</repeat>"""),
            form.replace("</h:body>","""<action><setvalue ref="/data/photo" value="'old.jpg'"/></action></h:body>"""),
            form.replace("</model>","""<bind nodeset="/data/photo" type="binary"/></model>"""),
            form.replace("<photo/>","<photo/><other/>").replace("</model>","""<bind nodeset="/data/other" type="binary"/></model>"""),
            """<!DOCTYPE html [<!ENTITY attacker SYSTEM "file:///etc/passwd">]>""" + form)) {
            assertFalse(accepts(changed))
        }
    }

    @Test fun signedInventoryAndExactTargetAreQualifiedTogether() {
        assertEquals("ca2cd79c13f58c109de7056fcda15efd5b471a8ee5c41f869ba2659ff47932c0",hash(form))
        fun id(n: Long) = UUID(0,n)
        val binding = ExplicitNewImageInventory.Binding(id(1),id(2),id(3),id(4),id(5),id(6),id(7),
            "uuid:" + id(8),"uuid:" + id(9),hash(form),"b".repeat(64),"c".repeat(64),"d".repeat(64))
        val scope = ExplicitNewImageApproval.Scope(UUID.fromString("00000000-0000-0000-0000-000000000012"),
            "45ed8c64c470fa76953fd4d02bbd431ea737ecd8c629e24cead17d5a08556a5e","1".repeat(64),"2".repeat(64),
            "06e3fd8fda29bb60ab59557de61edb0aecdb231134be30e75b455f8e1b792fa9",1790000001,1790000060)
        val env = ExplicitNewImageApproval.Envelope(scope,
            "OdOkZ_OBoo5nvvuZqbNqiFY76A-zAfNhIrEx7tREUaIPNv6sd8F_e7ZV5Ggo91zxTD330Ij9aooUwB24L7QjDw")
        val expected = ExplicitNewImageApproval.Expected(binding,image,"image/png",
            "efcdf5db714395ca91497758820074fe55c64133bb628d14a80e60137f498ec7","06e3fd8fda29bb60ab59557de61edb0aecdb231134be30e75b455f8e1b792fa9","4".repeat(64),1790000000,1790000090)
        val key = requireNotNull(ExplicitMappingAuthorizationVerifier.importPublicKey(java.util.Base64.getDecoder()
            .decode("MCowBQYDK2VwAyEA11qYAYKxCrfVS/7TyWQHOg7hcvPapiMlrwIaaPcHURo=")))
        val bytes = byteArrayOf(0x89.toByte(),0x50,0x4e,0x47,0x0d,0x0a,0x1a,0x0a,1,2,3,4)
        var calls = 0
        val proof = ExplicitNewImageApproval.inspectTarget(env,expected,key,1790000002,bytes,form,scalars) { _, _ ->
            calls++
            false
        }
        assertEquals("VERIFIED_NEW_IMAGE_TARGET_AND_SIGNATURE_EVIDENCE_ONLY_NO_AUTHORITY",proof.state)
        assertEquals(4,calls)
        assertFalse(proof.canTransfer || proof.canFinalize || proof.canUpload)
        calls=0
        assertEquals("BLOCKED_NEW_IMAGE_APPROVAL_EVIDENCE",
            ExplicitNewImageApproval.inspectTarget(env,expected,key,1790000002,bytes,form,scalars) { _, _ -> ++calls == 3 }.state)
        assertEquals("BLOCKED_NEW_IMAGE_APPROVAL_EVIDENCE",
            ExplicitNewImageApproval.inspectTarget(env,expected,key,1790000002,bytes,form.replace("New photo","Changed"),scalars) { _, _ -> false }.state)
    }
}
