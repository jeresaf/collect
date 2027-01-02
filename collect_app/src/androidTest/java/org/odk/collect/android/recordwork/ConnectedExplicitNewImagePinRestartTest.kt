package org.odk.collect.android.recordwork

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.util.Base64
import java.util.Properties
import java.util.UUID

/**
 * Two separate instrumentation invocations with an actual adb force-stop.
 * Fixed independently signed synthetic inventory, not a live server status,
 * operational receipt, capture authorization or upload acknowledgement.
 */
@RunWith(AndroidJUnit4::class)
class ConnectedExplicitNewImagePinRestartTest {
    private val formPin = UUID(0, 10).toString()
    private val clientRequestPin = UUID(0, 11).toString()
    private val completedChild = UUID(0, 12).toString()
    private val scalarValues = mapOf("/data/name" to "Alice & Bob")
    private val root: File
        get() = File(InstrumentationRegistry.getInstrumentation().targetContext.noBackupFilesDir,
            "u06-explicit-new-image-pin-restart")

    private data class Fixture(val local: QuarantinedWorkDraft, val request: ExplicitNewImageStagingStore.Request)

    // Exactly the independently generated signed vector of the platform fixture.
    private fun fixture(): Fixture {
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
        fun uuid(n: Long) = UUID(0,n)
        val binding = ExplicitNewImageInventory.Binding(uuid(1),uuid(2),uuid(3),uuid(4),uuid(5),uuid(6),uuid(7),
            "uuid:" + uuid(8),"uuid:" + uuid(9),ExplicitNewImageApproval.sha256(xml.toByteArray(Charsets.UTF_8)),
            "b".repeat(64),"c".repeat(64),"d".repeat(64))
        val scope = ExplicitNewImageApproval.Scope(UUID.fromString("00000000-0000-0000-0000-000000000012"),
            "45ed8c64c470fa76953fd4d02bbd431ea737ecd8c629e24cead17d5a08556a5e","1".repeat(64),"2".repeat(64),
            "06e3fd8fda29bb60ab59557de61edb0aecdb231134be30e75b455f8e1b792fa9",1790000001,1790000060)
        val expected = ExplicitNewImageApproval.Expected(binding,"/data/photo","image/png",
            "efcdf5db714395ca91497758820074fe55c64133bb628d14a80e60137f498ec7","06e3fd8fda29bb60ab59557de61edb0aecdb231134be30e75b455f8e1b792fa9","4".repeat(64),1790000000,1790000090)
        val key = requireNotNull(ExplicitMappingAuthorizationVerifier.importPublicKey(Base64.getDecoder()
            .decode("MCowBQYDK2VwAyEA11qYAYKxCrfVS/7TyWQHOg7hcvPapiMlrwIaaPcHURo=")))
        val decodedScope = scope.copy(inventorySha256="915add2b79419678d232feca96dc3f9983f9f0e3fd24105f2870e90b0430eac0")
        val decodedEnv = ExplicitNewImageApproval.Envelope(decodedScope,"dvy-VXWzm8wLpZSM1B9dlm7juadIzBecbz9Wh-aHT5GxMCf0BfmyewCcKWu9LU5hX4G3auMLUheeI3UiNbGsDw")
        val decodedExpected = expected.copy(scopeSha256="091ae3e012ba5f0c1f5eca8ead30d641439c63dc360a2459eabbae3fc8dde3f3")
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
        val request = ExplicitNewImageStagingStore.Request(
            decodedEnv, decodedExpected, key, xml, setOf("/data/name"), { 1790000002L }
        ) { _, _ -> false }
        return Fixture(local, request)
    }

    private fun folder(local: QuarantinedWorkDraft) =
        File(root, "recordwork-drafts/${local.projectId}/${local.workId}")

    private fun createVault(local: QuarantinedWorkDraft) {
        val folder = folder(local)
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
        FileOutputStream(File(folder, "binding.properties")).use {
            props.store(it, "Synthetic restart fixture")
            it.fd.sync()
        }
        assertEquals(local, QuarantinedWorkDraftVault(root).read(local.projectId, local.workId,
            local.actorContextSha256))
    }

    private fun statusFor(binding: ExplicitNewImageInventory.Binding, f: ExplicitNewImageStagingStore.FrozenEvidence): JSONObject {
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
        return JSONObject()
            .put("state","COMPLETED_VERIFIED").put("attempt",attempt).put("completion",completion)
    }

    private fun sha(file: File): String {
        require(file.isFile && !java.nio.file.Files.isSymbolicLink(file.toPath()))
        return ExplicitNewImageApproval.sha256(file.readBytes())
    }

    private fun vaultSnapshot(local: QuarantinedWorkDraft): Map<String, String> {
        val folder = folder(local)
        require(folder.isDirectory)
        val names = requireNotNull(folder.list()).toSet()
        assertEquals(setOf("binding.properties", "explicit-v2-new-image.aesgcm",
            "explicit-v2-new-image-frozen.aesgcm", "explicit-v2-new-image-completion-pin.aesgcm",
            "explicit-v2-new-image.lock"), names)
        assertEquals(0L, File(folder, "explicit-v2-new-image.lock").length())
        return names.associateWith { sha(File(folder, it)) }
    }

    private fun deny(action: () -> Unit) {
        assertTrue("Expected fail-closed denial", runCatching(action).exceptionOrNull() is Exception)
    }

