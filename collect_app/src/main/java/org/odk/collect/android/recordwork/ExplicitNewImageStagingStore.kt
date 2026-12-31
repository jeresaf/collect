package org.odk.collect.android.recordwork

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.security.PublicKey

/**
 * Isolated, immutable, encrypted NEW-image custody rehearsal. No ordinary
 * draft/image store, historical attachment resolver, editor or sender may
 * consume this evidence. Only a freshly selected stream is accepted.
 * A caller must independently authenticate the parent receipt, current
 * revision, actor and approval registry, and supply a live combined veto.
 * No production provider or capture-origin attestation is installed here.
 *
 * Cooperating staging processes also take a persistent work-scoped file
 * lock around publication/readback. Atomic rename occurs only for an absent
 * target while both locks are held. File data is synced; directory power-loss
 * durability, hostile filesystem writers and rollback are not asserted.
 */
internal class ExplicitNewImageStagingStore(
    private val noBackupRoot: File,
    private val cipher: PrivateDraftCipher = AndroidKeyStorePrivateDraftCipher(),
    private val vault: QuarantinedWorkDraftVault = QuarantinedWorkDraftVault(noBackupRoot),
    private val packageCipher: PrivateDraftCipher = AndroidKeyStorePrivateDraftCipher(13 * 1024 * 1024)
) {
    data class Request(
        val envelope: ExplicitNewImageApproval.Envelope,
        val expected: ExplicitNewImageApproval.Expected,
        val key: PublicKey,
        val targetXForm: String,
        val scalarPaths: Set<String>,
        val nowEpochSecond: () -> Long,
        val veto: ExplicitNewImageApproval.CurrentVeto
    )

    data class Evidence(
        val inventory: ExplicitNewImageInventory.Evidence,
        val ciphertextSha256: String
    ) {
        val state: String get() = "QUARANTINED_EXPLICIT_NEW_IMAGE_NO_AUTHORITY"
        val canReadHistoricalAnswers: Boolean get() = false
        val canTransfer: Boolean get() = false
        val canFinalize: Boolean get() = false
        val canUpload: Boolean get() = false
    }

    /** The input is closed on success or rejection; no URI/path is retained. */
    fun stageSelected(local: QuarantinedWorkDraft, request: Request, source: InputStream): Evidence {
        val snapshot = request.copy(scalarPaths = request.scalarPaths.toSet())
        val image = source.use { input ->
            synchronized(ProtectedDraftComponentLock.monitor) { slot(local, snapshot) }
            readBounded(input, 12, ExplicitNewImageContentProfile.MAX_BYTES)
        }
        try {
            val inventory = qualify(snapshot, image)
            val associated = aad(local, snapshot)
            val sealed = cipher.seal(image, associated)
            try {
                require(sealed.size == image.size + ENVELOPE_OVERHEAD && sealed.size <= MAX_SEALED)
                verifyEnvelope(sealed, associated, image)
                // Full proof again after encryption. No callback is invoked
                // while holding the local component lock.
                require(qualify(snapshot, image) == inventory)
                return withLockedSlot(local,snapshot) { target ->
                    val ciphertextSha = if (target.exists()) {
                        compare(target, associated, image)
                    } else {
                        publish(target, sealed, associated, image)
                    }
                    Evidence(inventory, ciphertextSha)
                }
            } finally { sealed.fill(0) }
        } finally { image.fill(0) }
    }

    /**
     * Recover only the exact authorized slot, never repair or restage. Image
     * bytes are not returned. A caller can additionally pin the earlier
     * ciphertext digest; the signed inventory always pins the plaintext.
     */
    fun recover(local: QuarantinedWorkDraft, request: Request,
                expectedCiphertextSha256: String? = null): Evidence? =
        withVerifiedStaged(local,request,expectedCiphertextSha256) { evidence, _ -> evidence }

    private fun <T> withVerifiedStaged(local: QuarantinedWorkDraft, request: Request,
                                       expectedCiphertextSha256: String?,
                                       consume: (Evidence,ByteArray) -> T): T? {
        require(expectedCiphertextSha256 == null || HASH.matches(expectedCiphertextSha256))
        val snapshot = request.copy(scalarPaths = request.scalarPaths.toSet())
        val associated = aad(local, snapshot)
        val sealed = withLockedSlot(local,snapshot) { target ->
            if (!target.exists()) {
                require(expectedCiphertextSha256 == null) { "Pinned encrypted new-image slot is missing" }
                null
            } else readSealed(target)
        } ?: return null
        try {
            val digest = ExplicitNewImageApproval.sha256(sealed)
            require(expectedCiphertextSha256 == null || digest == expectedCiphertextSha256)
            val image = cipher.open(sealed, associated)
            try {
                require(image.size in 12..ExplicitNewImageContentProfile.MAX_BYTES &&
                    sealed.size == image.size + ENVELOPE_OVERHEAD)
                val inventory = qualify(snapshot, image)
                withLockedSlot(local,snapshot) { target ->
                    require(compare(target, associated, image) == digest) {
                        "Encrypted new-image slot changed during validation"
                    }
                }
                return consume(Evidence(inventory,digest),image)
            } finally { image.fill(0) }
        } finally { sealed.fill(0) }
    }

    /**
     * Evidence-only native serialization from a verified immutable staged
     * image and independently authenticated current scalar revision values.
     * Never return XML or image bytes. Reopen and reauthorize after native
     * reconstruction, including the exact earlier ciphertext digest.
     */
    fun inspectNativeXml(local: QuarantinedWorkDraft, request: Request,
                         expectedScalars: Map<String,String>,
                         expectedCiphertextSha256: String): ExplicitNewImageNativeXmlProbe.Evidence? {
        val snapshot = request.copy(scalarPaths = request.scalarPaths.toSet())
        val values = expectedScalars.toMap()
        require(values.keys == snapshot.scalarPaths && HASH.matches(expectedCiphertextSha256))
        val staged = requireNotNull(recover(local,snapshot,expectedCiphertextSha256))
        val evidence = ExplicitNewImageNativeXmlProbe.inspect(local,snapshot,staged,values) ?: return null
        require(recover(local,snapshot,expectedCiphertextSha256) == staged)
        return evidence
    }

    data class FrozenEvidence(val packageSha256: String, val packageBytes: Int, val ciphertextSha256: String,
                              val reference: ExplicitNewImageNativeXmlProbe.Evidence, val wireSha256: String,
                              val binding: ExplicitNewImageInventory.Binding, val approvalScope: String,
                              val inventory: ExplicitNewImageInventory.Evidence) {
        val canTransfer: Boolean get() = false
        val canFinalize: Boolean get() = false
        val canUpload: Boolean get() = false
    }

    /** First-write-only encrypted XML + image package. No sender or bytes returned. */
    fun freezePackage(local: QuarantinedWorkDraft, request: Request, expectedScalars: Map<String,String>,
                      expectedStagedCiphertextSha: String): FrozenEvidence =
        frozen(local,request,expectedScalars,expectedStagedCiphertextSha,null)

    /** Reopen and verify exact previously pinned package; never reconstruct a missing file. */
    fun recoverFrozenPackage(local: QuarantinedWorkDraft, request: Request, expectedScalars: Map<String,String>,
                             expectedStagedCiphertextSha: String, expectedFrozenCiphertextSha: String): FrozenEvidence {
        require(HASH.matches(expectedFrozenCiphertextSha))
        return frozen(local,request,expectedScalars,expectedStagedCiphertextSha,expectedFrozenCiphertextSha)
    }

    /**
     * First-write-only, independently pinned historical completion reference.
     * Requires current full frozen-package qualification at publication; this
     * is neither a dispatch marker nor explicit V2 receipt authority.
     */
    fun retainCompletionPin(local: QuarantinedWorkDraft, request: Request, expectedScalars: Map<String,String>,
                            stagedSha: String, frozenSha: String, form: String, clientRequest: String): String {
        val snapshot=request.copy(scalarPaths=request.scalarPaths.toSet())
        val values=expectedScalars.toMap()
        val evidence=recoverFrozenPackage(local,snapshot,values,stagedSha,frozenSha)
        val associated=completionPinAad(local,snapshot,stagedSha,frozenSha,form,clientRequest)
        val clear=packCompletionPin(evidence)
        val sealed=cipher.seal(clear,associated)
        try {
            require(sealed.size<=MAX_COMPLETION_PIN && sealed.size==clear.size+ENVELOPE_OVERHEAD)
            verifyEnvelope(sealed,associated,clear,cipher)
            // Recheck current short-lived evidence, outside the file lock.
            require(recoverFrozenPackage(local,snapshot,values,stagedSha,frozenSha)==evidence)
            return withLockedSlot(local,snapshot) { target ->
                verifyCompletionPackage(target,snapshot,local,stagedSha,frozenSha,evidence)
                val pin=File(target.parentFile,COMPLETION_PIN)
                require(!Files.isSymbolicLink(pin.toPath()) && pin.canonicalFile==pin.absoluteFile)
                if(pin.exists()) compare(pin,associated,clear,cipher,MAX_COMPLETION_PIN)
                else publish(pin,sealed,associated,clear,cipher,MAX_COMPLETION_PIN)
            }
        } finally { sealed.fill(0);clear.fill(0);associated.fill(0) }
    }

    /**
     * Reconcile *historical* generic completion evidence without reopening an
     * expired approval as a live grant. Verify the exact pre-dispatch pinned
     * ciphertext and both owned encrypted packages; never publish, repair,
     * delete, send or acknowledge anything. Status must have been acquired
     * through authenticated current account scope by the independent caller.
     */
    fun reconcileRetainedCompletion(local: QuarantinedWorkDraft, request: Request,
                                    stagedSha: String, frozenSha: String, pinSha: String,
                                    form: String, clientRequest: String, status: RemoteProtectedAttemptStatus): String? {
        val snapshot=request.copy(scalarPaths=request.scalarPaths.toSet())
        require(HASH.matches(pinSha))
        val associated=completionPinAad(local,snapshot,stagedSha,frozenSha,form,clientRequest)
        try {
            val evidence=withLockedSlot(local,snapshot) { target ->
                val pin=File(target.parentFile,COMPLETION_PIN)
                val sealed=readSealed(pin,MAX_COMPLETION_PIN)
                try {
                    require(ExplicitNewImageApproval.sha256(sealed)==pinSha &&
                        sealed.size>ENVELOPE_OVERHEAD)
                    val clear=cipher.open(sealed,associated)
                    try {
                        require(clear.size+ENVELOPE_OVERHEAD==sealed.size)
                        val saved=unpackCompletionPin(snapshot,frozenSha,clear)
                        verifyCompletionPackage(target,snapshot,local,stagedSha,frozenSha,saved)
                        saved
                    } finally { clear.fill(0) }
                } finally { sealed.fill(0) }
            }
            // Pure candidate reconciliation only, no callbacks or transport.
            return ExplicitNewImageCompletionCandidate.inspect(evidence,form,clientRequest,status)
        } finally { associated.fill(0) }
    }

    private fun completionPinAad(local: QuarantinedWorkDraft, request: Request, stagedSha: String,
                                 frozenSha: String, form: String, clientRequest: String): ByteArray {
        require(HASH.matches(stagedSha) && HASH.matches(frozenSha) &&
            java.util.UUID.fromString(form).toString()==form && java.util.UUID.fromString(clientRequest).toString()==clientRequest &&
            form!="00000000-0000-0000-0000-000000000000" && clientRequest!="00000000-0000-0000-0000-000000000000")
        return listOf("DC_EXPLICIT_NEW_IMAGE_COMPLETION_PIN_AEAD_V1",
            ExplicitNewImageApproval.sha256(aad(local,request)),stagedSha,frozenSha,form,clientRequest)
            .joinToString("\n").toByteArray(Charsets.UTF_8)
    }

    private fun packCompletionPin(e: FrozenEvidence): ByteArray {
        val i=e.inventory
        val r=e.reference
        require(i.inventorySha256==r.inventorySha256 && i.filename==r.filename)
        return ByteArrayOutputStream().also { bytes ->
            DataOutputStream(bytes).use { out ->
                out.writeUTF("DC_EXPLICIT_NEW_IMAGE_COMPLETION_PIN_V1")
                out.writeUTF(e.packageSha256);out.writeInt(e.packageBytes);out.writeUTF(e.ciphertextSha256)
                out.writeInt(r.xmlBytes);out.writeUTF(r.xmlSha256);out.writeUTF(r.referenceSha256)
                out.writeUTF(e.wireSha256);out.writeUTF(e.approvalScope)
                out.writeUTF(i.inventorySha256);out.writeUTF(i.fieldPath);out.writeUTF(i.filename)
                out.writeUTF(i.mime);out.writeInt(i.bytes);out.writeUTF(i.sha256)
            }
        }.toByteArray()
    }

    private fun unpackCompletionPin(request: Request, frozenSha: String, clear: ByteArray): FrozenEvidence {
        require(clear.size in 1..(MAX_COMPLETION_PIN-ENVELOPE_OVERHEAD))
        return java.io.DataInputStream(java.io.ByteArrayInputStream(clear)).use { input ->
            require(input.readUTF()=="DC_EXPLICIT_NEW_IMAGE_COMPLETION_PIN_V1")
            val pack=input.readUTF()
            val packBytes=input.readInt()
            val cipherSha=input.readUTF()
            val xmlBytes=input.readInt()
            val xmlSha=input.readUTF()
            val reference=input.readUTF()
            val wire=input.readUTF()
            val scope=input.readUTF()
            val inventory=input.readUTF()
            val path=input.readUTF()
            val filename=input.readUTF()
            val mime=input.readUTF()
            val length=input.readInt()
            val imageSha=input.readUTF()
            require(input.read()==-1 && listOf(pack,cipherSha,xmlSha,reference,wire,scope,inventory,imageSha).all(HASH::matches) &&
                cipherSha==frozenSha && scope==request.expected.scopeSha256 &&
                inventory==request.envelope.scope.inventorySha256 &&
                path==request.expected.path && mime==request.expected.mime &&
                length in 12..ExplicitNewImageFrozenFrame.MAX_IMAGE &&
                xmlBytes in 1..ExplicitNewImageFrozenFrame.MAX_XML &&
                packBytes in 1..ExplicitNewImageFrozenFrame.MAX_FRAME)
            FrozenEvidence(pack,packBytes,cipherSha,
                ExplicitNewImageNativeXmlProbe.Evidence(xmlBytes,xmlSha,inventory,reference,filename),wire,
                request.expected.binding,scope,ExplicitNewImageInventory.Evidence(path,filename,mime,length,imageSha,inventory))
        }
    }

    // Called only under the persistent slot lock. Reopen exact authenticated
    // frame and staged image; neither raw buffer leaves this boundary.
    private fun verifyCompletionPackage(target: File, request: Request, local: QuarantinedWorkDraft,
                                        stagedSha: String, frozenSha: String, e: FrozenEvidence) {
        require(e.binding==request.expected.binding && e.approvalScope==request.expected.scopeSha256 &&
            e.ciphertextSha256==frozenSha && e.inventory.inventorySha256==request.envelope.scope.inventorySha256)
        val sealed=readSealed(File(target.parentFile,FROZEN),MAX_FROZEN_SEALED)
        try {
            require(ExplicitNewImageApproval.sha256(sealed)==frozenSha &&
                sealed.size==e.packageBytes+ENVELOPE_OVERHEAD)
            val associated=listOf("DC_EXPLICIT_NEW_IMAGE_FROZEN_AEAD_V1",
                ExplicitNewImageApproval.sha256(aad(local,request)),stagedSha,e.packageSha256,e.reference.referenceSha256)
                .joinToString("\n").toByteArray(Charsets.UTF_8)
            val frame=packageCipher.open(sealed,associated)
            try {
                require(frame.size==e.packageBytes)
                val parts=ExplicitNewImageFrozenFrame.open(frame,e.approvalScope,e.inventory.inventorySha256,e.packageSha256)
                try {
                    require(parts.xml.size==e.reference.xmlBytes && parts.xmlSha==e.reference.xmlSha256 &&
                        parts.referenceSha==e.reference.referenceSha256 && parts.path==e.inventory.fieldPath &&
                        parts.filename==e.inventory.filename && parts.mime==e.inventory.mime &&
                        parts.imageSha==e.inventory.sha256 && parts.image.size==e.inventory.bytes)
                    require(ExplicitNewImageInventory.compute(e.binding,e.inventory.fieldPath,e.inventory.mime,parts.image)==e.inventory)
                    require(compare(target,aad(local,request),parts.image)==stagedSha)
                    val b=e.binding
                    require(ProtectedWireCommitment.compute(b.project.toString(),b.actor.toString(),b.work.toString(),
                        b.source.toString(),b.target.toString(),b.attempt.toString(),b.reservedInstance,
                        RecordWorkType.AMENDMENT,ProtectedAttemptedPackageEvidence(parts.xml.size,parts.xmlSha,
                            listOf(ProtectedAttachmentEvidence(parts.filename,parts.mime,parts.image.size,parts.imageSha))))==e.wireSha256)
                } finally { parts.close() }
            } finally { frame.fill(0);associated.fill(0) }
        } finally { sealed.fill(0) }
    }

    private fun frozen(local: QuarantinedWorkDraft, request: Request, expectedScalars: Map<String,String>,
                       expectedStagedCiphertextSha: String, pinned: String?): FrozenEvidence {
        val snapshot = request.copy(scalarPaths = request.scalarPaths.toSet())
        val values = expectedScalars.toMap()
        require(values.keys == snapshot.scalarPaths && HASH.matches(expectedStagedCiphertextSha))
        return requireNotNull(withVerifiedStaged(local,snapshot,expectedStagedCiphertextSha) { staged,image ->
            requireNotNull(ExplicitNewImageNativeXmlProbe.withVerifiedXml(local,snapshot,staged,values) { xml,reference ->
                val i = staged.inventory
                val frame = ExplicitNewImageFrozenFrame.encode(snapshot.expected.scopeSha256,i.inventorySha256,
                    i.fieldPath,i.filename,i.mime,xml,image)
                try {
                    val digest = ExplicitNewImageFrozenFrame.sha(frame)
                    val parts = ExplicitNewImageFrozenFrame.open(frame,snapshot.expected.scopeSha256,i.inventorySha256,digest)
                    try {
                        require(parts.referenceSha == reference.referenceSha256 && parts.xmlSha == reference.xmlSha256 &&
                            parts.imageSha == i.sha256 && parts.xml.contentEquals(xml) && parts.image.contentEquals(image))
                    } finally { parts.close() }
                    // Use the existing protected wire format with the server
                    // binding, not the local draft ID or encrypted-file hash.
                    val b = snapshot.expected.binding
                    val wire = ProtectedWireCommitment.compute(b.project.toString(),b.actor.toString(),
                        b.work.toString(),b.source.toString(),b.target.toString(),b.attempt.toString(),
                        b.reservedInstance,RecordWorkType.AMENDMENT,ProtectedAttemptedPackageEvidence(
                            xml.size,reference.xmlSha256,listOf(ProtectedAttachmentEvidence(
                                i.filename,i.mime,image.size,i.sha256))))
                    val associated = listOf("DC_EXPLICIT_NEW_IMAGE_FROZEN_AEAD_V1",
                        ExplicitNewImageApproval.sha256(aad(local,snapshot)),staged.ciphertextSha256,
                        digest,reference.referenceSha256).joinToString("\n").toByteArray(Charsets.UTF_8)
                    // Seal only for a first-write candidate. Recovery compares
                    // the existing authenticated bytes against the exact fresh
                    // native evidence; never publishes or repairs a file.
                    val sealed = if (pinned == null) packageCipher.seal(frame,associated) else null
                    try {
                        if (sealed != null) {
                            require(sealed.size <= MAX_FROZEN_SEALED && sealed.size == frame.size + ENVELOPE_OVERHEAD)
                            verifyEnvelope(sealed,associated,frame,packageCipher)
                        }
                        // Recheck full current approval after native serialization
                        // and encryption, outside the cooperating file lock.
                        require(qualify(snapshot,image) == i)
                        withLockedSlot(local,snapshot) { target ->
                            require(compare(target,aad(local,snapshot),image) == staged.ciphertextSha256)
                            val file = File(target.parentFile,FROZEN)
                            require(!Files.isSymbolicLink(file.toPath()) && file.canonicalFile == file.absoluteFile)
                            val cipherDigest = if (file.exists()) {
                                compare(file,associated,frame,packageCipher,MAX_FROZEN_SEALED)
                            } else {
                                require(pinned == null && sealed != null) { "Pinned frozen package missing" }
                                publish(file,sealed,associated,frame,packageCipher,MAX_FROZEN_SEALED)
                            }
                            require(pinned == null || cipherDigest == pinned)
                            FrozenEvidence(digest,frame.size,cipherDigest,reference,wire,b,snapshot.expected.scopeSha256,i)
                        }
                    } finally { sealed?.fill(0) }
                } finally { frame.fill(0) }
            })
        })
    }

    private fun qualify(request: Request, image: ByteArray): ExplicitNewImageInventory.Evidence {
        require(ExplicitNewImageApproval.inspectDecodedTarget(
            request.envelope, request.expected, request.key, request.nowEpochSecond(),
            image, request.targetXForm, request.scalarPaths
        ) { binding, scope ->
            // Recheck live time across each native/decode boundary, not just
            // the original timestamp supplied before parsing.
            val now = request.nowEpochSecond()
            now < scope.issuedAt || now >= scope.expiresAt ||
                now < request.expected.parentNotBefore || now >= request.expected.parentExpiresAt ||
                request.veto.isBlocked(binding,scope)
        }.state == DECODED) { "Current signed new-image target/content evidence unavailable" }
        return ExplicitNewImageInventory.compute(request.expected.binding,
            request.expected.path, request.expected.mime, image).also {
            require(it.inventorySha256 == request.envelope.scope.inventorySha256)
        }
    }

    /** Require unchanged local vault and no pending/committed attempt. */
    private fun slot(local: QuarantinedWorkDraft, request: Request): File {
        val b = request.expected.binding
        require(local.workType == RecordWorkType.AMENDMENT && local.requiresDeprecatedId &&
            local.visitKey == null && local.workId == b.work.toString() &&
            local.sourceSubmissionId == b.source.toString() && local.targetFormVersionId == b.target.toString() &&
            local.sourceInstanceId == b.sourceInstance && local.reservedInstanceId == b.reservedInstance &&
            local.targetXFormSha256 == b.targetXFormSha256 &&
            !local.canOpenEditor && !local.canFinalize && !local.canUpload)
        ProtectedSubmissionAttemptGuard.requireEditable(noBackupRoot, local)
        require(vault.read(local.projectId, local.workId, local.actorContextSha256) == local)
        val root = noBackupRoot.canonicalFile
        val vaultDir = File(root, QuarantinedWorkDraftVault.VAULT_DIRECTORY)
        val project = File(vaultDir, local.projectId)
        val work = File(project, local.workId)
        for (dir in listOf(vaultDir, project, work)) {
            require(dir.isDirectory && dir.canonicalFile == dir.absoluteFile &&
                !Files.isSymbolicLink(dir.toPath()))
        }
        return File(work, SLOT).also {
            require(!Files.isSymbolicLink(it.toPath()) && it.canonicalFile == it.absoluteFile)
        }
    }

    private fun aad(local: QuarantinedWorkDraft, request: Request): ByteArray {
        val e = request.expected
        val b = e.binding
        require(request.scalarPaths.size in 1..30 && request.scalarPaths.all {
            it.length in 1..1024 && SCALAR_PATH.matches(it)
        } && e.path.length <= 128 && PATH.matches(e.path) && e.path !in request.scalarPaths &&
            e.mime in setOf("image/png", "image/jpeg") && request.targetXForm.length in 1..524288)
        // Exact local actor context AND independent server actor/receipt/revision.
        // A length-framed sorted manifest path set avoids ambiguous concatenation.
        val fields = listOf("DC_EXPLICIT_NEW_IMAGE_STAGING_V1",
            local.projectId, local.actorContextSha256, local.workId, local.sourceSubmissionId,
            local.sourceInstanceId, local.reservedInstanceId, local.sourceXmlSha256,
            local.sourceXFormSha256.orEmpty(), local.targetFormVersionId, local.targetFormId,
            local.targetVersion, local.targetXFormSha256, local.workType.name,
            local.reviewedPaths.toString(), local.validationTransfers.toString(),
            b.project.toString(), b.actor.toString(), b.work.toString(), b.source.toString(),
            b.target.toString(), b.receipt.toString(), b.attempt.toString(),
            b.sourceInstance, b.reservedInstance, b.targetXFormSha256, b.envelopeSha256,
            b.signatureSha256, b.revisionSha256, e.path, e.mime, e.scopeSha256,
            e.signingKeySha256, e.parentSigningKeySha256, e.parentNotBefore.toString(),
            e.parentExpiresAt.toString(), request.envelope.signatureBase64Url,
            request.envelope.scope.inventorySha256, request.scalarPaths.size.toString()) +
            request.scalarPaths.sorted()
        return ByteArrayOutputStream().also { bytes ->
            DataOutputStream(bytes).use { out ->
                for (field in fields) {
                    val encoded = field.toByteArray(Charsets.UTF_8)
                    out.writeInt(encoded.size)
                    out.write(encoded)
                }
            }
        }.toByteArray()
    }

    // Persistent lock inode is never removed by this store. Acquire under the
    // process-local monitor: JVM overlapping locks cannot race each other.
    // No network, decoder or approval callback may execute while held.
    private fun <T> withLockedSlot(local: QuarantinedWorkDraft, request: Request,
                                   action: (File) -> T): T =
        synchronized(ProtectedDraftComponentLock.monitor) {
            val target = slot(local,request)
            val lockFile = File(target.parentFile,LOCK)
            require(!Files.isSymbolicLink(lockFile.toPath()) &&
                lockFile.canonicalFile == lockFile.absoluteFile &&
                (!lockFile.exists() || (lockFile.isFile && lockFile.length() == 0L)))
            RandomAccessFile(lockFile,"rw").use { file ->
                val lock = requireNotNull(file.channel.tryLock()) { "New-image custody is busy" }
                try {
                    require(lockFile.isFile && !Files.isSymbolicLink(lockFile.toPath()) &&
                        lockFile.length() == 0L && slot(local,request) == target)
                    action(target)
                } finally { lock.release() }
            }
        }

    private fun publish(target: File, sealed: ByteArray, associated: ByteArray, image: ByteArray,
                        activeCipher: PrivateDraftCipher = cipher, maximum: Int = MAX_SEALED): String {
        val pending = File.createTempFile(".explicit-new-image-", ".pending", target.parentFile)
        try {
            FileOutputStream(pending).use { out -> out.write(sealed); out.fd.sync() }
            val digest = compare(pending, associated, image,activeCipher,maximum)
            require(digest == ExplicitNewImageApproval.sha256(sealed))
            // Android SELinux can deny link(2) for private files. The stable
            // work-scoped lock serializes all cooperating publishers; never
            // use a replacing move if a prior slot exists. No copy/delete
            // fallback if atomic rename is unsupported.
            require(!target.exists() && !Files.isSymbolicLink(target.toPath()))
            Files.move(pending.toPath(),target.toPath(),StandardCopyOption.ATOMIC_MOVE)
            require(compare(target, associated, image,activeCipher,maximum) == digest)
            return digest
        } finally {
            require(!pending.exists() || pending.delete()) { "Encrypted temp cleanup failed" }
        }
    }

    private fun compare(file: File, associated: ByteArray, expectedImage: ByteArray,
                        activeCipher: PrivateDraftCipher = cipher, maximum: Int = MAX_SEALED): String {
        val sealed = readSealed(file,maximum)
        try {
            verifyEnvelope(sealed, associated, expectedImage,activeCipher)
            return ExplicitNewImageApproval.sha256(sealed)
        } finally { sealed.fill(0) }
    }

    private fun verifyEnvelope(sealed: ByteArray, associated: ByteArray, expectedImage: ByteArray,
                               activeCipher: PrivateDraftCipher = cipher) {
        require(sealed.size == expectedImage.size + ENVELOPE_OVERHEAD)
        val actual = activeCipher.open(sealed, associated)
        try {
            require(MessageDigest.isEqual(actual, expectedImage)) {
                "Encrypted new-image slot differs from approved content"
            }
        } finally { actual.fill(0) }
    }

    private fun readSealed(file: File, maximum: Int = MAX_SEALED): ByteArray {
        require(file.isFile && !Files.isSymbolicLink(file.toPath()) &&
            file.canonicalFile == file.absoluteFile &&
            file.length() in (12 + ENVELOPE_OVERHEAD).toLong()..maximum.toLong())
        return FileInputStream(file).use {
            readBounded(it, 12 + ENVELOPE_OVERHEAD, maximum)
        }
    }

    private fun readBounded(input: InputStream, minimum: Int, maximum: Int): ByteArray {
        val buffer = ByteArray(maximum + 1)
        try {
            var count = 0
            while (count < buffer.size) {
                val n = input.read(buffer, count, buffer.size - count)
                if (n < 0) break
                if (n == 0) {
                    val one = input.read()
                    if (one < 0) break
                    buffer[count++] = one.toByte()
                } else {
                    require(n <= buffer.size - count)
                    count += n
                }
            }
            require(count in minimum..maximum)
            return buffer.copyOf(count)
        } finally { buffer.fill(0) }
    }

    companion object {
        private const val SLOT = "explicit-v2-new-image.aesgcm"
        private const val FROZEN = "explicit-v2-new-image-frozen.aesgcm"
        private const val COMPLETION_PIN = "explicit-v2-new-image-completion-pin.aesgcm"
        private const val MAX_COMPLETION_PIN = 4096
        private const val LOCK = "explicit-v2-new-image.lock"
        private const val ENVELOPE_OVERHEAD = 30
        private const val MAX_FROZEN_SEALED = ExplicitNewImageFrozenFrame.MAX_FRAME + ENVELOPE_OVERHEAD
        private const val MAX_SEALED = ExplicitNewImageContentProfile.MAX_BYTES + ENVELOPE_OVERHEAD
        private const val DECODED = "VERIFIED_NEW_IMAGE_DECODED_TARGET_SIGNATURE_EVIDENCE_ONLY_NO_AUTHORITY"
        private val HASH = Regex("[0-9a-f]{64}")
        private val SCALAR_PATH = Regex("/[A-Za-z_][A-Za-z0-9_.-]*(/[A-Za-z_][A-Za-z0-9_.-]*){1,11}")
        private val PATH = Regex("/[A-Za-z_][A-Za-z0-9_.-]*(/[A-Za-z_][A-Za-z0-9_.-]*){1,2}")
    }
}
