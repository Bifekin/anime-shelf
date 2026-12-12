package com.animeshelf.app;
import android.content.Intent;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk={29,34}) @GraphicsMode(GraphicsMode.Mode.LEGACY)
public class SmartChoicesTest {
    MediaBrowseTest f;
    @Before public void setup()throws Exception{f=new MediaBrowseTest();f.setup();}
    Set<Long> ids(SmartRule rule){LibraryQuery q=new LibraryQuery();q.mode="smart";q.rule=rule.toJson();return new HashSet<>(q.ids(f.db));}
    long media(String name){Models.MediaItem m=new Models.MediaItem();m.name=name;m.uri="content://choices/"+name;return f.db.upsertMedia(m);}
    @Test public void fourTagCombinationsHaveDistinctAndCorrectMeaning(){
        long b=f.db.createTag("第二标签"),onlyB=media("b"),none=media("none");f.db.addTagToMedia(f.first,b,"MANUAL",1);f.db.addTagToMedia(onlyB,b,"MANUAL",1);List<Set<Long>> expected=Arrays.asList(Collections.singleton(f.first),new HashSet<>(Arrays.asList(f.first,f.second,onlyB)),new HashSet<>(Arrays.asList(f.second,onlyB,none)),Collections.singleton(none));
        for(int mode=0;mode<4;mode++){SmartRule r=new SmartRule();r.groups.add(SmartChoices.tagGroup(Arrays.asList(f.tag,b,f.tag),mode));assertEquals(expected.get(mode),ids(r));assertEquals(expected.get(mode),ids(SmartRule.fromJson(r.toJson())));}
    }
    @Test public void relativeDatesExcludeUnknownAndFutureAndStayDynamic(){
        long now=System.currentTimeMillis();f.db.getWritableDatabase().execSQL("UPDATE media SET date_modified=? WHERE id=?",new Object[]{now-3L*86400000,f.first});f.db.getWritableDatabase().execSQL("UPDATE media SET date_modified=? WHERE id=?",new Object[]{now-400L*86400000,f.second});long future=media("future"),unknown=media("unknown");f.db.getWritableDatabase().execSQL("UPDATE media SET date_modified=? WHERE id=?",new Object[]{now+86400000,future});
        for(String op:new String[]{"lastDays","lastMonths","lastYears"}){SmartRule r=new SmartRule();r.conditions.add(new SmartRule.Condition("dateModified",op,"7"));Set<Long> expected="lastYears".equals(op)?new HashSet<>(Arrays.asList(f.first,f.second)):Collections.singleton(f.first);assertEquals(expected,ids(r));assertFalse(ids(r).contains(unknown));assertFalse(ids(r).contains(future));r.conditions.get(0).value="0";assertEquals("0=1",r.toSql().where);}
    }
    @Test public void negativePrefixAndSuffixUseLiteralEscapedMatching(){
        SmartRule r=new SmartRule();r.conditions.add(new SmartRule.Condition("name","notStartsWith","abc"));assertEquals(Collections.singleton(f.second),ids(r));r.conditions.get(0).op="notEndsWith";r.conditions.get(0).value="100%.jpg";assertEquals(Collections.singleton(f.second),ids(r));r.conditions.clear();r.conditions.add(new SmartRule.Condition("tag","notStartsWith","abc"));assertTrue(ids(r).isEmpty());
    }
    @Test public void galleryScopeIsEditableWithoutLosingTheOriginalSourceSearch()throws Exception{
        LibraryQuery q=new LibraryQuery();q.filename="abc";
        try(ActivityController<SmartAlbumActivity> host=Robolectric.buildActivity(SmartAlbumActivity.class,new Intent(f.c,SmartAlbumActivity.class).putExtra("sourceQuery",q.json())).setup()){
            SmartAlbumActivity a=host.get();
            a.editor.cs.get(0).summary.performClick();
            SmartAlbumActivity.ConditionForm form=a.activeForm;
            assertEquals(16,form.field.getCount());assertEquals(a.getString(R.string.origin_label),form.field.getItemAtPosition(15));
            assertTrue(Arrays.asList(form.keys).containsAll(Arrays.asList("albumRef","queryScope","nestedFolder")));
            assertEquals("图库范围",form.field.getSelectedItem());
            assertEquals(android.view.View.GONE,form.value.getVisibility());
            assertEquals(android.view.View.GONE,form.choose.getVisibility());
            SettingsLayoutTest.settle();
            android.widget.LinearLayout body=form.scopeFields.root;
            android.widget.Spinner range=(android.widget.Spinner)body.getChildAt(1);
            assertEquals(5,range.getCount());
            assertEquals("全部媒体",range.getItemAtPosition(0));assertEquals("回收站",range.getItemAtPosition(1));
            assertEquals("待保存元数据",range.getItemAtPosition(2));assertEquals("离线媒体",range.getItemAtPosition(3));
            assertEquals("隐藏媒体",range.getItemAtPosition(4));
            range.setSelection(4);
            LibraryQuery hidden=SmartSource.parse(form.value().value);
            assertEquals("hidden",hidden.filter);assertEquals("abc",hidden.filename);
            range.setSelection(2);
            a.activeDialog.confirm.performClick();
            LibraryQuery scoped=SmartSource.parse(a.collect().conditions.get(0).value);
            assertEquals("pending",scoped.filter);assertEquals("abc",scoped.filename);
            assertEquals(Collections.singleton(f.first),ids(a.collect()));
            f.db.getWritableDatabase().execSQL("UPDATE sidecar_jobs SET status='SAVED' WHERE media_id=?",new Object[]{f.first});
            assertTrue(ids(a.collect()).isEmpty());
        }
    }
}
