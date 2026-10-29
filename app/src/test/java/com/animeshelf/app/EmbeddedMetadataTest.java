package com.animeshelf.app;
import org.junit.Test;
import java.io.InputStream;
import static org.junit.Assert.*;
public class EmbeddedMetadataTest {
    @Test public void jpegIptcKeywordsAreDecodedAsUtf8()throws Exception{
        try(InputStream in=getClass().getResourceAsStream("/iptc.jpg")){
            XmpCodec.Data data=EmbeddedMetadata.readJpeg(in);assertTrue(data.tags.contains("IPTC角色"));assertTrue(data.tags.contains("legacy_keyword"));
        }
    }
    @Test public void windowsKeywordsAndRatingAreRead()throws Exception{
        try(InputStream in=getClass().getResourceAsStream("/windows.jpg")){
            XmpCodec.Data data=EmbeddedMetadata.readJpeg(in);assertTrue(data.tags.contains("Windows角色"));assertTrue(data.tags.contains("second_tag"));assertEquals(Integer.valueOf(5),data.rating);
        }
    }
}
