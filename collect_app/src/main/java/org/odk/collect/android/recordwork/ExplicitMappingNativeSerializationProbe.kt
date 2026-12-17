package org.odk.collect.android.recordwork

import org.javarosa.core.model.Constants
import org.javarosa.core.model.instance.TreeElement
import org.javarosa.core.services.transport.payload.ByteArrayPayload
import org.javarosa.model.xform.XFormSerializingVisitor
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Disposable, text/integer-only native serialization rehearsal.
 * Validated XML is scoped to the trusted encrypted package creator; no
 * plaintext file, editor, instance repository entry or upload grant is produced.
 * Unsupported native inventory fails closed.
 */
internal object ExplicitMappingNativeSerializationProbe {
    fun accepts(
        targetXForm: String,
        scope: ExplicitMappingAuthorizationVerifier.ConsentBoundScope,
        answers: Map<String, String>,
        binding: QuarantinedWorkDraft
    ): Boolean = inspect(targetXForm, scope, answers, binding) != null

    // Internal digest-only evidence for the exact serialized bytes. Do not log
    // or return it to an untrusted caller; it is not a confidentiality primitive.
    internal fun inspect(
        targetXForm: String,
        scope: ExplicitMappingAuthorizationVerifier.ConsentBoundScope,
        answers: Map<String, String>,
        binding: QuarantinedWorkDraft
    ): ProtectedAttemptedPackageEvidence? = withVerifiedXml(targetXForm, scope, answers, binding) { _, evidence ->
        evidence
    }

    // Only the trusted private package creator consumes the bytes while
    // they are in memory. The validated buffer is wiped on every exit.
    // No ordinary editor or uploader receives a plaintext path or handle.
    internal fun <T> withVerifiedXml(
        targetXForm: String,
        scope: ExplicitMappingAuthorizationVerifier.ConsentBoundScope,
        answers: Map<String, String>,
        binding: QuarantinedWorkDraft,
        consume: (ByteArray, ProtectedAttemptedPackageEvidence) -> T
    ): T? {
        val bytes = verifiedXml(targetXForm, scope, answers, binding) ?: return null
        try {
            return consume(bytes, ProtectedAttemptedPackageEvidence(bytes.size,
                ExplicitMappingAuthorizationVerifier.sha256(bytes), emptyList()))
        } finally {
            bytes.fill(0)
        }
    }

    private fun verifiedXml(
        targetXForm: String,
        scope: ExplicitMappingAuthorizationVerifier.ConsentBoundScope,
        answers: Map<String, String>,
        binding: QuarantinedWorkDraft
    ): ByteArray? = try {
        require(scope.mapping.manifest.rules.all {
            it.type == ExplicitScalarType.TEXT || it.type == ExplicitScalarType.INTEGER
        })
        val form = requireNotNull(ExplicitMappingNativeScalarProbe.prepareDisposable(
            targetXForm, scope, answers, binding))
        require(form.submissionProfile == null || form.submissionProfile.ref == null)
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
                    require(output.size() + count <= 8_388_608)
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            } finally {
                buffer.fill(0)
                output.wipe()
            }
        }
        try {
            require(bytes.isNotEmpty())
            val factory = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = true
                setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
                setFeature("http://xml.org/sax/features/external-general-entities", false)
                setFeature("http://xml.org/sax/features/external-parameter-entities", false)
            }
            val document = factory.newDocumentBuilder().parse(ByteArrayInputStream(bytes))
            val root = document.documentElement
            require(document.doctype == null &&
                root.getAttribute("id") == binding.targetFormId &&
                root.getAttribute("version") == binding.targetVersion)
            var count = 0
            fun compare(native: TreeElement, actual: Element, depth: Int) {
                require(++count <= 10_000 && depth <= 12 &&
                    native.name == actual.localName && actual.namespaceURI.isNullOrEmpty())
                for (i in 0 until actual.attributes.length) {
                    val attribute = actual.attributes.item(i)
                    require(attribute.namespaceURI == "http://www.w3.org/2000/xmlns/" ||
                        (depth == 0 && attribute.namespaceURI.isNullOrEmpty() &&
                            attribute.nodeName in setOf("id", "version")))
                }
                val children = mutableListOf<Element>()
                val text = StringBuilder()
                for (i in 0 until actual.childNodes.length) {
                    val child = actual.childNodes.item(i)
                    when (child.nodeType) {
                        Node.ELEMENT_NODE -> children.add(child as Element)
                        Node.TEXT_NODE, Node.CDATA_SECTION_NODE -> text.append(child.nodeValue)
                        else -> error("Unexpected serialized node")
                    }
                }
                if (native.isLeaf) {
                    require(children.isEmpty() && native.dataType in
                        setOf(Constants.DATATYPE_TEXT, Constants.DATATYPE_INTEGER))
                    val value = native.value?.value
                    require(value == null || value is String || value is Int)
                    require(text.toString() == (value?.toString() ?: ""))
                } else {
                    require(text.isBlank() && children.size == native.numChildren)
                    val names = (0 until native.numChildren).map { native.getChildAt(it).name }
                    require(names.size == names.toSet().size)
                    for (i in names.indices) compare(native.getChildAt(i), children[i], depth + 1)
                }
            }
            compare(form.instance.root, root, 0)
            bytes
        } catch (failure: Throwable) {
            bytes.fill(0)
            throw failure
        }
    } catch (_: Exception) {
        null
    }
}
