package org.odk.collect.android.recordwork

import android.content.Context
import android.widget.Button
import org.odk.collect.android.R

/**
 * The browser displays server-owned READY work separately from submitted
 * records. Labels distinguish later visits from amendments and never expose
 * answers, credentials, source XML or attachments.
 *
 * Selecting a row is still only a navigation hint: work state, ownership and
 * target authorization are independently checked during preparation.
 */
internal object RecordWorkPendingRow {
    fun create(context: Context, work: RemoteVisitWork, onSelect: (RemoteVisitWork) -> Unit): Button =
        Button(context).apply {
            val kind = when (work.type) {
                RecordWorkType.FOLLOW_UP -> context.getString(R.string.work_pending_followup_label)
                RecordWorkType.AMENDMENT -> context.getString(R.string.work_pending_amendment_label)
            }
            text = if (work.type == RecordWorkType.FOLLOW_UP) {
                context.getString(
                    R.string.work_pending_followup_row,
                    kind, work.id, work.sourceSubmissionId, work.visitKey.orEmpty()
                )
            } else {
                context.getString(R.string.work_pending_amendment_row, kind, work.id, work.sourceSubmissionId)
            }
            isAllCaps = false
            setOnClickListener { onSelect(work) }
        }
}
