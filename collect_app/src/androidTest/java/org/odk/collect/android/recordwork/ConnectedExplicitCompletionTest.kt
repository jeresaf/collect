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
    }
}
