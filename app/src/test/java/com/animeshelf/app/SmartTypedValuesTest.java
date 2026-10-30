package com.animeshelf.app;
import android.view.View;
import java.time.*;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk={29,34},qualifiers="w360dp-h800dp-mdpi") @GraphicsMode(GraphicsMode.Mode.LEGACY)
public class SmartTypedValuesTest {
    MediaBrowseTest f;
    @Before public void setup()throws Exception{f=new MediaBrowseTest();f.setup();}
    long media(String name,String path,String volume){Models.MediaItem m=new Models.MediaItem();m.name=name;m.relativePath=path;m.volume=volume;m.uri="content://typed/"+UUID.randomUUID();return f.db.upsertMedia(m);}
    Set<Long> ids(String field,String op,String value){SmartRule r=new SmartRule();r.conditions.add(new SmartRule.Condition(field,op,value));r.validate();LibraryQuery q=new LibraryQuery();q.mode="smart";q.rule=r.toJson();return new HashSet<>(q.ids(f.db));}
    @Test public void folderScopeDistinguishesVolumeDescendantsAndLiteralWildcards(){
        long direct=media("one.jpg","Pictures/test_%","primary"),child=media("two.jpg","Pictures/test_%/child","primary"),sibling=media("three.jpg","Pictures/testXX","primary"),card=media("four.jpg","Pictures/test_%","ABCD");long otherCase=media("case.jpg","Pictures/TEST_%/child","primary");
        String exact=SmartValues.folders(Arrays.asList("primary|Pictures/test_%"),false),tree=SmartValues.folders(Arrays.asList("primary|Pictures/test_%"),true);assertEquals(Collections.singleton(direct),ids("folder","in",exact));assertEquals(new HashSet<>(Arrays.asList(direct,child)),ids("folder","in",tree));Set<Long> inverse=ids("folder","notIn",tree);assertTrue(inverse.containsAll(Arrays.asList(sibling,card)));assertFalse(inverse.contains(direct));assertFalse(inverse.contains(child));assertEquals(new HashSet<>(Arrays.asList(direct,card)),ids("folder","in",SmartValues.folders(Arrays.asList("primary|Pictures/test_%","ABCD|Pictures/test_%","ABCD|Pictures/test_%"),false)));
        assertFalse(ids("folder","in",tree).contains(otherCase));LibraryQuery browse=new LibraryQuery();browse.mode="folder";browse.folder="primary|Pictures/test_%";browse.descendants=true;assertEquals(new HashSet<>(Arrays.asList(direct,child)),new HashSet<>(browse.ids(f.db)));assertEquals(1,SmartValues.paths(exact).size());SmartRule invalid=new SmartRule();invalid.conditions.add(new SmartRule.Condition("folder","in","{\"paths\":[],\"descendants\":true}"));assertEquals("0=1",invalid.toSql().where);
    }
    @Test public void dateRangeIncludesWholeDaysAcrossDaylightSavingBoundary(){
        TimeZone old=TimeZone.getDefault();TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"));try{LocalDate date=LocalDate.of(2026,3,8);String range=SmartValues.dateRange(date,date);org.json.JSONArray numbers=new org.json.JSONArray(range);assertEquals(23L*3600000-1,numbers.getLong(1)-numbers.getLong(0));long start=numbers.getLong(0),end=numbers.getLong(1);f.db.getWritableDatabase().execSQL("UPDATE media SET date_modified=? WHERE id=?",new Object[]{end,f.first});f.db.getWritableDatabase().execSQL("UPDATE media SET date_modified=? WHERE id=?",new Object[]{start-1,f.second});assertEquals(Collections.singleton(f.first),ids("dateModified","between",range));assertTrue(SmartValues.display(new SmartRule.Condition("dateModified","between",range)).contains("2026-03-08"));try{SmartValues.dateRange(date,date.minusDays(1));fail();}catch(IllegalArgumentException expected){}
        }catch(Exception e){throw new AssertionError(e);}finally{TimeZone.setDefault(old);}
    }
    @Test public void unitConversionAndNumericBoundsKeepTheirRealMeaning(){
        assertEquals("1572864",SmartValues.number("1.5",1048576));assertEquals("[1024,2048]",SmartValues.numericValue("1","2",1024,true));f.db.getWritableDatabase().execSQL("UPDATE media SET size=? WHERE id=?",new Object[]{1572864,f.first});f.db.getWritableDatabase().execSQL("UPDATE media SET size=? WHERE id=?",new Object[]{3145728,f.second});assertEquals(Collections.singleton(f.first),ids("size","between",SmartValues.numericValue("1","2",1048576,true)));assertEquals("1.5 MB",SmartValues.display(new SmartRule.Condition("size","eq","1572864")));for(String bad:new String[]{"-1","NaN","Infinity","100000000000000000000"})try{SmartValues.number(bad,1);fail(bad);}catch(IllegalArgumentException expected){}try{SmartValues.numericValue("3","2",1,true);fail();}catch(IllegalArgumentException expected){}
    }
    @Test public void formatListIsBoundAndRoundTripsWithoutMatchingInjection(){
        f.db.getWritableDatabase().execSQL("UPDATE media SET extension='png' WHERE id=?",new Object[]{f.first});f.db.getWritableDatabase().execSQL("UPDATE media SET extension='jpg' WHERE id=?",new Object[]{f.second});assertEquals(Collections.singleton(f.first),ids("extension","in","[\".PNG\",\"gif\"]"));assertEquals(Collections.singleton(f.second),ids("extension","notIn","[\"PNG\",\"gif\"]"));assertTrue(ids("extension","in","[\"png') OR 1=1 --\"]").isEmpty());SmartRule invalid=new SmartRule();invalid.conditions.add(new SmartRule.Condition("extension","in","[]"));assertEquals("0=1",invalid.toSql().where);
    }
    @Test public void structuredFormHidesJsonAndSummaryShowsHumanReadableValues(){
        try(ActivityController<SmartAlbumActivity> h=Robolectric.buildActivity(SmartAlbumActivity.class).setup()){
            SmartAlbumActivity a=h.get();int originalCount=f.db.getAlbums().size();String folder=SmartValues.folders(Arrays.asList("primary|Pictures/test"),true);a.editor.add(new SmartRule.Condition("folder","in",folder));a.editor.cs.get(0).summary.performClick();assertEquals(View.GONE,a.activeForm.value.getVisibility());assertFalse(a.activeForm.choose.getText().toString().contains("\"paths\""));assertEquals("选择文件夹",a.activeForm.choose.getText().toString());assertTrue(a.activeForm.folderPreview.getText().toString().contains("/storage/emulated/0/Pictures/test"));a.activeDialog.getButton(-2).performClick();assertEquals(folder,a.collect().conditions.get(0).value);SmartAlbumActivity.ConditionForm dates=a.new ConditionForm(new SmartRule.Condition("dateModified","between",SmartValues.dateRange(LocalDate.now(),LocalDate.now())));assertEquals(View.GONE,dates.value.getVisibility());assertEquals("选择日期范围",dates.choose.getText().toString());assertTrue(dates.folderPreview.getText().toString().contains(" 至 "));assertEquals(originalCount,f.db.getAlbums().size());
        }
    }
}
