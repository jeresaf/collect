package org.odk.collect.android.recordwork

import org.javarosa.core.model.Constants
import org.javarosa.core.model.FormDef
import org.javarosa.core.model.data.StringData
import org.javarosa.core.model.instance.InstanceInitializationFactory
import org.javarosa.form.api.FormEntryController
import org.javarosa.form.api.FormEntryModel
import org.javarosa.xform.parse.XFormParser
import org.javarosa.xform.util.XFormAnswerDataParser
import java.io.StringReader

/**
 * Disposable native validation only. Never attach this form to an editor,
 * persist a draft, or infer authorization from acceptance. The input values
 * must eventually come from an independently authorized server delivery.
 */
internal object ExplicitMappingNativeScalarProbe {
    fun accepts(
        targetXForm: String,
        scope: ExplicitMappingAuthorizationVerifier.ConsentBoundScope,
        values: Map<String, String>
    ): Boolean = prepareDisposable(targetXForm, scope, values) != null

    /** New in-memory form only. A null result discards the entire partial import. */
    internal fun prepareDisposable(
        targetXForm: String,
        scope: ExplicitMappingAuthorizationVerifier.ConsentBoundScope,
        values: Map<String, String>
    ): FormDef? = try {
        val mapping = scope.mapping
        require(targetXForm.length in 1..8_388_608)
        require(ExplicitMappingAuthorizationVerifier.sha256(targetXForm.toByteArray(Charsets.UTF_8)) ==
            mapping.identity.targetXFormSha256)
        val rules = mapping.manifest.rules.associateBy { it.targetPath }
        require(values.keys == rules.keys)
        // Only bounded, nonempty scalar strings; never interpret arbitrary XML as an answer.
        require(values.values.all { it.isNotBlank() && it.length <= 16_384 })
        val form = StringReader(targetXForm).use { reader ->
            synchronized(XFormParser::class.java) {
                XFormParser(reader).parse()
            }
        }
        form.initialize(true, InstanceInitializationFactory())
        val model = FormEntryModel(form)
        val controller = FormEntryController(model)
        val applied = mutableSetOf<String>()
        val accepted = mutableMapOf<String, Any>()
        var ended = false
        for (step in 0 until 10_000) {
            val event = controller.stepToNextEvent()
            if (event == FormEntryController.EVENT_END_OF_FORM) {
                ended = true
                break
            }
            if (event != FormEntryController.EVENT_QUESTION) continue
            val prompt = model.questionPrompt ?: error("Missing native question")
            val ref = prompt.index.reference.toString(false)
            val rule = rules[ref] ?: continue
            require(applied.add(ref) && !prompt.isReadOnly)
            val expected = when (rule.type) {
                ExplicitScalarType.TEXT -> Constants.DATATYPE_TEXT
                ExplicitScalarType.INTEGER -> Constants.DATATYPE_INTEGER
                ExplicitScalarType.DECIMAL -> Constants.DATATYPE_DECIMAL
                ExplicitScalarType.DATE -> Constants.DATATYPE_DATE
            }
            require(prompt.dataType == expected)
            val value = requireNotNull(values[ref])
            require(validLexical(value, rule.type))
            val answer = if (rule.type == ExplicitScalarType.TEXT) {
                StringData(value)
            } else {
                XFormAnswerDataParser.getAnswerData(value, prompt.dataType, prompt.question)
            }
            require(answer != null)
            // Retain a cloned native value for a final check after all mapped writes.
            accepted[ref] = requireNotNull(answer.clone().value)
            require(controller.answerQuestion(prompt.index, answer, true) == FormEntryController.ANSWER_OK)
        }
        require(ended && applied == rules.keys)
        for ((path, expectedValue) in accepted) {
            val segments = path.removePrefix("/").split("/")
            var node = form.mainInstance.root
            require(node.name == segments.first())
            for (segment in segments.drop(1)) {
                require(node.getChildMultiplicity(segment) == 1)
                node = requireNotNull(node.getChild(segment, 0))
            }
            require(node.value?.value == expectedValue)
        }
        form
    } catch (_: Exception) {
        null
    }

    private fun validLexical(value: String, type: ExplicitScalarType): Boolean = when (type) {
        ExplicitScalarType.TEXT -> true
        ExplicitScalarType.INTEGER -> value.matches(Regex("-?(0|[1-9][0-9]{0,9})")) &&
            value.toIntOrNull() != null
        ExplicitScalarType.DECIMAL -> value.length <= 128 &&
            value.matches(Regex("-?(0|[1-9][0-9]*)(\\.[0-9]+)?")) &&
            value.toDoubleOrNull()?.isFinite() == true
        ExplicitScalarType.DATE -> value.matches(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")) &&
            runCatching { java.time.LocalDate.parse(value).year >= 1 }.getOrDefault(false)
    }
}
