package org.odk.collect.android.recordwork;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import javax.xml.XMLConstants;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Identical narrow static profile on backend and Android. The caller must
 * securely parse the exact hash-pinned target XML before invoking this gate.
 * This does not parse historical answers or confer any operational rights.
 */
final class ExplicitNewImageStaticProfile {
    private static final String XF = "http://www.w3.org/2002/xforms";
    private static final String XHTML = "http://www.w3.org/1999/xhtml";
    private static final Pattern NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_.-]*");
    private static final Pattern PATH = Pattern.compile("/[A-Za-z_][A-Za-z0-9_.-]*(/[A-Za-z_][A-Za-z0-9_.-]*){1,11}");
    private static final Pattern IMAGE_PATH = Pattern.compile("/[A-Za-z_][A-Za-z0-9_.-]*(/[A-Za-z_][A-Za-z0-9_.-]*){1,2}");
    private static final List<String> SCALAR_TYPES = Arrays.asList("string", "int", "integer", "decimal", "date");
    private static final List<String> RESERVED = Arrays.asList("meta", "instanceid", "deprecatedid", "deviceid");

    private ExplicitNewImageStaticProfile() {}

    static boolean accepts(Document doc, String imagePath, Set<String> scalarPaths) {
        try {
            require(doc != null && doc.getDoctype() == null && doc.getElementsByTagName("*").getLength() <= 10000);
            require(isPath(imagePath, IMAGE_PATH) && !reserved(imagePath) &&
                    scalarPaths != null && !scalarPaths.isEmpty() && scalarPaths.size() <= 30);
            Set<String> expectedScalars = new HashSet<>(scalarPaths);
            require(expectedScalars.size() == scalarPaths.size());
            for (String p : expectedScalars)
                require(isPath(p, PATH) && !reserved(p) && !imagePath.equals(p));

            Element html = doc.getDocumentElement();
            require(is(html, XHTML, "html"));
            attributes(html);
            require(children(html).size() == 2 && containerTextBlank(html));
            Element head = unique(html, XHTML, "head");
            Element body = unique(html, XHTML, "body");
            attributes(head); attributes(body);
            require(children(head).size() == 2 && containerTextBlank(head));
            textLeaf(unique(head, XHTML, "title"));
            Element model = unique(head, XF, "model"); attributes(model);
            Element instance = unique(model, XF, "instance"); attributes(instance);
            require(children(instance).size() == 1 && containerTextBlank(instance) && containerTextBlank(model));
            Element data = children(instance).get(0);
            String dataNamespace = data.getNamespaceURI();
            require(dataNamespace == null || XF.equals(dataNamespace));
            attributes(data, "id", "version");
            require(nonBlankBounded(data.getAttribute("id")) && nonBlankBounded(data.getAttribute("version")));
            Map<String,Element> fields = new HashMap<>();
            scanData(data, "/" + data.getLocalName(), dataNamespace, 1, fields);
            Element image = fields.get(imagePath);
            require(image != null && children(image).isEmpty() && image.getTextContent().trim().isEmpty());

            Map<String,String> binds = new HashMap<>();
            for (Element element : children(model)) {
                if (is(element, XF, "instance")) continue;
                // Exact explicit type; no calculate/relevant/constraint,
                // nested bind, external instance, submission or action.
                require(is(element, XF, "bind") && children(element).isEmpty());
                attributes(element, "nodeset", "type");
                String path = element.getAttribute("nodeset");
                String type = element.getAttribute("type");
                require(isPath(path, PATH) && fields.containsKey(path) && children(fields.get(path)).isEmpty() &&
                        binds.put(path, type) == null);
                require(path.equals(imagePath) ? "binary".equals(type) : SCALAR_TYPES.contains(type));
            }
            require("binary".equals(binds.get(imagePath)));

            Set<String> inputs = new HashSet<>();
            Set<String> uploads = new HashSet<>();
            scanControls(body, fields, binds, imagePath, inputs, uploads, 1);
            require(uploads.size() == 1 && uploads.contains(imagePath) &&
                    inputs.containsAll(expectedScalars));
            for (String path : expectedScalars) require(SCALAR_TYPES.contains(binds.get(path)));
            return true;
        } catch (Exception rejected) {
            return false;
        }
    }

    private static void scanData(Element current, String path, String namespace, int depth,
                                 Map<String,Element> fields) {
        require(depth <= 12 && fields.size() < 10000 && current.getPrefix() == null &&
                java.util.Objects.equals(current.getNamespaceURI(), namespace) &&
                NAME.matcher(current.getLocalName()).matches() &&
                fields.put(path, current) == null);
        if (depth != 1) attributes(current);
        List<Element> children = children(current);
        if (!children.isEmpty()) require(containerTextBlank(current));
        for (Element child : children)
            scanData(child, path + "/" + child.getLocalName(), namespace, depth + 1, fields);
    }

    private static void scanControls(Element parent, Map<String,Element> fields, Map<String,String> binds,
                                     String imagePath, Set<String> inputs, Set<String> uploads, int depth) {
        require(depth <= 12 && containerTextBlank(parent));
        Set<String> notes = new HashSet<>();
        for (Element control : children(parent)) {
            require(XF.equals(control.getNamespaceURI()));
            String kind = control.getLocalName();
            switch (kind) {
                case "label":
                case "hint":
                    require(is(parent, XF, "group") && notes.add(kind));
                    textLeaf(control);
                    break;
                case "group":
                    attributes(control, "ref");
                    if (control.hasAttribute("ref")) {
                        String path = control.getAttribute("ref");
                        require(isPath(path, PATH) && fields.containsKey(path) && !children(fields.get(path)).isEmpty());
                    }
                    scanControls(control, fields, binds, imagePath, inputs, uploads, depth + 1);
                    break;
                case "input":
                    attributes(control, "ref");
                    String inputPath = control.getAttribute("ref");
                    require(isPath(inputPath, PATH) && fields.containsKey(inputPath) &&
                            SCALAR_TYPES.contains(binds.get(inputPath)) && inputs.add(inputPath) &&
                            !uploads.contains(inputPath) && !imagePath.equals(inputPath));
                    controlNotes(control);
                    break;
                case "upload":
                    attributes(control, "ref", "mediatype");
                    require(imagePath.equals(control.getAttribute("ref")) &&
                            "image/*".equals(control.getAttribute("mediatype")) &&
                            uploads.add(imagePath) && !inputs.contains(imagePath));
                    controlNotes(control);
                    break;
                default:
                    throw new IllegalArgumentException("Unsupported image form profile");
            }
        }
    }

    private static void controlNotes(Element control) {
        require(containerTextBlank(control));
        Set<String> kinds = new HashSet<>();
        for (Element child : children(control)) {
            require(XF.equals(child.getNamespaceURI()) &&
                    ("label".equals(child.getLocalName()) || "hint".equals(child.getLocalName())) &&
                    kinds.add(child.getLocalName()));
            textLeaf(child);
        }
        require(kinds.contains("label"));
    }

    private static boolean is(Element e, String namespace, String local) {
        return e != null && namespace.equals(e.getNamespaceURI()) && local.equals(e.getLocalName());
    }

    private static Element unique(Element parent, String namespace, String name) {
        Element found = null;
        for (Element child : children(parent)) {
            if (is(child, namespace, name)) {
                require(found == null);
                found = child;
            }
        }
        require(found != null);
        return found;
    }

    private static List<Element> children(Element parent) {
        List<Element> result = new ArrayList<>();
        for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element) result.add((Element) node);
            else require(node.getNodeType() == Node.TEXT_NODE || node.getNodeType() == Node.CDATA_SECTION_NODE);
        }
        return result;
    }

    private static boolean containerTextBlank(Element parent) {
        for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling())
            if (!(node instanceof Element) && !node.getNodeValue().trim().isEmpty()) return false;
        return true;
    }

    private static void textLeaf(Element e) {
        attributes(e); require(children(e).isEmpty());
    }

    private static void attributes(Element e, String... allowed) {
        for (int i=0; i<e.getAttributes().getLength(); i++) {
            Node attr = e.getAttributes().item(i);
            if (XMLConstants.XMLNS_ATTRIBUTE_NS_URI.equals(attr.getNamespaceURI())) continue;
            require(attr.getNamespaceURI() == null && Arrays.asList(allowed).contains(attr.getNodeName()));
        }
    }

    private static boolean reserved(String path) {
        for (String part : path.substring(1).split("/"))
            if (RESERVED.contains(part.toLowerCase(Locale.ROOT))) return true;
        return false;
    }

    private static boolean isPath(String path, Pattern pattern) {
        return path != null && path.length() <= 128 && pattern.matcher(path).matches();
    }

    private static boolean nonBlankBounded(String value) {
        return value != null && !value.trim().isEmpty() && value.length() <= 255;
    }

    private static void require(boolean value) {
        if (!value) throw new IllegalArgumentException("Unsupported image form profile");
    }
}
