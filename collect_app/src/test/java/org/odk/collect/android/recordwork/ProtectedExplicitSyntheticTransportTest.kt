package org.odk.collect.android.recordwork

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.odk.collect.android.BuildConfig
import org.odk.collect.settings.SettingsProvider
import org.odk.collect.settings.keys.ProjectKeys
import org.odk.collect.shared.settings.Settings
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.SocketTimeoutException
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/** Synthetic transport contract with no actual network access. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ProtectedExplicitSyntheticTransportTest {
    private fun id(n: Long) = java.util.UUID(0, n).toString()
    private val project = id(153)
    private val serverProject = "00000000-0000-0000-0000-000000000099"
    private val base = "https://10.0.2.2:8443/v1/projects/$serverProject"
    private val username = "synthetic-device"
    private val binding = QuarantinedWorkDraft(
        projectId = project,
        actorContextSha256 = QuarantinedWorkDraftVault.sha256(project + "\n" + base + "/records\n" + username),
        workId = id(1), sourceSubmissionId = id(2), sourceInstanceId = "uuid:" + id(3),
        targetFormVersionId = id(4), targetFormId = "synthetic-form", targetVersion = "2",
        workType = RecordWorkType.AMENDMENT, visitKey = null, reservedInstanceId = "uuid:" + id(5),
        sourceXmlSha256 = "b".repeat(64), sourceXFormSha256 = "c".repeat(64),
        targetXFormSha256 = "d".repeat(64), reviewedPaths = 1, validationTransfers = 0,
        requiresDeprecatedId = true
    )
    private val xml = "<data><name>synthetic résumé</name></data>".toByteArray(Charsets.UTF_8)
    private val receipt = ExplicitMappingRestrictedDeliveryVerifier.Receipt(id(7), id(8), id(9), id(10))
    private val query = ProtectedExplicitReceiptStore.CompletionQuery(serverProject, id(6), binding.workId,
        receipt, id(11), ProtectedWireCommitment.compute(serverProject, id(6), binding.workId,
            binding.sourceSubmissionId, binding.targetFormVersionId, id(11), binding.reservedInstanceId,
            binding.workType, ProtectedAttemptedPackageEvidence(xml.size,
                ExplicitMappingAuthorizationVerifier.sha256(xml), emptyList())),
        "e".repeat(64), "f".repeat(64))
    private val provider = mock<SettingsProvider>()
    private val values = mock<Settings>()
    private val expectedUrl = URL("$base/u06-synthetic-acceptance/${binding.workId}")
    private val acknowledgement = """{"state":"MOBILE_V2_AMENDMENT_PERSISTENCE_VERIFIED_NO_AUTHORITY","canSubmit":false,"canReadHistoricalAnswers":false}"""

    private fun configure(url: String = base, account: String = username): QuarantinedWorkDraft {
        whenever(provider.getUnprotectedSettings(project)).thenReturn(values)
        whenever(values.getString(ProjectKeys.KEY_SERVER_URL)).thenReturn(url)
        whenever(values.getString(ProjectKeys.KEY_USERNAME)).thenReturn(account)
        whenever(values.getString(ProjectKeys.KEY_PASSWORD)).thenReturn("disposable")
        return binding.copy(actorContextSha256 = QuarantinedWorkDraftVault.sha256(
            project + "\n" + url + "/records\n" + account))
    }

    @Test fun onlyExactFixtureAndWireCanOpenConnection() {
        configure()
        var opens = 0
        val client = ProtectedAttemptRemoteClient(provider) {
            opens++
            throw IllegalStateException("Connection must never open")
        }
        fun reject(b: QuarantinedWorkDraft = binding,
                   q: ProtectedExplicitReceiptStore.CompletionQuery = query, bytes: ByteArray = xml) {
            assertTrue(runCatching { client.sendSyntheticExplicitPackage(b, q, bytes) }.isFailure)
            assertEquals(0, opens)
        }
        // CompletionQuery intentionally isn't a data class: keep its
        // redacted diagnostic representation and construct negative scopes
        // explicitly without exposing copy semantics in the production type.
        fun altered(projectId: String = query.serverProjectId, workId: String = query.workId,
                    attemptId: String = query.attemptId, wire: String = query.wireCommitment) =
            ProtectedExplicitReceiptStore.CompletionQuery(projectId, query.actorId, workId,
                query.receipt, attemptId, wire, query.envelopeSha256, query.signatureSha256)
        reject(q = altered(wire = "0".repeat(64)))
        reject(q = altered(attemptId = id(100)))
        reject(q = altered(workId = id(100)))
        reject(q = altered(projectId = id(100)))
        reject(bytes = xml + byteArrayOf(0))
        reject(b = binding.copy(actorContextSha256 = "0".repeat(64)))
        reject(b = configure("https://example.invalid/v1/projects/$serverProject"))
        reject(b = configure("https://10.0.2.2:8444/v1/projects/$serverProject"))
        reject(b = configure("https://10.0.2.2:8443/v1/projects/${id(100)}"))
        configure()
        if (!BuildConfig.DEBUG) reject()
    }

    @Test fun exactMultipartAndStrictAcknowledgementWithoutRetry() {
        configure()
        if (!BuildConfig.DEBUG) return
        fun attempt(status: Int, body: String, timeout: Boolean = false): Pair<HttpsURLConnection, ByteArray> {
            val connection = mock<HttpsURLConnection>()
            val output = ByteArrayOutputStream()
            whenever(connection.url).thenReturn(expectedUrl)
            whenever(connection.outputStream).thenReturn(output)
            if (timeout) whenever(connection.responseCode).thenThrow(SocketTimeoutException("synthetic timeout"))
            else whenever(connection.responseCode).thenReturn(status)
            whenever(connection.contentType).thenReturn("application/json")
            whenever(connection.getHeaderField("Cache-Control")).thenReturn("no-store")
            whenever(connection.inputStream).thenReturn(ByteArrayInputStream(body.toByteArray(Charsets.UTF_8)))
            var opens = 0
            val client = ProtectedAttemptRemoteClient(provider) { destination ->
                opens++
                assertEquals(expectedUrl.toExternalForm(), destination.toExternalForm())
                connection
            }
            val result = runCatching { client.sendSyntheticExplicitPackage(binding, query, xml) }
            assertEquals(!timeout && status == 200 && body == acknowledgement, result.isSuccess)
            assertEquals(1, opens)
            verify(connection).setInstanceFollowRedirects(false)
            verify(connection).setUseCaches(false)
            verify(connection).setRequestMethod("POST")
            verify(connection).setRequestProperty("X-DataCollector-Attempt-Id", query.attemptId)
            verify(connection).setRequestProperty("X-U06-Synthetic-Receipt-Id", receipt.receiptId)
            verify(connection).disconnect()
            return connection to output.toByteArray()
        }
        val (connection, bytes) = attempt(200, acknowledgement)
        val boundary = String(bytes, Charsets.UTF_8).substringBefore("\r\n").removePrefix("--")
        assertTrue(boundary.matches(Regex("u06Native[0-9a-f]{32}")))
        val prefix = ("--$boundary\r\nContent-Disposition: form-data; " +
            "name=\"xml_submission_file\"; filename=\"submission.xml\"\r\n" +
            "Content-Type: text/xml\r\n\r\n").toByteArray(Charsets.US_ASCII)
        val suffix = "\r\n--$boundary--\r\n".toByteArray(Charsets.US_ASCII)
        assertTrue(bytes.contentEquals(prefix + xml + suffix))
        verify(connection).setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
        verify(connection).setFixedLengthStreamingMode(bytes.size)
        attempt(302, acknowledgement)
        attempt(409, acknowledgement)
        attempt(200, acknowledgement.replace("\"canSubmit\":false", "\"canSubmit\":true"))
        attempt(200, acknowledgement + " unexpected")
        attempt(200, acknowledgement, timeout = true)
        assertFalse(xml.all { it == 0.toByte() })
    }
}
