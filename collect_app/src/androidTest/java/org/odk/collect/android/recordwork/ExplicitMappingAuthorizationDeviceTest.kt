package org.odk.collect.android.recordwork

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertArrayEquals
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

    @Test
    fun platformChecksExactBlankNativeImageTargetWithoutGrantingRights() {
        val xml = """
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
        val target = UUID(0, 3)
        fun check(candidate: String) = ExplicitNewImageTargetProbe.accepts(candidate,
            ExplicitNewImageApproval.sha256(candidate.toByteArray(Charsets.UTF_8)),target,
            "/data/photo",setOf("/data/name"))
        assertEquals(true,check(xml))
        assertFalse(check(xml.replace("<photo/>","<photo>old.jpg</photo>")))
        assertFalse(check(xml.replace("image/*","audio/*")))
        assertFalse(check(xml.replace("""type="binary"""","""type="binary" readonly="true()"""")))
        assertFalse(ExplicitNewImageTargetProbe.accepts(xml,"0".repeat(64),target,
            "/data/photo",setOf("/data/name")))
        fun uuid(n: Long) = UUID(0,n)
        val binding = ExplicitNewImageInventory.Binding(uuid(1),uuid(2),uuid(3),uuid(4),uuid(5),uuid(6),uuid(7),
            "uuid:" + uuid(8),"uuid:" + uuid(9),ExplicitNewImageApproval.sha256(xml.toByteArray(Charsets.UTF_8)),
            "b".repeat(64),"c".repeat(64),"d".repeat(64))
        val scope = ExplicitNewImageApproval.Scope(UUID.fromString("00000000-0000-0000-0000-000000000012"),
            "45ed8c64c470fa76953fd4d02bbd431ea737ecd8c629e24cead17d5a08556a5e","1".repeat(64),"2".repeat(64),
            "06e3fd8fda29bb60ab59557de61edb0aecdb231134be30e75b455f8e1b792fa9",1790000001,1790000060)
        val env = ExplicitNewImageApproval.Envelope(scope,"OdOkZ_OBoo5nvvuZqbNqiFY76A-zAfNhIrEx7tREUaIPNv6sd8F_e7ZV5Ggo91zxTD330Ij9aooUwB24L7QjDw")
        val expected = ExplicitNewImageApproval.Expected(binding,"/data/photo","image/png",
            "efcdf5db714395ca91497758820074fe55c64133bb628d14a80e60137f498ec7","06e3fd8fda29bb60ab59557de61edb0aecdb231134be30e75b455f8e1b792fa9","4".repeat(64),1790000000,1790000090)
        val key = requireNotNull(ExplicitMappingAuthorizationVerifier.importPublicKey(Base64.getDecoder()
            .decode("MCowBQYDK2VwAyEA11qYAYKxCrfVS/7TyWQHOg7hcvPapiMlrwIaaPcHURo=")))
        val bytes = byteArrayOf(0x89.toByte(),0x50,0x4e,0x47,0x0d,0x0a,0x1a,0x0a,1,2,3,4)
        val proof = ExplicitNewImageApproval.inspectTarget(env,expected,key,1790000002,bytes,xml,setOf("/data/name")) { _, _ -> false }
        assertEquals("VERIFIED_NEW_IMAGE_TARGET_AND_SIGNATURE_EVIDENCE_ONLY_NO_AUTHORITY",proof.state)
        assertFalse(proof.canTransfer || proof.canUpload)
        assertEquals("BLOCKED_NEW_IMAGE_APPROVAL_EVIDENCE",
            ExplicitNewImageApproval.inspectTarget(env,expected,key,1790000002,bytes,
                xml.replace("New photo","Changed"),setOf("/data/name")) { _, _ -> false }.state)
        assertEquals("BLOCKED_NEW_IMAGE_APPROVAL_EVIDENCE",ExplicitNewImageApproval.inspectDecodedTarget(
            env,expected,key,1790000002,bytes,xml,setOf("/data/name")) { _, _ -> false }.state)
        val decodedScope = scope.copy(inventorySha256="915add2b79419678d232feca96dc3f9983f9f0e3fd24105f2870e90b0430eac0")
        val decodedEnv = ExplicitNewImageApproval.Envelope(decodedScope,"dvy-VXWzm8wLpZSM1B9dlm7juadIzBecbz9Wh-aHT5GxMCf0BfmyewCcKWu9LU5hX4G3auMLUheeI3UiNbGsDw")
        val decodedExpected = expected.copy(scopeSha256="091ae3e012ba5f0c1f5eca8ead30d641439c63dc360a2459eabbae3fc8dde3f3")
        val realImage = Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAIAAAD91JpzAAAAFElEQVR4nGP4z8DAAMIM////ZwAAHu8E/KPItPcAAAAASUVORK5CYII=")
        var checks = 0
        val decoded = ExplicitNewImageApproval.inspectDecodedTarget(decodedEnv,decodedExpected,key,1790000002,
            realImage,xml,setOf("/data/name")) { _, _ -> checks++; false }
        assertEquals("VERIFIED_NEW_IMAGE_DECODED_TARGET_SIGNATURE_EVIDENCE_ONLY_NO_AUTHORITY",decoded.state)
        assertEquals(6,checks)
        assertFalse(decoded.canReadHistoricalAnswers || decoded.canTransfer || decoded.canFinalize || decoded.canUpload)
        checks = 0
        assertEquals("BLOCKED_NEW_IMAGE_APPROVAL_EVIDENCE",ExplicitNewImageApproval.inspectDecodedTarget(
            decodedEnv,decodedExpected,key,1790000002,realImage,xml,setOf("/data/name")) { _, _ -> ++checks == 5 }.state)
        assertEquals("BLOCKED_NEW_IMAGE_APPROVAL_EVIDENCE",ExplicitNewImageApproval.inspectDecodedTarget(
            decodedEnv,decodedExpected,key,1790000002,realImage.copyOf().apply { this[lastIndex] = 0 },

            xml,setOf("/data/name")) { _, _ -> false }.state)
        qualifyEncryptedNewImageStaging(xml, binding, decodedEnv, decodedExpected, key, realImage)
    }

    /**
     * A fixed, disposable local vault fixture supports the independently
     * signed exact inventory vector above. This is NOT a live receipt or
     * revision provider; the synthetic current-veto test supplies that seam.
     */
    private fun qualifyEncryptedNewImageStaging(
        xml: String, binding: ExplicitNewImageInventory.Binding,
        envelope: ExplicitNewImageApproval.Envelope, expected: ExplicitNewImageApproval.Expected,
        key: java.security.PublicKey, image: ByteArray
    ) {
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val root = java.io.File.createTempFile("explicit-new-image-", ".fixture", context.noBackupFilesDir)
        check(root.delete() && root.mkdir())
        try {
            val local = QuarantinedWorkDraft(
                projectId = "fixture-project", actorContextSha256 = "a".repeat(64),
                workId = binding.work.toString(), sourceSubmissionId = binding.source.toString(),
                sourceInstanceId = binding.sourceInstance, targetFormVersionId = binding.target.toString(),
                targetFormId = "household", targetVersion = "2", workType = RecordWorkType.AMENDMENT,
                visitKey = null, reservedInstanceId = binding.reservedInstance,
                sourceXmlSha256 = "e".repeat(64), sourceXFormSha256 = "f".repeat(64),
                targetXFormSha256 = binding.targetXFormSha256, reviewedPaths = 2,
                validationTransfers = 1, requiresDeprecatedId = true
            )
            val folder = java.io.File(root, "recordwork-drafts/${local.projectId}/${local.workId}")
            check(folder.mkdirs())
            val props = java.util.Properties().apply {
                mapOf("projectId" to local.projectId, "actorContextSha256" to local.actorContextSha256,
                    "workId" to local.workId, "sourceSubmissionId" to local.sourceSubmissionId,
                    "sourceInstanceId" to local.sourceInstanceId,
                    "targetFormVersionId" to local.targetFormVersionId, "targetFormId" to local.targetFormId,
                    "targetVersion" to local.targetVersion, "workType" to local.workType.name, "visitKey" to "",
                    "reservedInstanceId" to local.reservedInstanceId, "sourceXmlSha256" to local.sourceXmlSha256,
                    "sourceXFormSha256" to local.sourceXFormSha256.orEmpty(), "targetXFormSha256" to local.targetXFormSha256,
                    "reviewedPaths" to local.reviewedPaths.toString(),
                    "validationTransfers" to local.validationTransfers.toString(), "requiresDeprecatedId" to "true"
                ).forEach { (k, v) -> setProperty(k,v) }
                setProperty("integritySha256", QuarantinedWorkDraftVault.sha256(
                    stringPropertyNames().sorted().joinToString("\n") { it + "=" + getProperty(it) }))
            }
            java.io.File(folder,"binding.properties").outputStream().use { props.store(it,"Synthetic fixture") }
            assertEquals(local,QuarantinedWorkDraftVault(root).read(local.projectId,local.workId,local.actorContextSha256))
            fun store() = ExplicitNewImageStagingStore(root)
            val request = ExplicitNewImageStagingStore.Request(
                envelope,expected,key,xml,setOf("/data/name"),{1790000002L}
            ) { _, _ ->
                check(!Thread.holdsLock(ProtectedDraftComponentLock.monitor))
                false
            }
            val file = java.io.File(folder,"explicit-v2-new-image.aesgcm")
            val source = java.io.ByteArrayInputStream(image)
            assertNull(store().recover(local,request))
            var closed = false
            var vetoChecks = 0
            val lateVeto = request.copy(veto = ExplicitNewImageApproval.CurrentVeto { _, _ ->
                check(!Thread.holdsLock(ProtectedDraftComponentLock.monitor))
                ++vetoChecks == 11
            })
            denyNewImage {
                store().stageSelected(local,lateVeto,object : java.io.ByteArrayInputStream(image) {
                    override fun close() { closed = true; super.close() }
                })
            }
            assertEquals(11,vetoChecks)
            assertEquals(true,closed)
            assertFalse(file.exists())
            denyNewImage { store().stageSelected(local,request.copy(nowEpochSecond={1790000060L}),source) }
            denyNewImage { store().stageSelected(local,request,java.io.ByteArrayInputStream(ByteArray(1_500_001))) }
            assertFalse(file.exists())
            var clockReads = 0
            denyNewImage { store().stageSelected(local,request.copy(nowEpochSecond={
                if (++clockReads >= 9) 1790000060L else 1790000002L
            }),java.io.ByteArrayInputStream(image)) }
            assertFalse(file.exists())
            val staged = store().stageSelected(local,request,java.io.ByteArrayInputStream(image))
            assertEquals("QUARANTINED_EXPLICIT_NEW_IMAGE_NO_AUTHORITY",staged.state)
            assertEquals(envelope.scope.inventorySha256,staged.inventory.inventorySha256)
            assertEquals(ExplicitNewImageApproval.sha256(image),staged.inventory.sha256)
            assertFalse(staged.canReadHistoricalAnswers || staged.canTransfer || staged.canFinalize || staged.canUpload)
            assertEquals("protected-eabf34e7eeda7903bdbc7ba167526728bb4a0727539079f39df1bb7c01b8ce53.png",staged.inventory.filename)
            assertEquals(image.size+30L,file.length())
            val encrypted = file.readBytes()
            assertEquals(staged.ciphertextSha256,ExplicitNewImageApproval.sha256(encrypted))
            assertFalse(encrypted.asList().windowed(image.size).any { it.toByteArray().contentEquals(image) })
            assertEquals(setOf("binding.properties","explicit-v2-new-image.aesgcm","explicit-v2-new-image.lock"),folder.list().orEmpty().toSet())
            // Recreate the store and keystore wrapper; readback never returns bytes.
            assertEquals(staged,store().recover(local,request,staged.ciphertextSha256))
            assertEquals(staged,store().stageSelected(local,request,java.io.ByteArrayInputStream(image)))
            val scalarValues = mapOf("/data/name" to "Alice & Bob")
            val fixture = "<data id=\"household\" version=\"2\"><meta><instanceID>" +
                binding.reservedInstance + "</instanceID><deprecatedID>" + binding.sourceInstance +
                "</deprecatedID></meta><name>Alice &amp; Bob</name><photo>" +
                staged.inventory.filename + "</photo></data>"
            val fixtureBytes = fixture.toByteArray(Charsets.UTF_8)
            val template = RecordWorkSafeXml.parse(xml,524288,19,10000)
            assertEquals(310,fixtureBytes.size)
            assertEquals("645a44df5269f92052faffcf7cfbbb0168c0a73171d5cfaa7b7f8824bd96806a",
                ExplicitNewImageApproval.sha256(fixtureBytes))
            assertEquals("ae574916dcc8624be6b43b2a71b27abc6f2788f6d2e535cd63dee93ce6a5f6c5",
                ExplicitNewImageXmlReferenceProfile.commitment(staged.inventory.inventorySha256,
                    ExplicitNewImageApproval.sha256(fixtureBytes),fixtureBytes.size))
            assertEquals(true,ExplicitNewImageXmlReferenceProfile.accepts(template,
                RecordWorkSafeXml.parse(fixture,524288,12,10000),staged.inventory.fieldPath,
                staged.inventory.filename,binding.sourceInstance,binding.reservedInstance,scalarValues))
            assertFalse(ExplicitNewImageXmlReferenceProfile.accepts(template,
                RecordWorkSafeXml.parse(fixture.replace(staged.inventory.filename,"old.jpg"),524288,12,10000),
                staged.inventory.fieldPath,staged.inventory.filename,binding.sourceInstance,binding.reservedInstance,scalarValues))
            val independentFrame = ExplicitNewImageFrozenFrame.encode(expected.scopeSha256,
                staged.inventory.inventorySha256,staged.inventory.fieldPath,staged.inventory.filename,
                staged.inventory.mime,fixtureBytes,image)
            try {
                assertEquals(886,independentFrame.size)
                assertEquals("622fb1437282de17d3b54bb907d9fa143278bb2aa1ad428cb0b13fcfb17b7957",
                    ExplicitNewImageFrozenFrame.sha(independentFrame))
            } finally { independentFrame.fill(0) }
            val wireVector = ProtectedWireCommitment.compute(binding.project.toString(),binding.actor.toString(),
                binding.work.toString(),binding.source.toString(),binding.target.toString(),binding.attempt.toString(),
                binding.reservedInstance,RecordWorkType.AMENDMENT,ProtectedAttemptedPackageEvidence(
                    fixtureBytes.size,ExplicitNewImageApproval.sha256(fixtureBytes),listOf(ProtectedAttachmentEvidence(
                        staged.inventory.filename,staged.inventory.mime,image.size,staged.inventory.sha256))))
            assertEquals("7a08bfc6efdb991eade8a244aa8b657b43db9b8abd7b158d81c4cbbd83d310ec",wireVector)
            val native = requireNotNull(store().inspectNativeXml(local,request,scalarValues,staged.ciphertextSha256))
            assertEquals(staged.inventory.inventorySha256,native.inventorySha256)
            assertEquals(staged.inventory.filename,native.filename)
            assertEquals(ExplicitNewImageXmlReferenceProfile.commitment(native.inventorySha256,native.xmlSha256,
                native.xmlBytes),native.referenceSha256)
            assertEquals(native,store().inspectNativeXml(local,request,scalarValues,staged.ciphertextSha256))
            assertFalse(native.canTransfer || native.canFinalize || native.canUpload)
            assertNull(store().inspectNativeXml(local,request,mapOf("/data/name" to ""),staged.ciphertextSha256))
            assertNull(store().inspectNativeXml(local,request,mapOf("/data/name" to staged.inventory.filename),staged.ciphertextSha256))
            denyNewImage { store().inspectNativeXml(local,request,mapOf("/data/other" to "Changed"),staged.ciphertextSha256) }
            var nativeVetoChecks = 0
            denyNewImage { store().inspectNativeXml(local,request.copy(veto=ExplicitNewImageApproval.CurrentVeto { _, _ ->
                ++nativeVetoChecks == 11
            }),scalarValues,staged.ciphertextSha256) }
            assertEquals(11,nativeVetoChecks)
            val frozenFile = java.io.File(folder,"explicit-v2-new-image-frozen.aesgcm")
            denyNewImage { store().recoverFrozenPackage(local,request,scalarValues,
                staged.ciphertextSha256,"0".repeat(64)) }
            assertFalse(frozenFile.exists())
            var freezeVeto = 0
            denyNewImage { store().freezePackage(local,request.copy(veto=ExplicitNewImageApproval.CurrentVeto { _, _ ->
                ++freezeVeto == 11
            }),scalarValues,staged.ciphertextSha256) }
            assertEquals(11,freezeVeto)
            assertFalse(frozenFile.exists())
            val frozen = store().freezePackage(local,request,scalarValues,staged.ciphertextSha256)
            assertEquals(native,frozen.reference)
            assertEquals(ProtectedWireCommitment.compute(binding.project.toString(),binding.actor.toString(),
                binding.work.toString(),binding.source.toString(),binding.target.toString(),binding.attempt.toString(),
                binding.reservedInstance,RecordWorkType.AMENDMENT,ProtectedAttemptedPackageEvidence(
                    native.xmlBytes,native.xmlSha256,listOf(ProtectedAttachmentEvidence(
                        staged.inventory.filename,staged.inventory.mime,image.size,staged.inventory.sha256)))),
                frozen.wireSha256)
            assertFalse(frozen.canTransfer || frozen.canFinalize || frozen.canUpload)
            assertEquals(frozen.packageBytes+30L,frozenFile.length())
            val frozenCiphertext = frozenFile.readBytes()
            assertEquals(frozen.ciphertextSha256,ExplicitNewImageApproval.sha256(frozenCiphertext))
            assertEquals(frozen,store().recoverFrozenPackage(local,request,scalarValues,
                staged.ciphertextSha256,frozen.ciphertextSha256))
            // Candidate status uses synthetic completed-response metadata only.
            // Derive the expected pin from the real encrypted native package;
            // no generic status is permitted to authorize a V2 receipt.
            val formPin = UUID(0,10).toString()
            val clientRequestPin = UUID(0,11).toString()
            val completedChild = UUID(0,12).toString()
            fun statusFor(f: ExplicitNewImageStagingStore.FrozenEvidence): RemoteProtectedAttemptStatus {
                val inventory = f.inventory
                val completion = org.json.JSONObject()
                    .put("workId",binding.work.toString()).put("sourceSubmissionId",binding.source.toString())
                    .put("sourceInstanceId",binding.sourceInstance).put("targetFormVersionId",binding.target.toString())
                    .put("formId",formPin).put("visitKey",org.json.JSONObject.NULL)
                    .put("submissionId",completedChild).put("instanceId",binding.reservedInstance)
                    .put("xmlBytes",f.reference.xmlBytes).put("xmlSha256",f.reference.xmlSha256)
                    .put("attachments",org.json.JSONArray().put(org.json.JSONObject()
                        .put("filename",inventory.filename).put("mime",inventory.mime)
                        .put("bytes",inventory.bytes).put("sha256",inventory.sha256)))
                val attempt = org.json.JSONObject()
                    .put("projectId",binding.project.toString()).put("actorId",binding.actor.toString())
                    .put("workId",binding.work.toString()).put("sourceId",binding.source.toString())
                    .put("targetVersionId",binding.target.toString()).put("attemptId",binding.attempt.toString())
                    .put("formId",formPin).put("clientRequestId",clientRequestPin)
                    .put("instanceId",binding.reservedInstance).put("wireSha256",f.wireSha256)
                    .put("acceptedSubmissionId",completedChild)
                return RemoteProtectedAttemptStatus.parse(org.json.JSONObject()
                    .put("state","COMPLETED_VERIFIED").put("attempt",attempt).put("completion",completion))
            }
            val completed = statusFor(frozen)
            fun inspect(status: RemoteProtectedAttemptStatus) = ExplicitNewImageCompletionCandidate.inspect(
                frozen,formPin,clientRequestPin,status)
            val candidate = requireNotNull(inspect(completed))
            assertEquals(candidate,ExplicitNewImageCompletionCandidate.inspect(
                store().recoverFrozenPackage(local,request,scalarValues,
                    staged.ciphertextSha256,frozen.ciphertextSha256),formPin,clientRequestPin,completed))
            val pinFile=java.io.File(folder,"explicit-v2-new-image-completion-pin.aesgcm")
            val stale=request.copy(nowEpochSecond={1790000200L},
                veto=ExplicitNewImageApproval.CurrentVeto { _, _ -> true })
            denyNewImage { store().retainCompletionPin(local,stale,scalarValues,
                staged.ciphertextSha256,frozen.ciphertextSha256,formPin,clientRequestPin) }
            assertFalse(pinFile.exists())
            denyNewImage { store().reconcileRetainedCompletion(local,request,
                staged.ciphertextSha256,frozen.ciphertextSha256,"0".repeat(64),formPin,clientRequestPin,completed) }
            val pinSha=store().retainCompletionPin(local,request,scalarValues,
                staged.ciphertextSha256,frozen.ciphertextSha256,formPin,clientRequestPin)
            val pinBytes=pinFile.readBytes()
            assertEquals(pinSha,ExplicitNewImageApproval.sha256(pinBytes))
            assertEquals(pinSha,store().retainCompletionPin(local,request,scalarValues,
                staged.ciphertextSha256,frozen.ciphertextSha256,formPin,clientRequestPin))
            assertArrayEquals(pinBytes,pinFile.readBytes())
            // Historical comparison remains possible after approval expiry/veto,
            // while normal frozen recovery and any new pin publication deny.
            denyNewImage { store().recoverFrozenPackage(local,stale,scalarValues,
                staged.ciphertextSha256,frozen.ciphertextSha256) }
            assertEquals(candidate,store().reconcileRetainedCompletion(local,stale,
                staged.ciphertextSha256,frozen.ciphertextSha256,pinSha,formPin,clientRequestPin,completed))
            assertNull(store().reconcileRetainedCompletion(local,stale,
                staged.ciphertextSha256,frozen.ciphertextSha256,pinSha,formPin,clientRequestPin,
                completed.copy(state=RemoteProtectedAttemptState.BOUND_EXACT_CONTENT_ADMISSIBLE)))
            denyNewImage { store().reconcileRetainedCompletion(local,stale,
                staged.ciphertextSha256,frozen.ciphertextSha256,pinSha,formPin,formPin,completed) }
            denyNewImage { store().reconcileRetainedCompletion(local,stale.copy(expected=expected.copy(
                binding=binding.copy(receipt=UUID(0,10)))),staged.ciphertextSha256,frozen.ciphertextSha256,
                pinSha,formPin,clientRequestPin,completed) }
            denyNewImage { store().retainCompletionPin(local,request,scalarValues,
                staged.ciphertextSha256,frozen.ciphertextSha256,formPin,formPin) }
            val damagedPin=pinBytes.copyOf().apply { this[lastIndex]=(last().toInt() xor 1).toByte() }
            pinFile.writeBytes(damagedPin)
            denyNewImage { store().reconcileRetainedCompletion(local,stale,
                staged.ciphertextSha256,frozen.ciphertextSha256,pinSha,formPin,clientRequestPin,completed) }
            denyNewImage { store().retainCompletionPin(local,request,scalarValues,
                staged.ciphertextSha256,frozen.ciphertextSha256,formPin,clientRequestPin) }
            assertArrayEquals(damagedPin,pinFile.readBytes())
            // Disposable fixture restores exact bytes only to test recovery;
            // the store itself never repairs or removes a damaged pin.
            pinFile.writeBytes(pinBytes)
            assertEquals(candidate,store().reconcileRetainedCompletion(local,stale,
                staged.ciphertextSha256,frozen.ciphertextSha256,pinSha,formPin,clientRequestPin,completed))
            assertArrayEquals(frozenCiphertext,frozenFile.readBytes())
            assertArrayEquals(encrypted,file.readBytes())
            assertNull(inspect(completed.copy(state=RemoteProtectedAttemptState.BOUND_EXACT_CONTENT_ADMISSIBLE)))
            assertNull(inspect(completed.copy(attempt=completed.attempt.copy(actorId=binding.project.toString()))))
            assertNull(inspect(completed.copy(attempt=completed.attempt.copy(clientRequestId=formPin))))
            assertNull(inspect(completed.copy(attempt=completed.attempt.copy(acceptedSubmissionId=formPin))))
            assertNull(ExplicitNewImageCompletionCandidate.inspect(frozen.copy(binding=binding.copy(receipt=UUID(0,10))),
                formPin,clientRequestPin,completed))
            fun altered(change: (org.json.JSONObject)->Unit): RemoteProtectedAttemptStatus {
                val c=org.json.JSONObject(requireNotNull(completed.completion).toString())
                change(c)
                return completed.copy(completion=c)
            }
            assertNull(inspect(altered { it.put("visitKey","visit") }))
            assertNull(inspect(altered { it.put("xmlSha256","0".repeat(64)) }))
            assertNull(inspect(altered { it.put("xmlBytes",frozen.reference.xmlBytes.toString()) }))
            assertNull(inspect(altered { it.put("extra",true) }))
            assertNull(inspect(altered { it.getJSONArray("attachments").getJSONObject(0).put("bytes", "77") }))
            assertNull(inspect(altered { it.getJSONArray("attachments").getJSONObject(0).put("sha256","0".repeat(64)) }))
            assertNull(inspect(altered { it.getJSONArray("attachments").put(it.getJSONArray("attachments").getJSONObject(0)) }))
            // Independent canonical vector, separate from platform-specific serialization bytes.
            val vector = frozen.copy(packageSha256="622fb1437282de17d3b54bb907d9fa143278bb2aa1ad428cb0b13fcfb17b7957",
                wireSha256=wireVector,reference=native.copy(xmlBytes=fixtureBytes.size,
                    xmlSha256=ExplicitNewImageApproval.sha256(fixtureBytes),
                    referenceSha256="ae574916dcc8624be6b43b2a71b27abc6f2788f6d2e535cd63dee93ce6a5f6c5"))
            assertEquals("7db7e551d693b00585477e97794b4e40868eb13e0ada28c37234d5296dbf1a39",
                ExplicitNewImageCompletionCandidate.inspect(vector,formPin,clientRequestPin,statusFor(vector)))
            assertEquals(frozen,store().freezePackage(local,request,scalarValues,staged.ciphertextSha256))
            denyNewImage { store().freezePackage(local,request,mapOf("/data/name" to "Changed"),staged.ciphertextSha256) }
            denyNewImage { store().recoverFrozenPackage(local,request,scalarValues,
                staged.ciphertextSha256,"0".repeat(64)) }
            val badFrozen = frozenCiphertext.copyOf().apply { this[lastIndex] = (last().toInt() xor 1).toByte() }
            frozenFile.writeBytes(badFrozen)
            denyNewImage { store().reconcileRetainedCompletion(local,stale,
                staged.ciphertextSha256,frozen.ciphertextSha256,pinSha,formPin,clientRequestPin,completed) }
            denyNewImage { store().recoverFrozenPackage(local,request,scalarValues,
                staged.ciphertextSha256,frozen.ciphertextSha256) }
            denyNewImage { store().freezePackage(local,request,scalarValues,staged.ciphertextSha256) }
            assertEquals(ExplicitNewImageApproval.sha256(badFrozen),ExplicitNewImageApproval.sha256(frozenFile.readBytes()))
            assertEquals(staged,store().recover(local,request))
            // A competing cooperating writer must not replace the file. An
            // unavailable lock fails closed and is never deleted/recreated.
            val lockFile = java.io.File(folder,"explicit-v2-new-image.lock")
            java.io.RandomAccessFile(lockFile,"rw").use { other ->
                val lock = other.channel.lock()
                try { denyNewImage { store().recover(local,request) } }
                finally { lock.release() }
            }
            assertEquals(staged,store().recover(local,request))
            assertEquals(0L,lockFile.length())
            denyNewImage { store().recover(local,request,"0".repeat(64)) }
            denyNewImage { store().recover(local,request.copy(scalarPaths=setOf("/data/other"))) }
            denyNewImage { store().recover(local.copy(actorContextSha256="b".repeat(64)),request) }
            denyNewImage { store().recover(local,request.copy(expected=expected.copy(
                binding=binding.copy(receipt=UUID(0,10))))) }
            denyNewImage { store().recover(local,request.copy(expected=expected.copy(
                binding=binding.copy(revisionSha256="9".repeat(64))))) }
            denyNewImage { store().recover(local,request.copy(veto=ExplicitNewImageApproval.CurrentVeto { _, _ -> true })) }
            denyNewImage { store().stageSelected(local,request,java.io.ByteArrayInputStream(
                image.copyOf().apply { this[lastIndex] = 0 })) }
            assertEquals(staged,store().recover(local,request))
            assertEquals(staged.ciphertextSha256,ExplicitNewImageApproval.sha256(file.readBytes()))
            val attemptArea = java.io.File(root,"recordwork-committed/${local.projectId}/${local.workId}")
            check(attemptArea.mkdirs())
            val marker = java.io.File(attemptArea,"protected-explicit-pending.aesgcm")
            check(marker.createNewFile())
            denyNewImage { store().recover(local,request) }
            denyNewImage { store().stageSelected(local,request,java.io.ByteArrayInputStream(image)) }
            check(marker.delete())
            // Damaged publication must never be overwritten or treated as absent.
            val corrupted = encrypted.copyOf().apply { this[lastIndex] = (last().toInt() xor 1).toByte() }
            file.writeBytes(corrupted)
            denyNewImage { store().reconcileRetainedCompletion(local,stale,
                staged.ciphertextSha256,frozen.ciphertextSha256,pinSha,formPin,clientRequestPin,completed) }
            denyNewImage { store().recover(local,request) }
            denyNewImage { store().stageSelected(local,request,java.io.ByteArrayInputStream(image)) }
            assertEquals(ExplicitNewImageApproval.sha256(corrupted),ExplicitNewImageApproval.sha256(file.readBytes()))
            // An unpublished ciphertext temp is not a published slot. This
            // fixture deletes its own corrupted slot only to test absence.
            check(file.delete())
            java.io.File(folder,".explicit-new-image-crash.pending").writeBytes(encrypted)
            assertNull(store().recover(local,request))
            denyNewImage { store().recover(local,request,staged.ciphertextSha256) }
            assertFalse(file.exists())
        } finally { check(root.deleteRecursively()) }
    }

    private fun denyNewImage(action: () -> Unit) {
        var denied = false
        try { action() } catch (_: Exception) { denied = true }
        assertEquals(true,denied)
    }

    @Test
    fun platformActuallyDecodesBoundedNewImageContent() {
        checkDecoded("image/png","iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAIAAAD91JpzAAAAFElEQVR4nGP4z8DAAMIM////ZwAAHu8E/KPItPcAAAAASUVORK5CYII=","886eca293713dd0dc77ee8c492c64e81359f6e0286b79d5f6df20c506466d1e2")
        checkDecoded("image/png","iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAYAAABytg0kAAAAFElEQVR4nGP4z8DwHwyBNBAw/AcAR8oI+ItOQ4UAAAAASUVORK5CYII=","f6b373ee62d8abe053e1decceb83b38627e0ce3df932ce72729f10a2e6e8fc58")
        checkDecoded("image/jpeg","/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDAAMCAgMCAgMDAwMEAwMEBQgFBQQEBQoHBwYIDAoMDAsKCwsNDhIQDQ4RDgsLEBYQERMUFRUVDA8XGBYUGBIUFRT/2wBDAQMEBAUEBQkFBQkUDQsNFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBT/wAARCAACAAIDASIAAhEBAxEB/8QAHwAAAQUBAQEBAQEAAAAAAAAAAAECAwQFBgcICQoL/8QAtRAAAgEDAwIEAwUFBAQAAAF9AQIDAAQRBRIhMUEGE1FhByJxFDKBkaEII0KxwRVS0fAkM2JyggkKFhcYGRolJicoKSo0NTY3ODk6Q0RFRkdISUpTVFVWV1hZWmNkZWZnaGlqc3R1dnd4eXqDhIWGh4iJipKTlJWWl5iZmqKjpKWmp6ipqrKztLW2t7i5usLDxMXGx8jJytLT1NXW19jZ2uHi4+Tl5ufo6erx8vP09fb3+Pn6/8QAHwEAAwEBAQEBAQEBAQAAAAAAAAECAwQFBgcICQoL/8QAtREAAgECBAQDBAcFBAQAAQJ3AAECAxEEBSExBhJBUQdhcRMiMoEIFEKRobHBCSMzUvAVYnLRChYkNOEl8RcYGRomJygpKjU2Nzg5OkNERUZHSElKU1RVVldYWVpjZGVmZ2hpanN0dXZ3eHl6goOEhYaHiImKkpOUlZaXmJmaoqOkpaanqKmqsrO0tba3uLm6wsPExcbHyMnK0tPU1dbX2Nna4uPk5ebn6Onq8vP09fb3+Pn6/9oADAMBAAIRAxEAPwD6v+APhXRb/wCBHw4ubnR7C4uZvDemySzS2qM8jm1jJZiRkkkkkmiiiv8AP3Ov+Rniv+vk/wD0pn45mP8Avtb/ABS/Nn//2Q==","1f767c69d4ce75709f77a34676b178b1d35c7d30fd31743ae68fb7e2ad319fd3")
        assertNull(ExplicitNewImageContent.inspect("image/png",Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAIAAAD91JpzAAAAC0lEQVR4nGNlQAYAAFQABh4+QxAAAAAASUVORK5CYII="))) // bad_filter
        assertNull(ExplicitNewImageContent.inspect("image/png",Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAIAAAD91JpzAAAAC0lEQVR4nGNgAAMAAAcAAbKGrPQAAAAASUVORK5CYII="))) // bad_inflate_short
        assertNull(ExplicitNewImageContent.inspect("image/png",Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAIAAAD91JpzAAAAC0lEQVR4nGNgQAEAAA8AAbVWKT4AAAAASUVORK5CYII="))) // bad_inflate_extra
        assertNull(ExplicitNewImageContent.inspect("image/png",Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAIAAAD91JpzAAAAG0lEQVR4nGP4z8DAAMIM////ZwAAHu8E/GdhcmJhZ2X6oHSoAAAAAElFTkSuQmCC"))) // bad_zlib_trailing
        assertNull(ExplicitNewImageContent.inspect("image/png",Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAEAAAABAACAIAAAB9wbNAAAAAFElEQVR4nGP4z8DAAMIM////ZwAAHu8E/KPItPcAAAAASUVORK5CYII="))) // bad_dimensions
        assertNull(ExplicitNewImageContent.inspect("image/png",Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAIAAAGK06rlAAAAFElEQVR4nGP4z8DAAMIM////ZwAAHu8E/KPItPcAAAAASUVORK5CYII="))) // bad_interlace
        assertNull(ExplicitNewImageContent.inspect("image/png",Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAIAAAD91JpzAAAADnRFWHRjb250ZXh0AGhpZGRlbgDOr+wAAAAUSURBVHicY/jPwMAAwgz///9nAAAe7wT8o8i09wAAAABJRU5ErkJggg=="))) // bad_ancillary
        assertNull(ExplicitNewImageContent.inspect("image/jpeg",Base64.getDecoder().decode("/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDAAMCAgMCAgMDAwMEAwMEBQgFBQQEBQoHBwYIDAoMDAsKCwsNDhIQDQ4RDgsLEBYQERMUFRUVDA8XGBYUGBIUFRT/2wBDAQMEBAUEBQkFBQkUDQsNFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBT/wgARCAACAAIDASIAAhEBAxEB/8QAFQABAQAAAAAAAAAAAAAAAAAAAAf/xAAVAQEBAAAAAAAAAAAAAAAAAAAGCP/aAAwDAQACEAMQAAABq4n4b//EABcQAAMBAAAAAAAAAAAAAAAAAAIDBQT/2gAIAQEAAQUCgZUnC//EABkRAAEFAAAAAAAAAAAAAAAAAAABAgQzcf/aAAgBAwEBPwGRc/VP/8QAGhEAAAcAAAAAAAAAAAAAAAAAAAEDBDRysf/aAAgBAgEBPwF7JVsej//EABsQAAIBBQAAAAAAAAAAAAAAAAECAwAEBSIx/9oACAEBAAY/AsczQozG2jJJXuor/8QAFhABAQEAAAAAAAAAAAAAAAAAAQAx/9oACAEBAAE/IT8SlVbN/9oADAMBAAIAAwAAABD3/8QAFxEAAwEAAAAAAAAAAAAAAAAAAAFR8P/aAAgBAwEBPxDYrP/EABYRAAMAAAAAAAAAAAAAAAAAAABR8P/aAAgBAgEBPxCSx//EABYQAQEBAAAAAAAAAAAAAAAAAAEAEf/aAAgBAQABPxBH1Cqoomqqqt//2Q=="))) // bad_progressive
        assertNull(ExplicitNewImageContent.inspect("image/jpeg",Base64.getDecoder().decode("/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDAAMCAgMCAgMDAwMEAwMEBQgFBQQEBQoHBwYIDAoMDAsKCwsNDhIQDQ4RDgsLEBYQERMUFRUVDA8XGBYUGBIUFRT/2wBDAQMEBAUEBQkFBQkUDQsNFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBT/wAARCAACAAIDASIAAhEBAxEB/8QAHwAAAQUBAQEBAQEAAAAAAAAAAAECAwQFBgcICQoL/8QAtRAAAgEDAwIEAwUFBAQAAAF9AQIDAAQRBRIhMUEGE1FhByJxFDKBkaEII0KxwRVS0fAkM2JyggkKFhcYGRolJicoKSo0NTY3ODk6Q0RFRkdISUpTVFVWV1hZWmNkZWZnaGlqc3R1dnd4eXqDhIWGh4iJipKTlJWWl5iZmqKjpKWmp6ipqrKztLW2t7i5usLDxMXGx8jJytLT1NXW19jZ2uHi4+Tl5ufo6erx8vP09fb3+Pn6/8QAHwEAAwEBAQEBAQEBAQAAAAAAAAECAwQFBgcICQoL/8QAtREAAgECBAQDBAcFBAQAAQJ3AAECAxEEBSExBhJBUQdhcRMiMoEIFEKRobHBCSMzUvAVYnLRChYkNOEl8RcYGRomJygpKjU2Nzg5OkNERUZHSElKU1RVVldYWVpjZGVmZ2hpanN0dXZ3eHl6goOEhYaHiImKkpOUlZaXmJmaoqOkpaanqKmqsrO0tba3uLm6wsPExcbHyMnK0tPU1dbX2Nna4uPk5ebn6Onq8vP09fb3+Pn6/9oADAMBAAIRAxEAPwAA/9k="))) // bad_jpeg_entropy
        assertNull(ExplicitNewImageContent.inspect("image/png",Base64.getDecoder().decode("iVBORw0KGgoBAgME")))
        assertNull(ExplicitNewImageContent.inspect("image/png",ByteArray(1_500_001)))
    }

    private fun checkDecoded(mime: String, encoded: String, hash: String) {
        val image = Base64.getDecoder().decode(encoded)
        val decoded = requireNotNull(ExplicitNewImageContent.inspect(mime,image))
        assertEquals(mime,decoded.mime)
        assertEquals(2,decoded.width)
        assertEquals(2,decoded.height)
        assertEquals(image.size,decoded.bytes)
        assertEquals(hash,decoded.sha256)
        assertEquals(encoded,Base64.getEncoder().encodeToString(image))
        assertNull(ExplicitNewImageContent.inspect(mime,image.copyOf(image.size+1)))
        assertNull(ExplicitNewImageContent.inspect(if (mime == "image/png") "image/jpeg" else "image/png",image))
    }
}
