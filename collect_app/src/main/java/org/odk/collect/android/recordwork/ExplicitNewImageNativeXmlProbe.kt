package org.odk.collect.android.recordwork

import org.javarosa.core.model.Constants
import org.javarosa.core.model.data.StringData
import org.javarosa.core.model.instance.InstanceInitializationFactory
import org.javarosa.core.model.instance.TreeElement
import org.javarosa.core.services.transport.payload.ByteArrayPayload
import org.javarosa.form.api.FormEntryController
import org.javarosa.form.api.FormEntryModel
import org.javarosa.model.xform.XFormSerializingVisitor
import org.javarosa.xform.parse.XFormParser
import org.javarosa.xform.util.XFormAnswerDataParser
import java.io.ByteArrayOutputStream
import java.io.StringReader
import java.nio.ByteBuffer

/**
 * Disposable native XML serialization for one freshly approved image slot.
 * Called only after the isolated store authenticates the exact ciphertext
 * and decoded inventory. Values must be independently derived from the
 * current authenticated scalar revision; a synthetic map is not authority.
 * No plaintext file, ordinary ODK instance, finalization or upload.
 */
internal object ExplicitNewImageNativeXmlProbe {
    data class Evidence(val xmlBytes: Int, val xmlSha256: String, val inventorySha256: String,
                        val referenceSha256: String, val filename: String) {
        val canTransfer: Boolean get() = false
        val canFinalize: Boolean get() = false
        val canUpload: Boolean get() = false
    }

    fun inspect(local: QuarantinedWorkDraft, request: ExplicitNewImageStagingStore.Request,
                staged: ExplicitNewImageStagingStore.Evidence,
                expectedScalars: Map<String,String>): Evidence? =
        withVerifiedXml(local,request,staged,expectedScalars) { _, evidence -> evidence }

