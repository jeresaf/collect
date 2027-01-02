package org.odk.collect.android.recordwork

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.io.File

class ProtectedTypedReviewStoreTest {
    @get:Rule val disk = TemporaryFolder()
    private val project = "synthetic-project"
    private val actor = "a".repeat(64)
    private val work = "e6bddba9-e98b-49cb-8bed-dce91d400520"
    private val source = "a8c07f51-b4c1-40a4-b31c-956d2ca5e048"
    private val target = "5a6f0bf6-795c-4d91-9861-16910542b4f1"
    private val instance = "uuid:9e1e9e90-5cc8-4e65-a5d0-acb5bdc1500d"
    private val oldHash = "1".repeat(64)
    private val newHash = "2".repeat(64)
    private val sourceHash = "3".repeat(64)
    private val path = "/data/age"
    private val cipher = EncryptedPrivateTextDraftStoreTest.TestAesGcmCipher()

    private data class Fixture(
        val binding: QuarantinedWorkDraft,
        val plan: HistoricalMappingPlan,
        val findings: List<TypedMappingFinding>
    )

    private fun fixture(newHash: String = this.newHash): Fixture {
        val plan = HistoricalMappingPlan(
            workId = work, sourceSubmissionId = source, targetFormVersionId = target,
            workType = RecordWorkType.AMENDMENT, sourceXFormSha256 = oldHash,
            targetXFormSha256 = newHash,
            sourceFormId = "household", sourceVersion = "1",
            targetFormId = "household", targetVersion = "2",
            candidates = listOf(TargetFieldCandidate(path, path, emptySet(), true)),
            removedSourcePaths = emptySet(), globalRisks = emptySet()
        )
        val review = MappingReviewSnapshot(
            work, oldHash, newHash, mapOf(path to MappingDecision.REENTER), true
        )
        val prepared = PreparedRecordPreview(
            workId = work, sourceSubmissionId = source,
            targetFormVersionId = target, targetFormId = "household",
            targetFormVersion = "2", type = RecordWorkType.AMENDMENT,
            mappingApprovalRequired = true,
            assessment = CrossVersionAssessment(
                work, source, target, RecordWorkType.AMENDMENT,
                sourceHash, newHash, "1", "2", 1, 1, 0,
                emptyList(), setOf(MappingIssue.JAVAROSA_EVALUATION_REQUIRED)
            ),
            mappingPlan = plan,
            nativeStaging = NativeStagingEvidence(
                work, source, target, RecordWorkType.AMENDMENT,
                oldHash, newHash, true, true, 1, true
            ),
            sourceInstanceId = instance, visitKey = null
        )
        val proof = ReviewedTransferEvidence(
            work, source, target, RecordWorkType.AMENDMENT,
            instance, sourceHash, oldHash, newHash,
            1, 0, 1, 0
        )
        val binding = QuarantinedWorkDraftVault(disk.root)
            .stage(project, actor, prepared, review, proof)
        return Fixture(binding, plan, listOf(
            TypedMappingFinding(path, PrivateScalarType.INTEGER,
                TypedMappingVerdict.REVIEW_SAME_TYPE, "Native same-type candidate")
        ))
    }

    private fun store() = ProtectedTypedReviewStore(disk.root, cipher)
    private fun file() = File(disk.root,
        "recordwork-drafts/$project/$work/typed-mapping-review.aesgcm")
    private val accepted = mapOf(path to TypedReviewDecision.REQUEST_SEPARATE_RULE_REVIEW)

    @Test fun encryptedReviewSurvivesRestartWithoutAnswerValuesOrPermission() {
        val f = fixture()
        val initial = store().save(f.binding, f.plan, f.findings, accepted)
        val reopened = store().read(f.binding, f.plan, f.findings)
        assertEquals(initial, reopened)
        assertEquals(accepted, reopened?.decisions)
        assertFalse(initial.canTransfer)
        assertFalse(initial.canFinalize)
        assertFalse(initial.canUpload)
        assertTrue(file().isFile)
        assertFalse(file().readBytes().toString(Charsets.ISO_8859_1)
            .contains("Native same-type candidate"))
        assertTrue(file().parentFile.listFiles().orEmpty().none { it.name.endsWith(".xml") })
    }

    @Test fun immutableDecisionsCannotChangeAfterFirstApproval() {
        val f = fixture()
        val initial = store().save(f.binding, f.plan, f.findings, accepted)
        assertEquals(initial, store().save(f.binding, f.plan, f.findings, accepted))
        rejects {
            store().save(f.binding, f.plan, f.findings,
                mapOf(path to TypedReviewDecision.LEAVE_EMPTY))
        }
        assertEquals(initial, store().read(f.binding, f.plan, f.findings))
    }

    @Test fun blockedFieldCannotRequestMappingRule() {
        val f = fixture()
        val denied = f.findings.map {
            it.copy(verdict = TypedMappingVerdict.BLOCKED_TYPE_CHANGE)
        }
        rejects { store().save(f.binding, f.plan, denied, accepted) }
        assertFalse(file().exists())
    }

