package org.odk.collect.android.recordwork

import java.io.File
import java.nio.file.Files
import java.util.UUID

/** Work-scoped conservative guard; no marker is ever cleared here.
 * Callers mutating draft state hold the same process-local monitor as sender.
 */
internal object ProtectedSubmissionAttemptGuard {
    private val projectIdPattern = Regex("[A-Za-z0-9_-]{1,128}")
    private val markers = listOf("submission-attempt.aesgcm", "submitted-receipt.aesgcm",
        ".submitted-receipt-write", "protected-attempt-request.aesgcm",
        "protected-attempt-server.aesgcm", "protected-bound-receipt.aesgcm",
        "protected-explicit-package.aesgcm", "protected-explicit-pending.aesgcm",
        "protected-explicit-send-started.aesgcm",
        "protected-explicit-completed.aesgcm")
    private val boundMarkers = markers.filter { it.startsWith("protected-") }

    private fun markerExists(directory: File, name: String): Boolean {
        val file = File(directory, name)
        return file.exists() || Files.isSymbolicLink(file.toPath())
    }

    fun hasAttempt(root: File, binding: QuarantinedWorkDraft): Boolean =
        synchronized(ProtectedDraftComponentLock.monitor) {
            val base = root.canonicalFile
            require(binding.projectId.matches(projectIdPattern) &&
                UUID.fromString(binding.workId).toString() == binding.workId)
            val committed = File(base, "recordwork-committed")
            val project = File(committed, binding.projectId)
            val work = File(project, binding.workId)
            for (dir in listOf(committed, project, work)) {
                require(!Files.isSymbolicLink(dir.toPath()) &&
                    dir.canonicalFile == dir.absoluteFile) { "Unsafe protected submission directory" }
                if (!dir.exists()) return@synchronized false
                require(dir.isDirectory) { "Unsafe protected submission directory" }
            }
            markers.any { markerExists(work, it) }
        }

    /** Marker presence (including damaged or partial files) selects only
     * the bound recovery path. Never fall back to the unbound sender. */
    fun hasBoundAttempt(root: File, binding: QuarantinedWorkDraft): Boolean =
        synchronized(ProtectedDraftComponentLock.monitor) {
            if (!hasAttempt(root, binding)) return@synchronized false
            val area = ProtectedMultipartSubmission.submissionAttemptArea(root, binding)
            boundMarkers.any { markerExists(area, it) }
        }

    fun requireEditable(root: File, binding: QuarantinedWorkDraft) {
        require(!hasAttempt(root, binding)) { "Submission attempt requires reconciliation" }
    }
}
