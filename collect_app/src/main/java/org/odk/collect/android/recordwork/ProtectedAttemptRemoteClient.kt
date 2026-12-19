package org.odk.collect.android.recordwork

import android.util.Base64
import org.json.JSONObject
import org.json.JSONTokener
import org.odk.collect.settings.SettingsProvider
import org.odk.collect.settings.keys.ProjectKeys
import java.io.ByteArrayOutputStream
import java.net.URL
import javax.net.ssl.HttpsURLConnection

internal data class RemoteProtectedAttempt(
    val workId: String, val attemptId: String, val clientRequestId: String,
    val projectId: String, val actorId: String, val sourceId: String,
    val targetVersionId: String, val formId: String, val instanceId: String,
    val wireSha256: String?, val acceptedSubmissionId: String?
) {
    companion object {
        internal fun parse(obj: JSONObject): RemoteProtectedAttempt {
            require(obj.keys().asSequence().toSet() == setOf("workId", "attemptId", "clientRequestId",
                "projectId", "actorId", "sourceId", "targetVersionId", "formId", "instanceId",
                "wireSha256", "acceptedSubmissionId")) { "U08_ATTEMPT_JSON_SHAPE" }
            fun id(key: String) = ProtectedWireCommitment.uuid(obj.get(key) as String)
            val wire = if (obj.isNull("wireSha256")) {
                null
            } else {
                (obj.get("wireSha256") as String).also {
                    require(it.matches(Regex("[0-9a-f]{64}")))
                }
            }
            val accepted = if (obj.isNull("acceptedSubmissionId")) null else id("acceptedSubmissionId")
            require(accepted == null || wire != null)
            val instance = obj.get("instanceId") as String
            require(instance.startsWith("uuid:"))
            ProtectedWireCommitment.uuid(instance.removePrefix("uuid:"))
            return RemoteProtectedAttempt(id("workId"), id("attemptId"), id("clientRequestId"),
                id("projectId"), id("actorId"), id("sourceId"), id("targetVersionId"), id("formId"),
                instance, wire, accepted)
        }
    }
}

internal enum class RemoteProtectedAttemptState {
    RESERVED_UNBOUND, BOUND_EXACT_CONTENT_ADMISSIBLE, COMPLETED_VERIFIED
}

internal data class RemoteProtectedAttemptStatus(
    val state: RemoteProtectedAttemptState, val attempt: RemoteProtectedAttempt,
    val completion: JSONObject?
) {
    companion object {
        internal fun parse(obj: JSONObject): RemoteProtectedAttemptStatus {
            require(obj.keys().asSequence().toSet() == setOf("state", "attempt", "completion")) {
                "U08_STATUS_JSON_SHAPE"
            }
            val state = RemoteProtectedAttemptState.valueOf(obj.get("state") as String)
            val attempt = RemoteProtectedAttempt.parse(obj.getJSONObject("attempt"))
            val completion = if (obj.isNull("completion")) null else obj.getJSONObject("completion")
            require(when (state) {
                RemoteProtectedAttemptState.RESERVED_UNBOUND ->
                    attempt.wireSha256 == null && attempt.acceptedSubmissionId == null && completion == null
                RemoteProtectedAttemptState.BOUND_EXACT_CONTENT_ADMISSIBLE ->
                    attempt.wireSha256 != null && attempt.acceptedSubmissionId == null && completion == null
                RemoteProtectedAttemptState.COMPLETED_VERIFIED ->
                    attempt.wireSha256 != null && attempt.acceptedSubmissionId != null && completion != null
            })
            return RemoteProtectedAttemptStatus(state, attempt, completion)
        }
    }
}

/** Fixed status code only; never carry a server body or credential. */
internal class ProtectedAttemptHttpException(val code: Int) :
    IllegalArgumentException("U08_HTTP_STATUS $code")