    @Test
    fun phaseOneRetainsExactEncryptedImageCompletionPin() {
        check(!root.exists() && !java.nio.file.Files.isSymbolicLink(root.toPath()) && root.mkdir())
        val (local, request) = fixture()
        createVault(local)
        val store = ExplicitNewImageStagingStore(root)
        val image = Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAIAAAD91JpzAAAAFElEQVR4nGP4z8DAAMIM////ZwAAHu8E/KPItPcAAAAASUVORK5CYII=")
        val staged = store.stageSelected(local, request, ByteArrayInputStream(image))
        assertFalse(staged.canTransfer || staged.canFinalize || staged.canUpload)
        assertEquals(request.envelope.scope.inventorySha256, staged.inventory.inventorySha256)
        val frozen = store.freezePackage(local, request, scalarValues, staged.ciphertextSha256)
        assertFalse(frozen.canTransfer || frozen.canFinalize || frozen.canUpload)
        val pinSha = store.retainCompletionPin(local, request, scalarValues, staged.ciphertextSha256,
            frozen.ciphertextSha256, formPin, clientRequestPin)
        val statusJson = statusFor(request.expected.binding, frozen)
        val status = RemoteProtectedAttemptStatus.parse(statusJson)
        val candidate = requireNotNull(ExplicitNewImageCompletionCandidate.inspect(frozen, formPin, clientRequestPin, status))
        val hashes = vaultSnapshot(local)
        assertEquals(staged.ciphertextSha256, hashes["explicit-v2-new-image.aesgcm"])
        assertEquals(frozen.ciphertextSha256, hashes["explicit-v2-new-image-frozen.aesgcm"])
        assertEquals(pinSha, hashes["explicit-v2-new-image-completion-pin.aesgcm"])
        // Only hashes, synthetic generic completion metadata and PID, never
        // clear XML/image or private signing key bytes, are written here.
        val statusFile = File(root, "fixture-status.json")
        check(statusFile.createNewFile())
        FileOutputStream(statusFile).use {
            it.write(statusJson.toString().toByteArray(Charsets.UTF_8))
            it.fd.sync()
        }
        val marker = File(root, "restart.properties")
        check(marker.createNewFile())
        val evidence = Properties().apply {
            setProperty("pid", android.os.Process.myPid().toString())
            setProperty("candidate", candidate)
            setProperty("statusSha256", sha(statusFile))
            hashes.forEach { (name, digest) -> setProperty("vault:$name", digest) }
        }
        FileOutputStream(marker).use {
            evidence.store(it, "Synthetic process boundary evidence")
            it.fd.sync()
        }
    }

    @Test
    fun phaseTwoReconcilesHistoricalPinAfterForceStopWithoutWrites() {
        val (local, request) = fixture()
        val marker = File(root, "restart.properties")
        val statusFile = File(root, "fixture-status.json")
        val markerSha = sha(marker)
        val evidence = Properties().apply { marker.inputStream().use { load(it) } }
        fun requireEvidence(key: String) = requireNotNull(evidence.getProperty(key))
        assertNotEquals(requireEvidence("pid"), android.os.Process.myPid().toString())
        val before = vaultSnapshot(local)
        before.forEach { (name, digest) -> assertEquals(requireEvidence("vault:$name"), digest) }
        val stagedSha = requireEvidence("vault:explicit-v2-new-image.aesgcm")
        val frozenSha = requireEvidence("vault:explicit-v2-new-image-frozen.aesgcm")
        val pinSha = requireEvidence("vault:explicit-v2-new-image-completion-pin.aesgcm")
        val statusSha = requireEvidence("statusSha256")
        assertEquals(statusSha, sha(statusFile))
        val status = RemoteProtectedAttemptStatus.parse(JSONObject(statusFile.readText(Charsets.UTF_8)))
        assertEquals(local, QuarantinedWorkDraftVault(root).read(local.projectId, local.workId,
            local.actorContextSha256))

        // No new live approval or package regeneration before reconciliation.
        var vetoCalls = 0
        val stale = request.copy(nowEpochSecond = { 1790000200L },
            veto = ExplicitNewImageApproval.CurrentVeto { _, _ -> vetoCalls++; true })
        val store = ExplicitNewImageStagingStore(root)
        val candidate = requireEvidence("candidate")
        assertEquals(candidate, store.reconcileRetainedCompletion(local, stale, stagedSha, frozenSha,
            pinSha, formPin, clientRequestPin, status))
        assertEquals(0, vetoCalls)
        assertEquals(candidate, store.reconcileRetainedCompletion(local, stale, stagedSha, frozenSha,
            pinSha, formPin, clientRequestPin, status))
        assertNull(store.reconcileRetainedCompletion(local, stale, stagedSha, frozenSha,
            pinSha, formPin, clientRequestPin,
            status.copy(state = RemoteProtectedAttemptState.BOUND_EXACT_CONTENT_ADMISSIBLE)))
        deny { store.reconcileRetainedCompletion(local, stale, stagedSha, frozenSha,
            "0".repeat(64), formPin, clientRequestPin, status) }
        deny { store.reconcileRetainedCompletion(local, stale, stagedSha, frozenSha,
            pinSha, formPin, formPin, status) }
        deny { store.reconcileRetainedCompletion(local, stale.copy(expected = stale.expected.copy(
            binding = stale.expected.binding.copy(receipt = UUID(0, 10)))), stagedSha, frozenSha,
            pinSha, formPin, clientRequestPin, status) }
        deny { store.recoverFrozenPackage(local, stale, scalarValues, stagedSha, frozenSha) }
        deny { store.retainCompletionPin(local, stale, scalarValues, stagedSha, frozenSha,
            formPin, clientRequestPin) }
        assertEquals(before, vaultSnapshot(local))
        assertEquals(markerSha, sha(marker))
        assertEquals(statusSha, sha(statusFile))
        assertEquals(setOf("recordwork-drafts", "restart.properties", "fixture-status.json"),
            requireNotNull(root.list()).toSet())
        // Remove only this disposable synthetic fixture, after all no-write assertions.
        check(root.deleteRecursively())
    }
}
