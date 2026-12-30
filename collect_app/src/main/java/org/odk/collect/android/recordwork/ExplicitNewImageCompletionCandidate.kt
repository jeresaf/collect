package org.odk.collect.android.recordwork

import org.json.JSONObject

/**
 * Digest-only candidate reconciliation from an independently frozen package
 * and previously reserved form/request pins. A generic completed status is
 * NOT an explicit V2 receipt or permission to acknowledge/delete or resend.
 */
internal object ExplicitNewImageCompletionCandidate {
    fun inspect(frozen: ExplicitNewImageStagingStore.FrozenEvidence,
                form: String, clientRequest: String, status: RemoteProtectedAttemptStatus): String? {
        return try {
            if (status.state != RemoteProtectedAttemptState.COMPLETED_VERIFIED) return null
            val b = frozen.binding
            val i = frozen.inventory
            val r = frozen.reference
            require(i.inventorySha256 == r.inventorySha256 && i.filename == r.filename)
            val context = ExplicitNewImageCompletionProfile.Context(
                b.project.toString(), b.actor.toString(), b.work.toString(), b.source.toString(),
                b.target.toString(), b.receipt.toString(), b.attempt.toString(), b.sourceInstance,
                b.reservedInstance, b.targetXFormSha256, b.envelopeSha256, b.signatureSha256,
                b.revisionSha256, form, clientRequest)
            val pin = ExplicitNewImageCompletionProfile.Pin(context, frozen.approvalScope,
                i.inventorySha256, r.referenceSha256, frozen.packageSha256, frozen.wireSha256,
                i.fieldPath, r.xmlBytes, r.xmlSha256, ExplicitNewImageCompletionProfile.Media(
                    i.filename, i.mime, i.bytes.toLong(), i.sha256))
            val a = status.attempt
            val c = requireNotNull(status.completion)
            require(c.keys().asSequence().toSet() == setOf("workId", "sourceSubmissionId",
                "sourceInstanceId", "targetFormVersionId", "formId", "visitKey", "submissionId",
                "instanceId", "xmlBytes", "xmlSha256", "attachments") && c.isNull("visitKey"))
            val attachments = c.getJSONArray("attachments")
            require(attachments.length() == 1)
            val media = attachments.getJSONObject(0)
            require(media.keys().asSequence().toSet() == setOf("filename", "mime", "bytes", "sha256"))
            val xmlLength = exactLong(c, "xmlBytes")
            require(xmlLength in 1L..8_388_608L)
            val attempt = ExplicitNewImageCompletionProfile.Attempt(a.projectId, a.actorId,
                a.workId, a.sourceId, a.targetVersionId, a.attemptId, a.formId, a.clientRequestId,
                a.instanceId, requireNotNull(a.wireSha256), requireNotNull(a.acceptedSubmissionId))
            val completion = ExplicitNewImageCompletionProfile.Completion(
                text(c, "workId"), text(c, "sourceSubmissionId"), text(c, "sourceInstanceId"),
                text(c, "targetFormVersionId"), text(c, "formId"), null, text(c, "submissionId"),
                text(c, "instanceId"), xmlLength.toInt(), text(c, "xmlSha256"),
                listOf(ExplicitNewImageCompletionProfile.Media(text(media, "filename"),
                    text(media, "mime"), exactLong(media, "bytes"), text(media, "sha256"))))
            ExplicitNewImageCompletionProfile.reconcile(pin, status.state.name, attempt, completion)
        } catch (_: Exception) {
            null
        }
    }

    private fun text(obj: JSONObject, key: String): String = obj.get(key) as String
    private fun exactLong(obj: JSONObject, key: String): Long {
        val raw = obj.get(key)
        require(raw is Int || raw is Long)
        return (raw as Number).toLong()
    }
}
