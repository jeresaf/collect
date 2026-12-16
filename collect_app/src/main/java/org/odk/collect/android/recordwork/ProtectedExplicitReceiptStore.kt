package org.odk.collect.android.recordwork

import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.security.MessageDigest
import java.security.PublicKey

/**
 * Immutable, encrypted receipt provenance rehearsal in the existing no-backup
 * vault. Receipt records contain no values. Separate quarantined checkpoints
 * contain only encrypted, verified mapped scalars; no instance XML, editor or upload rights.
 * Callers must obtain the expected receipt, scope, project and key from
 * independently authenticated server state. This is not a delivery ledger.
 * The shared monitor is process-local; no network calls occur while held.
 */
internal class ProtectedExplicitReceiptStore(
    private val root: File,
    private val cipher: PrivateDraftCipher,
    private val vault: QuarantinedWorkDraftVault = QuarantinedWorkDraftVault(root)
) {
    data class Evidence(val state: String, val workingRevision: String? = null) {
        val canOpenEditor: Boolean get() = false
        val canTransfer: Boolean get() = false
        val canFinalize: Boolean get() = false
        val canUpload: Boolean get() = false
    }

    fun record(
        binding: QuarantinedWorkDraft,
        serverProjectId: String,
        envelope: ExplicitMappingAuthorizationVerifier.ConsentBoundEnvelope,
        receipt: ExplicitMappingRestrictedDeliveryVerifier.Receipt,
        expectedReceipt: ExplicitMappingRestrictedDeliveryVerifier.Receipt,
        expected: ExplicitMappingAuthorizationVerifier.Expected,
        trustedKey: PublicKey?,
        nowEpochSecond: Long,
        veto: ExplicitMappingAuthorizationVerifier.ConsentBoundVeto?
    ): Evidence {
        verify(binding, serverProjectId, envelope, receipt, expectedReceipt,
            expected, trustedKey, nowEpochSecond, veto)
        return synchronized(ProtectedDraftComponentLock.monitor) {
            ProtectedSubmissionAttemptGuard.requireEditable(root, binding)
            val file = fileOf(binding)
            val clear = material(envelope, receipt)
            try {
                if (file.exists()) {
                    require(matches(file, binding, clear)) { "Receipt provenance cannot be replaced" }
                } else {
                    val encrypted = cipher.seal(clear, aad(binding))
                    require(encrypted.size in 30..MAX_CIPHER)
                    val pending = File.createTempFile(".explicit-receipt-", ".pending", file.parentFile)
                    try {
                        FileOutputStream(pending).use {
                            it.write(encrypted)
                            it.fd.sync()
                        }
                        require(!file.exists() && pending.renameTo(file)) { "Receipt provenance commit failed" }
                    } finally {
                        pending.delete()
                    }
                    require(matches(file, binding, clear)) { "Receipt provenance readback failed" }
                }
                Evidence("RECORDED_EXPLICIT_V2_RECEIPT_NO_AUTHORITY")
            } finally {
                clear.fill(0)
            }
        }
    }

    fun recover(
        binding: QuarantinedWorkDraft,
        serverProjectId: String,
        envelope: ExplicitMappingAuthorizationVerifier.ConsentBoundEnvelope,
        receipt: ExplicitMappingRestrictedDeliveryVerifier.Receipt,
        expectedReceipt: ExplicitMappingRestrictedDeliveryVerifier.Receipt,
        expected: ExplicitMappingAuthorizationVerifier.Expected,
        trustedKey: PublicKey?,
        nowEpochSecond: Long,
        veto: ExplicitMappingAuthorizationVerifier.ConsentBoundVeto?
    ): Evidence? {
        verify(binding, serverProjectId, envelope, receipt, expectedReceipt,
            expected, trustedKey, nowEpochSecond, veto)
        return synchronized(ProtectedDraftComponentLock.monitor) {
            ProtectedSubmissionAttemptGuard.requireEditable(root, binding)
            val file = fileOf(binding)
            if (!file.exists()) return@synchronized null
            val clear = material(envelope, receipt)
            try {
                require(matches(file, binding, clear)) { "Receipt provenance differs" }
                Evidence("RECOVERED_EXPLICIT_V2_RECEIPT_NO_AUTHORITY")
            } finally {
                clear.fill(0)
            }
        }
    }

    /**
     * First-save-only checkpoint for independently verified delivery evidence.
     * No live caller or editor is connected. Values never leave this store on
     * recovery; the disposable native model is reconstructed and discarded.
     */
    fun checkpoint(
        binding: QuarantinedWorkDraft,
        serverProjectId: String,
        envelope: ExplicitMappingAuthorizationVerifier.ConsentBoundEnvelope,
        receipt: ExplicitMappingRestrictedDeliveryVerifier.Receipt,
        expectedReceipt: ExplicitMappingRestrictedDeliveryVerifier.Receipt,
        expected: ExplicitMappingAuthorizationVerifier.Expected,
        trustedKey: PublicKey?,
        nowEpochSecond: Long,
        veto: ExplicitMappingAuthorizationVerifier.ConsentBoundVeto?,
        targetXForm: String,
        answers: Map<String, String>,
        expectedCommitment: String
    ): Evidence {
        val snapshot = answers.toMap()
        verify(binding, serverProjectId, envelope, receipt, expectedReceipt,
            expected, trustedKey, nowEpochSecond, veto)
        require(ExplicitMappingRestrictedDeliveryVerifier.inspect(envelope, receipt, snapshot,
            targetXForm, expectedReceipt, expectedCommitment, trustedKey, expected,
            nowEpochSecond, veto, binding).state == VERIFIED_DELIVERY)
        return synchronized(ProtectedDraftComponentLock.monitor) {
            ProtectedSubmissionAttemptGuard.requireEditable(root, binding)
            val file = checkpointFile(binding, envelope, receipt)
            val clear = packAnswers(envelope, snapshot)
            val associated = checkpointAad(binding, envelope, receipt, expectedCommitment)
            try {
                if (file.exists()) {
                    val prior = openCheckpoint(file, associated)
                    try {
                        require(MessageDigest.isEqual(prior, clear)) { "Checkpoint cannot be replaced" }
                    } finally {
                        prior.fill(0)
                    }
                } else {
                    val encrypted = cipher.seal(clear, associated)
                    require(encrypted.size in 30..MAX_CHECKPOINT)
                    val pending = File.createTempFile(".explicit-values-", ".pending", file.parentFile)
                    try {
                        FileOutputStream(pending).use {
                            it.write(encrypted)
                            it.fd.sync()
                        }
                        require(!file.exists() && pending.renameTo(file)) { "Checkpoint commit failed" }
                    } finally {
                        pending.delete()
                    }
                    val stored = openCheckpoint(file, associated)
                    try {
                        require(MessageDigest.isEqual(stored, clear))
                    } finally {
                        stored.fill(0)
                    }
                }
                Evidence("QUARANTINED_EXPLICIT_VALUES_NO_AUTHORITY")
            } finally {
                clear.fill(0)
            }
        }
    }

    /** Synthetic binary delivery admission; receipt provenance must already
     * be recorded. No endpoint, UI admission or upload authority is enabled. */
    fun checkpointFrame(
        binding: QuarantinedWorkDraft,
        serverProjectId: String,
        envelope: ExplicitMappingAuthorizationVerifier.ConsentBoundEnvelope,
        receipt: ExplicitMappingRestrictedDeliveryVerifier.Receipt,
        expectedReceipt: ExplicitMappingRestrictedDeliveryVerifier.Receipt,
        expected: ExplicitMappingAuthorizationVerifier.Expected,
        trustedKey: PublicKey?,
        nowEpochSecond: Long,
        veto: ExplicitMappingAuthorizationVerifier.ConsentBoundVeto?,
        targetXForm: String,
        payload: ByteArray,
        expectedCommitment: String
    ): Evidence {
        verify(binding, serverProjectId, envelope, receipt, expectedReceipt,
            expected, trustedKey, nowEpochSecond, veto)
        val answers = ExplicitMappingRestrictedDeliveryVerifier.decodeFrame(
            envelope, expectedReceipt, expectedCommitment, payload)
        return checkpoint(binding, serverProjectId, envelope, receipt, expectedReceipt,
            expected, trustedKey, nowEpochSecond, veto, targetXForm, answers, expectedCommitment)
    }

    fun recoverCheckpoint(
        binding: QuarantinedWorkDraft,
        serverProjectId: String,
        envelope: ExplicitMappingAuthorizationVerifier.ConsentBoundEnvelope,
        receipt: ExplicitMappingRestrictedDeliveryVerifier.Receipt,
        expectedReceipt: ExplicitMappingRestrictedDeliveryVerifier.Receipt,
        expected: ExplicitMappingAuthorizationVerifier.Expected,
        trustedKey: PublicKey?,
        nowEpochSecond: Long,
        veto: ExplicitMappingAuthorizationVerifier.ConsentBoundVeto?,
        targetXForm: String,
        expectedCommitment: String,
        rehearseSerialization: Boolean = false
    ): Evidence? {
        verify(binding, serverProjectId, envelope, receipt, expectedReceipt,
            expected, trustedKey, nowEpochSecond, veto)
        val snapshot = synchronized(ProtectedDraftComponentLock.monitor) {
            ProtectedSubmissionAttemptGuard.requireEditable(root, binding)
            val file = checkpointFile(binding, envelope, receipt)
            if (!file.exists()) return null
            val clear = openCheckpoint(file, checkpointAad(binding, envelope, receipt, expectedCommitment))
            try {
                unpackAnswers(envelope, clear)
            } finally {
                clear.fill(0)
            }
        }
        // No network-capable veto callback runs while the component lock is held.
        require(ExplicitMappingRestrictedDeliveryVerifier.inspect(envelope, receipt, snapshot,
            targetXForm, expectedReceipt, expectedCommitment, trustedKey, expected,
            nowEpochSecond, veto, binding).state == VERIFIED_DELIVERY)
        if (rehearseSerialization) {
            require(ExplicitMappingNativeSerializationProbe.accepts(targetXForm, envelope.scope, snapshot, binding))
            verify(binding, serverProjectId, envelope, receipt, expectedReceipt,
                expected, trustedKey, nowEpochSecond, veto)
        }
        synchronized(ProtectedDraftComponentLock.monitor) {
            ProtectedSubmissionAttemptGuard.requireEditable(root, binding)
            val file = checkpointFile(binding, envelope, receipt)
            val clear = openCheckpoint(file, checkpointAad(binding, envelope, receipt, expectedCommitment))
            val expectedClear = packAnswers(envelope, snapshot)
            try {
                require(MessageDigest.isEqual(clear, expectedClear))
            } finally {
                clear.fill(0)
                expectedClear.fill(0)
            }
        }
        return Evidence(if (rehearseSerialization) "RECOVERED_NATIVE_SERIALIZATION_NO_AUTHORITY"
            else "RECOVERED_EXPLICIT_VALUES_NO_AUTHORITY")
    }

    /** Metadata-only disposable editor admission. No answers, native model,
     * ordinary editor intent or operational permission leave this boundary. */
    data class EditorEvidence(val workingRevision: String?, val editablePaths: List<String>) {
        val canOpenEditor: Boolean get() = false
        val canUpload: Boolean get() = false
    }

    fun rehearseEditorAdmission(
        binding: QuarantinedWorkDraft,
        serverProjectId: String,
        envelope: ExplicitMappingAuthorizationVerifier.ConsentBoundEnvelope,
        receipt: ExplicitMappingRestrictedDeliveryVerifier.Receipt,
        expectedReceipt: ExplicitMappingRestrictedDeliveryVerifier.Receipt,
        expected: ExplicitMappingAuthorizationVerifier.Expected,
        trustedKey: PublicKey?,
        nowEpochSecond: Long,
        veto: ExplicitMappingAuthorizationVerifier.ConsentBoundVeto?,
        targetXForm: String,
        expectedCommitment: String
    ): EditorEvidence {
        requireNotNull(recoverCheckpoint(binding, serverProjectId, envelope, receipt,
            expectedReceipt, expected, trustedKey, nowEpochSecond, veto,
            targetXForm, expectedCommitment, true))
        fun current() = readEditorSnapshot(binding, envelope, receipt, expectedCommitment)
        val snapshot = synchronized(ProtectedDraftComponentLock.monitor) { current() }
        require(ExplicitMappingNativeSerializationProbe.accepts(targetXForm, envelope.scope, snapshot.second, binding))
        verify(binding, serverProjectId, envelope, receipt, expectedReceipt,
            expected, trustedKey, nowEpochSecond, veto)
        synchronized(ProtectedDraftComponentLock.monitor) {
            require(current() == snapshot) { "Working copy changed during admission" }
        }
        return EditorEvidence(snapshot.first, envelope.scope.mapping.manifest.rules.map { it.targetPath })
    }

    /** Single-field edit rehearsal. Only the exact reviewed path may be
     * changed; derive previous values from authenticated local state and use
     * the existing compare-and-save gate to detect concurrent edits. */
    fun rehearseEditorFieldSave(
        binding: QuarantinedWorkDraft,
        serverProjectId: String,
        envelope: ExplicitMappingAuthorizationVerifier.ConsentBoundEnvelope,
        receipt: ExplicitMappingRestrictedDeliveryVerifier.Receipt,
        expectedReceipt: ExplicitMappingRestrictedDeliveryVerifier.Receipt,
        expected: ExplicitMappingAuthorizationVerifier.Expected,
        trustedKey: PublicKey?,
        nowEpochSecond: Long,
        veto: ExplicitMappingAuthorizationVerifier.ConsentBoundVeto?,
        targetXForm: String,
        expectedCommitment: String,
        expectedRevision: String?,
        path: String,
        value: String
    ): Evidence {
        require(envelope.scope.mapping.manifest.rules.any { it.targetPath == path })
        val admitted = rehearseEditorAdmission(binding, serverProjectId, envelope, receipt,
            expectedReceipt, expected, trustedKey, nowEpochSecond, veto, targetXForm, expectedCommitment)
        require(admitted.workingRevision == expectedRevision)
        val snapshot = synchronized(ProtectedDraftComponentLock.monitor) {
            readEditorSnapshot(binding, envelope, receipt, expectedCommitment)
        }
        require(snapshot.first == expectedRevision)
        return rehearseWorkingSave(binding, serverProjectId, envelope, receipt, expectedReceipt,
            expected, trustedKey, nowEpochSecond, veto, targetXForm, expectedCommitment,
            expectedRevision, snapshot.second, snapshot.second + (path to value))
    }

    // Under the shared lock: only initial admission may use the immutable
    // baseline when no working file exists. A corrupt working file never falls back.
    private fun readEditorSnapshot(
        binding: QuarantinedWorkDraft,
        envelope: ExplicitMappingAuthorizationVerifier.ConsentBoundEnvelope,
        receipt: ExplicitMappingRestrictedDeliveryVerifier.Receipt,
        expectedCommitment: String
    ): Pair<String?, Map<String, String>> {
        ProtectedSubmissionAttemptGuard.requireEditable(root, binding)
        val baseline = checkpointFile(binding, envelope, receipt)
        val working = File(baseline.parentFile, "explicit-v2-working.aesgcm")
        require(!Files.isSymbolicLink(working.toPath()))
        if (working.exists()) return readWorkingSnapshot(binding, envelope, receipt, expectedCommitment)
        val clear = openCheckpoint(baseline, checkpointAad(binding, envelope, receipt, expectedCommitment))
        try {
            val values = unpackAnswers(envelope, clear)
            require(ExplicitMappingRestrictedDeliveryVerifier.commitment(envelope, receipt, values) == expectedCommitment)
            return null to values
        } finally { clear.fill(0) }
    }

    /**
     * Synthetic working-copy save/recovery rehearsal. The imported checkpoint
     * is immutable; only a separate encrypted working copy can change.
     * Expected encrypted revision and previous values provide process-local
     * compare-and-save, including changes away from and back to prior values.
     * No UI, transport or production caller is wired to this method.
     */
    fun rehearseWorkingSave(
        binding: QuarantinedWorkDraft,
        serverProjectId: String,
        envelope: ExplicitMappingAuthorizationVerifier.ConsentBoundEnvelope,
        receipt: ExplicitMappingRestrictedDeliveryVerifier.Receipt,
        expectedReceipt: ExplicitMappingRestrictedDeliveryVerifier.Receipt,
        expected: ExplicitMappingAuthorizationVerifier.Expected,
        trustedKey: PublicKey?,
        nowEpochSecond: Long,
        veto: ExplicitMappingAuthorizationVerifier.ConsentBoundVeto?,
        targetXForm: String,
        expectedCommitment: String,
        expectedRevision: String?,
        expectedPrevious: Map<String, String>,
        proposed: Map<String, String>
    ): Evidence {
        val previous = expectedPrevious.toMap()
        val next = proposed.toMap()
        val paths = envelope.scope.mapping.manifest.rules.map { it.targetPath }.toSet()
        require(previous.keys == paths && next.keys == paths)
        requireNotNull(recoverCheckpoint(binding, serverProjectId, envelope, receipt,
            expectedReceipt, expected, trustedKey, nowEpochSecond, veto,
            targetXForm, expectedCommitment, true))
        // Validate a fresh native instance of the edited values, never mutate
        // the imported baseline or the existing protected re-entry draft.
        require(ExplicitMappingNativeSerializationProbe.accepts(targetXForm, envelope.scope, next, binding))
        verify(binding, serverProjectId, envelope, receipt, expectedReceipt,
            expected, trustedKey, nowEpochSecond, veto)
        return synchronized(ProtectedDraftComponentLock.monitor) {
            ProtectedSubmissionAttemptGuard.requireEditable(root, binding)
            val baseline = checkpointFile(binding, envelope, receipt)
            val baselineAad = checkpointAad(binding, envelope, receipt, expectedCommitment)
            val imported = openCheckpoint(baseline, baselineAad)
            val associated = frame(listOf("DC_EXPLICIT_WORKING_COPY_V1",
                ExplicitMappingAuthorizationVerifier.sha256(baselineAad)))
            val working = File(baseline.parentFile, "explicit-v2-working.aesgcm")
            try {
                require(!Files.isSymbolicLink(working.toPath()))
                val originals = unpackAnswers(envelope, imported)
                require(ExplicitMappingRestrictedDeliveryVerifier.commitment(envelope, receipt, originals) ==
                    expectedCommitment)
                val prior = if (working.exists()) openWorking(working, associated) else null
                val current = prior?.clear ?: imported.copyOf()
                val expectedClear = packAnswers(envelope, previous)
                val nextClear = packAnswers(envelope, next)
                try {
                    require(prior?.revision == expectedRevision && MessageDigest.isEqual(current, expectedClear)) {
                        "Working copy changed; reopen before saving"
                    }
                    var revision = prior?.revision
                    if (prior == null || !MessageDigest.isEqual(current, nextClear)) {
                        val encrypted = cipher.seal(nextClear, associated)
                        require(encrypted.size in 30..MAX_CHECKPOINT)
                        // Authenticate the candidate before replacing an existing save.
                        val readback = cipher.open(encrypted, associated)
                        try {
                            require(MessageDigest.isEqual(readback, nextClear))
                        } finally {
                            readback.fill(0)
                        }
                        val pending = File.createTempFile(".explicit-working-", ".pending", working.parentFile)
                        try {
                            FileOutputStream(pending).use {
                                it.write(encrypted)
                                it.fd.sync()
                            }
                            require(pending.renameTo(working)) { "Atomic working save failed" }
                            revision = ExplicitMappingAuthorizationVerifier.sha256(encrypted)
                        } finally {
                            pending.delete()
                        }
                    }
                    Evidence("QUARANTINED_EXPLICIT_WORKING_COPY_NO_AUTHORITY", requireNotNull(revision))
                } finally {
                    current.fill(0)
                    expectedClear.fill(0)
                    nextClear.fill(0)
                }
            } finally {
                imported.fill(0)
            }
        }
    }

    /**
     * Read-only rehearsal of recovering the latest encrypted working copy and
     * matching an independently expected XML-only protected wire commitment.
     * The supplied attempt identifier is not proof of server reservation.
     * Only an opaque ciphertext revision is returned with evidence state;
     * no XML, answers, answer/wire commitments or upload permission.
     */
    fun rehearseWorkingSubmission(
        binding: QuarantinedWorkDraft,
        serverProjectId: String,
        envelope: ExplicitMappingAuthorizationVerifier.ConsentBoundEnvelope,
        receipt: ExplicitMappingRestrictedDeliveryVerifier.Receipt,
        expectedReceipt: ExplicitMappingRestrictedDeliveryVerifier.Receipt,
        expected: ExplicitMappingAuthorizationVerifier.Expected,
        trustedKey: PublicKey?,
        nowEpochSecond: Long,
        veto: ExplicitMappingAuthorizationVerifier.ConsentBoundVeto?,
        targetXForm: String,
        expectedCommitment: String,
        expectedRevision: String,
        attemptId: String,
        expectedWireCommitment: String
    ): Evidence {
        require(expectedRevision.matches(Regex("[0-9a-f]{64}")) &&
            expectedWireCommitment.matches(Regex("[0-9a-f]{64}")) &&
            ProtectedWireCommitment.uuid(attemptId) != "00000000-0000-0000-0000-000000000000")
        requireNotNull(recoverCheckpoint(binding, serverProjectId, envelope, receipt,
            expectedReceipt, expected, trustedKey, nowEpochSecond, veto,
            targetXForm, expectedCommitment, true))
        fun readCurrent() = readWorkingSnapshot(binding, envelope, receipt, expectedCommitment)
        val snapshot = synchronized(ProtectedDraftComponentLock.monitor) { readCurrent() }
        require(snapshot.first == expectedRevision) { "Working revision changed; reopen before submission" }
        val local = requireNotNull(ExplicitMappingNativeSerializationProbe.inspect(
            targetXForm, envelope.scope, snapshot.second, binding))
        val wire = ProtectedWireCommitment.compute(serverProjectId,
            envelope.scope.mapping.intendedActorId, binding.workId, binding.sourceSubmissionId,
            binding.targetFormVersionId, attemptId, binding.reservedInstanceId,
            binding.workType, local)
        require(MessageDigest.isEqual(wire.toByteArray(Charsets.US_ASCII),
            expectedWireCommitment.toByteArray(Charsets.US_ASCII)))
        verify(binding, serverProjectId, envelope, receipt, expectedReceipt,
            expected, trustedKey, nowEpochSecond, veto)
        synchronized(ProtectedDraftComponentLock.monitor) {
            require(readCurrent() == snapshot) { "Working copy changed during serialization" }
        }
        return Evidence("RECOVERED_EXPLICIT_WORKING_WIRE_NO_AUTHORITY", snapshot.first)
    }

    /**
     * Recover the authenticated local revision after process restart.
     * No answers or editor authority leave the store.
     */
    fun rehearseWorkingRecovery(
        binding: QuarantinedWorkDraft,
        serverProjectId: String,
        envelope: ExplicitMappingAuthorizationVerifier.ConsentBoundEnvelope,
        receipt: ExplicitMappingRestrictedDeliveryVerifier.Receipt,
        expectedReceipt: ExplicitMappingRestrictedDeliveryVerifier.Receipt,
        expected: ExplicitMappingAuthorizationVerifier.Expected,
        trustedKey: PublicKey?,
        nowEpochSecond: Long,
        veto: ExplicitMappingAuthorizationVerifier.ConsentBoundVeto?,
        targetXForm: String,
        expectedCommitment: String
    ): Evidence {
        requireNotNull(recoverCheckpoint(binding, serverProjectId, envelope, receipt,
            expectedReceipt, expected, trustedKey, nowEpochSecond, veto,
            targetXForm, expectedCommitment, true))
        fun readCurrent() = readWorkingSnapshot(binding, envelope, receipt, expectedCommitment)
        val snapshot = synchronized(ProtectedDraftComponentLock.monitor) { readCurrent() }
        require(ExplicitMappingNativeSerializationProbe.accepts(targetXForm, envelope.scope, snapshot.second, binding))
        verify(binding, serverProjectId, envelope, receipt, expectedReceipt,
            expected, trustedKey, nowEpochSecond, veto)
        synchronized(ProtectedDraftComponentLock.monitor) {
            require(readCurrent() == snapshot) { "Working copy changed during recovery" }
        }
        return Evidence("RECOVERED_EXPLICIT_WORKING_REVISION_NO_AUTHORITY", snapshot.first)
    }

    // Called under the shared process-local monitor.
    private fun readWorkingSnapshot(
        binding: QuarantinedWorkDraft,
        envelope: ExplicitMappingAuthorizationVerifier.ConsentBoundEnvelope,
        receipt: ExplicitMappingRestrictedDeliveryVerifier.Receipt,
        expectedCommitment: String
    ): Pair<String, Map<String, String>> {
        val baselineAad = checkpointAad(binding, envelope, receipt, expectedCommitment)
        val associated = frame(listOf("DC_EXPLICIT_WORKING_COPY_V1",
            ExplicitMappingAuthorizationVerifier.sha256(baselineAad)))
        ProtectedSubmissionAttemptGuard.requireEditable(root, binding)
        val baseline = checkpointFile(binding, envelope, receipt)
        val original = openCheckpoint(baseline, baselineAad)
        try {
            require(ExplicitMappingRestrictedDeliveryVerifier.commitment(
                envelope, receipt, unpackAnswers(envelope, original)) == expectedCommitment)
            val working = File(baseline.parentFile, "explicit-v2-working.aesgcm")
            // Never silently fall back to the original answers.
            val snapshot = openWorking(working, associated)
            try {
                return snapshot.revision to unpackAnswers(envelope, snapshot.clear)
            } finally {
                snapshot.clear.fill(0)
            }
        } finally {
            original.fill(0)
        }
    }

    private fun checkpointFile(
        binding: QuarantinedWorkDraft,
        envelope: ExplicitMappingAuthorizationVerifier.ConsentBoundEnvelope,
        receipt: ExplicitMappingRestrictedDeliveryVerifier.Receipt
    ): File {
        val record = fileOf(binding)
        val clear = material(envelope, receipt)
        try {
            require(record.exists() && matches(record, binding, clear)) { "Receipt provenance required" }
        } finally {
            clear.fill(0)
        }
        return File(record.parentFile, "explicit-v2-values.aesgcm").also {
            require(!Files.isSymbolicLink(it.toPath()))
        }
    }

    private fun checkpointAad(
        binding: QuarantinedWorkDraft,
        envelope: ExplicitMappingAuthorizationVerifier.ConsentBoundEnvelope,
        receipt: ExplicitMappingRestrictedDeliveryVerifier.Receipt,
        commitment: String
    ): ByteArray {
        require(commitment.matches(Regex("[0-9a-f]{64}")))
        val receiptMaterial = material(envelope, receipt)
        return try {
            frame(listOf("DC_EXPLICIT_VALUES_CHECKPOINT_V1",
                ExplicitMappingAuthorizationVerifier.sha256(aad(binding)),
                ExplicitMappingAuthorizationVerifier.sha256(receiptMaterial), commitment))
        } finally {
            receiptMaterial.fill(0)
        }
    }

    private fun packAnswers(
        envelope: ExplicitMappingAuthorizationVerifier.ConsentBoundEnvelope,
        answers: Map<String, String>
    ): ByteArray = frame(envelope.scope.mapping.manifest.rules.flatMap {
        listOf(it.targetPath, answers.getValue(it.targetPath))
    }).also { require(it.size in 1..(MAX_CHECKPOINT - 30)) }

    private fun unpackAnswers(
        envelope: ExplicitMappingAuthorizationVerifier.ConsentBoundEnvelope,
        clear: ByteArray
    ): Map<String, String> {
        require(clear.size in 1..(MAX_CHECKPOINT - 30))
        val input = DataInputStream(ByteArrayInputStream(clear))
        fun read(max: Int): String {
            val size = input.readInt()
            require(size in 1..max && size <= input.available())
            val bytes = ByteArray(size)
            return try {
                input.readFully(bytes)
                Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString()
            } finally {
                bytes.fill(0)
            }
        }
        val result = linkedMapOf<String, String>()
        for (rule in envelope.scope.mapping.manifest.rules) {
            require(read(1024) == rule.targetPath)
            result[rule.targetPath] = read(65536)
        }
        require(input.available() == 0)
        return result
    }

    private class OpenWorking(val revision: String, val clear: ByteArray)

    // Derive an opaque local revision from the exact authenticated ciphertext.
    // Randomized AEAD makes a new save a new revision even if values repeat.
    // This is not a server token or protection against filesystem rollback.
    private fun openWorking(file: File, associated: ByteArray): OpenWorking {
        require(file.isFile && !Files.isSymbolicLink(file.toPath()) &&
            file.length() in 30..MAX_CHECKPOINT.toLong())
        val encrypted = file.readBytes()
        require(encrypted.size in 30..MAX_CHECKPOINT)
        val revision = ExplicitMappingAuthorizationVerifier.sha256(encrypted)
        return OpenWorking(revision, cipher.open(encrypted, associated))
    }

    private fun openCheckpoint(file: File, associated: ByteArray): ByteArray {
        require(file.isFile && !Files.isSymbolicLink(file.toPath()) &&
            file.length() in 30..MAX_CHECKPOINT.toLong())
        return cipher.open(file.readBytes(), associated)
    }

    private fun verify(
        b: QuarantinedWorkDraft,
        project: String,
        envelope: ExplicitMappingAuthorizationVerifier.ConsentBoundEnvelope,
        receipt: ExplicitMappingRestrictedDeliveryVerifier.Receipt,
        expectedReceipt: ExplicitMappingRestrictedDeliveryVerifier.Receipt,
        expected: ExplicitMappingAuthorizationVerifier.Expected,
        trustedKey: PublicKey?,
        now: Long,
        veto: ExplicitMappingAuthorizationVerifier.ConsentBoundVeto?
    ) {
        val identity = envelope.scope.mapping.identity
        require(b.workType == RecordWorkType.AMENDMENT &&
            identity.projectId == project && identity.workId == b.workId &&
            identity.sourceSubmissionId == b.sourceSubmissionId &&
            identity.sourceInstanceId == b.sourceInstanceId &&
            identity.targetFormVersionId == b.targetFormVersionId &&
            identity.sourceXmlSha256 == b.sourceXmlSha256 &&
            identity.sourceXFormSha256 == b.sourceXFormSha256 &&
            identity.targetXFormSha256 == b.targetXFormSha256 &&
            receipt == expectedReceipt && receipt.grantId == identity.grantId &&
            receipt.recommendationId == identity.recommendationId &&
            ExplicitMappingAuthorizationVerifier.inspectV2(envelope, trustedKey, expected, now, veto).state ==
            "VERIFIED_CONSENT_BOUND_V2_EVIDENCE_ONLY_NO_OPERATIONAL_GRANT") {
            "Current explicit receipt scope unavailable"
        }
    }

    private fun fileOf(b: QuarantinedWorkDraft): File {
        require(vault.read(b.projectId, b.workId, b.actorContextSha256) == b)
        val base = root.canonicalFile
        val vaultDir = File(base, QuarantinedWorkDraftVault.VAULT_DIRECTORY)
        val project = File(vaultDir, b.projectId)
        val work = File(project, b.workId)
        for (directory in listOf(vaultDir, project, work)) {
            require(directory.isDirectory && !Files.isSymbolicLink(directory.toPath()) &&
                directory.canonicalFile == directory.absoluteFile)
        }
        return File(work, "explicit-v2-receipt.aesgcm").also {
            require(!Files.isSymbolicLink(it.toPath()))
        }
    }

    private fun matches(file: File, b: QuarantinedWorkDraft, expected: ByteArray): Boolean {
        require(file.isFile && !Files.isSymbolicLink(file.toPath()) &&
            file.length() in 30..MAX_CIPHER.toLong())
        val clear = cipher.open(file.readBytes(), aad(b))
        return try {
            MessageDigest.isEqual(clear, expected)
        } finally {
            clear.fill(0)
        }
    }

    private fun material(
        envelope: ExplicitMappingAuthorizationVerifier.ConsentBoundEnvelope,
        receipt: ExplicitMappingRestrictedDeliveryVerifier.Receipt
    ): ByteArray = frame(listOf("DC_EXPLICIT_RECEIPT_PROVENANCE_V1",
        ExplicitMappingAuthorizationVerifier.sha256(
            ExplicitMappingAuthorizationVerifier.canonicalBytes(envelope.scope)),
        ExplicitMappingAuthorizationVerifier.sha256(
            java.util.Base64.getUrlDecoder().decode(envelope.signatureBase64Url)),
        receipt.receiptId, receipt.grantId, receipt.recommendationId, receipt.requestId))

    private fun aad(b: QuarantinedWorkDraft): ByteArray = frame(listOf(
        "DC_EXPLICIT_RECEIPT_CIPHERTEXT_V1", b.projectId, b.actorContextSha256,
        b.workId, b.sourceSubmissionId, b.sourceInstanceId, b.reservedInstanceId,
        b.targetFormVersionId, b.targetFormId, b.targetVersion, b.sourceXmlSha256,
        b.sourceXFormSha256.orEmpty(), b.targetXFormSha256, b.workType.name))

    private fun frame(fields: List<String>): ByteArray = ByteArrayOutputStream().also { bytes ->
        DataOutputStream(bytes).use { out ->
            for (field in fields) {
                val value = field.toByteArray(Charsets.UTF_8)
                out.writeInt(value.size)
                out.write(value)
            }
        }
    }.toByteArray()

    companion object {
        private const val MAX_CIPHER = 2048
        private const val MAX_CHECKPOINT = 2_100_000
        private const val VERIFIED_DELIVERY = "VERIFIED_RESTRICTED_DELIVERY_EVIDENCE_ONLY_NO_OPERATIONAL_GRANT"
    }
}