    @Test fun changedNativeInventoryOrActorFailsClosed() {
        val f = fixture()
        store().save(f.binding, f.plan, f.findings, accepted)
        rejects {
            store().read(f.binding, f.plan, f.findings.map {
                it.copy(nativeType = PrivateScalarType.DECIMAL)
            })
        }
        rejects {
            store().read(f.binding.copy(actorContextSha256 = "b".repeat(64)),
                f.plan, f.findings)
        }
        rejects {
            store().read(f.binding.copy(sourceXmlSha256 = "f".repeat(64)),
                f.plan, f.findings)
        }
        assertEquals(accepted, store().read(f.binding, f.plan, f.findings)?.decisions)
    }

    @Test fun tamperedCiphertextIsRejected() {
        val f = fixture()
        store().save(f.binding, f.plan, f.findings, accepted)
        val bytes = file().readBytes()
        bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte()
        file().writeBytes(bytes)
        rejects { store().read(f.binding, f.plan, f.findings) }
    }

    @Test fun neverGrantsUploadOrHistoricalTransfer() {
        val f = fixture()
        val saved = store().save(f.binding, f.plan, f.findings,
            mapOf(path to TypedReviewDecision.REENTER))
        rejects { saved.copy(canTransfer = true) }
        rejects { saved.copy(canFinalize = true) }
        rejects { saved.copy(canUpload = true) }
    }

    @Test fun explicitReceiptProvenanceIsImmutableEncryptedAndRestartScoped() =
        explicitReceiptScenario(freezePackage = false)

    @Test fun explicitNativeWorkingPackageIsEncryptedBoundAndRequiredForRecovery() =
        explicitReceiptScenario(freezePackage = true)

    @Test fun explicitNativeWorkingPackageTimeoutNeverResends() =
        explicitReceiptScenario(freezePackage = true, dispatchTimeout = true)

