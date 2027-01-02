package org.odk.collect.android.recordwork;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import javax.xml.XMLConstants;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Identical narrow XML/attachment reconciliation on both platforms.
 * Securely parsed, exact trusted target and one candidate serialized
 * instance only. Never interprets an attachment as a path or grants rights.
 */
final class ExplicitNewImageXmlReferenceProfile {
    private static final String XF = "http://www.w3.org/2002/xforms";
    static final int MAX_XML_BYTES = 8_388_608;
    private ExplicitNewImageXmlReferenceProfile() {}

    static boolean accepts(Document target, Document submitted, String imagePath, String filename,
                           String sourceInstance, String reservedInstance,
                           Map<String,String> scalarValues) {
        try {
            require(target != null && submitted != null && submitted.getDoctype() == null &&
                    scalarValues != null && ExplicitNewImageStaticProfile.accepts(target,imagePath,scalarValues.keySet()));
            require(filename != null && filename.matches("protected-[0-9a-f]{64}\\.(png|jpg)") &&
                    canonicalInstance(sourceInstance) && canonicalInstance(reservedInstance) &&
                    !sourceInstance.equals(reservedInstance));
            require(submitted.getElementsByTagName("*").getLength() <= 10000);
            Element actual = submitted.getDocumentElement();
            require(actual != null);
            for (Node n=submitted.getFirstChild();n!=null;n=n.getNextSibling())
                require(n == actual || n.getNodeType() == Node.TEXT_NODE && n.getNodeValue().trim().isEmpty());
            var instances = target.getElementsByTagNameNS(XF,"instance");
            require(instances.getLength() == 1);
            var templates = children((Element) instances.item(0));
            require(templates.size() == 1);
            Element template = templates.get(0);
            String rootPath = "/" + template.getLocalName();
            var binds = target.getElementsByTagNameNS(XF,"bind");
            Map<String,String> types = new HashMap<>();
            for (int i=0;i<binds.getLength();i++) {
                Element bind=(Element)binds.item(i);
                require(types.put(bind.getAttribute("nodeset"),bind.getAttribute("type")) == null);
            }
            Map<String,String> leaves = new HashMap<>();
            for (var entry:scalarValues.entrySet()) {
                String value=entry.getValue(), type=types.get(entry.getKey());
                require(value != null && !value.trim().isEmpty() && value.length() <= 16384 && !filename.equals(value));
                if ("int".equals(type) || "integer".equals(type)) {
                    require(value.matches("-?(0|[1-9][0-9]{0,9})") && Integer.toString(Integer.parseInt(value)).equals(value));
                } else require("string".equals(type));
                require(leaves.put(entry.getKey(),value)==null);
            }
            require(leaves.put(imagePath,filename)==null && "binary".equals(types.get(imagePath)));
            String instancePath=rootPath+"/meta/instanceID", deprecatedPath=rootPath+"/meta/deprecatedID";
            require("string".equals(types.get(instancePath)) && "string".equals(types.get(deprecatedPath)));
            require(leaves.put(instancePath,reservedInstance)==null && leaves.put(deprecatedPath,sourceInstance)==null);
            Set<String> seen=new HashSet<>();
            compare(template,actual,rootPath,rootPath,leaves,seen,0);
            return seen.equals(leaves.keySet());
        } catch (Exception rejected) {
            return false;
        }
    }

