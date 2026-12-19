package org.odk.collect.android.recordwork

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.odk.collect.settings.SettingsProvider
import org.odk.collect.settings.keys.ProjectKeys
import org.odk.collect.shared.settings.Settings
import java.io.File
import java.io.FileOutputStream
import java.net.SocketTimeoutException
import java.net.URL
import java.security.KeyStore
import java.security.PublicKey
import java.security.cert.CertificateFactory
import java.time.Instant
import java.util.Base64
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory

/**
 * Actual device-originated native scalar submission. The disposable host
 * bridge receives only identity and byte inventory, never XML, values or a
 * private signing key. Every phase runs in a distinct instrumentation process.
 */
@RunWith(AndroidJUnit4::class)
class ConnectedNativeExplicitPackageTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val root get() = File(context.noBackupFilesDir, "u06-native-disposable-vault")
    private val project = ProtectedAttemptRemoteClient.SYNTHETIC_PROJECT
    private val namePath = "/data/name"
    private val baseline = "M3D4B2B NONDISCLOSABLE TEST ANSWER"
    private val edited = "synthetic edited answer"
    private val verifier = ExplicitMappingAuthorizationVerifier
    private fun now() = Instant.now().epochSecond
    // Fixed, non-sensitive stage names are the only extra runner diagnostics.
    private var checkpointStage = "START"
    private fun file(name: String) = File(context.noBackupFilesDir, "u06_native_$name")
    private fun read(name: String, max: Long = 32_768L): JSONObject {
        val path = file(name)
        require(path.isFile && !java.nio.file.Files.isSymbolicLink(path.toPath()) && path.length() in 1..max)
        return JSONObject(path.readText(Charsets.UTF_8))
    }
    private fun publish(name: String, data: JSONObject) {
        val output = file(name)
        require(!output.exists() && !java.nio.file.Files.isSymbolicLink(output.toPath()) && output.createNewFile())
        FileOutputStream(output).use { stream ->
            stream.write(data.toString().toByteArray(Charsets.UTF_8))
            stream.fd.sync()
        }
    }

    private data class Fixture(
        val metadata: JSONObject,
        val envelope: ExplicitMappingAuthorizationVerifier.ConsentBoundEnvelope,
        val receipt: ExplicitMappingRestrictedDeliveryVerifier.Receipt,
        val expected: ExplicitMappingAuthorizationVerifier.Expected,
        val key: PublicKey,
        val veto: ExplicitMappingAuthorizationVerifier.ConsentBoundVeto,
        val username: String,
        val password: String,
        val base: String,
        val actorContext: String
    )

    private fun fixture(): Fixture {
        val f = read("fixture.json")
        require(f.getString("mode") == "NATIVE_XML_ONLY" && f.getString("project") == project &&
            f.getString("formId") == "m2_http_form" && f.getString("targetVersion") == "2" &&
            f.getString("verifierReference") == "synthetic-test-only")
        val identity = ExplicitMappingAuthorizationVerifier.Identity(
            f.getString("grant"), project, f.getString("work"), f.getString("recommendation"),
            f.getString("source"), f.getString("target"), f.getString("reviewer"), f.getString("signer"),
            f.getString("sourceInstance"), f.getString("sourceXmlSha256"), f.getString("sourceXFormSha256"),
            f.getString("targetXFormSha256"), f.getString("recommendationSha256"), f.getString("signingKeyId"),
            f.getLong("issuedAt"), f.getLong("notBefore"), f.getLong("expiresAt"))
        val manifest = ExplicitMappingManifest(identity.workId, identity.sourceSubmissionId,
            identity.targetFormVersionId, identity.sourceXFormSha256, identity.targetXFormSha256,
            listOf(ExplicitFieldRule(namePath, namePath, ExplicitScalarType.TEXT)))
        val mapping = ExplicitMappingAuthorizationVerifier.Scope(identity, manifest, f.getString("actor"),
            f.getString("endorsementSha256"), f.getString("consentEvidenceSha256"), f.getLong("consentExpiresAt"))
        val scope = ExplicitMappingAuthorizationVerifier.ConsentBoundScope(mapping,
            ExplicitMappingAuthorizationVerifier.ConsentBinding(f.getString("subjectReferenceSha256"),
                f.getString("verificationEvidenceSha256"), f.getString("verifierReference"),
                f.getLong("consentVerifiedAt"), f.getLong("consentBindingExpiresAt")))
        val envelope = ExplicitMappingAuthorizationVerifier.ConsentBoundEnvelope(scope, f.getString("signature"))
        val expected = ExplicitMappingAuthorizationVerifier.Expected(f.getString("envelopeSha256"),
            f.getString("actor"), f.getString("signingKeyId"))
        val key = requireNotNull(verifier.importPublicKey(Base64.getDecoder().decode(f.getString("publicKey"))))
        require(verifier.sha256(verifier.canonicalBytes(scope)) == expected.canonicalSha256 &&
            verifier.sha256(Base64.getUrlDecoder().decode(envelope.signatureBase64Url)) == f.getString("signatureSha256") &&
            verifier.sha256(f.getString("sourceXForm").toByteArray(Charsets.UTF_8)) == identity.sourceXFormSha256 &&
            verifier.sha256(f.getString("targetXForm").toByteArray(Charsets.UTF_8)) == identity.targetXFormSha256)
        val receipt = ExplicitMappingRestrictedDeliveryVerifier.Receipt(f.getString("receiptId"),
            identity.grantId, identity.recommendationId, f.getString("requestId"))
        // This fixture is independently published only after authenticated
        // server receipt inspection. The actual accepting transaction must
        // recheck live vetoes. No production veto provider is installed here.
        val veto = ExplicitMappingAuthorizationVerifier.ConsentBoundVeto { grant, keyId, evidence ->
            grant != identity.grantId || keyId != identity.signingKeyId ||
                evidence != scope.consent.verificationEvidenceSha256
        }
        val credential = String(Base64.getDecoder().decode(f.getString("syntheticBasic")), Charsets.UTF_8)
        val username = credential.substringBefore(':')
        val password = credential.substringAfter(':')
        val base = "https://10.0.2.2:8443/v1/projects/$project"
        require(username.isNotBlank() && password.isNotBlank())
        return Fixture(f, envelope, receipt, expected, key, veto, username, password, base,
            QuarantinedWorkDraftVault.sha256(project + "\n" + base + "/records\n" + username))
    }
    private fun verified(f: Fixture) {
        assertEquals("VERIFIED_CONSENT_BOUND_V2_EVIDENCE_ONLY_NO_OPERATIONAL_GRANT",
            verifier.inspectV2(f.envelope, f.key, f.expected, now(), f.veto).state)
    }
    private fun binding(f: Fixture) = requireNotNull(QuarantinedWorkDraftVault(root)
        .read(project, f.metadata.getString("work"), f.actorContext))
    private fun store() = ProtectedExplicitReceiptStore(root, AndroidKeyStorePrivateDraftCipher())
    private fun area(b: QuarantinedWorkDraft) = File(root, "recordwork-committed/${b.projectId}/${b.workId}")
    private fun retained(b: QuarantinedWorkDraft): Map<String, String> {
        val draft = File(root, "recordwork-drafts/${b.projectId}/${b.workId}")
        val committed = area(b)
        return listOf(File(draft, "explicit-v2-receipt.aesgcm"), File(draft, "explicit-v2-values.aesgcm"),
            File(draft, "explicit-v2-working.aesgcm"), File(committed, "protected-explicit-package.aesgcm"),
            File(committed, "protected-explicit-pending.aesgcm")).associate { path ->
            require(path.isFile && path.length() in 30L..2_100_000L)
            val bytes = path.readBytes()
            try {
                require(!String(bytes, Charsets.ISO_8859_1).contains(baseline) &&
                    !String(bytes, Charsets.ISO_8859_1).contains(edited))
                path.name to verifier.sha256(bytes)
            } finally { bytes.fill(0) }
        }
    }

    private fun approval(f: Fixture, b: QuarantinedWorkDraft): JSONObject {
        val a = read("approval.json")
        val p = read("proposal.json")
        val q = a.getJSONObject("query")
        require(a.getString("state") == "READY_BOUND_NATIVE_FIXTURE" &&
            a.getString("project") == project && a.getString("work") == b.workId &&
            a.getString("instanceId") == b.reservedInstanceId &&
            a.getString("instanceId") == p.getString("instanceId") &&
            a.getString("revision") == p.getString("revision") &&
            a.getInt("xmlBytes") == p.getInt("xmlBytes") &&
            a.getString("xmlSha256") == p.getString("xmlSha256") &&
            q.getString("wireSha256") == p.getString("wireSha256") &&
            q.getString("attemptId") == f.metadata.getString("attemptId") &&
            q.getString("attemptId") == p.getString("attemptId") &&
            q.getString("receiptId") == f.receipt.receiptId && q.getString("requestId") == f.receipt.requestId &&
            q.getString("envelopeSha256") == f.expected.canonicalSha256 &&
            q.getString("signatureSha256") == f.metadata.getString("signatureSha256"))
        return a
    }

    private fun tls(): SSLContext {
        val certificate = InstrumentationRegistry.getInstrumentation().context.assets.open("u06_t04a_ca.pem").use {
            CertificateFactory.getInstance("X.509").generateCertificate(it)
        }
        val keys = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null)
            setCertificateEntry("native-synthetic-ca", certificate)
        }
        val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
            init(keys)
        }.trustManagers
        return SSLContext.getInstance("TLS").apply { init(null, trust, null) }
    }

    private fun remote(f: Fixture, delay: Boolean, onOpen: (URL) -> Unit): ProtectedAttemptRemoteClient {
        val provider = mock<SettingsProvider>()
        val values = mock<Settings>()
        whenever(provider.getUnprotectedSettings(project)).thenReturn(values)
        whenever(values.getString(ProjectKeys.KEY_SERVER_URL)).thenReturn(f.base)
        whenever(values.getString(ProjectKeys.KEY_USERNAME)).thenReturn(f.username)
        whenever(values.getString(ProjectKeys.KEY_PASSWORD)).thenReturn(f.password)
        val context = tls()
        return ProtectedAttemptRemoteClient(provider) { url ->
            onOpen(url)
            (url.openConnection() as HttpsURLConnection).also {
                it.sslSocketFactory = context.socketFactory
                if (delay) it.setRequestProperty("X-U06-Synthetic-Delay-Acceptance", "once")
            }
        }
    }

    @Test fun nativePhaseOneStageAndProposeInventory() = phase("STAGE") {
        val f = fixture()
        verified(f)
        val m = f.metadata
        val i = f.envelope.scope.mapping.identity
        val sourceXml = "<data id=\"m2_http_form\" version=\"1\"><meta><instanceID>" + i.sourceInstanceId +
            "</instanceID></meta><name>" + baseline + "</name></data>"
        require(verifier.sha256(sourceXml.toByteArray(Charsets.UTF_8)) == i.sourceXmlSha256)
        val targetXForm = m.getString("targetXForm")
        val sourceXForm = m.getString("sourceXForm")
        val plan = HistoricalSchemaMappingEngine.plan(i.workId, i.sourceSubmissionId, i.targetFormVersionId,
            RecordWorkType.AMENDMENT, sourceXml, sourceXForm, targetXForm, "m2_http_form", "2")
        require(MappingRisk.SOURCE_SCHEMA_MISMATCH !in plan.globalRisks &&
            plan.candidates.any { it.targetPath == namePath })
        val review = HistoricalMappingReview(plan).apply {
            for (candidate in plan.candidates) decide(candidate.targetPath,
                if (candidate.targetPath == namePath) MappingDecision.REENTER else MappingDecision.LEAVE_EMPTY)
        }.snapshot()
        val cache = File(context.cacheDir, "u06-native-fixture-schema")
        val native = JavaRosaStagingProbe(cache).inspect(plan, targetXForm, sourceXForm, review)
        val transfer = ReviewedScalarTransferProbe(cache).validate(plan, review, sourceXml, i.sourceXmlSha256,
            i.sourceInstanceId, sourceXForm, targetXForm)
        assertEquals(0, transfer.pathsTransferred)
        val assessment = CrossVersionAssessmentEngine.assess(i.workId, i.sourceSubmissionId,
            i.targetFormVersionId, RecordWorkType.AMENDMENT, sourceXml, targetXForm, "m2_http_form", "2")
        val prepared = PreparedRecordPreview(workId = i.workId, sourceSubmissionId = i.sourceSubmissionId,
            targetFormVersionId = i.targetFormVersionId, targetFormId = "m2_http_form", targetFormVersion = "2",
            type = RecordWorkType.AMENDMENT, mappingApprovalRequired = true, assessment = assessment,
            mappingPlan = plan, nativeStaging = native, sourceInstanceId = i.sourceInstanceId, visitKey = null)
        val b = QuarantinedWorkDraftVault(root).stage(project, f.actorContext, prepared, review, transfer)
        assertFalse(b.canUpload || b.canOpenEditor || b.canFinalize)
        val s = store()
        val delivery = m.getString("deliveryCommitment")
        val answers = mapOf(namePath to baseline)
        assertEquals(delivery, ExplicitMappingRestrictedDeliveryVerifier.commitment(f.envelope, f.receipt, answers))
        assertFalse(s.record(b, project, f.envelope, f.receipt, f.receipt, f.expected, f.key, now(), f.veto).canUpload)
        checkpointStage = "NATIVE_SCALAR"
        requireNotNull(ExplicitMappingNativeScalarProbe.prepareDisposable(targetXForm, f.envelope.scope, answers, b))
        checkpointStage = "NATIVE_SERIALIZATION"
        requireNotNull(ExplicitMappingNativeSerializationProbe.inspect(targetXForm, f.envelope.scope, answers, b))
        checkpointStage = "DELIVERY_FRAME"
        val frame = ExplicitMappingRestrictedDeliveryVerifier.wireFrame(f.envelope, f.receipt, answers)
        try {
            assertEquals("VERIFIED_RESTRICTED_DELIVERY_EVIDENCE_ONLY_NO_OPERATIONAL_GRANT",
                ExplicitMappingRestrictedDeliveryVerifier.inspectFrame(f.envelope, f.receipt, delivery, frame,
                    targetXForm, f.key, f.expected, now(), f.veto, b).state)
            checkpointStage = "CHECKPOINT"
            assertFalse(s.checkpointFrame(b, project, f.envelope, f.receipt, f.receipt, f.expected, f.key,
                now(), f.veto, targetXForm, frame, delivery).canUpload)
        } finally { frame.fill(0) }
        checkpointStage = "EDIT"
        val edit = s.rehearseEditorFieldSave(b, project, f.envelope, f.receipt, f.receipt, f.expected, f.key,
            now(), f.veto, targetXForm, delivery, null, namePath, edited)
        assertFalse(edit.canUpload)
        val revision = requireNotNull(edit.workingRevision)
        assertEquals(revision, s.rehearseWorkingRecovery(b, project, f.envelope, f.receipt, f.receipt, f.expected,
            f.key, now(), f.veto, targetXForm, delivery).workingRevision)
        checkpointStage = "INVENTORY"
        val inventory = requireNotNull(ExplicitMappingNativeSerializationProbe.inspect(targetXForm, f.envelope.scope,
            mapOf(namePath to edited), b))
        assertTrue(inventory.attachments.isEmpty())
        val attempt = m.getString("attemptId")
        val wire = ProtectedWireCommitment.compute(project, f.envelope.scope.mapping.intendedActorId, b.workId,
            b.sourceSubmissionId, b.targetFormVersionId, attempt, b.reservedInstanceId, b.workType, inventory)
        publish("proposal.json", JSONObject().put("instanceId", b.reservedInstanceId).put("attemptId", attempt)
            .put("revision", revision).put("xmlBytes", inventory.xmlBytes).put("xmlSha256", inventory.xmlSha256)
            .put("wireSha256", wire))
    }

    @Test fun nativePhaseTwoFreezeBoundWorkingPackage() = phase("FREEZE") {
        val f = fixture()
        verified(f)
        val b = binding(f)
        val a = approval(f, b)
        val q = a.getJSONObject("query")
        val revision = a.getString("revision")
        val s = store()
        val proof = s.rehearsePendingWorkingPackage(b, project, f.envelope, f.receipt, f.receipt, f.expected,
            f.key, now(), f.veto, f.metadata.getString("targetXForm"), f.metadata.getString("deliveryCommitment"),
            revision, q.getString("attemptId"), q.getString("wireSha256"))
        assertEquals("EXPLICIT_ENCRYPTED_PACKAGE_PENDING_NO_AUTHORITY", proof.state)
        assertFalse(proof.canUpload || proof.canOpenEditor)
        publish("retained.json", JSONObject(retained(b)))
    }

    @Test fun nativePhaseThreeDispatchExactlyOnceAfterRestart() = phase("DISPATCH") {
        val f = fixture()
        verified(f)
        val b = binding(f)
        val a = approval(f, b)
        val q = a.getJSONObject("query")
        val revision = a.getString("revision")
        val prior = read("retained.json")
        for ((name, digest) in retained(b)) assertEquals(prior.getString(name), digest)
        val s = store()
        assertFalse(s.rehearsePreparedWorkingPackageRecovery(b, project, f.envelope, f.receipt, revision,
            q.getString("attemptId"), q.getString("wireSha256")).canUpload)
        var opens = 0
        val client = remote(f, delay = true) { url ->
            assertEquals(f.base + "/u06-synthetic-acceptance/" + b.workId, url.toExternalForm())
            opens++
        }
        fun dispatch() = store().rehearseSyntheticHttpsPreparedSubmission(b, project, f.envelope, f.receipt,
            f.receipt, f.expected, f.key, now(), f.veto, revision, q.getString("attemptId"), q.getString("wireSha256"), client)
        val failure = runCatching { dispatch() }.exceptionOrNull()
        require(failure is SocketTimeoutException) { "Expected post-commit timeout" }
        assertEquals(1, opens)
        val marker = File(area(b), "protected-explicit-send-started.aesgcm")
        require(marker.isFile && marker.length() >= 30)
        val markerHash = verifier.sha256(marker.readBytes())
        assertFalse(File(area(b), "protected-explicit-completed.aesgcm").exists())
        assertTrue(runCatching { dispatch() }.isFailure)
        assertEquals(1, opens)
        assertEquals(markerHash, verifier.sha256(marker.readBytes()))
        for ((name, digest) in retained(b)) assertEquals(prior.getString(name), digest)
        publish("dispatch.json", JSONObject().put("markerSha256", markerHash))
    }

    @Test fun nativePhaseFourRecoverCommittedPackageWithoutResending() = phase("RECOVERY") {
        val f = fixture()
        val b = binding(f)
        val a = approval(f, b)
        val q = a.getJSONObject("query")
        val revision = a.getString("revision")
        val prior = read("retained.json")
        for ((name, digest) in retained(b)) assertEquals(prior.getString(name), digest)
        val sendMarker = File(area(b), "protected-explicit-send-started.aesgcm")
        assertEquals(read("dispatch.json").getString("markerSha256"), verifier.sha256(sendMarker.readBytes()))
        var reads = 0
        val client = remote(f, delay = false) { url ->
            assertEquals(f.base + "/u06-synthetic-completion/" + b.workId, url.toExternalForm())
            reads++
        }
        fun recover() = store().rehearseSyntheticHttpsCompletionRecovery(b, project, f.envelope, f.receipt,
            revision, q.getString("attemptId"), q.getString("wireSha256"), client)
        val proof = recover()
        assertEquals("EXPLICIT_COMPLETION_RECONCILED_NO_AUTHORITY", proof.state)
        assertFalse(proof.canUpload || proof.canOpenEditor || proof.canFinalize || proof.canTransfer)
        val completion = File(area(b), "protected-explicit-completed.aesgcm")
        assertTrue(completion.isFile)
        val hash = verifier.sha256(completion.readBytes())
        assertEquals(proof, recover())
        assertEquals(hash, verifier.sha256(completion.readBytes()))
        assertEquals(2, reads)
        assertTrue(runCatching {
            store().rehearseSyntheticHttpsPreparedSubmission(b, project, f.envelope, f.receipt, f.receipt,
                f.expected, f.key, now(), f.veto, revision, q.getString("attemptId"), q.getString("wireSha256"), client)
        }.isFailure)
        assertEquals(2, reads)
        for ((name, digest) in retained(b)) assertEquals(prior.getString(name), digest)
        assertEquals(read("dispatch.json").getString("markerSha256"), verifier.sha256(sendMarker.readBytes()))
        // All encrypted evidence remains, but remove runner fixture metadata
        // including the ephemeral account. No production instance was created.
        for (name in listOf("fixture.json", "approval.json", "proposal.json", "retained.json", "dispatch.json"))
            assertTrue(file(name).delete())
    }

    private fun phase(name: String, action: () -> Unit) {
        try {
            action()
        } catch (failure: Throwable) {
            val line = failure.stackTrace.firstOrNull { it.className.contains("ConnectedNativeExplicitPackageTest") }?.lineNumber ?: -1
            throw AssertionError("U06_NATIVE_DEVICE_FAILURE phase=$name kind=${failure.javaClass.simpleName} line=$line stage=$checkpointStage", failure)
        }
    }
}
