package com.animeshelf.app;

import org.w3c.dom.*;
import java.io.*;
import java.util.*;
import javax.xml.parsers.*;
import javax.xml.transform.*;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;

/** Namespace-aware codec. A parse failure is never treated as an empty document. */
public final class XmpCodec {
    public static final String DC="http://purl.org/dc/elements/1.1/";
    public static final String XMP="http://ns.adobe.com/xap/1.0/";
    public static final String RDF="http://www.w3.org/1999/02/22-rdf-syntax-ns#";
    public static final String FSTOP="http://www.fstopapp.com/xmp/";
    public static class Data {
        public final LinkedHashSet<String> tags=new LinkedHashSet<>();
        public boolean tagsPresent;
        public Integer rating;
        public Boolean favorite;
    }
    public static Document parse(byte[] bytes) throws Exception {
        DocumentBuilderFactory f=DocumentBuilderFactory.newInstance();
        f.setNamespaceAware(true);
        String lexical=new String(bytes,java.nio.charset.StandardCharsets.ISO_8859_1).replace("\u0000","").toUpperCase(Locale.ROOT);
        if(lexical.contains("<!DOCTYPE")||lexical.contains("<!ENTITY"))throw new IOException("XMP 不允许 DTD 或实体声明");
        try{f.setFeature("http://apache.org/xml/features/disallow-doctype-decl",true);}catch(ParserConfigurationException ignored){}
        try{f.setFeature("http://xml.org/sax/features/external-general-entities",false);}catch(ParserConfigurationException ignored){}
        try{f.setFeature("http://xml.org/sax/features/external-parameter-entities",false);}catch(ParserConfigurationException ignored){}
        f.setExpandEntityReferences(false);
        DocumentBuilder b=f.newDocumentBuilder();
        b.setEntityResolver((publicId,systemId)->{throw new org.xml.sax.SAXException("不允许外部实体");});
        b.setErrorHandler(new org.xml.sax.helpers.DefaultHandler(){
            @Override public void error(org.xml.sax.SAXParseException e)throws org.xml.sax.SAXException{throw e;}
            @Override public void fatalError(org.xml.sax.SAXParseException e)throws org.xml.sax.SAXException{throw e;}
        });
        Document d=b.parse(new ByteArrayInputStream(bytes));
        int depth=0;
        for(Node node=d.getDocumentElement();node!=null;){
            if(node.hasChildNodes()){
                if(++depth>128)throw new IOException("XMP 嵌套层级过深");
                node=node.getFirstChild();
            }else{
                while(node!=null&&node.getNextSibling()==null){node=node.getParentNode();depth--;}
                if(node!=null)node=node.getNextSibling();
            }
        }
        if(d.getElementsByTagNameNS(RDF,"RDF").getLength()==0)
            throw new IOException("文件不是有效的 XMP，已保留原文件");
        return d;
    }
    private static String field(Document d,String ns,String name) {
        NodeList desc=d.getElementsByTagNameNS(RDF,"Description");
        for(int i=0;i<desc.getLength();i++){
            Element e=(Element)desc.item(i);
            if(e.hasAttributeNS(ns,name))return e.getAttributeNS(ns,name);
        }
        NodeList nodes=d.getElementsByTagNameNS(ns,name);
        return nodes.getLength()==0?null:nodes.item(0).getTextContent();
    }
    public static Data read(byte[] bytes)throws Exception {
        Document d=parse(bytes); Data out=new Data();
        NodeList subjects=d.getElementsByTagNameNS(DC,"subject");out.tagsPresent=subjects.getLength()>0;
        for(int i=0;i<subjects.getLength();i++){
            NodeList li=((Element)subjects.item(i)).getElementsByTagNameNS(RDF,"li");
            for(int j=0;j<li.getLength();j++){
                String tag=li.item(j).getTextContent().trim();
                if(!tag.isEmpty())out.tags.add(tag);
            }
        }
        String rating=field(d,XMP,"Rating");
        if(rating!=null) {
            double r=Double.parseDouble(rating.trim());
            if(!Double.isFinite(r)||r < -1||r>5)throw new IOException("XMP 评分无效");
            out.rating=(int)Math.max(0,Math.round(r));
        }
        for(String ns:new String[]{FSTOP,"http://www.fstopapp.com/","http://ns.fstopapp.com/"}){
            String fav=field(d,ns,"favorite");
            if(fav!=null) {
                if(!Arrays.asList("true","false","1","0","yes","no").contains(fav.trim().toLowerCase(Locale.ROOT)))
                    throw new IOException("XMP 收藏字段无效");
                out.favorite=Arrays.asList("true","1","yes").contains(fav.trim().toLowerCase(Locale.ROOT));
                break;
            }
        }
        return out;
    }
    public static byte[] write(byte[] original, Collection<String> tags,int rating,boolean favorite)throws Exception {
        Document d;
        if(original==null){
            d=DocumentBuilderFactory.newInstance().newDocumentBuilder().newDocument();
            Element root=d.createElementNS("adobe:ns:meta/","x:xmpmeta");d.appendChild(root);
            Element rdf=d.createElementNS(RDF,"rdf:RDF");root.appendChild(rdf);
            Element description=d.createElementNS(RDF,"rdf:Description");rdf.appendChild(description);
            description.setAttributeNS(RDF,"rdf:about","");
        }else d=parse(original);
        Element desc=(Element)d.getElementsByTagNameNS(RDF,"Description").item(0);
        if(desc==null)throw new IOException("XMP 缺少 Description，原文件未改动");
        remove(d,DC,"subject");
        remove(d,XMP,"Rating");
        for(String ns:new String[]{FSTOP,"http://www.fstopapp.com/","http://ns.fstopapp.com/"})remove(d,ns,"favorite");
        desc.setAttributeNS(XMP,"xmp:Rating",Integer.toString(Math.max(0,Math.min(5,rating))));
        desc.setAttributeNS(FSTOP,"fstop:favorite",favorite?"1":"0");
        Element subject=d.createElementNS(DC,"dc:subject"), bag=d.createElementNS(RDF,"rdf:Bag");
        subject.appendChild(bag);desc.appendChild(subject);
        for(String tag:new LinkedHashSet<>(tags)){
            if(tag==null||tag.trim().isEmpty())continue;
            Element li=d.createElementNS(RDF,"rdf:li");li.setTextContent(tag.trim());bag.appendChild(li);
        }
        Transformer t=TransformerFactory.newInstance().newTransformer();
        t.setOutputProperty(OutputKeys.ENCODING,"UTF-8");
        t.setOutputProperty(OutputKeys.OMIT_XML_DECLARATION,"yes");
        t.setOutputProperty(OutputKeys.INDENT,"yes");
        // Match the packet envelope emitted by F-Stop/Exiv2. Rebuild only packet PIs.
        for(Node n=d.getFirstChild();n!=null;){Node next=n.getNextSibling();if(n.getNodeType()==Node.PROCESSING_INSTRUCTION_NODE&&"xpacket".equals(n.getNodeName()))d.removeChild(n);n=next;}
        d.insertBefore(d.createProcessingInstruction("xpacket","begin=\"\ufeff\" id=\"W5M0MpCehiHzreSzNTczkc9d\""),d.getDocumentElement());
        d.appendChild(d.createProcessingInstruction("xpacket","end=\"w\""));
        d.getDocumentElement().setAttributeNS("adobe:ns:meta/","x:xmptk","XMP Core 4.4.0-Exiv2");
        desc.setAttributeNS("http://www.w3.org/2000/xmlns/","xmlns:dc",DC);
        desc.setAttributeNS("http://www.w3.org/2000/xmlns/","xmlns:xmp",XMP);
        desc.setAttributeNS("http://www.w3.org/2000/xmlns/","xmlns:fstop",FSTOP);
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        t.transform(new DOMSource(d),new StreamResult(out));
        byte[] result=out.toByteArray();read(result);return result;
    }
    private static void remove(Document d,String ns,String name){
        NodeList nodes=d.getElementsByTagNameNS(ns,name);
        for(int i=nodes.getLength()-1;i>=0;i--){Node n=nodes.item(i);n.getParentNode().removeChild(n);}
        NodeList desc=d.getElementsByTagNameNS(RDF,"Description");
        for(int i=0;i<desc.getLength();i++)((Element)desc.item(i)).removeAttributeNS(ns,name);
    }
}
