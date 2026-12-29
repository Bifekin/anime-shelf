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
        public boolean updatesTags() { return tagsPresent || tagsCleared || !tags.isEmpty(); }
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
        t.setOutputProperty(OutputKeys.INDENT, "yes");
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
        private final StringBuilder liText = new StringBuilder();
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

        @Override
        public void startElement(String uri, String localName, String qName, Attributes attrs) throws SAXException {
            if (++depth > 128) throw new DepthLimit();
            String ns = uri == null ? "" : uri;
            String local = (localName == null || localName.isEmpty()) ? qName : localName;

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
                hasRdf = true;
                if (hasNonXmlnsAttr(attrs)) hasUnknownFields = true;
                return;
            }
            if (RDF.equals(ns) && "Description".equals(local)) {
                descriptionCount++;
                descriptionDepth++;
                if (descriptionCount > 1) hasUnknownFields = true;
                for (int i = 0, n = attrs.getLength(); i < n; i++) {
                    String aUri = attrs.getURI(i);
                    String aQName = attrs.getQName(i);
                    if (isXmlnsAttr(aUri, aQName)) continue;
                    String aLocal = attrs.getLocalName(i);
                    String aVal = attrs.getValue(i);
                    if(attribution(aUri,aLocal))source(aVal);
                    if (RDF.equals(aUri) && "about".equals(aLocal)) {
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
                out.tagsPresent = true;
                subjectDepth++;
                if (descriptionDepth == 0 || hasNonXmlnsAttr(attrs)) hasUnknownFields = true;
                return;
            }
            if (subjectDepth > 0 && RDF.equals(ns) && "Bag".equals(local)) {
                bagDepth++;
                if (hasNonXmlnsAttr(attrs)) hasUnknownFields = true;
                return;
            }
            if (subjectDepth > 0 && RDF.equals(ns) && "li".equals(local)) {
                if (liDepth == 0) liText.setLength(0);
                liDepth++;
                if (bagDepth == 0 || hasNonXmlnsAttr(attrs)) hasUnknownFields = true;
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
            if (liDepth > 0) liText.append(ch, start, length);
            if (captureTarget != CAPTURE_NONE) fieldText.append(ch, start, length);
        }

        @Override
        public void endElement(String uri, String localName, String qName) {
            String ns = uri == null ? "" : uri;
            String local = (localName == null || localName.isEmpty()) ? qName : localName;

            if(depth==sourceDepth){
                if(sourceText!=null)source(sourceText.toString());
                sourceText=null;
                sourceDepth=0;
            }
            if (liDepth > 0 && RDF.equals(ns) && "li".equals(local)) {
                liDepth--;
                if (liDepth == 0) {
                    String tag = liText.toString().trim();
                    if (!tag.isEmpty()) out.tags.add(tag);
                    liText.setLength(0);
                }
            } else if (bagDepth > 0 && RDF.equals(ns) && "Bag".equals(local)) {
                bagDepth--;
            } else if (subjectDepth > 0 && DC.equals(ns) && "subject".equals(local)) {
                subjectDepth--;
            } else if (captureTarget != CAPTURE_NONE && depth == captureDepth) {
                if (captureTarget == CAPTURE_RATING) {
                    ratingElem = fieldText.toString();
                } else {
                    favElem[captureTarget - CAPTURE_FAV_BASE] = fieldText.toString();
                }
                fieldText.setLength(0);
                captureTarget = CAPTURE_NONE;
            }
            if (descriptionDepth > 0 && RDF.equals(ns) && "Description".equals(local)) {
                descriptionDepth--;
            }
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
        return writeDomPreservingUnknowns(original, tags, rating, favorite);
    }

    private static byte[] writeDomPreservingUnknowns(byte[] original, Collection<String> tags, int rating, boolean favorite) throws Exception {
        Document d = parse(original);
        Element desc = (Element) d.getElementsByTagNameNS(RDF, "Description").item(0);
        if (desc == null) throw new IOException("XMP 缺少 Description，原文件未改动");

        remove(d, DC, "subject");
        remove(d, XMP, "Rating");
        remove(d, SHELF, "tagsCleared");
        for (String ns : FSTOP_NAMESPACES) remove(d, ns, "favorite");

        desc.setAttributeNS(XMP, "xmp:Rating", Integer.toString(Math.max(0, Math.min(5, rating))));
        desc.setAttributeNS(FSTOP, "fstop:favorite", favorite ? "1" : "0");

        LinkedHashSet<String> cleaned = cleanTags(tags);
        if (cleaned.isEmpty()) {
            String prefix = "ashelf";
            while (desc.lookupNamespaceURI(prefix) != null && !SHELF.equals(desc.lookupNamespaceURI(prefix))) {
                prefix += "_";
            }
            ensureNamespace(desc, prefix, SHELF);
            desc.setAttributeNS(SHELF, prefix + ":tagsCleared", "1");
        } else {
            Element subject = d.createElementNS(DC, "dc:subject");
            Element bag = d.createElementNS(RDF, "rdf:Bag");
            subject.appendChild(bag);
            desc.appendChild(subject);
            for (String tag : cleaned) {
                Element li = d.createElementNS(RDF, "rdf:li");
                li.setTextContent(tag);
                bag.appendChild(li);
            }
        }

        // Remove all existing xpacket PIs; we emit clean standalone packet envelope lines around serialized XML.
        for (Node n = d.getFirstChild(); n != null;) {
            Node next = n.getNextSibling();
            if (n.getNodeType() == Node.PROCESSING_INSTRUCTION_NODE && "xpacket".equals(n.getNodeName())) {
                d.removeChild(n);
            }
            n = next;
        }

        Element root = d.getDocumentElement();
        ensureNamespace(root, "x", X_NS);
        root.setAttributeNS(X_NS, "x:xmptk", "XMP Core 4.4.0-Exiv2");

        Element rdfEl = (Element) d.getElementsByTagNameNS(RDF, "RDF").item(0);
        if (rdfEl != null) {
            String rdfPrefix = rdfEl.getPrefix();
            if (rdfPrefix != null && !rdfPrefix.isEmpty()) {
                ensureNamespace(rdfEl, rdfPrefix, RDF);
            }
            if (!RDF.equals(rdfEl.lookupNamespaceURI("rdf"))) {
                ensureNamespace(rdfEl, "rdf", RDF);
            }
        }
        ensureNamespace(desc, "dc", DC);
        ensureNamespace(desc, "xmp", XMP);
        ensureNamespace(desc, "fstop", FSTOP);

        StringWriter sw = new StringWriter(512);
        transformer().transform(new DOMSource(d), new StreamResult(sw));
        String body = sw.toString().trim();
        String wrapped = XPACKET_BEGIN + "\n" + body + "\n" + XPACKET_END;
        byte[] result = wrapped.getBytes(StandardCharsets.UTF_8);
        read(result);
        return result;
    }

    /** Compare extension fields by namespace, tree structure and value, independent of prefix choice. */
    public static boolean preservesExtensions(byte[] original, byte[] replacement) throws Exception {
        if (Arrays.equals(original, replacement)) return true;
        var before = new ArrayList<String>();
        var after = new ArrayList<String>();
        collectExtensions(parse(original), before, false);
        collectExtensions(parse(replacement), after, false);
        return before.equals(after);
    }

    private static boolean managed(String ns, String name) {
        return XMP.equals(ns) && "Rating".equals(name) || SHELF.equals(ns) && "tagsCleared".equals(name)
                || "favorite".equals(name) && favoriteNamespaceIndex(ns) >= 0;
    }

    private static void collectExtensions(Node node, List<String> fields, boolean inSubject) {
        for (Node child=node.getFirstChild(); child!=null; child=child.getNextSibling()) {
            String ns=child.getNamespaceURI(), name=child.getLocalName();
            if (child instanceof Element element) {
                boolean desc=RDF.equals(ns) && "Description".equals(name);
                boolean packet=X_NS.equals(ns) && "xmpmeta".equals(name);
                boolean subject=DC.equals(ns) && "subject".equals(name);
                boolean wrapper=subject || managed(ns,name) || inSubject && RDF.equals(ns)
                        && ("li".equals(name) || "Bag".equals(name));
                if (!wrapper) fields.add("<"+ns+"#"+name);
                NamedNodeMap attrs=element.getAttributes();
                var ordered=new TreeMap<String,String>();
                for(int i=0;i<attrs.getLength();i++){
                    Node a=attrs.item(i);
                    String uri=a.getNamespaceURI(), local=a.getLocalName();
                    if(isXmlnsAttr(uri,a.getNodeName()) || desc && managed(uri,local)
                            || packet && X_NS.equals(uri) && "xmptk".equals(local))continue;
                    ordered.put("@"+uri+"#"+local,a.getNodeValue());
                }
                ordered.forEach((k,v)->{fields.add(k);fields.add(v);});
                collectExtensions(child,fields,subject || inSubject);
                if(!wrapper)fields.add(">");
            } else if (child.getNodeType()==Node.TEXT_NODE || child.getNodeType()==Node.CDATA_SECTION_NODE) {
                if(!child.getNodeValue().trim().isEmpty() && !managed(node.getNamespaceURI(),node.getLocalName())
                        && !(inSubject && RDF.equals(node.getNamespaceURI()) && "li".equals(node.getLocalName())))
                    fields.add("="+child.getNodeValue());
            } else if(child.getNodeType()==Node.PROCESSING_INSTRUCTION_NODE && !"xpacket".equals(child.getNodeName())) {
                fields.add("?"+child.getNodeName());
                fields.add(child.getNodeValue());
            }
        }
    }

    private static void ensureNamespace(Element element, String prefix, String uri) {
        if (element == null) return;
        String bound = element.lookupNamespaceURI(prefix);
        if (!uri.equals(bound)) {
            element.setAttributeNS(XMLNS, "xmlns:" + prefix, uri);
        }
    }

    private static void remove(Document d, String ns, String name) {
        NodeList nodes = d.getElementsByTagNameNS(ns, name);
        for (int i = nodes.getLength() - 1; i >= 0; i--) {
            Node n = nodes.item(i);
            n.getParentNode().removeChild(n);
        }
        NodeList desc = d.getElementsByTagNameNS(RDF, "Description");
        for (int i = 0; i < desc.getLength(); i++) {
            ((Element) desc.item(i)).removeAttributeNS(ns, name);
        }
    }
}
