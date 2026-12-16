package org.odk.collect.android.recordwork

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.odk.collect.settings.SettingsProvider
import org.odk.collect.settings.keys.ProjectKeys
import org.odk.collect.shared.settings.Settings
import java.net.URL
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.util.Base64
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory

/** Actual Android HTTPS against a committed synthetic backend test fixture.
 * No production endpoint or historical answers; fixture asset is CI-only. */
@RunWith(AndroidJUnit4::class)
class ConnectedExplicitCompletionTest {
    @Test
    fun realHttpsRecoversCommittedEvidenceAndRejectsWrongWireAndAccount() {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val f = JSONObject(assets.open("u06_completion_fixture.json").bufferedReader().use { it.readText() })
        val q = f.getJSONObject("query")
        val project = f.getString("project")
        val work = f.getString("work")
        val base = "https://10.0.2.2:8443/v1/projects/$project"
        val credentials = String(Base64.getDecoder().decode(f.getString("syntheticBasic")), Charsets.UTF_8)
        val user = credentials.substringBefore(':')
        val password = credentials.substringAfter(':')
        val binding = QuarantinedWorkDraft(project,
            QuarantinedWorkDraftVault.sha256(project + "\n" + base + "/records\n" + user),
            work, f.getString("source"), f.getString("sourceInstance"), f.getString("target"),
            "synthetic-form", "2", RecordWorkType.AMENDMENT, null, f.getString("instance"),
            f.getString("sourceXmlSha256"), f.getString("sourceXFormSha256"),
            f.getString("targetXFormSha256"), 1, 1, true)
        val receipt = ExplicitMappingRestrictedDeliveryVerifier.Receipt(q.getString("receiptId"),
            f.getString("grant"), f.getString("recommendation"), q.getString("requestId"))
        fun query(wire: String = q.getString("wireSha256")) =
            ProtectedExplicitReceiptStore.CompletionQuery(project, f.getString("actor"), work,
                receipt, q.getString("attemptId"), wire, q.getString("envelopeSha256"),
                q.getString("signatureSha256"))
        val certificate = assets.open("u06_t04a_ca.pem").use {
            CertificateFactory.getInstance("X.509").generateCertificate(it)
        }
        val keys = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null)
            setCertificateEntry("synthetic-completion-ca", certificate)
        }
        val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            .apply { init(keys) }.trustManagers
        val tls = SSLContext.getInstance("TLS").apply { init(null, trust, null) }
        val provider = mock<SettingsProvider>()
        val values = mock<Settings>()
        whenever(provider.getUnprotectedSettings(project)).thenReturn(values)
        whenever(values.getString(ProjectKeys.KEY_SERVER_URL)).thenReturn(base)
        whenever(values.getString(ProjectKeys.KEY_USERNAME)).thenReturn(user)
        whenever(values.getString(ProjectKeys.KEY_PASSWORD)).thenReturn(password)
        var delayNextResponse = false
        val client = ProtectedAttemptRemoteClient(provider) { destination: URL ->
            (destination.openConnection() as HttpsURLConnection).also {
                it.sslSocketFactory = tls.socketFactory
                if (delayNextResponse) {
                    it.setRequestProperty("X-U06-Synthetic-Delay-Response", "once")
                    delayNextResponse = false
                }
            }
        }
        assertTrue(client.inspectSyntheticExplicitCompletion(binding, query()))
        assertTrue(client.inspectSyntheticExplicitCompletion(binding, query()))
        try {
            client.inspectSyntheticExplicitCompletion(binding, query("0".repeat(64)))
            fail("Wrong wire must not recover completion")
        } catch (e: ProtectedAttemptHttpException) { assertEquals(409, e.code) }
        whenever(values.getString(ProjectKeys.KEY_PASSWORD)).thenReturn("incorrect-synthetic-password")
        try {
            client.inspectSyntheticExplicitCompletion(binding, query())
            fail("Wrong credentials must not recover completion")
        } catch (e: ProtectedAttemptHttpException) { assertEquals(401, e.code) }
        whenever(values.getString(ProjectKeys.KEY_PASSWORD)).thenReturn(password)
        assertTrue(client.inspectSyntheticExplicitCompletion(binding, query()))

        // Real server verifies the committed evidence before delaying its
        // first response beyond the client's normal 20-second read timeout.
        // No mocked connection, shortened timeout or client authority change.
        delayNextResponse = true
        try {
            client.inspectSyntheticExplicitCompletion(binding, query())
            fail("Delayed verified response must time out")
        } catch (_: java.net.SocketTimeoutException) {
            assertTrue(!delayNextResponse)
        }
        // A fresh connection and fresh server transaction must recover the
        // exact same completed receipt without submitting any record.
        val reopened = ProtectedAttemptRemoteClient(provider) { destination: URL ->
            (destination.openConnection() as HttpsURLConnection).also {
                it.sslSocketFactory = tls.socketFactory
            }
        }
        assertTrue(reopened.inspectSyntheticExplicitCompletion(binding, query()))
        assertTrue(reopened.inspectSyntheticExplicitCompletion(binding, query()))

        // Stage a distinct synthetic device-native working copy with the
        // real signed fixture and Android Keystore. It deliberately has a
        // different reserved instance from the committed backend fixture.
        // A successful generic completion response must not be substituted
        // for verification of this different exact native package.
        org.javarosa.model.xform.XFormsModule().registerModule()
        val verifier = ExplicitMappingAuthorizationVerifier
        val identity = ExplicitMappingAuthorizationVerifier.Identity(
            f.getString("grant"), project, work, f.getString("recommendation"),
            binding.sourceSubmissionId, binding.targetFormVersionId, f.getString("reviewer"),
            f.getString("signer"), binding.sourceInstanceId, binding.sourceXmlSha256,
            requireNotNull(binding.sourceXFormSha256), binding.targetXFormSha256,
            f.getString("recommendationSha256"), f.getString("signingKeyId"),
            f.getLong("issuedAt"), f.getLong("notBefore"), f.getLong("expiresAt"))
        val path = "/data/name"
        val manifest = ExplicitMappingManifest(work, binding.sourceSubmissionId, binding.targetFormVersionId,
            identity.sourceXFormSha256, identity.targetXFormSha256,
            listOf(ExplicitFieldRule(path, path, ExplicitScalarType.TEXT)))
        val scope = ExplicitMappingAuthorizationVerifier.ConsentBoundScope(
            ExplicitMappingAuthorizationVerifier.Scope(identity, manifest, f.getString("actor"),
                f.getString("endorsementSha256"), f.getString("consentEvidenceSha256"), f.getLong("consentExpiresAt")),
            ExplicitMappingAuthorizationVerifier.ConsentBinding(f.getString("subjectReferenceSha256"),
                f.getString("verificationEvidenceSha256"), f.getString("verifierReference"),
                f.getLong("verifiedAt"), f.getLong("verifiedExpiresAt")))
        val envelope = ExplicitMappingAuthorizationVerifier.ConsentBoundEnvelope(scope, f.getString("signature"))
        val expected = ExplicitMappingAuthorizationVerifier.Expected(q.getString("envelopeSha256"),
            f.getString("actor"), identity.signingKeyId)
        val key = requireNotNull(verifier.importPublicKey(Base64.getDecoder().decode(f.getString("publicKey"))))
        val clock = identity.notBefore
        val veto = ExplicitMappingAuthorizationVerifier.ConsentBoundVeto { _, _, _ -> false }
        assertEquals(expected.canonicalSha256, verifier.sha256(verifier.canonicalBytes(scope)))
        assertEquals(q.getString("signatureSha256"),
            verifier.sha256(Base64.getUrlDecoder().decode(envelope.signatureBase64Url)))
        val root = java.io.File(InstrumentationRegistry.getInstrumentation().targetContext.noBackupFilesDir,
            "u06-connected-native-" + work)
        assertTrue(root.mkdir())
        try {
            val plan = HistoricalMappingPlan(workId = work, sourceSubmissionId = binding.sourceSubmissionId,
                targetFormVersionId = binding.targetFormVersionId, workType = RecordWorkType.AMENDMENT,
                sourceXFormSha256 = identity.sourceXFormSha256, targetXFormSha256 = identity.targetXFormSha256,
                sourceFormId = "m2_http_form", sourceVersion = "1", targetFormId = "m2_http_form", targetVersion = "2",
                candidates = listOf(TargetFieldCandidate(path, path, emptySet(), true)),
                removedSourcePaths = emptySet(), globalRisks = emptySet())
            val review = MappingReviewSnapshot(work, identity.sourceXFormSha256, identity.targetXFormSha256,
                mapOf(path to MappingDecision.REENTER), true)
            val prepared = PreparedRecordPreview(workId = work, sourceSubmissionId = binding.sourceSubmissionId,
                targetFormVersionId = binding.targetFormVersionId, targetFormId = "m2_http_form",
                targetFormVersion = "2", type = RecordWorkType.AMENDMENT, mappingApprovalRequired = true,
                assessment = CrossVersionAssessment(work, binding.sourceSubmissionId, binding.targetFormVersionId,
                    RecordWorkType.AMENDMENT, binding.sourceXmlSha256, identity.targetXFormSha256,
                    "1", "2", 1, 1, 0, emptyList(), setOf(MappingIssue.JAVAROSA_EVALUATION_REQUIRED)),
                mappingPlan = plan, nativeStaging = NativeStagingEvidence(work, binding.sourceSubmissionId,
                    binding.targetFormVersionId, RecordWorkType.AMENDMENT, identity.sourceXFormSha256,
                    identity.targetXFormSha256, true, true, 1, true),
                sourceInstanceId = binding.sourceInstanceId, visitKey = null)
            val proof = ReviewedTransferEvidence(work, binding.sourceSubmissionId, binding.targetFormVersionId,
                RecordWorkType.AMENDMENT, binding.sourceInstanceId, binding.sourceXmlSha256,
                identity.sourceXFormSha256, identity.targetXFormSha256, 1, 0, 1, 0)
            val local = QuarantinedWorkDraftVault(root).stage(project, binding.actorContextSha256, prepared, review, proof)
            assertTrue(local.reservedInstanceId != binding.reservedInstanceId)
            fun store() = ProtectedExplicitReceiptStore(root, AndroidKeyStorePrivateDraftCipher())
            val xml = f.getString("targetXForm")
            val commitment = f.getString("deliveryCommitment")
            // Fixed synthetic test input, not exported source answers.
            val original = mapOf(path to "M3D4B2B NONDISCLOSABLE TEST ANSWER")
            val edited = mapOf(path to "synthetic edited answer")
            store().record(local, project, envelope, receipt, receipt, expected, key, clock, veto)
            store().checkpoint(local, project, envelope, receipt, receipt, expected, key, clock,
                veto, xml, original, commitment)
            val revision = requireNotNull(store().rehearseWorkingSave(local, project, envelope, receipt,
                receipt, expected, key, clock, veto, xml, commitment, null, original, edited).workingRevision)
            val native = requireNotNull(ExplicitMappingNativeSerializationProbe.inspect(xml, scope, edited, local))
            val localWire = ProtectedWireCommitment.compute(project, scope.mapping.intendedActorId, work,
                local.sourceSubmissionId, local.targetFormVersionId, q.getString("attemptId"),
                local.reservedInstanceId, local.workType, native)
            assertTrue(localWire != q.getString("wireSha256"))
            store().rehearsePendingCompletion(local, project, envelope, receipt, receipt, expected, key,
                clock, veto, xml, commitment, revision, q.getString("attemptId"), localWire)
            val area = java.io.File(root, "recordwork-committed/$project/$work")
            val pending = java.io.File(area, "protected-explicit-pending.aesgcm")
            val completed = java.io.File(area, "protected-explicit-completed.aesgcm")
            val before = pending.readBytes()
            try {
                store().rehearseSyntheticHttpsCompletionRecovery(local, project, envelope, receipt,
                    revision, q.getString("attemptId"), localWire, reopened)
                fail("Different native package must not recover committed evidence")
            } catch (e: ProtectedAttemptHttpException) { assertEquals(409, e.code) }
            assertTrue(before.contentEquals(pending.readBytes()))
            assertTrue(!completed.exists())
            assertTrue(ProtectedSubmissionAttemptGuard.hasAttempt(root, local))
        } finally {
            root.deleteRecursively()
        }
    }
}
