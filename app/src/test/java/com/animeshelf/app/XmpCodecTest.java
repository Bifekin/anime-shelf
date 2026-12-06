package com.animeshelf.app;
import org.junit.Test;
import static org.junit.Assert.*;
import java.io.InputStream;
import java.util.*;
import java.nio.charset.StandardCharsets;

public class XmpCodecTest {
    @Test public void roundTripUnicodeAndUnknownFields()throws Exception{
        byte[] original=("<x:xmpmeta xmlns:x='adobe:ns:meta/'><r:RDF xmlns:r='"+XmpCodec.RDF+"'><r:Description xmlns:custom='urn:test' custom:Keep='不可丢失' xmlns:q='"+XmpCodec.XMP+"' q:Rating='5'><custom:Child a='b'>原内容</custom:Child></r:Description></r:RDF></x:xmpmeta>").getBytes(StandardCharsets.UTF_8);
        XmpCodec.Data parsedOriginal=XmpCodec.read(original);
        assertTrue(parsedOriginal.hasUnknownFields);
        byte[] saved=XmpCodec.write(original,Arrays.asList("角色 A","含 & 符号","角色 A","星空"),0,false);
        String xml=new String(saved,StandardCharsets.UTF_8);
        assertTrue(xml.startsWith("<?xpacket begin=\"\ufeff\" id=\"W5M0MpCehiHzreSzNTczkc9d\"?>\n"));
        assertTrue(xml.endsWith("\n<?xpacket end=\"w\"?>"));
        assertTrue(xml.contains("xmlns:x=\"adobe:ns:meta/\""));
        assertTrue(xml.contains("xmlns:xmp=\""+XmpCodec.XMP+"\""));
        assertTrue(xml.contains("xmlns:dc=\""+XmpCodec.DC+"\""));
        assertTrue(xml.contains("xmlns:fstop=\""+XmpCodec.FSTOP+"\""));
        assertFalse(xml.contains("ns0:"));
        XmpCodec.Data data=XmpCodec.read(saved);assertEquals(Integer.valueOf(0),data.rating);assertFalse(data.favorite);
        assertEquals(3,data.tags.size());assertTrue(data.tags.contains("含 & 符号"));
        org.w3c.dom.Document doc=XmpCodec.parse(saved);
        assertEquals("原内容",doc.getElementsByTagNameNS("urn:test","Child").item(0).getTextContent());
        assertEquals("不可丢失",((org.w3c.dom.Element)doc.getElementsByTagNameNS(XmpCodec.RDF,"Description").item(0)).getAttributeNS("urn:test","Keep"));
    }

    @Test public void fastWriterMatchesFStopByteForByteAndOmitsEmptySubject()throws Exception{
        byte[] sample;
        try(InputStream in=getClass().getResourceAsStream("/fstop54-sample.xmp")){
            assertNotNull(in);
            sample=StorageAccess.bytes(in,16384);
        }
        String expected=new String(sample,StandardCharsets.UTF_8).replace("\r\n","\n");
        XmpCodec.Data parsedSample=XmpCodec.read(sample);
        assertFalse("Standard F-Stop sidecar should route to fast writer",parsedSample.hasUnknownFields);

        byte[] generated=XmpCodec.write(null,Arrays.asList("artist-demo","风景示例"),5,true);
        String actual=new String(generated,StandardCharsets.UTF_8);
        assertEquals(expected,actual);
        assertNotEquals("Must not emit UTF-8 file BOM before <?xpacket",(byte)0xEF,generated[0]);
        assertTrue(actual.startsWith("<?xpacket begin=\"\ufeff\" id=\"W5M0MpCehiHzreSzNTczkc9d\"?>\n"));
        assertTrue(actual.endsWith("\n<?xpacket end=\"w\"?>"));
        assertTrue(actual.contains("xmlns:x=\"adobe:ns:meta/\""));
        assertTrue(actual.contains("xmlns:rdf=\""+XmpCodec.RDF+"\""));
        assertTrue(actual.contains("xmlns:xmp=\""+XmpCodec.XMP+"\""));
        assertTrue(actual.contains("xmlns:dc=\""+XmpCodec.DC+"\""));
        assertTrue(actual.contains("xmlns:fstop=\""+XmpCodec.FSTOP+"\""));
        assertFalse(actual.contains("ns0:"));

        // Empty tags must NOT emit <dc:subject> or <rdf:Bag/>
        byte[] empty=XmpCodec.write(generated,Collections.emptyList(),3,false);
        String emptyXml=new String(empty,StandardCharsets.UTF_8);
        assertFalse("Empty tags must not emit dc:subject",emptyXml.contains("<dc:subject"));
        assertFalse("Empty tags must not emit rdf:Bag",emptyXml.contains("rdf:Bag"));
        assertTrue(emptyXml.contains("xmp:Rating=\"3\""));
        assertTrue(emptyXml.contains("fstop:favorite=\"0\""));
        XmpCodec.Data emptyRead=XmpCodec.read(empty);
        assertFalse(emptyRead.tagsPresent);
        assertTrue(emptyRead.tags.isEmpty());
        assertEquals(Integer.valueOf(3),emptyRead.rating);
        assertEquals(Boolean.FALSE,emptyRead.favorite);
    }

