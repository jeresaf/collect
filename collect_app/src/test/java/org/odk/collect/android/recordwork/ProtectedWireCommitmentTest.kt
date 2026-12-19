package org.odk.collect.android.recordwork

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.mockito.Mockito.verify
import org.odk.collect.settings.SettingsProvider
import org.odk.collect.settings.keys.ProjectKeys
import org.odk.collect.shared.settings.Settings
import javax.net.ssl.HttpsURLConnection
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.URL
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ProtectedWireCommitmentTest {
    private fun id(n: Int) = "00000000-0000-4000-8000-" + n.toString().padStart(12, '0')
    private val local = ProtectedAttemptedPackageEvidence(15,
        "c13861b386c0f5b3d6c48c8400d2baf858a393533cb01506e681898e05adffe1",
        listOf(
            ProtectedAttachmentEvidence("a.png", "image/png", 3,
                "039058c6f2c0cb492c533b0a4d14ef77cc0f78abccced5287d84a1a2011cfb81"),
            ProtectedAttachmentEvidence("b.jpg", "image/jpeg", 3,
                "787c798e39a5bc1910355bae6d0cd87a36b2e10fd0202a83e3bb6b005da83472")
        ))

    private fun compute(e: ProtectedAttemptedPackageEvidence = local, attempt: Int = 6) =
        ProtectedWireCommitment.compute(id(1), id(2), id(3), id(4), id(5), id(attempt),
            "uuid:" + id(7), RecordWorkType.FOLLOW_UP, e)

    @Test
    fun canonicalVectorAndOrdering() {
        assertEquals("d0f6d79d8a42fa9932499d9fc0e801e023a1289a51e7b06776b2d7f79e06bbdd", compute())
        assertEquals(compute(), compute(local.copy(attachments = local.attachments.reversed())))
        assertNotEquals(compute(), compute(attempt = 8))
        assertNotEquals(compute(), compute(local.copy(xmlBytes = 16)))
        assertThrows(IllegalArgumentException::class.java) {
            compute(local.copy(attachments = listOf(local.attachments.first(), local.attachments.first())))
        }
        assertThrows(IllegalArgumentException::class.java) {
            compute(local.copy(attachments = listOf(local.attachments.first().copy(mime = "image/webp"))))
        }
    }

    @Test
    fun syntheticExplicitCompletionUsesExactAccountAndStrictResponse() {
        val project = id(1)
        val base = "https://collect.example.org/v1/projects/$project"
        val binding = QuarantinedWorkDraft(project,
            QuarantinedWorkDraftVault.sha256(project + "\n" + base + "/records\nenumerator"),
            id(3), id(4), "uuid:" + id(10), id(5), "synthetic-form", "2",
            RecordWorkType.AMENDMENT, null, "uuid:" + id(7),
            "1".repeat(64), "2".repeat(64), "3".repeat(64), 1, 1, true)
        val query = ProtectedExplicitReceiptStore.CompletionQuery(project, id(2), id(3),
            ExplicitMappingRestrictedDeliveryVerifier.Receipt(id(11), id(12), id(13), id(14)),
            id(6), "4".repeat(64), "5".repeat(64), "6".repeat(64))
        val provider = mock<SettingsProvider>()
        val values = mock<Settings>()
        whenever(provider.getUnprotectedSettings(project)).thenReturn(values)
        whenever(values.getString(ProjectKeys.KEY_SERVER_URL)).thenReturn(base)
        whenever(values.getString(ProjectKeys.KEY_USERNAME)).thenReturn("enumerator")
        whenever(values.getString(ProjectKeys.KEY_PASSWORD)).thenReturn("synthetic-password")
        val valid = JSONObject().put("state", "MOBILE_V2_COMPLETION_EVIDENCE_ONLY_NO_AUTHORITY")
            .put("canSubmit", false).put("canReadHistoricalAnswers", false)
        val sent = ByteArrayOutputStream()
        val destinations = mutableListOf<URL>()
        val connection = mock<HttpsURLConnection>()
        whenever(connection.responseCode).thenReturn(200)
        whenever(connection.contentType).thenReturn("application/json")
        whenever(connection.getHeaderField("Cache-Control")).thenReturn("no-store")
        whenever(connection.outputStream).thenReturn(sent)
        whenever(connection.inputStream).thenAnswer { ByteArrayInputStream(valid.toString().toByteArray()) }
        val client = ProtectedAttemptRemoteClient(provider) { destination ->
            destinations += destination
            connection
        }
        assertTrue(client.inspectSyntheticExplicitCompletion(binding, query))
        assertEquals(listOf("$base/u06-synthetic-completion/" + id(3)), destinations.map { it.toString() })
        val body = JSONObject(sent.toString("UTF-8"))
        assertEquals(setOf("receiptId", "requestId", "attemptId", "wireSha256",
            "envelopeSha256", "signatureSha256"), body.keys().asSequence().toSet())
        assertEquals(id(11), body.getString("receiptId"))
        assertEquals(id(14), body.getString("requestId"))
        assertEquals(id(6), body.getString("attemptId"))
        assertEquals("4".repeat(64), body.getString("wireSha256"))
        verify(connection).setInstanceFollowRedirects(false)
        verify(connection).setUseCaches(false)
        verify(connection).setRequestMethod("POST")
        verify(connection).setRequestProperty("Cache-Control", "no-store")
        verify(connection).setRequestProperty("Authorization", "Basic " +
            android.util.Base64.encodeToString("enumerator:synthetic-password".toByteArray(), android.util.Base64.NO_WRAP))
        verify(connection).disconnect()
        assertFalse(ProtectedAttemptRemoteClient.verifiesExplicitCompletion(
            JSONObject(valid.toString()).put("state", "READY")))
        for (bad in listOf(JSONObject(valid.toString()).put("canSubmit", true),
            JSONObject(valid.toString()).put("canSubmit", "false"),
            JSONObject(valid.toString()).put("childSubmissionId", id(15)))) {
            assertThrows(IllegalArgumentException::class.java) {
                ProtectedAttemptRemoteClient.verifiesExplicitCompletion(bad)
            }
        }
        for (code in listOf(302, 401, 403, 404, 409, 503)) {
            whenever(connection.responseCode).thenReturn(code)
            assertThrows(ProtectedAttemptHttpException::class.java) {
                client.inspectSyntheticExplicitCompletion(binding, query)
            }
        }
        whenever(connection.responseCode).thenReturn(200)
        whenever(connection.getHeaderField("Cache-Control")).thenReturn("private")
        assertThrows(IllegalArgumentException::class.java) {
            client.inspectSyntheticExplicitCompletion(binding, query)
        }
        val count = destinations.size
        whenever(values.getString(ProjectKeys.KEY_USERNAME)).thenReturn("different-user")
        assertThrows(IllegalArgumentException::class.java) {
            client.inspectSyntheticExplicitCompletion(binding, query)
        }
        assertEquals(count, destinations.size)
    }

    private fun view(wire: Any = JSONObject.NULL, accepted: Any = JSONObject.NULL) =
        JSONObject().put("workId", id(3)).put("attemptId", id(6)).put("clientRequestId", id(8))
            .put("projectId", id(1)).put("actorId", id(2)).put("sourceId", id(4))
            .put("targetVersionId", id(5)).put("formId", id(9)).put("instanceId", "uuid:" + id(7))
            .put("wireSha256", wire).put("acceptedSubmissionId", accepted)

    @Test
    fun statusRequiresExactShapeAndCoherentState() {
        fun status(state: String, a: JSONObject, completion: Any = JSONObject.NULL) =
            JSONObject().put("state", state).put("attempt", a).put("completion", completion)
        assertEquals(RemoteProtectedAttemptState.RESERVED_UNBOUND,
            RemoteProtectedAttemptStatus.parse(status("RESERVED_UNBOUND", view())).state)
        assertEquals(RemoteProtectedAttemptState.BOUND_EXACT_CONTENT_ADMISSIBLE,
            RemoteProtectedAttemptStatus.parse(status("BOUND_EXACT_CONTENT_ADMISSIBLE", view(compute()))).state)
        assertThrows(IllegalArgumentException::class.java) {
            RemoteProtectedAttemptStatus.parse(status("BOUND_EXACT_CONTENT_ADMISSIBLE", view()))
        }
        assertThrows(IllegalArgumentException::class.java) {
            RemoteProtectedAttemptStatus.parse(status("COMPLETED_VERIFIED", view(compute(), id(10))))
        }
        assertThrows(IllegalArgumentException::class.java) {
            RemoteProtectedAttempt.parse(view().put("unexpected", true))
        }
        assertThrows(IllegalArgumentException::class.java) {
            RemoteProtectedAttempt.parse(view().put("wireSha256", "invalid"))
        }
    }
}
