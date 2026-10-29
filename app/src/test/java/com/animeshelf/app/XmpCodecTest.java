package com.animeshelf.app;
import org.junit.Test;
import static org.junit.Assert.*;
import java.util.*;
import java.nio.charset.StandardCharsets;

public class XmpCodecTest {
    @Test public void roundTripUnicodeAndUnknownFields()throws Exception{
        byte[] original=("<x:xmpmeta xmlns:x='adobe:ns:meta/'><r:RDF xmlns:r='"+XmpCodec.RDF+"'><r:Description xmlns:custom='urn:test' custom:Keep='不可丢失' xmlns:q='"+XmpCodec.XMP+"' q:Rating='5'><custom:Child a='b'>原内容</custom:Child></r:Description></r:RDF></x:xmpmeta>").getBytes(StandardCharsets.UTF_8);
        byte[] saved=XmpCodec.write(original,Arrays.asList("角色 A","含 & 符号","角色 A","星空"),0,false);
        XmpCodec.Data data=XmpCodec.read(saved);assertEquals(Integer.valueOf(0),data.rating);assertFalse(data.favorite);
        assertEquals(3,data.tags.size());assertTrue(data.tags.contains("含 & 符号"));
        org.w3c.dom.Document doc=XmpCodec.parse(saved);
        assertEquals("原内容",doc.getElementsByTagNameNS("urn:test","Child").item(0).getTextContent());
        assertEquals("不可丢失",((org.w3c.dom.Element)doc.getElementsByTagNameNS(XmpCodec.RDF,"Description").item(0)).getAttributeNS("urn:test","Keep"));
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
