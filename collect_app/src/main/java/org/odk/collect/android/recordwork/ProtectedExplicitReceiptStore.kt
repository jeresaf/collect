package org.odk.collect.android.recordwork

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.security.MessageDigest
import java.security.PublicKey

/**
 * Immutable, encrypted receipt provenance rehearsal in the existing no-backup
 * vault. No historical values, instance XML, editor admission or upload rights.
 * Callers must obtain the expected receipt, scope, project and key from
 * independently authenticated server state. This is not a delivery ledger.
 * The shared monitor is process-local; no network calls occur while held.
 */
internal class ProtectedExplicitReceiptStore(
    private val root: File,
    private val cipher: PrivateDraftCipher,
    private val vault: QuarantinedWorkDraftVault = QuarantinedWorkDraftVault(root)
) {
    data class Evidence(val state: String) {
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
    }
}