    private static void compare(Element template,Element actual,String path,String rootPath,
                                Map<String,String> leaves,Set<String> seen,int depth) {
        require(depth<=12 && template.getLocalName().equals(actual.getLocalName()) &&
                (actual.getNamespaceURI()==null || actual.getNamespaceURI().isEmpty()) &&
                (actual.getPrefix()==null || actual.getPrefix().isEmpty()));
        for (int i=0;i<actual.getAttributes().getLength();i++) {
            Node attr=actual.getAttributes().item(i);
            require(XMLConstants.XMLNS_ATTRIBUTE_NS_URI.equals(attr.getNamespaceURI()) ||
                    depth==0 && attr.getNamespaceURI()==null &&
                    ("id".equals(attr.getNodeName()) || "version".equals(attr.getNodeName())));
        }
        if (depth==0)
            require(template.getAttribute("id").equals(actual.getAttribute("id")) &&
                    template.getAttribute("version").equals(actual.getAttribute("version")));
        List<Element> expectedChildren=children(template), actualChildren=children(actual);
        require(expectedChildren.size()==actualChildren.size());
        // A blank target schema is mandatory; no default image, old scalar,
        // extra protocol metadata or hidden prefilled value may survive.
        if (expectedChildren.isEmpty()) {
            require(text(template).trim().isEmpty());
            String expected=leaves.get(path);
            if (path.startsWith(rootPath+"/meta/"))
                require(path.equals(rootPath+"/meta/instanceID") || path.equals(rootPath+"/meta/deprecatedID"));
            if (expected!=null) require(seen.add(path));
            require(text(actual).equals(expected==null?"":expected));
            return;
        }
        require(!leaves.containsKey(path) && text(template).trim().isEmpty() && text(actual).trim().isEmpty());
        if (path.equals(rootPath+"/meta")) require(expectedChildren.size()==2);
        Set<String> names=new HashSet<>();
        for (int i=0;i<expectedChildren.size();i++) {
            String name=expectedChildren.get(i).getLocalName();
            require(names.add(name));
            compare(expectedChildren.get(i),actualChildren.get(i),path+"/"+name,rootPath,leaves,seen,depth+1);
        }
    }

    private static List<Element> children(Element element) {
        var children=new ArrayList<Element>();
        for (Node n=element.getFirstChild();n!=null;n=n.getNextSibling()) {
            if (n.getNodeType()==Node.ELEMENT_NODE) children.add((Element)n);
            else require(n.getNodeType()==Node.TEXT_NODE || n.getNodeType()==Node.CDATA_SECTION_NODE);
        }
        return children;
    }
    private static String text(Element element) {
        var value=new StringBuilder();
        for (Node n=element.getFirstChild();n!=null;n=n.getNextSibling())
            if (n.getNodeType()==Node.TEXT_NODE || n.getNodeType()==Node.CDATA_SECTION_NODE) value.append(n.getNodeValue());
        return value.toString();
    }
    private static boolean canonicalInstance(String value) {
        if (value==null || !value.startsWith("uuid:")) return false;
        UUID uuid=UUID.fromString(value.substring(5));
        return !uuid.equals(new UUID(0,0)) && value.equals("uuid:"+uuid);
    }

    /** Evidence-only joint digest; not the existing multipart wire contract. */
    static String commitment(String inventorySha256,String xmlSha256,int xmlBytes) {
        try {
            require(inventorySha256.matches("[0-9a-f]{64}") && xmlSha256.matches("[0-9a-f]{64}") &&
                    xmlBytes>0 && xmlBytes<=MAX_XML_BYTES);
            MessageDigest digest=MessageDigest.getInstance("SHA-256");
            for (String field:new String[]{"DC_EXPLICIT_NEW_IMAGE_XML_REFERENCE_V1",inventorySha256,xmlSha256,
                    Integer.toString(xmlBytes)}) {
                byte[] bytes=field.getBytes(StandardCharsets.UTF_8);
                digest.update(ByteBuffer.allocate(4).putInt(bytes.length).array());
                digest.update(bytes);
            }
            var result=new StringBuilder(64);
            for (byte b:digest.digest()) {
                int n=b&255;
                result.append("0123456789abcdef".charAt(n>>>4)).append("0123456789abcdef".charAt(n&15));
            }
            return result.toString();
        } catch (Exception rejected) { throw new IllegalArgumentException("Invalid XML/image commitment",rejected); }
    }

    private static void require(boolean value) {
        if (!value) throw new IllegalArgumentException("Unsupported exact XML/image reference");
    }
}