    private fun explicitReceiptScenario(freezePackage: Boolean, dispatchTimeout: Boolean = false) {
        org.javarosa.model.xform.XFormsModule().registerModule()
        val xml = """
            <h:html xmlns:h="http://www.w3.org/1999/xhtml" xmlns="http://www.w3.org/2002/xforms">
              <h:head><h:title>Checkpoint fixture</h:title><model>
                <instance><data id="household" version="2"><age/><defaulted>target default</defaulted><meta><instanceID/>${if (freezePackage) "<deprecatedID/>" else ""}</meta>${if (freezePackage) "<followUpNote/>" else ""}</data></instance>
                <bind nodeset="/data/age" type="int"/>
                <bind nodeset="/data/defaulted" type="string"/>
                <bind nodeset="/data/meta/instanceID" type="string"/>
                ${if (freezePackage) """<bind nodeset="/data/meta/deprecatedID" type="string"/><bind nodeset="/data/followUpNote" type="string"/>""" else ""}
              </model></h:head>
              <h:body><input ref="/data/age"><label>Age</label></input></h:body>
            </h:html>
        """.trimIndent()
        val newHash = ExplicitMappingAuthorizationVerifier.sha256(xml.toByteArray(Charsets.UTF_8))
        val b = fixture(newHash).binding
        fun id(n: Long) = java.util.UUID(0, n).toString()
        val verifier = ExplicitMappingAuthorizationVerifier
        val identity = ExplicitMappingAuthorizationVerifier.Identity(
            id(1), ProtectedAttemptRemoteClient.SYNTHETIC_PROJECT, work, id(4), source, target, id(7), id(8), instance,
            sourceHash, oldHash, newHash, "d".repeat(64), "synthetic-key",
            1790000000, 1790000001, 1790000060)
        val manifest = ExplicitMappingManifest(work, source, target, oldHash, newHash,
            listOf(ExplicitFieldRule(path, path, ExplicitScalarType.INTEGER)))
        val mapping = ExplicitMappingAuthorizationVerifier.Scope(identity, manifest, id(9),
            "e".repeat(64), "f".repeat(64), 1790000120)
        val scope = ExplicitMappingAuthorizationVerifier.ConsentBoundScope(mapping,
            ExplicitMappingAuthorizationVerifier.ConsentBinding("8".repeat(64), "7".repeat(64),
                "synthetic-verifier", 1789999990, 1790000090))
        val canonical = verifier.canonicalBytes(scope)
        val keys = java.security.KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
        val signer = java.security.Signature.getInstance("Ed25519")
        signer.initSign(keys.private)
        signer.update(canonical)
        val envelope = ExplicitMappingAuthorizationVerifier.ConsentBoundEnvelope(scope,
            java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(signer.sign()))
        val expected = ExplicitMappingAuthorizationVerifier.Expected(verifier.sha256(canonical), id(9), "synthetic-key")
        val receipt = ExplicitMappingRestrictedDeliveryVerifier.Receipt(id(11), id(1), id(4), id(12))
        val allow = ExplicitMappingAuthorizationVerifier.ConsentBoundVeto { _, _, _ -> false }
        fun provenance() = ProtectedExplicitReceiptStore(disk.root, cipher)
        fun record(r: ExplicitMappingRestrictedDeliveryVerifier.Receipt = receipt) =
            provenance().record(b, ProtectedAttemptRemoteClient.SYNTHETIC_PROJECT, envelope, r, r, expected, keys.public, 1790000002, allow)
        fun recover(binding: QuarantinedWorkDraft = b,
                    veto: ExplicitMappingAuthorizationVerifier.ConsentBoundVeto = allow) =
            provenance().recover(binding, ProtectedAttemptRemoteClient.SYNTHETIC_PROJECT, envelope, receipt, receipt, expected, keys.public, 1790000002, veto)
        val file = File(disk.root, "recordwork-drafts/$project/$work/explicit-v2-receipt.aesgcm")
        org.junit.Assert.assertNull(recover())
        val partial = File(file.parentFile, ".explicit-receipt-crash.pending")
        partial.writeText("interrupted")
        org.junit.Assert.assertNull(recover())
        val proof = record()
        assertFalse(proof.canOpenEditor)
        assertFalse(proof.canTransfer)
        assertFalse(proof.canFinalize)
        assertFalse(proof.canUpload)
        assertEquals(proof, record())
        assertEquals("RECOVERED_EXPLICIT_V2_RECEIPT_NO_AUTHORITY", recover()?.state)
        assertFalse(file.readBytes().toString(Charsets.ISO_8859_1).contains(receipt.receiptId))
        rejects { record(receipt.copy(requestId = id(13))) }
        rejects { recover(b.copy(actorContextSha256 = "b".repeat(64))) }
        rejects { recover(veto = ExplicitMappingAuthorizationVerifier.ConsentBoundVeto { _, _, _ -> true }) }
        val answers = mapOf(path to "42")
        val native = requireNotNull(ExplicitMappingNativeScalarProbe.prepareDisposable(xml, scope, answers, b))
        val meta = requireNotNull(native.mainInstance.root.getChild("meta", 0))
        assertEquals(b.reservedInstanceId, meta.getChild("instanceID", 0)?.value?.value)
        assertEquals(b.sourceInstanceId, meta.getChild("deprecatedID", 0)?.value?.value)
        assertEquals(42, native.mainInstance.root.getChild("age", 0)?.value?.value)
        if (freezePackage) {
            val note = requireNotNull(native.mainInstance.root.getChild("followUpNote", 0))
            assertEquals(org.javarosa.core.model.Constants.DATATYPE_TEXT, note.dataType)
            org.junit.Assert.assertNull(note.value)
        }
        assertTrue(ExplicitMappingNativeSerializationProbe.accepts(xml, scope, answers, b))
        assertFalse(ExplicitMappingNativeSerializationProbe.accepts(xml, scope, answers, b.copy(targetVersion = "3")))
        org.junit.Assert.assertNull(ExplicitMappingNativeScalarProbe.prepareDisposable(
            xml, scope, answers, b.copy(reservedInstanceId = b.sourceInstanceId)))
        org.junit.Assert.assertNull(ExplicitMappingNativeScalarProbe.prepareDisposable(
            xml, scope, answers, b.copy(targetFormVersionId = id(13))))
        val commitment = ExplicitMappingRestrictedDeliveryVerifier.commitment(envelope, receipt, answers)
        fun saveCheckpoint(values: Map<String, String> = answers, digest: String = commitment) =
            provenance().checkpoint(b, ProtectedAttemptRemoteClient.SYNTHETIC_PROJECT, envelope, receipt, receipt, expected, keys.public,
                1790000002, allow, xml, values, digest)
        fun recoverCheckpoint(digest: String = commitment,
                              veto: ExplicitMappingAuthorizationVerifier.ConsentBoundVeto = allow,
                              serialize: Boolean = false) =
            provenance().recoverCheckpoint(b, ProtectedAttemptRemoteClient.SYNTHETIC_PROJECT, envelope, receipt, receipt, expected, keys.public,
                1790000002, veto, xml, digest, serialize)
        org.junit.Assert.assertNull(recoverCheckpoint())
        val incomplete = File(file.parentFile, ".explicit-values-crash.pending")
        incomplete.writeText("interrupted")
        org.junit.Assert.assertNull(recoverCheckpoint())
        val deliveryFrame = ExplicitMappingRestrictedDeliveryVerifier.wireFrame(envelope, receipt, answers)
        fun saveFrame(bytes: ByteArray = deliveryFrame,
                      veto: ExplicitMappingAuthorizationVerifier.ConsentBoundVeto = allow) =
            provenance().checkpointFrame(b, ProtectedAttemptRemoteClient.SYNTHETIC_PROJECT, envelope, receipt, receipt, expected, keys.public,
                1790000002, veto, xml, bytes, commitment)
        rejects { saveFrame(deliveryFrame + byteArrayOf(0)) }
        rejects { saveFrame(veto = ExplicitMappingAuthorizationVerifier.ConsentBoundVeto { _, _, _ -> true }) }
        org.junit.Assert.assertNull(recoverCheckpoint())
        val checkpoint = saveFrame()
        assertEquals(checkpoint, saveFrame())
        assertEquals("QUARANTINED_EXPLICIT_VALUES_NO_AUTHORITY", checkpoint.state)
        assertFalse(checkpoint.canOpenEditor)
        assertFalse(checkpoint.canUpload)
        assertEquals(checkpoint, saveCheckpoint())
        assertEquals("RECOVERED_EXPLICIT_VALUES_NO_AUTHORITY", recoverCheckpoint()?.state)
        assertEquals("RECOVERED_NATIVE_SERIALIZATION_NO_AUTHORITY", recoverCheckpoint(serialize = true)?.state)
        assertFalse(requireNotNull(recoverCheckpoint(serialize = true)).canUpload)
        assertTrue(file.parentFile.listFiles().orEmpty().none { it.name.endsWith(".xml") })
        rejects { saveCheckpoint(mapOf(path to "43")) }
        rejects { saveCheckpoint(mapOf(path to "43"),
            ExplicitMappingRestrictedDeliveryVerifier.commitment(envelope, receipt, mapOf(path to "43"))) }
        rejects { recoverCheckpoint("0".repeat(64)) }
        rejects { recoverCheckpoint(veto = ExplicitMappingAuthorizationVerifier.ConsentBoundVeto { _, _, _ -> true }) }
        val checkpointFile = File(file.parentFile, "explicit-v2-values.aesgcm")
        assertTrue(checkpointFile.isFile)
        val originalCiphertext = checkpointFile.readBytes()
        fun workingSave(revision: String?, previous: Map<String, String>, next: Map<String, String>) =
            provenance().rehearseWorkingSave(b, ProtectedAttemptRemoteClient.SYNTHETIC_PROJECT, envelope, receipt, receipt, expected,
                keys.public, 1790000002, allow, xml, commitment, revision, previous, next)
        val edited = mapOf(path to "43")
        val secondEdit = mapOf(path to "44")
        val workingFile = File(file.parentFile, "explicit-v2-working.aesgcm")
        assertFalse(workingFile.exists())
        rejects { workingSave(null, answers, mapOf(path to "invalid integer")) }
        assertFalse(workingFile.exists())
        fun admission(veto: ExplicitMappingAuthorizationVerifier.ConsentBoundVeto = allow) =
            provenance().rehearseEditorAdmission(b, ProtectedAttemptRemoteClient.SYNTHETIC_PROJECT, envelope, receipt, receipt, expected,
                keys.public, 1790000002, veto, xml, commitment)
        fun edit(revision: String?, field: String = path, value: String = "43",
                 veto: ExplicitMappingAuthorizationVerifier.ConsentBoundVeto = allow) =
            provenance().rehearseEditorFieldSave(b, ProtectedAttemptRemoteClient.SYNTHETIC_PROJECT, envelope, receipt, receipt, expected,
                keys.public, 1790000002, veto, xml, commitment, revision, field, value)
        val initialAdmission = admission()
        org.junit.Assert.assertNull(initialAdmission.workingRevision)
        assertEquals(listOf(path), initialAdmission.editablePaths)
        assertFalse(initialAdmission.canOpenEditor)
        assertFalse(initialAdmission.canUpload)
        rejects { edit(null, "/data/meta/instanceID") }
        rejects { edit(null, value = "invalid integer") }
        rejects { edit(null, veto = ExplicitMappingAuthorizationVerifier.ConsentBoundVeto { _, _, _ -> true }) }
        assertFalse(workingFile.exists())
        val savedEdit = edit(null)
        val firstRevision = requireNotNull(savedEdit.workingRevision)
        assertFalse(savedEdit.canOpenEditor)
        assertFalse(savedEdit.canUpload)
        assertTrue(workingFile.isFile)
        val savedCiphertext = workingFile.readBytes()
        // New store object, stale save rejected, exact retry does not rewrite.
        rejects { workingSave(null, answers, secondEdit) }
        assertTrue(savedCiphertext.contentEquals(workingFile.readBytes()))
        assertEquals(savedEdit, workingSave(firstRevision, edited, edited))
        assertTrue(savedCiphertext.contentEquals(workingFile.readBytes()))
        assertEquals(firstRevision, admission().workingRevision)
        rejects { edit(null, value = "44") }
        val secondRevision = requireNotNull(edit(firstRevision, value = "44").workingRevision)
        val thirdRevision = requireNotNull(workingSave(secondRevision, secondEdit, edited).workingRevision)
        assertFalse(firstRevision == thirdRevision)
        // Values have returned to the first saved edit, but that stale revision cannot save.
        rejects { workingSave(firstRevision, edited, answers) }
        val currentRevision = requireNotNull(workingSave(thirdRevision, edited, secondEdit).workingRevision)
        assertFalse(secondRevision == currentRevision)
        fun recoverRevision(veto: ExplicitMappingAuthorizationVerifier.ConsentBoundVeto = allow) =
            provenance().rehearseWorkingRecovery(b, ProtectedAttemptRemoteClient.SYNTHETIC_PROJECT, envelope, receipt, receipt, expected,
                keys.public, 1790000002, veto, xml, commitment)
        val recoveredRevision = recoverRevision()
        assertEquals(currentRevision, recoveredRevision.workingRevision)
        assertFalse(recoveredRevision.canOpenEditor)
        assertFalse(recoveredRevision.canUpload)
        rejects { recoverRevision(ExplicitMappingAuthorizationVerifier.ConsentBoundVeto { _, _, _ -> true }) }
        // Reconstruct the independently expected wire digest for this synthetic
        // native model. The working-copy path must use the latest saved values.
        val attemptId = id(21)
        fun wire(values: Map<String, String>, attempt: String = attemptId): String {
            val nativeEvidence = requireNotNull(ExplicitMappingNativeSerializationProbe.inspect(xml, scope, values, b))
            return ProtectedWireCommitment.compute(ProtectedAttemptRemoteClient.SYNTHETIC_PROJECT, mapping.intendedActorId, work,
                source, target, attempt, b.reservedInstanceId, RecordWorkType.AMENDMENT, nativeEvidence)
        }
        fun recoverWire(digest: String = wire(secondEdit), attempt: String = attemptId,
                        veto: ExplicitMappingAuthorizationVerifier.ConsentBoundVeto = allow,
                        revision: String = currentRevision) =
            provenance().rehearseWorkingSubmission(b, ProtectedAttemptRemoteClient.SYNTHETIC_PROJECT, envelope, receipt, receipt,
                expected, keys.public, 1790000002, veto, xml, commitment, revision, attempt, digest)
        val recoveredWire = recoverWire()
        assertEquals("RECOVERED_EXPLICIT_WORKING_WIRE_NO_AUTHORITY", recoveredWire.state)
        assertFalse(recoveredWire.canUpload)
        assertFalse(recoveredWire.canOpenEditor)
        assertEquals(currentRevision, recoveredWire.workingRevision)
        rejects { recoverWire(revision = secondRevision) }
        rejects { recoverWire(wire(answers)) }
        rejects { recoverWire(wire(edited)) }
        rejects { recoverWire(attempt = id(22)) }
        rejects { recoverWire(veto = ExplicitMappingAuthorizationVerifier.ConsentBoundVeto { _, _, _ -> true }) }

        assertTrue(originalCiphertext.contentEquals(checkpointFile.readBytes()))
        assertEquals("RECOVERED_NATIVE_SERIALIZATION_NO_AUTHORITY", recoverCheckpoint(serialize = true)?.state)
        rejects { workingSave(currentRevision, edited, answers) }
        val area = File(disk.root, "recordwork-committed/$project/$work")
        assertTrue(area.mkdirs())
        val attempt = File(area, "protected-attempt-request.aesgcm")
        assertTrue(attempt.createNewFile())
        rejects { recoverRevision() }
        rejects { admission() }
        rejects { edit(currentRevision) }
        rejects { workingSave(currentRevision, secondEdit, answers) }
        rejects { recoverWire() }
        assertTrue(attempt.delete())
        val intactWorking = workingFile.readBytes()
        val changedWorking = workingFile.readBytes()
        changedWorking[changedWorking.lastIndex] = (changedWorking.last().toInt() xor 1).toByte()
        workingFile.writeBytes(changedWorking)
        rejects { admission() }
        rejects { edit(currentRevision) }
        rejects { recoverRevision() }
        rejects { recoverWire() }
        rejects { workingSave(currentRevision, secondEdit, answers) }
        assertTrue(originalCiphertext.contentEquals(checkpointFile.readBytes()))
        assertFalse(File(file.parentFile, "private-answers.aesgcm").exists())
        val tampered = checkpointFile.readBytes()
        tampered[tampered.lastIndex] = (tampered.last().toInt() xor 1).toByte()
        checkpointFile.writeBytes(tampered)
        rejects { recoverCheckpoint() }
        rejects { saveCheckpoint() }
        val intactReceipt = file.readBytes()
        val bytes = file.readBytes()
        bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte()
        file.writeBytes(bytes)
        rejects { recover() }
        rejects { record() }

        // Restore only this disposable fixture after corruption testing.
        file.writeBytes(intactReceipt)
        checkpointFile.writeBytes(originalCiphertext)
        workingFile.writeBytes(intactWorking)
        val pendingFile = File(area, "protected-explicit-pending.aesgcm")
        val completedFile = File(area, "protected-explicit-completed.aesgcm")
        val packageFile = File(area, "protected-explicit-package.aesgcm")
        fun pending(revision: String = currentRevision, digest: String = wire(secondEdit)) =
            if (freezePackage) provenance().rehearsePendingWorkingPackage(
                b, ProtectedAttemptRemoteClient.SYNTHETIC_PROJECT, envelope, receipt, receipt, expected, keys.public, 1790000002, allow,
                xml, commitment, revision, attemptId, digest)
            else provenance().rehearsePendingCompletion(
                b, ProtectedAttemptRemoteClient.SYNTHETIC_PROJECT, envelope, receipt, receipt, expected, keys.public, 1790000002, allow,
                xml, commitment, revision, attemptId, digest)
        fun preparedRecovery(revision: String = currentRevision, digest: String = wire(secondEdit),
                             attempt: String = attemptId) =
            provenance().rehearsePreparedWorkingPackageRecovery(
                b, ProtectedAttemptRemoteClient.SYNTHETIC_PROJECT, envelope, receipt, revision, attempt, digest)
        // A crashed package publication by itself is already a conservative
        // attempt marker. Never overwrite it, recover it as a valid package,
        // fall back to the legacy path, or admit further edits.
        if (freezePackage) {
            packageFile.writeBytes(byteArrayOf(1, 2, 3))
            assertTrue(ProtectedSubmissionAttemptGuard.hasAttempt(disk.root, b))
            assertTrue(ProtectedSubmissionAttemptGuard.hasBoundAttempt(disk.root, b))
            rejects { edit(currentRevision) }
            rejects { pending() }
            rejects { preparedRecovery() }
            assertTrue(packageFile.readBytes().contentEquals(byteArrayOf(1, 2, 3)))
            assertTrue(packageFile.delete()) // disposable test reset only
        }
        rejects { pending(secondRevision) }
        rejects { pending(digest = wire(edited)) }
        assertFalse(packageFile.exists())
        assertFalse(pendingFile.exists())
        val pendingEvidence = pending()
        assertEquals(if (freezePackage) "EXPLICIT_ENCRYPTED_PACKAGE_PENDING_NO_AUTHORITY"
            else "EXPLICIT_COMPLETION_PENDING_NO_AUTHORITY", pendingEvidence.state)
        assertFalse(pendingEvidence.canUpload)
        val packageCiphertext = if (freezePackage) packageFile.readBytes() else null
        if (freezePackage) {
            assertTrue(packageFile.isFile)
            val encrypted = requireNotNull(packageCiphertext)
            assertFalse(encrypted.toString(Charsets.ISO_8859_1).contains("<data"))
            assertFalse(encrypted.toString(Charsets.ISO_8859_1).contains("<age>44</age>"))
            val recovered = preparedRecovery()
            assertEquals("RECOVERED_EXPLICIT_ENCRYPTED_PACKAGE_NO_AUTHORITY", recovered.state)
            assertEquals(currentRevision, recovered.workingRevision)
            assertFalse(recovered.canUpload)
            assertFalse(recovered.canFinalize)
            assertFalse(recovered.canOpenEditor)
            assertEquals(recovered, preparedRecovery())
            assertTrue(encrypted.contentEquals(packageFile.readBytes()))
            rejects { preparedRecovery(revision = secondRevision) }
            rejects { preparedRecovery(digest = wire(edited)) }
            rejects { preparedRecovery(attempt = id(22)) }
        } else {
            assertFalse(packageFile.exists())
            rejects { preparedRecovery() }
        }
        assertTrue(pendingFile.isFile)
        assertTrue(ProtectedSubmissionAttemptGuard.hasAttempt(disk.root, b))
        assertTrue(ProtectedSubmissionAttemptGuard.hasBoundAttempt(disk.root, b))
        rejects { admission() }
        rejects { edit(currentRevision) }
        rejects { pending() }
        fun reconcile(revision: String = currentRevision, attempt: String = attemptId,
                      digest: String = wire(secondEdit), response: Boolean = true) =
            provenance().rehearseCompletionRecovery(b, ProtectedAttemptRemoteClient.SYNTHETIC_PROJECT, envelope, receipt, revision, attempt, digest) { query ->
                assertEquals(ProtectedAttemptRemoteClient.SYNTHETIC_PROJECT, query.serverProjectId)
                assertEquals(mapping.intendedActorId, query.actorId)
                assertEquals(work, query.workId)
                assertEquals(receipt, query.receipt)
                assertEquals(attemptId, query.attemptId)
                assertEquals(wire(secondEdit), query.wireCommitment)
                response
            }
        rejects { reconcile(response = false) }
        rejects { reconcile(revision = secondRevision) }
        rejects { reconcile(attempt = id(22)) }
        rejects { reconcile(digest = wire(edited)) }
        assertFalse(completedFile.exists())
        val pendingCiphertext = pendingFile.readBytes()
        // Recovery must fail before contacting an oracle if either retained
        // ciphertext differs from the exact pending revision.
        fun changed(bytes: ByteArray) = bytes.copyOf().also {
            it[it.lastIndex] = (it.last().toInt() xor 1).toByte()
        }
        fun deniedBeforeOracle() {
            var contacted = false
            rejects {
                provenance().rehearseCompletionRecovery(b, ProtectedAttemptRemoteClient.SYNTHETIC_PROJECT, envelope, receipt,
                    currentRevision, attemptId, wire(secondEdit)) {
                    contacted = true
                    true
                }
            }
            assertFalse(contacted)
            assertFalse(completedFile.exists())
            assertTrue(pendingCiphertext.contentEquals(pendingFile.readBytes()))
        }
        workingFile.writeBytes(changed(intactWorking))
        deniedBeforeOracle()
        workingFile.writeBytes(intactWorking)
        checkpointFile.writeBytes(changed(originalCiphertext))
        deniedBeforeOracle()
        checkpointFile.writeBytes(originalCiphertext)
        assertTrue(workingFile.delete())
        deniedBeforeOracle()
        workingFile.writeBytes(intactWorking)
        if (freezePackage) {
            val encrypted = requireNotNull(packageCiphertext)
            packageFile.writeBytes(changed(encrypted))
            rejects { preparedRecovery() }
            deniedBeforeOracle()
            packageFile.writeBytes(encrypted)
            assertTrue(packageFile.delete())
            rejects { preparedRecovery() }
            // V3 must not fall back to the V2 pending/recovery path.
            deniedBeforeOracle()
            packageFile.writeBytes(encrypted)
            assertTrue(pendingFile.delete())
            assertTrue(ProtectedSubmissionAttemptGuard.hasAttempt(disk.root, b))
            rejects { preparedRecovery() }
            var contacted = false
            rejects {
                provenance().rehearseCompletionRecovery(b, ProtectedAttemptRemoteClient.SYNTHETIC_PROJECT, envelope, receipt,
                    currentRevision, attemptId, wire(secondEdit)) {
                    contacted = true
                    true
                }
            }
            assertFalse(contacted)
            pendingFile.writeBytes(pendingCiphertext)
            assertEquals("RECOVERED_EXPLICIT_ENCRYPTED_PACKAGE_NO_AUTHORITY", preparedRecovery().state)
        } else {
            // An unexpected package cannot alter the authenticated legacy latch.
            packageFile.writeBytes(byteArrayOf(1, 2, 3))
            deniedBeforeOracle()
            assertTrue(packageFile.delete())
        }

        // The sender must consume the retained exact native bytes, outside
        // the component monitor, only after a durable one-shot dispatch latch.
        val sendStarted = File(area, "protected-explicit-send-started.aesgcm")
        val remote = mock<ProtectedAttemptRemoteClient>()
        var dispatchCalls = 0
        var sentBytes: ByteArray? = null
        doAnswer { invocation ->
            dispatchCalls++
            assertTrue(sendStarted.isFile && sendStarted.length() >= 30)
            assertFalse(Thread.holdsLock(ProtectedDraftComponentLock.monitor))
            val query = invocation.getArgument<ProtectedExplicitReceiptStore.CompletionQuery>(1)
            val nativeBytes = invocation.getArgument<ByteArray>(2)
            sentBytes = nativeBytes
            val recomputed = ProtectedWireCommitment.compute(ProtectedAttemptRemoteClient.SYNTHETIC_PROJECT, mapping.intendedActorId, work,
                source, target, attemptId, b.reservedInstanceId, RecordWorkType.AMENDMENT,
                ProtectedAttemptedPackageEvidence(nativeBytes.size, verifier.sha256(nativeBytes), emptyList()))
            assertEquals(wire(secondEdit), recomputed)
            assertEquals(recomputed, query.wireCommitment)
            assertEquals(receipt, query.receipt)
            assertTrue(String(nativeBytes, Charsets.UTF_8).contains("<age>44</age>"))
            if (dispatchTimeout) throw java.net.SocketTimeoutException("synthetic dispatch timeout")
            null
        }.whenever(remote).sendSyntheticExplicitPackage(eq(b), any(), any())
        fun dispatch(revision: String = currentRevision, digest: String = wire(secondEdit),
                     now: Long = 1790000002,
                     veto: ExplicitMappingAuthorizationVerifier.ConsentBoundVeto = allow,
                     expectedReceipt: ExplicitMappingRestrictedDeliveryVerifier.Receipt = receipt) =
            provenance().rehearseSyntheticHttpsPreparedSubmission(b, ProtectedAttemptRemoteClient.SYNTHETIC_PROJECT, envelope, receipt,
                expectedReceipt, expected, keys.public, now, veto, revision, attemptId, digest, remote)
        rejects { dispatch(revision = secondRevision) }
        rejects { dispatch(digest = wire(edited)) }
        rejects { dispatch(now = 1790000121) }
        rejects { dispatch(veto = ExplicitMappingAuthorizationVerifier.ConsentBoundVeto { _, _, _ -> true }) }
        rejects { dispatch(expectedReceipt = receipt.copy(requestId = id(13))) }
        assertFalse(sendStarted.exists())
        assertEquals(0, dispatchCalls)
        if (freezePackage) {
            val encrypted = requireNotNull(packageCiphertext)
            packageFile.writeBytes(changed(encrypted))
            rejects { dispatch() }
            packageFile.writeBytes(encrypted)
            assertTrue(packageFile.delete())
            rejects { dispatch() }
            packageFile.writeBytes(encrypted)
            // Crash between exclusive creation and marker commit: even
            // incomplete marker presence permanently refuses another dispatch.
            sendStarted.writeBytes(byteArrayOf(1, 2))
            rejects { dispatch() }
            assertTrue(sendStarted.readBytes().contentEquals(byteArrayOf(1, 2)))
            assertTrue(sendStarted.delete()) // disposable fixture reset only
            assertEquals(0, dispatchCalls)
            if (dispatchTimeout) {
                rejects { dispatch() }
            } else {
                val ack = dispatch()
                assertEquals("EXPLICIT_SYNTHETIC_ACK_RECONCILIATION_REQUIRED_NO_AUTHORITY", ack.state)
                assertFalse(ack.canUpload || ack.canOpenEditor || ack.canFinalize || ack.canTransfer)
            }
            assertEquals(1, dispatchCalls)
            assertTrue(requireNotNull(sentBytes).all { it == 0.toByte() })
            assertTrue(sendStarted.isFile)
            assertFalse(completedFile.exists())
            val dispatchMarker = sendStarted.readBytes()
            rejects { dispatch() } // new store object; never resend after either outcome
            assertEquals(1, dispatchCalls)
            assertTrue(dispatchMarker.contentEquals(sendStarted.readBytes()))
            assertTrue(ProtectedSubmissionAttemptGuard.hasBoundAttempt(disk.root, b))
        } else {
            // Digest-only V2 pending receipts cannot publish or dispatch XML.
            rejects { dispatch() }
            assertFalse(sendStarted.exists())
            assertEquals(0, dispatchCalls)
        }

        // A response loss or a change while the oracle is executing must
        // never publish completion or clear the immutable pending latch.
        rejects {
            provenance().rehearseCompletionRecovery(b, ProtectedAttemptRemoteClient.SYNTHETIC_PROJECT, envelope, receipt,
                currentRevision, attemptId, wire(secondEdit)) {
                throw java.net.SocketTimeoutException("synthetic response loss")
            }
        }
        assertFalse(completedFile.exists())
        val retainedFiles = listOf(
            workingFile to intactWorking, checkpointFile to originalCiphertext
        ) + (if (freezePackage) listOf(packageFile to requireNotNull(packageCiphertext)) else emptyList())
        for ((retainedFile, original) in retainedFiles) {
            var contacted = false
            rejects {
                provenance().rehearseCompletionRecovery(b, ProtectedAttemptRemoteClient.SYNTHETIC_PROJECT, envelope, receipt,
                    currentRevision, attemptId, wire(secondEdit)) {
                    contacted = true
                    retainedFile.writeBytes(changed(original))
                    true
                }
            }
            assertTrue(contacted)
            assertFalse(completedFile.exists())
            assertTrue(pendingCiphertext.contentEquals(pendingFile.readBytes()))
            retainedFile.writeBytes(original)
        }
        val reconciled = reconcile()
        assertEquals("EXPLICIT_COMPLETION_RECONCILED_NO_AUTHORITY", reconciled.state)
        assertFalse(reconciled.canOpenEditor)
        assertFalse(reconciled.canUpload)
        val completedCiphertext = completedFile.readBytes()
        assertEquals(reconciled, reconcile())
        rejects { dispatch() }
        assertEquals(if (freezePackage) 1 else 0, dispatchCalls)
        assertTrue(completedCiphertext.contentEquals(completedFile.readBytes()))
        assertTrue(pendingFile.exists())
        assertTrue(originalCiphertext.contentEquals(checkpointFile.readBytes()))
        assertTrue(intactWorking.contentEquals(workingFile.readBytes()))
        if (freezePackage) {
            assertTrue(requireNotNull(packageCiphertext).contentEquals(packageFile.readBytes()))
            assertEquals("RECOVERED_EXPLICIT_ENCRYPTED_PACKAGE_NO_AUTHORITY", preparedRecovery().state)
        }
        rejects { admission() }
        rejects { reconcile(response = false) }
        val corrupted = completedCiphertext.copyOf()
        corrupted[corrupted.lastIndex] = (corrupted.last().toInt() xor 1).toByte()
        completedFile.writeBytes(corrupted)
        rejects { reconcile() }
        if (freezePackage) rejects { preparedRecovery() }
        assertTrue(corrupted.contentEquals(completedFile.readBytes()))
        rejects { edit(currentRevision) }
    }

    private fun rejects(block: () -> Unit) {
        var rejected = false
        try { block() } catch (_: Exception) { rejected = true }
        assertTrue("Unsafe mapping review operation must fail closed", rejected)
    }
}