    @Test public void illegalXml10ControlCharsAreStrippedAndRoundTripped()throws Exception{
        List<String> dirtyTags=Arrays.asList(
                "bell\u0007tag",
                "unit\u001Fsep",
                "null\u0000byte",
                "lone\uD800surrogate",
                "\u0007\u001F", // becomes empty after stripping -> omitted
                "valid & <tag> \"' 角色");
        byte[] saved=XmpCodec.write(null,dirtyTags,4,true);
        XmpCodec.Data parsed=XmpCodec.read(saved);
        assertEquals(new LinkedHashSet<>(Arrays.asList(
                "belltag","unitsep","nullbyte","lonesurrogate","valid & <tag> \"' 角色")),parsed.tags);
        assertEquals(Integer.valueOf(4),parsed.rating);
        assertEquals(Boolean.TRUE,parsed.favorite);

        // Also test DOM slow path with unknown fields + illegal control characters
        byte[] withUnknown=("<x:xmpmeta xmlns:x='adobe:ns:meta/'><rdf:RDF xmlns:rdf='"+XmpCodec.RDF+"'>"
                +"<rdf:Description rdf:about='' xmlns:lr='http://ns.adobe.com/lightroom/1.0/' xmlns:photoshop='http://ns.adobe.com/photoshop/1.0/' photoshop:City='Tokyo'>"
                +"<lr:hierarchicalSubject><rdf:Bag><rdf:li>Anime|Mecha</rdf:li></rdf:Bag></lr:hierarchicalSubject>"
                +"</rdf:Description></rdf:RDF></x:xmpmeta>").getBytes(StandardCharsets.UTF_8);
        byte[] savedSlow=XmpCodec.write(withUnknown,dirtyTags,2,false);
        XmpCodec.Data parsedSlow=XmpCodec.read(savedSlow);
        assertTrue(parsedSlow.hasUnknownFields);
        assertEquals(parsed.tags,parsedSlow.tags);
        org.w3c.dom.Document doc=XmpCodec.parse(savedSlow);
        assertEquals("Tokyo",((org.w3c.dom.Element)doc.getElementsByTagNameNS(XmpCodec.RDF,"Description").item(0))
                .getAttributeNS("http://ns.adobe.com/photoshop/1.0/","City"));
        assertEquals("Anime|Mecha",doc.getElementsByTagNameNS("http://ns.adobe.com/lightroom/1.0/","hierarchicalSubject").item(0).getTextContent().trim());
    }

    @Test public void readsElementAndLegacyFavorite()throws Exception{
        byte[] raw=("<r:RDF xmlns:r='"+XmpCodec.RDF+"'><r:Description xmlns:a='"+XmpCodec.XMP+"' xmlns:f='http://www.fstopapp.com/'><a:Rating>4</a:Rating><f:favorite>False</f:favorite></r:Description></r:RDF>").getBytes(StandardCharsets.UTF_8);
        XmpCodec.Data x=XmpCodec.read(raw);assertEquals(Integer.valueOf(4),x.rating);assertEquals(Boolean.FALSE,x.favorite);
    }
    @Test public void rejectsDtdAndMalformedXml()throws Exception{
        for(String s:new String[]{"<!DOCTYPE a [<!ENTITY x SYSTEM 'file:///secret'>]><a>&x;</a>","<broken>","<unrelated/>"}){
            try{XmpCodec.read(s.getBytes(StandardCharsets.UTF_8));fail(s);}catch(Exception expected){}
        }
    }
    @Test public void naturalNamesAndExtension(){
        List<String> names=new ArrayList<>(Arrays.asList("图10.png","图2.png","图1.png"));
        names.sort(Comparator.comparing(NaturalNames::key));assertEquals(Arrays.asList("图1.png","图2.png","图10.png"),names);
        assertEquals("webp",NaturalNames.extension("a.b.WEBP"));
    }
}