    // Trusted private freeze creator consumes only this already validated
    // in-memory XML snapshot. No raw output reaches an editor or sender.
    internal fun <T> withVerifiedXml(local: QuarantinedWorkDraft, request: ExplicitNewImageStagingStore.Request,
                staged: ExplicitNewImageStagingStore.Evidence, expectedScalars: Map<String,String>,
                consume: (ByteArray,Evidence) -> T): T? = try {
        val values = expectedScalars.toMap()
        val binding = request.expected.binding
        val inventory = staged.inventory
        val targetXForm = request.targetXForm
        require(values.keys == request.scalarPaths &&
            values.values.all { it.isNotBlank() && it.length <= 16384 } &&
            inventory.inventorySha256 == request.envelope.scope.inventorySha256 &&
            inventory.fieldPath == request.expected.path && inventory.mime == request.expected.mime &&
            local.workId == binding.work.toString() && local.sourceSubmissionId == binding.source.toString() &&
            local.targetFormVersionId == binding.target.toString() &&
            local.sourceInstanceId == binding.sourceInstance && local.reservedInstanceId == binding.reservedInstance &&
            local.targetXFormSha256 == binding.targetXFormSha256 && local.workType == RecordWorkType.AMENDMENT &&
            local.requiresDeprecatedId && local.visitKey == null &&
            ExplicitNewImageTargetProbe.accepts(targetXForm,binding.targetXFormSha256,binding.target,
                inventory.fieldPath,values.keys))
        val target = RecordWorkSafeXml.parse(targetXForm,524288,19,10000)
        val form = StringReader(targetXForm).use { reader ->
            synchronized(XFormParser::class.java) { XFormParser(reader).parse() }
        }
        form.initialize(true,InstanceInitializationFactory())
        require(form.submissionProfile == null || form.submissionProfile.ref == null)
        val root = form.mainInstance.root
        val meta = resolve(root,"/" + root.name + "/meta")
        require(meta.numChildren == 2)
        setMetadata(meta,"instanceID",local.reservedInstanceId)
        setMetadata(meta,"deprecatedID",local.sourceInstanceId)
        val model = FormEntryModel(form)
        val controller = FormEntryController(model)
        val encountered = mutableSetOf<String>()
        var imageSeen = false
        var ended = false
        for (step in 0 until 10000) {
            val event = controller.stepToNextEvent()
            if (event == FormEntryController.EVENT_END_OF_FORM) { ended = true; break }
            if (event != FormEntryController.EVENT_QUESTION) continue
            val prompt = requireNotNull(model.questionPrompt)
            val path = prompt.index.reference.toString(false)
            if (path == inventory.fieldPath) {
                require(!imageSeen && !prompt.isReadOnly && prompt.dataType == Constants.DATATYPE_BINARY &&
                    prompt.question.controlType == Constants.CONTROL_IMAGE_CHOOSE &&
                    prompt.question.dynamicChoices == null && resolve(root,path).value == null)
                require(controller.answerQuestion(prompt.index,StringData(inventory.filename),true) ==
                    FormEntryController.ANSWER_OK)
                imageSeen = true
            } else if (path in values) {
                require(!prompt.isReadOnly && encountered.add(path))
                val raw = values.getValue(path)
                val answer = when (prompt.dataType) {
                    Constants.DATATYPE_TEXT -> StringData(raw)
                    Constants.DATATYPE_INTEGER -> {
                        require(raw.matches(Regex("-?(0|[1-9][0-9]{0,9})")) &&
                            raw.toIntOrNull()?.toString() == raw)
                        XFormAnswerDataParser.getAnswerData(raw,prompt.dataType,prompt.question)
                    }
                    else -> error("Unqualified scalar type")
                }
                require(answer != null && controller.answerQuestion(prompt.index,answer,true) ==
                    FormEntryController.ANSWER_OK)
            }
        }
        require(ended && imageSeen && encountered == values.keys &&
            resolve(root,inventory.fieldPath).value?.value == inventory.filename)
        for ((path,value) in values) require(resolve(root,path).value?.value?.toString() == value)
        val payload = XFormSerializingVisitor(false)
            .createSerializedPayload(form.instance) as ByteArrayPayload
        val bytes = payload.payloadStream.use { input ->
            val output = object : ByteArrayOutputStream() {
                fun wipe() { buf.fill(0); reset() }
            }
            val buffer = ByteArray(8192)
            try {
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    require(count > 0 && output.size() + count <= ExplicitNewImageXmlReferenceProfile.MAX_XML_BYTES)
                    output.write(buffer,0,count)
                }
                output.toByteArray()
            } finally { buffer.fill(0); output.wipe() }
        }
        try {
            val document = RecordWorkSafeXml.parse(Charsets.UTF_8.newDecoder()
                .decode(ByteBuffer.wrap(bytes)).toString(),ExplicitNewImageXmlReferenceProfile.MAX_XML_BYTES,12,10000)
            require(document.documentElement.getAttribute("id") == local.targetFormId &&
                document.documentElement.getAttribute("version") == local.targetVersion &&
                ExplicitNewImageXmlReferenceProfile.accepts(target,document,inventory.fieldPath,inventory.filename,
                    binding.sourceInstance,binding.reservedInstance,values))
            val digest = ExplicitNewImageApproval.sha256(bytes)
            val evidence = Evidence(bytes.size,digest,inventory.inventorySha256,
                ExplicitNewImageXmlReferenceProfile.commitment(inventory.inventorySha256,digest,bytes.size),
                inventory.filename)
            consume(bytes,evidence)
        } finally { bytes.fill(0) }
    } catch (_: Exception) {
        null
    }

    private fun setMetadata(meta: TreeElement, name: String, value: String) {
        require(meta.getChildMultiplicity(name) == 1)
        val node = requireNotNull(meta.getChild(name,0))
        require(node.isLeaf && node.dataType == Constants.DATATYPE_TEXT && node.value == null)
        node.setValue(StringData(value))
    }

    private fun resolve(root: TreeElement, path: String): TreeElement {
        val names = path.removePrefix("/").split("/")
        var node = root
        require(node.name == names.first())
        for (name in names.drop(1)) {
            require(node.getChildMultiplicity(name) == 1)
            node = requireNotNull(node.getChild(name,0))
        }
        return node
    }
}
