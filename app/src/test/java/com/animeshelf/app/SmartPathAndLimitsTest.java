package com.animeshelf.app;
import java.util.*;
import org.json.JSONArray;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk={29,34}) @GraphicsMode(GraphicsMode.Mode.LEGACY)
public class SmartPathAndLimitsTest {
    MediaBrowseTest f;
    @Before public void setup()throws Exception{f=new MediaBrowseTest();f.setup();}
    Set<Long> ids(String field,String op,String value){SmartRule r=new SmartRule();r.conditions.add(new SmartRule.Condition(field,op,value));r.validate();LibraryQuery q=new LibraryQuery();q.mode="smart";q.rule=r.toJson();return new HashSet<>(q.ids(f.db));}
    @Test public void fullPathIncludesFilenameWithoutChangingExistingDirectoryConditions(){
        String expected=StoragePaths.root("primary").getAbsolutePath().replace('\\','/')+"/Pictures/Test/abc_100%.jpg";
        assertEquals("Current storage root",Collections.singleton(f.first),ids("fullPath","eq",expected));
        assertEquals("Complete path search",Collections.singleton(f.first),ids("fullPath","contains","Test/abc_100%.jpg"));
        assertTrue(ids("path","contains","Test/abc_100%.jpg").isEmpty());
        assertEquals("Literal suffix",Collections.singleton(f.first),ids("fullPath","endsWith","_100%.jpg"));
        assertEquals("Literal exclusion",Collections.singleton(f.second),ids("fullPath","notContains","_100%.jpg"));
        assertEquals("Directory search",Collections.singleton(f.first),ids("path","contains","Pictures/Test"));
    }
    @Test public void knownAbsolutePathsTakePriorityAndUnknownPathsAreNotInvented(){
        Models.MediaItem card=new Models.MediaItem();card.name="card.png";card.uri="content://path/card";card.volume="ABCD";card.relativePath="Pictures/Comic/";long id=f.db.upsertMedia(card);assertEquals(Collections.singleton(id),ids("fullPath","eq","/storage/ABCD/Pictures/Comic/card.png"));f.db.getWritableDatabase().execSQL("UPDATE media SET path=? WHERE id=?",new Object[]{"/mounted/special/card.png",id});assertEquals(Collections.singleton(id),ids("fullPath","eq","/mounted/special/card.png"));assertTrue(ids("fullPath","eq","/storage/ABCD/Pictures/Comic/card.png").isEmpty());Models.MediaItem unknown=new Models.MediaItem();unknown.name="unknown.jpg";unknown.uri="offline:unknown-path";unknown.offline=true;long missing=f.db.upsertMedia(unknown);assertTrue(ids("fullPath","isEmpty","").contains(missing));
    }
    @Test public void oversizedBoundListsAreRejectedBeforeSavingAndFailClosed(){
        JSONArray values=new JSONArray();for(int n=0;n<500;n++)values.put(n);SmartRule r=new SmartRule();r.conditions.add(new SmartRule.Condition("size","in",values.toString()));r.validate();assertFalse("0=1".equals(r.toSql().where));r.conditions.add(new SmartRule.Condition("width","in",values.toString()));try{r.validate();fail();}catch(IllegalArgumentException expected){assertTrue(expected.getMessage().contains("900"));}assertEquals("0=1",r.toSql().where);assertNotNull(SmartRule.fromJson(r.toJson()).error);
    }
}
