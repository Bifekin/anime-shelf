package com.animeshelf.app;

import org.w3c.dom.*;
import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;
import org.xml.sax.helpers.DefaultHandler;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import javax.xml.parsers.*;
import javax.xml.transform.*;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;

/** Namespace-aware codec. A parse failure is never treated as an empty document. */
public final class XmpCodec {
    public static final String DC = "http://purl.org/dc/elements/1.1/";
    public static final String XMP = "http://ns.adobe.com/xap/1.0/";
    public static final String RDF = "http://www.w3.org/1999/02/22-rdf-syntax-ns#";
    public static final String FSTOP = "http://www.fstopapp.com/xmp/";
    private static final String SHELF = "https://animeshelf.app/xmp/1.0/";
    private static final String X_NS = "adobe:ns:meta/";
    private static final String XMLNS = "http://www.w3.org/2000/xmlns/";
    private static final String FSTOP_LEGACY_1 = "http://www.fstopapp.com/";
    private static final String FSTOP_LEGACY_2 = "http://ns.fstopapp.com/";
    private static final String[] FSTOP_NAMESPACES = {FSTOP, FSTOP_LEGACY_1, FSTOP_LEGACY_2};
    private static final String XPACKET_BEGIN = "<?xpacket begin=\"\ufeff\" id=\"W5M0MpCehiHzreSzNTczkc9d\"?>";
    private static final String XPACKET_END = "<?xpacket end=\"w\"?>";

