package com.animeshelf.app;
import com.animeshelf.app.rename.RenameSpec;
import org.junit.*;
import java.util.*;
import static org.junit.Assert.*;

public class RenameSpecTest {
    TimeZone previous;Models.MediaItem item;
    @Before public void setup(){previous=TimeZone.getDefault();TimeZone.setDefault(TimeZone.getTimeZone("UTC"));item=new Models.MediaItem();item.name="角色.png";item.relativePath="Pictures/角色/";item.width=1000;item.height=2000;item.dateTaken=java.time.Instant.parse("2020-01-02T03:04:05Z").toEpochMilli();}
    @After public void close(){TimeZone.setDefault(previous);}
    @Test public void counterStartStepPaddingAndOriginalSuffixMatchThePreview(){
        RenameSpec s=new RenameSpec();s.pattern="作品_{n}_{name}";s.start=10;s.step=2;s.digits=3;assertEquals("作品_010_角色.png",s.name(item,0));assertEquals("作品_018_角色.png",s.name(item,4));
        s.pattern="AS_{#counter#}_{#name#}";assertEquals("AS_010_角色.png",s.name(item,0));
    }
    @Test public void dateVariablesAreStableForTheWholeBatchAndMetadataFallbackIsExplicit(){
        RenameSpec s=new RenameSpec();s.now=java.time.Instant.parse("2026-10-26T12:34:56Z").toEpochMilli();s.pattern="{date}_{time}_{takenDate}_{takenTime}_{width}x{height}";assertEquals("20261026_123456_20200102_030405_1000x2000.png",s.name(item,0));
        item.dateModified=item.dateTaken;item.dateTaken=0;s.pattern="{#metadata:date#}_{folder}";assertEquals("20200102_角色.png",s.name(item,0));
    }
    @Test public void unsafeUnknownUnclosedAndOverlongNamesAreRejected(){
        for(String pattern:new String[]{"../{name}","{unknown}","{name","{name}}","",String.join("",Collections.nCopies(90,"字"))}){
            RenameSpec s=new RenameSpec();s.pattern=pattern;try{s.name(item,0);fail(pattern);}catch(IllegalArgumentException expected){}
        }
        RenameSpec s=new RenameSpec();s.start=Long.MAX_VALUE;try{s.name(item,1);fail("overflow");}catch(IllegalArgumentException expected){}
    }
}
