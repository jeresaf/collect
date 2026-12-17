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
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.security.MessageDigest
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.util.Base64
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory

/** Actual Android HTTPS acceptance and recovery against an isolated synthetic backend.
 * No production endpoint or historical answers; fixture metadata is a private CI-only file. */
@RunWith(AndroidJUnit4::class)
class ConnectedExplicitCompletionTest {
    private val boundary = "u06SyntheticAndroidBoundary"

    private fun privateFile(name: String) =
        File(InstrumentationRegistry.getInstrumentation().targetContext.filesDir, name)

    private fun readFixture(remove: Boolean): JSONObject {
        val file = privateFile("u06_completion_fixture.json")
        require(file.isFile && file.length() in 1L..8192L)
        val f = JSONObject(file.readText())
        require(f.getBoolean("deviceUpload") && f.getBoolean("requiresInterruptedIngress"))
        if (remove) require(file.delete())
        return f
    }

    private fun tlsContext(): SSLContext {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val certificate = assets.open("u06_t04a_ca.pem").use {
            CertificateFactory.getInstance("X.509").generateCertificate(it)
        }
        val keys = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null)
            setCertificateEntry("synthetic-completion-ca", certificate)
        }
        val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            .apply { init(keys) }.trustManagers
        return SSLContext.getInstance("TLS").apply { init(null, trust, null) }
    }

    private fun hex(bytes: ByteArray): String =
        bytes.joinToString("") { "%02x".format(it.toInt() and 0xff) }

    private fun exactMultipart(f: JSONObject): ByteArray {
        // Independently reconstruct the fixed synthetic fixture in both processes.
        // Metadata is not historical answer values or a production authorization.
        val xml = "<data id=\"m2_http_form\" version=\"2\"><meta><instanceID>" +
            f.getString("instance") + "</instanceID><deprecatedID>" +
            f.getString("sourceInstance") + "</deprecatedID></meta>" +
            "<name>synthetic edited answer</name><followUpNote></followUpNote></data>"
        val xmlBytes = xml.toByteArray(Charsets.UTF_8)
        try {
            assertEquals(f.getString("xmlSha256"), hex(MessageDigest.getInstance("SHA-256").digest(xmlBytes)))
            return ("--$boundary\r\nContent-Disposition: form-data; " +
                "name=\"xml_submission_file\"; filename=\"submission.xml\"\r\n" +
                "Content-Type: text/xml\r\n\r\n" + xml + "\r\n--$boundary--\r\n")
                .toByteArray(Charsets.UTF_8)
        } finally {
            xmlBytes.fill(0)
        }
    }

    private fun exactBindingDigest(f: JSONObject, multipart: ByteArray): String {
        val q = f.getJSONObject("query")
        val identity = listOf(
            f.getString("project"), f.getString("actor"), f.getString("work"),
            f.getString("source"), f.getString("sourceInstance"), f.getString("target"),
            f.getString("instance"), f.getString("grant"), f.getString("recommendation"),
            f.getString("sourceXmlSha256"), f.getString("sourceXFormSha256"), f.getString("targetXFormSha256"),
            q.getString("receiptId"), q.getString("requestId"), q.getString("attemptId"),
            q.getString("wireSha256"), q.getString("envelopeSha256"), q.getString("signatureSha256")
        ).joinToString("\n") + "\n"
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(identity.toByteArray(Charsets.UTF_8))
        return hex(digest.digest(multipart))
    }

    private fun requireExactRetry(expected: String, f: JSONObject, multipart: ByteArray) {
        require(expected.matches(Regex("[0-9a-f]{64}")) &&
            expected == exactBindingDigest(f, multipart)) { "Synthetic retry binding changed" }
    }

    @Test
    fun realHttpsInterruptsExplicitMultipartBeforeCommit() {
        var phase = "FIXTURE"
        try {
            val f = readFixture(remove = false)
            val marker = privateFile("u06_partial_package.sha256")
            require(!marker.exists())
            val multipart = exactMultipart(f)
            try {
                val q = f.getJSONObject("query")
                val path = "/v1/projects/" + f.getString("project") +
                    "/u06-synthetic-acceptance/" + f.getString("work")
                // Explicit framing lets the ingress independently prove that
                // body bytes arrived but not the announced complete length.
                fun headers(headerLength: String): ByteArray =
                    ("POST $path HTTP/1.1\r\n" +
                        "Host: 10.0.2.2:8443\r\n" +
                        "Authorization: Basic " + f.getString("syntheticBasic") + "\r\n" +
                        "X-DataCollector-Attempt-Id: " + q.getString("attemptId") + "\r\n" +
                        "X-U06-Synthetic-Receipt-Id: " + q.getString("receiptId") + "\r\n" +
                        "X-U06-Synthetic-Partial-Header-Bytes: $headerLength\r\n" +
                        "Content-Type: multipart/form-data; boundary=$boundary\r\n" +
                        "Content-Length: " + multipart.size + "\r\n" +
                        "Expect: 100-continue\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII)
                val headerLength = headers("00000").size
                val header = headers(headerLength.toString().padStart(5, '0'))
                require(header.size == headerLength && multipart.size > 2)
                phase = "TLS"
                val tls = tlsContext()
                Socket().use { raw ->
                    raw.connect(InetSocketAddress("10.0.2.2", 8443), 10_000)
                    (tls.socketFactory.createSocket(raw, "10.0.2.2", 8443, true) as SSLSocket).use { socket ->
                        socket.soTimeout = 10_000
                        // Validate both the per-run trusted CA and the IP SAN.
                        socket.sslParameters = socket.sslParameters.apply {
                            endpointIdentificationAlgorithm = "HTTPS"
                        }
                        socket.startHandshake()
                        phase = "CONTINUE"
                        val output = socket.outputStream
                        output.write(header)
                        output.flush()
                        val reader = socket.inputStream.bufferedReader(Charsets.US_ASCII)
                        assertEquals("HTTP/1.1 100 Continue", reader.readLine())
                        var ended = false
                        for (i in 0 until 8) {
                            if (requireNotNull(reader.readLine()).isEmpty()) {
                                ended = true
                                break
                            }
                        }
                        assertTrue(ended)
                        phase = "PARTIAL"
                        // Intentionally stop mid-body. Never write the rest of
                        // the declared bytes or the closing multipart boundary.
                        output.write(multipart, 0, multipart.size / 2)
                        output.flush()
                        Thread.sleep(500)
                    }
                }
                phase = "MARKER"
                // Private digest only; the restarted process must reconstruct
                // the identical package and exact receipt/attempt/wire scope.
                require(marker.createNewFile())
                marker.writeText(exactBindingDigest(f, multipart), Charsets.US_ASCII)
            } finally {
                multipart.fill(0)
            }
        } catch (failure: Throwable) {
            throw AssertionError("U06_EXPLICIT_INGRESS_FAILURE phase=$phase kind=" +
                failure.javaClass.simpleName, failure)
        }
    }

    @Test
    fun realHttpsRecoversCommittedEvidenceAndRejectsWrongWireAndAccount() {
        val f = readFixture(remove = true)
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
        val tls = tlsContext()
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
        // The real backend must still be READY: completion is unavailable
        // until this device submits the exact synthetic XML package.
        try {
            client.inspectSyntheticExplicitCompletion(binding, query())
            fail("Unsubmitted work must not recover completion")
        } catch (e: ProtectedAttemptHttpException) { assertEquals(409, e.code) }

        val multipart = exactMultipart(f)
        val marker = privateFile("u06_partial_package.sha256")
        require(marker.isFile && marker.length() == 64L)
        val interruptedBinding = marker.readText(Charsets.US_ASCII)
        require(marker.delete())
        // Exercise the same local retry guard with changed bytes and attempt
        // metadata. These negatives must never open an upload connection.
        val changed = multipart.copyOf()
        changed[changed.lastIndex] = (changed.last().toInt() xor 1).toByte()
        try {
            try {
                requireExactRetry(interruptedBinding, f, changed)
                fail("Changed multipart must not retry")
            } catch (_: IllegalArgumentException) {
                // Expected fail-closed local binding.
            }
        } finally {
            changed.fill(0)
        }
        val changedAttempt = JSONObject(f.toString())
        changedAttempt.getJSONObject("query").put("attemptId", "00000000-0000-4000-8000-000000000000")
        try {
            requireExactRetry(interruptedBinding, changedAttempt, multipart)
            fail("Changed attempt must not retry")
        } catch (_: IllegalArgumentException) {
            // Expected fail-closed local binding.
        }
        requireExactRetry(interruptedBinding, f, multipart)
        // Only this explicit test invocation retries, after the fixture JVM
        // independently proved READY and the original attempt remained unaccepted.
        val upload = URL("$base/u06-synthetic-acceptance/$work").openConnection() as HttpsURLConnection
        try {
            upload.sslSocketFactory = tls.socketFactory
            upload.instanceFollowRedirects = false
            upload.useCaches = false
            upload.connectTimeout = 20_000
            upload.readTimeout = 20_000
            upload.requestMethod = "POST"
            upload.doOutput = true
            upload.setRequestProperty("Authorization", "Basic " + f.getString("syntheticBasic"))
            upload.setRequestProperty("X-DataCollector-Attempt-Id", q.getString("attemptId"))
            upload.setRequestProperty("X-U06-Synthetic-Receipt-Id", receipt.receiptId)
            upload.setRequestProperty("X-U06-Synthetic-Delay-Acceptance", "once")
            upload.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            upload.setFixedLengthStreamingMode(multipart.size)
            upload.outputStream.use { it.write(multipart) }
            try {
                upload.responseCode
                fail("Committed amendment acknowledgement must time out")
            } catch (_: java.net.SocketTimeoutException) {
                // No retry or fallback: independently inspect completion.
            }
        } finally {
            upload.disconnect()
            multipart.fill(0)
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
    }
}