    private static final byte[] DOCTYPE_BYTES = "<!DOCTYPE".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] ENTITY_BYTES = "<!ENTITY".getBytes(StandardCharsets.US_ASCII);

    public static class Data {
        public final LinkedHashSet<String> tags = new LinkedHashSet<>();
        public boolean tagsPresent;
        private boolean tagsCleared;
        private boolean unreadableTags;
        private boolean nestedSubject;
        // A readable subset is useful for inspection, never for replacing a library's tags.
        public boolean hasUnreadableTags() { return unreadableTags; }
        public Data requireCompleteTags() throws IncompleteTags {
            if (unreadableTags) throw new IncompleteTags();
            return this;
        }
        public boolean updatesTags() { return !unreadableTags && (tagsPresent || tagsCleared || !tags.isEmpty()); }
        public Integer rating;
        public Boolean favorite;
        public boolean hasUnknownFields;
        // Only host names from explicit attribution fields, never the original link.
        public final java.util.Set<String> sourceHosts=new java.util.LinkedHashSet<>();
    }

    private static final ThreadLocal<SAXParser> SAX_PARSER = new ThreadLocal<>();
    private static final ThreadLocal<Transformer> DOM_TRANSFORMER = new ThreadLocal<>();

    private static SAXParser newSaxParser() throws Exception {
        SAXParserFactory f = SAXParserFactory.newInstance();
        f.setNamespaceAware(true);
        try { f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true); } catch (Exception ignored) {}
        try { f.setFeature("http://xml.org/sax/features/external-general-entities", false); } catch (Exception ignored) {}
        try { f.setFeature("http://xml.org/sax/features/external-parameter-entities", false); } catch (Exception ignored) {}
        return f.newSAXParser();
    }

    private static SAXParser saxParser() throws Exception {
        SAXParser p = SAX_PARSER.get();
        if (p == null) {
            p = newSaxParser();
            SAX_PARSER.set(p);
            return p;
        }
        try {
            p.reset();
            return p;
        } catch (UnsupportedOperationException unsupported) {
            p = newSaxParser();
            SAX_PARSER.set(p);
            return p;
        }
    }

    private static DocumentBuilder newDocumentBuilder() throws Exception {
        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        f.setNamespaceAware(true);
        try { f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true); } catch (ParserConfigurationException ignored) {}
        try { f.setFeature("http://xml.org/sax/features/external-general-entities", false); } catch (ParserConfigurationException ignored) {}
        try { f.setFeature("http://xml.org/sax/features/external-parameter-entities", false); } catch (ParserConfigurationException ignored) {}
        f.setExpandEntityReferences(false);
        return f.newDocumentBuilder();
    }

    private static DocumentBuilder documentBuilder() throws Exception {
        // Android's DOM reset can disable namespace awareness on the next packet.
        // Only packets with extension fields use this path. Keep the SAX fast path independent.
        DocumentBuilder b = newDocumentBuilder();
        b.setEntityResolver((publicId, systemId) -> { throw new SAXException("不允许外部实体"); });
        b.setErrorHandler(new DefaultHandler() {
            @Override public void error(SAXParseException e) throws SAXException { throw e; }
            @Override public void fatalError(SAXParseException e) throws SAXException { throw e; }
        });
        return b;
    }

    private static Transformer newTransformer() throws Exception {
        return TransformerFactory.newInstance().newTransformer();
    }

    private static Transformer transformer() throws Exception {
        Transformer t = DOM_TRANSFORMER.get();
        if (t == null) {
            t = newTransformer();
            DOM_TRANSFORMER.set(t);
        } else {
            try {
                t.reset();
            } catch (UnsupportedOperationException unsupported) {
                t = newTransformer();
                DOM_TRANSFORMER.set(t);
            }
        }
        t.setOutputProperty(OutputKeys.ENCODING, "UTF-8");
        t.setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "yes");
        // Preserve existing whitespace and mixed content when reusing an external DOM.
        t.setOutputProperty(OutputKeys.INDENT, "no");
        return t;
    }

    private static void rejectDoctypeOrEntity(byte[] bytes) throws IOException {
        if (bytes == null || bytes.length == 0) return;
        int docMatched = 0;
        int entMatched = 0;
        for (byte rawByte : bytes) {
            int b = rawByte & 0xFF;
            if (b == 0) continue; // Ignore NUL bytes (matches UTF-16 encodings too)
            if (b >= 'a' && b <= 'z') b -= 32;
            docMatched = advanceMatch(DOCTYPE_BYTES, docMatched, b);
            if (docMatched == DOCTYPE_BYTES.length) throw new IOException("XMP 不允许 DTD 或实体声明");
            entMatched = advanceMatch(ENTITY_BYTES, entMatched, b);
            if (entMatched == ENTITY_BYTES.length) throw new IOException("XMP 不允许 DTD 或实体声明");
        }
    }

    private static int advanceMatch(byte[] target, int matched, int upperByte) {
        if (upperByte == target[matched]) return matched + 1;
        return upperByte == target[0] ? 1 : 0;
    }

    public static Document parse(byte[] bytes) throws Exception {
        rejectDoctypeOrEntity(bytes);
        DocumentBuilder b = documentBuilder();
        Document d = b.parse(new ByteArrayInputStream(bytes));
        int depth = 0;
        for (Node node = d.getDocumentElement(); node != null;) {
            if (node.hasChildNodes()) {
                if (++depth > 128) throw new IOException("XMP 嵌套层级过深");
                node = node.getFirstChild();
            } else {
                while (node != null && node.getNextSibling() == null) { node = node.getParentNode(); depth--; }
                if (node != null) node = node.getNextSibling();
            }
        }
        if (d.getElementsByTagNameNS(RDF, "RDF").getLength() == 0)
            throw new IOException("文件不是有效的 XMP，已保留原文件");
        return d;
    }

    public static final class IncompleteTags extends IOException {
        public static final String MESSAGE = "XMP 标签无法完整读取，已保留原件和图库标注。请先用外部编辑器核对标签。";
        private IncompleteTags() { super(MESSAGE); }
    }

    /** Use this for whole-record operations that would acknowledge or replace all tags. */
    public static Data readForSync(byte[] bytes) throws Exception {
        return read(bytes).requireCompleteTags();
    }

    public static Data read(byte[] bytes) throws Exception {
        rejectDoctypeOrEntity(bytes);
        XmpSaxHandler handler = new XmpSaxHandler();
        saxParser().parse(new ByteArrayInputStream(bytes), handler);
        if (!handler.hasRdf)
            throw new IOException("文件不是有效的 XMP，已保留原文件");
        Data out = handler.out;
        out.hasUnknownFields = handler.hasUnknownFields;
        String rating = handler.ratingAttr != null ? handler.ratingAttr : handler.ratingElem;
        if (rating != null) {
            double r = Double.parseDouble(rating.trim());
            if (!Double.isFinite(r) || r < -1 || r > 5) throw new IOException("XMP 评分无效");
            out.rating = (int) Math.max(0, Math.round(r));
        }
        for (int i = 0; i < FSTOP_NAMESPACES.length; i++) {
            String fav = handler.favAttr[i] != null ? handler.favAttr[i] : handler.favElem[i];
            if (fav != null) {
                String normalized = fav.trim().toLowerCase(Locale.ROOT);
                if ("true".equals(normalized) || "1".equals(normalized) || "yes".equals(normalized)) {
                    out.favorite = Boolean.TRUE;
                } else if ("false".equals(normalized) || "0".equals(normalized) || "no".equals(normalized)) {
                    out.favorite = Boolean.FALSE;
                } else {
                    throw new IOException("XMP 收藏字段无效");
                }
                break;
            }
        }
        return out;
    }

    /**
     * Returns true iff raw is a valid XMP containing no tags, rating == 0 (or absent),
     * favorite == false (or absent), and no third-party/unknown XMP fields.
     * Corrupt or unreadable XML returns false so it is never deleted automatically.
     */
    public static boolean isEmptyShell(byte[] raw) {
        if (raw == null || raw.length == 0) return false;
        try {
            Data data = read(raw);
            if (data.hasUnknownFields) return false;
            if (!data.tags.isEmpty()) return false;
            if (data.rating != null && data.rating != 0) return false;
            if (Boolean.TRUE.equals(data.favorite)) return false;
            return true;
        } catch (Exception unreadableOrMalformed) {
            return false;
        }
    }

    private static int favoriteNamespaceIndex(String ns) {
        if (FSTOP.equals(ns)) return 0;
        if (FSTOP_LEGACY_1.equals(ns)) return 1;
        if (FSTOP_LEGACY_2.equals(ns)) return 2;
        return -1;
    }

    private static boolean isXmlnsAttr(String uri, String qName) {
        return XMLNS.equals(uri) || "xmlns".equals(qName) || (qName != null && qName.startsWith("xmlns:"));
    }

    private static boolean hasNonXmlnsAttr(Attributes attrs) {
        for (int i = 0, n = attrs.getLength(); i < n; i++) {
            if (!isXmlnsAttr(attrs.getURI(i), attrs.getQName(i))) return true;
        }
        return false;
    }

    /** A parser safety limit is not evidence of a malformed file. */
    public static final class DepthLimit extends SAXException {
        DepthLimit() { super("XMP 嵌套层级过深"); }
    }

    /** Shared literal selection for the streaming reader and the two DOM write checks.
     * Levels are relative to the outer rdf:li. Qualifier descendants never supply text. */
    private static final class TagLiteral {
        private final StringBuilder text = new StringBuilder();
        private static final int NEED_VALUE = -1, FINISHED = -2;
        private int textLevel;
        private boolean wrapped, invalid, requiresValue;

        void begin(boolean indirect, String parseType) {
            text.setLength(0);
            textLevel = 0;
            wrapped = false;
            requiresValue = parseType != null;
            invalid = indirect || requiresValue && !"Resource".equals(parseType);
        }

        void open(int level, String ns, String name, boolean indirect) {
            if (textLevel > 0) invalid = true; // An rdf:value containing XML is not a literal.
            if (level == 1) {
                boolean description = RDF.equals(ns) && "Description".equals(name);
                if (wrapped || description && (textLevel != 0 || indirect)) invalid = true;
                wrapped = description;
                if (textLevel == 0) {
                    if (text.length() > 0 && !text.toString().trim().isEmpty()) invalid = true;
                    text.setLength(0);
                    textLevel = NEED_VALUE;
                }
            }
            if (level == (wrapped ? 2 : 1) && RDF.equals(ns) && "value".equals(name)) {
                if (textLevel != NEED_VALUE || indirect) invalid = true;
                textLevel = level;
            }
        }

        void close(int level) {
            if (level == textLevel) textLevel = FINISHED;
        }

        boolean container(int level) { return level == 0 || wrapped && level == 1; }

        String label() {
            if (invalid || textLevel == NEED_VALUE || requiresValue && textLevel == 0) return null;
            String tag = text.toString().trim();
            return tag.isEmpty() ? null : tag;
        }

        private static boolean indirect(Element e) {
            return e.hasAttributeNS(RDF, "resource") || e.hasAttributeNS(RDF, "nodeID");
        }

        static String label(Element item) {
            TagLiteral literal = new TagLiteral();
            literal.begin(indirect(item), item.hasAttributeNS(RDF, "parseType") ? item.getAttributeNS(RDF, "parseType") : null);
            literal.visit(item, 0);
            return literal.label();
        }

        private void visit(Element node, int level) {
            for (Node n = node.getFirstChild(); n != null && !invalid; n = n.getNextSibling()) {
                if (n instanceof Element child) {
                    open(level + 1, n.getNamespaceURI(), n.getLocalName(),
                            indirect(child) || child.hasAttributeNS(RDF, "parseType"));
                    if (textLevel == level + 1 || wrapped && level == 0) visit(child, level + 1);
                    close(level + 1);
                } else if (n.getNodeType() == Node.TEXT_NODE || n.getNodeType() == Node.CDATA_SECTION_NODE) {
                    if (level == textLevel) text.append(n.getNodeValue());
                    else if (container(level) && isNonBlankText(n)) invalid = true;
                }
            }
        }
    }

    private static final class XmpSaxHandler extends DefaultHandler {
        private static final int CAPTURE_NONE = -1;
        private static final int CAPTURE_RATING = 0;
        private static final int CAPTURE_FAV_BASE = 1;

        final Data out = new Data();
        boolean hasRdf;
        boolean hasUnknownFields;
        String ratingAttr;
        String ratingElem;
        final String[] favAttr = new String[3];
        final String[] favElem = new String[3];

        private int depth;
        private int rdfDepth;
        private int descriptionCount;
        private int descriptionDepth;
        private int sourceDepth;
        private StringBuilder sourceText;
        private static boolean attribution(String ns,String name){
            return DC.equals(ns)&&"source".equals(name)
                    ||"http://ns.adobe.com/photoshop/1.0/".equals(ns)&&"Source".equals(name);
        }
        private void source(String text){
            if(text==null||text.length()>2048||out.sourceHosts.size()>=16)return;
            try{
                java.net.URI uri=new java.net.URI(text.trim());
                if(("https".equalsIgnoreCase(uri.getScheme())||"http".equalsIgnoreCase(uri.getScheme()))
                        &&uri.getRawUserInfo()==null&&uri.getHost()!=null)out.sourceHosts.add(uri.getHost());
            }catch(java.net.URISyntaxException ignored){}
        }
        private int subjectDepth;
        private int bagDepth;
        private int liDepth;
        private int captureTarget = CAPTURE_NONE;
        private int captureDepth;
        private final TagLiteral tag = new TagLiteral();
        private final StringBuilder fieldText = new StringBuilder();

        @Override
        public InputSource resolveEntity(String publicId, String systemId) throws SAXException {
            throw new SAXException("不允许外部实体");
        }

        @Override
        public void error(SAXParseException e) throws SAXException {
            throw e;
        }

        @Override
        public void fatalError(SAXParseException e) throws SAXException {
            throw e;
        }

        @Override
        public void processingInstruction(String target, String data) {
            if (!"xpacket".equals(target)) hasUnknownFields = true;
        }

        private void incomplete() {
            out.tagsPresent = true;
            out.unreadableTags = true;
            hasUnknownFields = true;
        }

        // A property attribute or numbered RDF member may carry a tag. Never
        // infer its value, or treat the remaining children as the complete list.
        private static boolean indirect(Attributes attrs) {
            for (int i = 0, count = attrs.getLength(); i < count; i++) {
                if (!RDF.equals(attrs.getURI(i))) continue;
                String key = attrs.getLocalName(i);
                if ("resource".equals(key) || "nodeID".equals(key) || "value".equals(key)
                        || "li".equals(key) || (key.length() > 1 && key.charAt(0) == '_'
                        && Character.isDigit(key.charAt(1)))) return true;
            }
            return false;
        }

        private void subjectElement(String ns, String local, Attributes attrs) {
            if (liDepth != 0) {
                hasUnknownFields = true;
                tag.open(depth - liDepth, ns, local, indirect(attrs) || attrs.getValue(RDF, "parseType") != null);
            } else if (depth == subjectDepth + 1 && RDF.equals(ns)
                    && ("Bag".equals(local) || "Seq".equals(local))) {
                bagDepth = depth;
                if (!"Bag".equals(local) || hasNonXmlnsAttr(attrs)) hasUnknownFields = true;
                if (indirect(attrs) || attrs.getValue(RDF, "parseType") != null) incomplete();
            } else if (bagDepth != 0 && depth == bagDepth + 1 && RDF.equals(ns) && "li".equals(local)) {
                liDepth = depth;
                if (attrs.getLength() == 0) {
                    tag.begin(false, null);
                } else {
                    if (hasNonXmlnsAttr(attrs)) hasUnknownFields = true;
                    tag.begin(indirect(attrs), attrs.getValue(RDF, "parseType"));
                }
            } else {
                incomplete();
            }
        }

        private static boolean nonBlank(char[] ch, int start, int length) {
            for (int i = start, end = start + length; i < end; i++) if (ch[i] > ' ') return true;
            return false;
        }

        @Override
        public void startElement(String uri, String localName, String qName, Attributes attrs) throws SAXException {
            if (++depth > 128) throw new DepthLimit();
            String ns = uri == null ? "" : uri;
            String local = (localName == null || localName.isEmpty()) ? qName : localName;

            if (subjectDepth != 0) {
                subjectElement(ns, local, attrs);
                return;
            }
            // Only direct properties of the media description belong to the image.
            // A nested resource can have its own subject, rating and clear marker.
            if (descriptionDepth != 0 && depth > descriptionDepth + 1) {
                hasUnknownFields = true;
                if (DC.equals(ns) && "subject".equals(local)) out.nestedSubject = true;
                return;
            }
            if (X_NS.equals(ns) && "xmpmeta".equals(local)) {
                for (int i = 0, n = attrs.getLength(); i < n; i++) {
                    String aUri = attrs.getURI(i);
                    String aQName = attrs.getQName(i);
                    if (isXmlnsAttr(aUri, aQName)) continue;
                    String aLocal = attrs.getLocalName(i);
                    if (!(X_NS.equals(aUri) && "xmptk".equals(aLocal))) {
                        hasUnknownFields = true;
                    }
                }
                return;
            }
            if (RDF.equals(ns) && "RDF".equals(local)) {
                if (rdfDepth == 0) rdfDepth = depth;
                hasRdf = true;
                if (hasNonXmlnsAttr(attrs)) hasUnknownFields = true;
                return;
            }
            if (RDF.equals(ns) && "Description".equals(local)) {
                if (rdfDepth == 0 || depth != rdfDepth + 1) {
                    hasUnknownFields = true;
                    return;
                }
                descriptionCount++;
                descriptionDepth = depth;
                if (descriptionCount > 1) hasUnknownFields = true;
                for (int i = 0, n = attrs.getLength(); i < n; i++) {
                    String aUri = attrs.getURI(i);
                    String aQName = attrs.getQName(i);
                    if (isXmlnsAttr(aUri, aQName)) continue;
                    String aLocal = attrs.getLocalName(i);
                    String aVal = attrs.getValue(i);
                    if(attribution(aUri,aLocal))source(aVal);
                    if (DC.equals(aUri) && "subject".equals(aLocal)) {
                        incomplete();
                    } else if (RDF.equals(aUri) && "about".equals(aLocal)) {
                        if (aVal != null && !aVal.isEmpty()) hasUnknownFields = true;
                    } else if (SHELF.equals(aUri) && "tagsCleared".equals(aLocal) && "1".equals(aVal)) {
                        out.tagsCleared = true;
                    } else if (XMP.equals(aUri) && "Rating".equals(aLocal)) {
                        if (ratingAttr == null) ratingAttr = aVal;
                    } else if ("favorite".equals(aLocal)) {
                        int favIdx = favoriteNamespaceIndex(aUri);
                        if (favIdx >= 0) {
                            if (favAttr[favIdx] == null) favAttr[favIdx] = aVal;
                        } else {
                            hasUnknownFields = true;
                        }
                    } else {
                        hasUnknownFields = true;
                    }
                }
                return;
            }
            if(descriptionDepth>0&&attribution(ns,local)){
                hasUnknownFields=true;
                sourceDepth=depth;
                sourceText=new StringBuilder();
                source(attrs.getValue(RDF,"resource"));
            }
            if (DC.equals(ns) && "subject".equals(local)) {
                if (descriptionDepth == 0) {
                    incomplete();
                    return;
                }
                out.tagsPresent = true;
                subjectDepth = depth;
                if (hasNonXmlnsAttr(attrs)) hasUnknownFields = true;
                if (indirect(attrs) || attrs.getValue(RDF, "parseType") != null) incomplete();
                return;
            }
            if (XMP.equals(ns) && "Rating".equals(local)) {
                if (ratingElem == null && captureTarget == CAPTURE_NONE) {
                    captureTarget = CAPTURE_RATING;
                    captureDepth = depth;
                    fieldText.setLength(0);
                }
                if (hasNonXmlnsAttr(attrs)) hasUnknownFields = true;
                return;
            }
            if ("favorite".equals(local)) {
                int favIdx = favoriteNamespaceIndex(ns);
                if (favIdx >= 0) {
                    if (favElem[favIdx] == null && captureTarget == CAPTURE_NONE) {
                        captureTarget = CAPTURE_FAV_BASE + favIdx;
                        captureDepth = depth;
                        fieldText.setLength(0);
                    }
                    if (hasNonXmlnsAttr(attrs)) hasUnknownFields = true;
                    return;
                }
            }
            hasUnknownFields = true;
        }

        @Override
        public void characters(char[] ch, int start, int length) {
            if(sourceText!=null){
                if(length>2048-sourceText.length())sourceText=null;
                else sourceText.append(ch,start,length);
            }
            if (subjectDepth != 0) {
                int level = depth - liDepth;
                if (liDepth != 0 && tag.textLevel == level) tag.text.append(ch, start, length);
                else if (liDepth == 0 || tag.container(level)) {
                    if (nonBlank(ch, start, length)) incomplete();
                }
                return;
            }
            if (captureTarget != CAPTURE_NONE) fieldText.append(ch, start, length);
        }

        @Override
        public void endElement(String uri, String localName, String qName) {
            if(depth==sourceDepth){
                if(sourceText!=null)source(sourceText.toString());
                sourceText=null;
                sourceDepth=0;
            }
            if (subjectDepth != 0) {
                if (liDepth == depth) {
                    String label = tag.label();
                    if (label == null) incomplete();
                    else out.tags.add(label);
                    liDepth = 0;
                } else if (liDepth != 0) tag.close(depth - liDepth);
                else if (bagDepth == depth) bagDepth = 0;
                else if (subjectDepth == depth) subjectDepth = 0;
                depth--;
                return;
            }
            if (captureTarget != CAPTURE_NONE && depth == captureDepth) {
                if (captureTarget == CAPTURE_RATING) {
                    ratingElem = fieldText.toString();
                } else {
                    favElem[captureTarget - CAPTURE_FAV_BASE] = fieldText.toString();
                }
                fieldText.setLength(0);
                captureTarget = CAPTURE_NONE;
            }
            if (depth == descriptionDepth) descriptionDepth = 0;
            if (depth == rdfDepth) rdfDepth = 0;
            depth--;
        }
    }

    /** Strips characters forbidden by XML 1.0 (control chars, lone surrogates, 0xFFFE/0xFFFF). */
    public static String sanitizeXml10(String input) {
        if (input == null || input.isEmpty()) return "";
        int len = input.length();
        StringBuilder sb = null;
        for (int i = 0; i < len; i++) {
            char c = input.charAt(i);
            boolean valid;
            if (c >= 0x20 && c <= 0xD7FF) {
                valid = true;
            } else if (c == 0x09 || c == 0x0A || c == 0x0D) {
                valid = true;
            } else if (c >= 0xE000 && c <= 0xFFFD) {
                valid = true;
            } else if (Character.isHighSurrogate(c) && i + 1 < len && Character.isLowSurrogate(input.charAt(i + 1))) {
                if (sb != null) {
                    sb.append(c);
                    sb.append(input.charAt(i + 1));
                }
                i++;
                continue;
            } else {
                valid = false;
            }
            if (valid) {
                if (sb != null) sb.append(c);
            } else if (sb == null) {
                sb = new StringBuilder(len);
                sb.append(input, 0, i);
            }
        }
        return sb == null ? input : sb.toString();
    }

    private static LinkedHashSet<String> cleanTags(Collection<String> tags) {
        LinkedHashSet<String> cleaned = new LinkedHashSet<>();
        if (tags == null) return cleaned;
        for (String tag : tags) {
            if (tag == null) continue;
            String safe = sanitizeXml10(tag).trim();
            if (!safe.isEmpty()) cleaned.add(safe);
        }
        return cleaned;
    }

    private static void appendXmlEscaped(StringBuilder sb, String s) {
        for (int i = 0, len = s.length(); i < len; i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&': sb.append("&amp;"); break;
                case '<': sb.append("&lt;"); break;
                case '>': sb.append("&gt;"); break;
                case '"': sb.append("&quot;"); break;
                case '\'': sb.append("&apos;"); break;
                default: sb.append(c); break;
            }
        }
    }

    /**
     * Fast template writer aligned byte-for-byte with F-Stop / Exiv2 XMP output.
     * Emits explicit xmlns declarations, standalone xpacket lines, and omits dc:subject when empty.
     */
    public static byte[] writeFast(Collection<String> tags, int rating, boolean favorite) {
        LinkedHashSet<String> cleaned = cleanTags(tags);
        int clamped = Math.max(0, Math.min(5, rating));
        StringBuilder sb = new StringBuilder(384 + cleaned.size() * 32);
        sb.append(XPACKET_BEGIN).append('\n');
        sb.append("<x:xmpmeta xmlns:x=\"").append(X_NS).append("\" x:xmptk=\"XMP Core 4.4.0-Exiv2\">\n");
        sb.append(" <rdf:RDF xmlns:rdf=\"").append(RDF).append("\">\n");
        sb.append("  <rdf:Description rdf:about=\"\"\n");
        sb.append("    xmlns:xmp=\"").append(XMP).append("\"\n");
        sb.append("    xmlns:dc=\"").append(DC).append("\"\n");
        sb.append("    xmlns:fstop=\"").append(FSTOP).append("\"\n");
        sb.append("   xmp:Rating=\"").append(clamped).append("\"\n");
        sb.append("   fstop:favorite=\"").append(favorite ? "1" : "0").append('"');
        if (cleaned.isEmpty()) {
            // Omit dc:subject for interoperability, but distinguish an intentional clear from a partial edit.
            sb.append(" xmlns:ashelf=\"").append(SHELF).append("\" ashelf:tagsCleared=\"1\"/>\n");
        } else {
            sb.append(">\n");
            sb.append("   <dc:subject>\n");
            sb.append("    <rdf:Bag>\n");
            for (String tag : cleaned) {
                sb.append("     <rdf:li>");
                appendXmlEscaped(sb, tag);
                sb.append("</rdf:li>\n");
            }
            sb.append("    </rdf:Bag>\n");
            sb.append("   </dc:subject>\n");
            sb.append("  </rdf:Description>\n");
        }
        sb.append(" </rdf:RDF>\n");
        sb.append("</x:xmpmeta>\n");
        sb.append(XPACKET_END);
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    /** A writer that also stores a complete library-side snapshot cannot accept a partial tag list. */
    public static byte[] writeForSync(byte[] original, Collection<String> tags, int rating, boolean favorite) throws Exception {
        return write(original, original == null ? null : readForSync(original), tags, rating, favorite);
    }

    public static byte[] write(byte[] original, Collection<String> tags, int rating, boolean favorite) throws Exception {
        return write(original, null, tags, rating, favorite);
    }

    public static byte[] write(byte[] original, Data parsedOriginal, Collection<String> tags, int rating, boolean favorite) throws Exception {
        if (original == null) {
            return writeFast(tags, rating, favorite);
        }
        Data info = parsedOriginal != null ? parsedOriginal : read(original);
        if (!info.hasUnknownFields) {
            return writeFast(tags, rating, favorite);
        }
        return writeDomPreservingUnknowns(original, info, tags, rating, favorite);
    }

    /** A valid packet cannot represent this edit without losing third-party data. */
    public static final class ExtensionConflict extends IOException {
        private ExtensionConflict() {
            super("无法安全保留 XMP 扩展字段，已保留原件。请保留带附加信息的标签，或先核对外部文件。");
        }
    }

    private static boolean is(Node n, String ns, String local) {
        return n != null && ns.equals(n.getNamespaceURI()) && local.equals(n.getLocalName());
    }

    // Only change membership in an unambiguous bag. Never transplant qualifiers by position.
    private static void updateSubject(Document d, Element desc, Set<String> wanted) throws ExtensionConflict {
        NodeList subjects = d.getElementsByTagNameNS(DC, "subject");
        if (subjects.getLength() > 1 || desc.hasAttributeNS(DC, "subject")) throw new ExtensionConflict();
        Element subject = (Element) subjects.item(0);
        if (subject == null) {
            subject = d.createElementNS(DC, qualified(desc, "dc", DC, "subject"));
            desc.appendChild(subject);
        } else if (!isDescription(subject.getParentNode())) {
            throw new ExtensionConflict();
        }

        Element bag = null;
        boolean keepContainer = hasMetadata(subject);
        for (Node child = subject.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child instanceof Element element) {
                if (bag != null || !is(element, RDF, "Bag")) throw new ExtensionConflict();
                bag = element;
            } else if (isNonBlankText(child)) {
                throw new ExtensionConflict();
            } else if (child.getNodeType() != Node.TEXT_NODE) {
                keepContainer = true;
            }
        }
        if (bag == null) {
            bag = d.createElementNS(RDF, qualified(subject, "rdf", RDF, "Bag"));
            subject.appendChild(bag);
        }
        Set<String> additions = new LinkedHashSet<>(wanted);
        for (Node child = bag.getFirstChild(); child != null;) {
            Node next = child.getNextSibling();
            if (is(child, RDF, "li")) {
                String tag = TagLiteral.label((Element) child);
                if (tag == null) throw new ExtensionConflict();
                if (wanted.contains(tag)) {
                    additions.remove(tag);
                } else {
                    // A deleted tag cannot donate its language or role to another name.
                    // The final extension comparison also guards nested and non-tag fields.
                    if (hasMetadata(child)) throw new ExtensionConflict();
                    bag.removeChild(child);
                }
            } else if (child instanceof Element || isNonBlankText(child)) {
                throw new ExtensionConflict();
            } else if (child.getNodeType() != Node.TEXT_NODE) {
                keepContainer = true;
            }
            child = next;
        }
        if (!additions.isEmpty()) {
            String name = qualified(bag, "rdf", RDF, "li");
            for (String tag : additions) {
                Element li = d.createElementNS(RDF, name);
                li.setTextContent(tag);
                bag.appendChild(li);
            }
        }
        if (wanted.isEmpty() && !keepContainer && !hasMetadata(bag))
            subject.getParentNode().removeChild(subject);
    }

    private static boolean isNonBlankText(Node n) {
        return (n.getNodeType() == Node.TEXT_NODE || n.getNodeType() == Node.CDATA_SECTION_NODE)
                && !n.getNodeValue().trim().isEmpty();
    }

    private static boolean hasMetadata(Node n) {
        NamedNodeMap attrs = n.getAttributes();
        for (int i = 0; i < attrs.getLength(); i++) {
            Node attr = attrs.item(i);
            if (!isXmlnsAttr(attr.getNamespaceURI(), attr.getNodeName())) return true;
        }
        return false;
    }

    private static byte[] writeDomPreservingUnknowns(byte[] original, Data info, Collection<String> tags,
                                                     int rating, boolean favorite) throws Exception {
        Document d = parse(original);
        NodeList descriptions = d.getElementsByTagNameNS(RDF, "Description");
        Element desc = (Element) descriptions.item(0);
        if (!isDescription(desc)) throw new ExtensionConflict();

        List<String> before = extensionFields(d);
        LinkedHashSet<String> cleaned = cleanTags(tags);
        // dc:subject is an unordered set to the library. A rating-only edit, including
        // a different database sort order, must not re-create any of its XML nodes.
        if (!cleaned.equals(info.tags)) {
            if (info.hasUnreadableTags()) throw new IncompleteTags();
            updateSubject(d, desc, cleaned);
        }
        clearManagedFields(descriptions);
        int clamped = Math.max(0, Math.min(5, rating));
        desc.setAttributeNS(XMP, qualified(desc, "xmp", XMP, "Rating"), Integer.toString(clamped));
        desc.setAttributeNS(FSTOP, qualified(desc, "fstop", FSTOP, "favorite"), favorite ? "1" : "0");
        // A rating edit must not turn a nested-only subject into an explicit media clear.
        boolean writeTags = !info.hasUnreadableTags()
                && (!info.nestedSubject || info.updatesTags() || !cleaned.isEmpty());
        if (cleaned.isEmpty() && writeTags)
            desc.setAttributeNS(SHELF, qualified(desc, "ashelf", SHELF, "tagsCleared"), "1");

        // Remove all existing xpacket PIs; we emit clean standalone packet envelope lines around serialized XML.
        for (Node n = d.getFirstChild(); n != null;) {
            Node next = n.getNextSibling();
            if (n.getNodeType() == Node.PROCESSING_INSTRUCTION_NODE && "xpacket".equals(n.getNodeName())) {
                d.removeChild(n);
            }
            n = next;
        }

        Element root = d.getDocumentElement();
        if (is(root, X_NS, "xmpmeta"))
            root.setAttributeNS(X_NS, qualified(root, "x", X_NS, "xmptk"), "XMP Core 4.4.0-Exiv2");

        StringWriter sw = new StringWriter(512);
        transformer().transform(new DOMSource(d), new StreamResult(sw));
        String body = sw.toString().trim();
        String wrapped = XPACKET_BEGIN + "\n" + body + "\n" + XPACKET_END;
        byte[] result = wrapped.getBytes(StandardCharsets.UTF_8);
        // Verify the serialized bytes, before any caller can publish them or record a receipt.
        Data actual = read(result);
        if (!cleaned.equals(actual.tags) || actual.hasUnreadableTags() != info.hasUnreadableTags()
                || actual.updatesTags() != writeTags
                || !Objects.equals(actual.rating, clamped)
                || !Objects.equals(actual.favorite, favorite)
                || !before.equals(extensionFields(parse(result)))) throw new ExtensionConflict();
        return result;
    }

    /** Compare extension fields by namespace, tree structure and value, independent of prefix choice. */
    public static boolean preservesExtensions(byte[] original, byte[] replacement) throws Exception {
        if (Arrays.equals(original, replacement)) return true;
        return extensionFields(parse(original)).equals(extensionFields(parse(replacement)));
    }

    private static List<String> extensionFields(Document document) {
        List<String> fields = new ArrayList<>();
        collectExtensions(document, fields);
        return fields;
    }

    private static boolean managed(String ns, String name) {
        return XMP.equals(ns) && "Rating".equals(name) || SHELF.equals(ns) && "tagsCleared".equals(name)
                || "favorite".equals(name) && favoriteNamespaceIndex(ns) >= 0;
    }

    private static boolean tagBag(Node n) {
        return (is(n, RDF, "Bag") || is(n, RDF, "Seq")) && is(n.getParentNode(), DC, "subject")
                && isDescription(n.getParentNode().getParentNode());
    }

    private static boolean tagItem(Node node) {
        return is(node, RDF, "li") && tagBag(node.getParentNode());
    }

    private static void collectExtensions(Node node, List<String> fields) {
        for (Node child=node.getFirstChild(); child!=null; child=child.getNextSibling()) {
            String ns=child.getNamespaceURI(), name=child.getLocalName();
            if (child instanceof Element element) {
                boolean desc = isDescription(element);
                boolean packet = is(element, X_NS, "xmpmeta") && node instanceof Document;
                boolean subject = is(element, DC, "subject") && isDescription(node);
                boolean wrapper = subject || managed(ns, name) && isDescription(node)
                        || tagBag(element) || tagItem(element);
                int start = fields.size();
                if (!wrapper) fields.add("<"+ns+"#"+name);
                NamedNodeMap attrs=element.getAttributes();
                TreeMap<String,String> ordered=null;
                for(int i=0;i<attrs.getLength();i++){
                    Node a=attrs.item(i);
                    String uri=a.getNamespaceURI(), local=a.getLocalName();
                    if(isXmlnsAttr(uri,a.getNodeName()) || desc && managed(uri,local)
                            || packet && X_NS.equals(uri) && "xmptk".equals(local))continue;
                    if (ordered==null) ordered=new TreeMap<>();
                    ordered.put("@"+uri+"#"+local,a.getNodeValue());
                }
                if (ordered!=null) ordered.forEach((k,v)->{fields.add(k);fields.add(v);});
                collectExtensions(child,fields);
                // Ignore plain managed fields. For a qualified item its owner is part
                // of the extension, even when both packets contain identical attributes.
                if (wrapper) {
                    if (fields.size() == start) continue;
                    fields.add(start, "<" + ns + "#" + name);
                    if (tagItem(element)) {
                        String label = TagLiteral.label(element);
                        fields.add(start + 1, label == null ? "unreadable" : "tag=" + label);
                    }
                }
                fields.add(">");
            } else if (isNonBlankText(child)) {
                if (!(managed(node.getNamespaceURI(), node.getLocalName()) && isDescription(node.getParentNode()))
                        && !tagItem(node))
                    fields.add("="+child.getNodeValue());
            } else if(child.getNodeType()==Node.PROCESSING_INSTRUCTION_NODE && !"xpacket".equals(child.getNodeName())) {
                fields.add("?"+child.getNodeName());
                fields.add(child.getNodeValue());
            }
        }
    }

    // XMP producers can use arbitrary prefixes. Never rebind one already used by the template.
    private static String qualified(Element scope, String preferred, String uri, String local) {
        String prefix = preferred;
        for (int suffix = 1; ; suffix++) {
            String bound = scope.lookupNamespaceURI(prefix);
            if (bound == null) scope.setAttributeNS(XMLNS, "xmlns:" + prefix, uri);
            if (bound == null || uri.equals(bound)) return prefix + ":" + local;
            prefix = preferred + suffix;
        }
    }

    private static boolean isDescription(Node node) {
        if (!is(node, RDF, "Description") || !is(node.getParentNode(), RDF, "RDF")) return false;
        // Qualifiers can contain a complete RDF fragment of their own.
        for (Node n = node.getParentNode().getParentNode(); n != null; n = n.getParentNode()) {
            if (is(n, RDF, "RDF") || is(n, DC, "subject")) return false;
        }
        return true;
    }

    // Rating and favorite on a nested resource (e.g. a qualified tag) are not file fields.
    private static void clearManagedFields(NodeList descriptions) {
        for (int i = descriptions.getLength() - 1; i >= 0; i--) {
            Element desc = (Element) descriptions.item(i);
            if (!isDescription(desc)) continue;
            desc.removeAttributeNS(XMP, "Rating");
            desc.removeAttributeNS(SHELF, "tagsCleared");
            for (String ns : FSTOP_NAMESPACES) desc.removeAttributeNS(ns, "favorite");
            for (Node node = desc.getFirstChild(); node != null;) {
                Node next = node.getNextSibling();
                if (managed(node.getNamespaceURI(), node.getLocalName())) desc.removeChild(node);
                node = next;
            }
        }
    }
}
