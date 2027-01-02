package org.odk.collect.android.recordwork

import org.javarosa.core.model.Constants
import org.javarosa.core.model.instance.InstanceInitializationFactory
import org.javarosa.core.model.instance.TreeElement
import org.javarosa.form.api.FormEntryController
import org.javarosa.form.api.FormEntryModel
import org.javarosa.xform.parse.XFormParser
import java.io.StringReader
import java.util.UUID

/**
 * Independent static + actual JavaRosa probe for one blank direct target
 * image question. No old submission, historical attachment, native editor
 * handle, persistence or upload authorization is produced.
 */
internal object ExplicitNewImageTargetProbe {
    fun accepts(targetXForm: String, expectedTargetHash: String, targetVersion: UUID,
                imagePath: String, scalarPaths: Set<String>): Boolean = try {
        require(targetXForm.length in 1..524288 && targetVersion != UUID(0, 0) &&
            ExplicitNewImageApproval.sha256(targetXForm.toByteArray(Charsets.UTF_8)) == expectedTargetHash)
        val expectedScalars = scalarPaths.toSet()
        val document = RecordWorkSafeXml.parse(targetXForm, 524288, 19, 10000)
        require(ExplicitNewImageStaticProfile.accepts(document,imagePath,expectedScalars))
        val form = StringReader(targetXForm).use { reader ->
            synchronized(XFormParser::class.java) { XFormParser(reader).parse() }
        }
        form.initialize(true, InstanceInitializationFactory())
        require(form.submissionProfile == null || form.submissionProfile.ref == null)
        val image = resolve(form.mainInstance.root,imagePath)
        require(image.isLeaf && image.dataType == Constants.DATATYPE_BINARY && image.value == null)
        val model = FormEntryModel(form)
        val controller = FormEntryController(model)
        val encounteredScalars = mutableSetOf<String>()
        var imageSeen = false
        var ended = false
        for (step in 0 until 10000) {
            val event = controller.stepToNextEvent()
            if (event == FormEntryController.EVENT_END_OF_FORM) {
                ended = true
                break
            }
            if (event != FormEntryController.EVENT_QUESTION) continue
            val prompt = requireNotNull(model.questionPrompt)
            val path = prompt.index.reference.toString(false)
            if (imagePath == path) {
                require(!imageSeen && !prompt.isReadOnly &&
                    prompt.question.controlType == Constants.CONTROL_IMAGE_CHOOSE &&
                    prompt.dataType == Constants.DATATYPE_BINARY && prompt.question.dynamicChoices == null)
                imageSeen = true
            } else if (path in expectedScalars) {
                require(!prompt.isReadOnly && encounteredScalars.add(path) && prompt.dataType != Constants.DATATYPE_BINARY)
            }
        }
        ended && imageSeen && encounteredScalars == expectedScalars && image.value == null
    } catch (_: Exception) {
        false
    }

    private fun resolve(root: TreeElement, path: String): TreeElement {
        val parts = path.removePrefix("/").split("/")
        var node = root
        require(node.name == parts.first())
        for (part in parts.drop(1)) {
            require(node.getChildMultiplicity(part) == 1)
            node = requireNotNull(node.getChild(part,0))
        }
        return node
    }
}