/** Explicit HTTPS reserve, bind and status. The only explicit-package
 * transport is pinned to the disposable emulator fixture, not production. */
internal class ProtectedAttemptRemoteClient(
    private val settings: SettingsProvider,
    private val openConnection: (URL) -> HttpsURLConnection = { it.openConnection() as HttpsURLConnection }
) {
    private data class Account(val base: String, val username: String, val password: String)

    private fun account(b: QuarantinedWorkDraft, explicitCompletion: Boolean = false): Account {
        val values = settings.getUnprotectedSettings(b.projectId)
        val base = values.getString(ProjectKeys.KEY_SERVER_URL).orEmpty()
        val paths = RecordWorkApiPaths.fromProjectUrl(base)
        val user = values.getString(ProjectKeys.KEY_USERNAME).orEmpty()
        val password = values.getString(ProjectKeys.KEY_PASSWORD).orEmpty()
        val eligible = if (explicitCompletion) {
            b.workType == RecordWorkType.AMENDMENT && b.requiresDeprecatedId && b.visitKey == null &&
                b.sourceXFormSha256 != null && b.reservedInstanceId != b.sourceInstanceId
        } else ProtectedReentryWork.eligible(b)
        require(eligible && user.isNotBlank() && password.isNotBlank() &&
            user.none { it == ':' || it.isISOControl() } && password.none { it.isISOControl() } &&
            QuarantinedWorkDraftVault.sha256(b.projectId + "\n" + paths.records() + "\n" + user) ==
            b.actorContextSha256)
        return Account(base, user, password)
    }

    internal fun serverProjectId(b: QuarantinedWorkDraft): String =
        ProtectedWireCommitment.uuid(RecordWorkApiPaths.fromProjectUrl(account(b).base).serverProjectId())

    internal fun reserve(b: QuarantinedWorkDraft, requestId: String): RemoteProtectedAttempt =
        RemoteProtectedAttempt.parse(call(b, { it.protectedAttempt(b.workId) },
            JSONObject().put("clientRequestId", ProtectedWireCommitment.uuid(requestId))
                .put("instanceId", b.reservedInstanceId)))

    internal fun bind(b: QuarantinedWorkDraft, attemptId: String, wire: String): RemoteProtectedAttempt {
        require(wire.matches(Regex("[0-9a-f]{64}")))
        return RemoteProtectedAttempt.parse(call(b, { it.protectedCommitment(b.workId, attemptId) },
            JSONObject().put("wireSha256", wire)))
    }

    internal fun status(b: QuarantinedWorkDraft, attemptId: String): RemoteProtectedAttemptStatus =
        RemoteProtectedAttemptStatus.parse(call(b, { it.protectedAttempt(b.workId, attemptId) }, null))

    /** Synthetic completion contract only; the server route exists solely
     * on the disposable test classpath. No fallback to ordinary status,
     * no submission bytes and no production UI caller. */
    internal fun inspectSyntheticExplicitCompletion(
        b: QuarantinedWorkDraft, query: ProtectedExplicitReceiptStore.CompletionQuery
    ): Boolean {
        val before = account(b, explicitCompletion = true)
        val paths = RecordWorkApiPaths.fromProjectUrl(before.base)
        require(query.serverProjectId == ProtectedWireCommitment.uuid(paths.serverProjectId()) &&
            query.workId == b.workId)
        val request = JSONObject()
            .put("receiptId", ProtectedWireCommitment.uuid(query.receipt.receiptId))
            .put("requestId", ProtectedWireCommitment.uuid(query.receipt.requestId))
            .put("attemptId", ProtectedWireCommitment.uuid(query.attemptId))
        for ((key, value) in listOf("wireSha256" to query.wireCommitment,
            "envelopeSha256" to query.envelopeSha256, "signatureSha256" to query.signatureSha256)) {
            require(value.matches(Regex("[0-9a-f]{64}")))
            request.put(key, value)
        }
        val result = call(b, {
            val submission = it.submission()
            require(submission.endsWith("/submission") && it.serverProjectId() == query.serverProjectId)
            submission.removeSuffix("/submission") + "/u06-synthetic-completion/" +
                ProtectedWireCommitment.uuid(b.workId)
        }, request, explicitCompletion = true)
        require(account(b, explicitCompletion = true) == before)
        return verifiesExplicitCompletion(result)
    }

    /**
     * Single invocation of the test-classpath acceptance route. This is not
     * an ordinary submission transport: no arbitrary host, project, route,
     * media, redirects, fallback, retry or operational capability.
     * The store owns the authenticated pending package and durable send latch.
     */
    internal fun sendSyntheticExplicitPackage(
        b: QuarantinedWorkDraft, query: ProtectedExplicitReceiptStore.CompletionQuery, xml: ByteArray
    ) {
        require(org.odk.collect.android.BuildConfig.DEBUG)
        val before = account(b, explicitCompletion = true)
        val paths = RecordWorkApiPaths.fromProjectUrl(before.base)
        require(before.base.trimEnd('/') == SYNTHETIC_BASE &&
            paths.serverProjectId() == SYNTHETIC_PROJECT && query.serverProjectId == SYNTHETIC_PROJECT &&
            query.workId == b.workId && xml.size in 1..2_099_970)
        require(query.envelopeSha256.matches(Regex("[0-9a-f]{64}")) &&
            query.signatureSha256.matches(Regex("[0-9a-f]{64}")))
        val receiptId = ProtectedWireCommitment.uuid(query.receipt.receiptId)
        val attemptId = ProtectedWireCommitment.uuid(query.attemptId)
        ProtectedWireCommitment.uuid(query.receipt.requestId)
        val wire = ProtectedWireCommitment.compute(query.serverProjectId, query.actorId, b.workId,
            b.sourceSubmissionId, b.targetFormVersionId, attemptId, b.reservedInstanceId, b.workType,
            ProtectedAttemptedPackageEvidence(xml.size, ExplicitMappingAuthorizationVerifier.sha256(xml), emptyList()))
        require(wire == query.wireCommitment) { "Synthetic package wire differs" }
        val destination = URL(SYNTHETIC_BASE + "/u06-synthetic-acceptance/" + ProtectedWireCommitment.uuid(b.workId))
        val boundary = "u06Native" + java.util.UUID.randomUUID().toString().replace("-", "")
        val prefix = ("--$boundary\r\nContent-Disposition: form-data; " +
            "name=\"xml_submission_file\"; filename=\"submission.xml\"\r\n" +
            "Content-Type: text/xml\r\n\r\n").toByteArray(Charsets.US_ASCII)
        val suffix = "\r\n--$boundary--\r\n".toByteArray(Charsets.US_ASCII)
        val connection = openConnection(destination)
        try {
            require(connection.url.toExternalForm() == destination.toExternalForm() &&
                account(b, explicitCompletion = true) == before)
            connection.requestMethod = "POST"
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = 20_000
            connection.readTimeout = 20_000
            connection.doOutput = true
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("Cache-Control", "no-store")
            val credentials = "${before.username}:${before.password}".toByteArray(Charsets.UTF_8)
            try {
                connection.setRequestProperty("Authorization", "Basic " +
                    java.util.Base64.getEncoder().encodeToString(credentials))
            } finally { credentials.fill(0) }
            connection.setRequestProperty("X-DataCollector-Attempt-Id", attemptId)
            connection.setRequestProperty("X-U06-Synthetic-Receipt-Id", receiptId)
            connection.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            connection.setFixedLengthStreamingMode(prefix.size + xml.size + suffix.size)
            require(account(b, explicitCompletion = true) == before)
            connection.outputStream.use { output ->
                output.write(prefix)
                output.write(xml)
                output.write(suffix)
            }
            val status = connection.responseCode
            if (status != 200) throw ProtectedAttemptHttpException(status)
            require(connection.contentType?.substringBefore(';')?.trim().equals("application/json", true) &&
                connection.getHeaderField("Cache-Control").orEmpty().contains("no-store", true))
            val payload = ByteArrayOutputStream()
            connection.inputStream.use { input ->
                val buffer = ByteArray(1024)
                try {
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        require(payload.size() + count <= 4096)
                        payload.write(buffer, 0, count)
                    }
                } finally { buffer.fill(0) }
            }
            val tokener = JSONTokener(Charsets.UTF_8.newDecoder().decode(
                java.nio.ByteBuffer.wrap(payload.toByteArray())).toString())
            val result = tokener.nextValue() as JSONObject
            require(tokener.nextClean() == '\u0000' &&
                result.keys().asSequence().toSet() == setOf("state", "canSubmit", "canReadHistoricalAnswers") &&
                result.get("state") == "MOBILE_V2_AMENDMENT_PERSISTENCE_VERIFIED_NO_AUTHORITY" &&
                result.get("canSubmit") == false && result.get("canReadHistoricalAnswers") == false &&
                account(b, explicitCompletion = true) == before)
            // Even a valid acknowledgement does not establish local completion.
        } finally { connection.disconnect() }
    }

    private fun call(b: QuarantinedWorkDraft, endpoint: (RecordWorkApiPaths) -> String, body: JSONObject?,
        explicitCompletion: Boolean = false): JSONObject {
        val before = account(b, explicitCompletion)
        val url = endpoint(RecordWorkApiPaths.fromProjectUrl(before.base))
        val connection = openConnection(URL(url))
        try {
            connection.requestMethod = if (body == null) "GET" else "POST"
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = 20_000
            connection.readTimeout = 20_000
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("Cache-Control", "no-store")
            connection.setRequestProperty("Authorization", "Basic " + Base64.encodeToString("${before.username}:${before.password}".toByteArray(Charsets.UTF_8), Base64.NO_WRAP))
            if (body != null) {
                val bytes = body.toString().toByteArray(Charsets.UTF_8)
                require(bytes.size <= 4096)
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.setFixedLengthStreamingMode(bytes.size)
                connection.outputStream.use { it.write(bytes) }
            }
            // No fallback on 404, no redirect, and no response-body exception.
            val responseCode = connection.responseCode
            if (responseCode != 200) throw ProtectedAttemptHttpException(responseCode)
            require(connection.contentType?.substringBefore(';')?.trim().equals("application/json", true)) {
                "U08_RESPONSE_MEDIA_TYPE"
            }
            require(connection.getHeaderField("Cache-Control").orEmpty().contains("no-store", true)) {
                "U08_RESPONSE_CACHE_POLICY"
            }
            val output = ByteArrayOutputStream()
            connection.inputStream.use { input ->
                val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    require(output.size() + count <= if (explicitCompletion) 4096 else 1_048_576)
                    output.write(buffer, 0, count)
                }
            }
            val text = Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(output.toByteArray())).toString()
            val tokener = JSONTokener(text)
            val result = tokener.nextValue() as JSONObject
            require(tokener.nextClean() == '\u0000' && account(b, explicitCompletion) == before)
            return result
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        internal const val SYNTHETIC_PROJECT = "00000000-0000-0000-0000-000000000099"
        private const val SYNTHETIC_BASE = "https://10.0.2.2:8443/v1/projects/" + SYNTHETIC_PROJECT

        internal fun verifiesExplicitCompletion(result: JSONObject): Boolean {
            require(result.keys().asSequence().toSet() ==
                setOf("state", "canSubmit", "canReadHistoricalAnswers"))
            require(result.get("canSubmit") == false && result.get("canReadHistoricalAnswers") == false)
            return result.get("state") == "MOBILE_V2_COMPLETION_EVIDENCE_ONLY_NO_AUTHORITY"
        }
    }
}
