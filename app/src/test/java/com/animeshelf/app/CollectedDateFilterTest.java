package com.animeshelf.app;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.CancellationSignal;
import android.view.View;
import android.widget.RadioButton;
import java.io.File;
import java.io.FileOutputStream;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.util.ReflectionHelpers;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="zh-rCN-w360dp-h820dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class CollectedDateFilterTest {
    private final LibraryDatabaseTest fixture=new LibraryDatabaseTest();
    private final CancellationSignal stop=new CancellationSignal();
    private AppDatabase db;

    @Before public void setup()throws Exception{
        fixture.setup();
        db=fixture.db;
        db.context().getSharedPreferences("search_history",0).edit().clear().commit();
    }
    @After public void close(){fixture.close();}

    private long add(String name,long collected,long modified,long taken)throws Exception{
        long id=fixture.media(name+".jpg").id;
        db.getWritableDatabase().execSQL("UPDATE media SET date_collected=?,date_modified=?,date_taken=? WHERE id=?",
                new Object[]{collected,modified,taken,id});
        return id;
    }

    @Test public void dateFiltersPersistAcrossHistoryBackupAndSmartAlbumWithoutChangingTheClock()throws Exception{
        LocalDate day=LocalDate.of(2026,3,8);
        long begin=day.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli();
        long next=day.plusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli();
        var hits=Map.of("dateCollected",add("a",begin,next,next),
                "dateModified",add("b",next,next-1,next),"dateTaken",add("c",next,next,begin));
        add("unknown",0,0,0);
        var history=new SearchHistory(db.context());
        for(String field:SmartRule.DATE_FIELDS){
            SearchDraft draft=new SearchDraft(new SearchSpec());
            draft.dateField(field);
            assertFalse(draft.spec.active());
            draft.range("Date","",day.toString());
            assertEquals(List.of(hits.get(field)),draft.spec.query().ids(db));
            draft.edit("minDate",day.toString());
            draft.spec.sort="collected";draft.spec.grouping="month";
            var s=SearchSpec.parse(draft.spec.json());
            assertEquals(field,s.dateField());
            assertEquals(Set.of("Date"),SearchDraft.items(s));
            assertEquals(1,draft.advanced());
            assertEquals(List.of(hits.get(field)),s.raw(db,stop));
            history.save(null,field,s);

            long id=s.saveAlbum(db,field,stop);
            var stored=SmartRule.fromJson(AlbumRules.definition(db,id).ruleJson);
            assertNull(stored.error);
            assertEquals(s.view(),stored.view);
            assertEquals(2,stored.conditions.size());
            for(var c:stored.conditions)assertEquals(field,c.field);
            var q=new LibraryQuery();q.mode="smart";q.id=id;
            assertEquals(List.of(hits.get(field)),q.ids(db));
            var edited=new SearchSpec();edited.replaceTree(stored);
            assertEquals("",edited.advanced);
            assertEquals(s.filters,edited.filters);
            assertEquals(List.of(hits.get(field)),edited.query().ids(db));
        }
        assertEquals(3,new SearchHistory(db.context()).recent.size());
        var backup=new JSONObject().put("savedQueries",SearchHistory.archive(db.context()).toString());
        db.context().getSharedPreferences("search_history",0).edit().clear().commit();
        SearchHistory.restore(db.context(),backup);
        var saved=new SearchHistory(db.context()).saved;
        assertEquals(3,saved.size());
        for(var row:saved){
            SearchSpec spec=SearchSpec.parse(row.query());
            assertEquals(row.name(),spec.dateField());
            assertEquals("collected",spec.sort);
            assertEquals(List.of(hits.get(row.name())),spec.query().ids(db));
        }
    }

    @Test public void legacyDatesStillUseModifiedAndTheSortFallbackIsNeverAFilter()throws Exception{
        long now=LocalDate.of(2026,8,1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli();
        long before=add("a",now-1,now,0);
        add("b",now,now-1,now);
        var old=new SearchSpec();old.filters.put("minDate","2026-08-01");
        assertFalse(old.json().contains("dateField"));
        var restored=SearchSpec.parse(new JSONObject(old.json()).put("schema",1).toString());
        assertEquals(List.of(before),restored.query().ids(db));
        var draft=new SearchDraft(old);
        draft.dateField("dateCollected");
        assertEquals(1,draft.advanced());
        draft.edit("minDate","");
        assertFalse(draft.spec.active());
        draft.edit("maxDate","2026-07-31");
        assertEquals("dateCollected",draft.spec.dateField());
        SearchDraft.remove(draft.spec,"Date");assertTrue(draft.spec.filters.isEmpty());
        assertThrows(IllegalArgumentException.class,()->draft.dateField("takenModified"));
        old.filters.put("dateField","takenModified");
        assertThrows(IllegalArgumentException.class,()->old.rule(db,true));
        old.filters.remove("minDate");
        assertThrows(IllegalArgumentException.class,()->old.rule(db,true));
        old.filters.clear();
        old.filters.put("dateField:other","dateTaken");
        assertThrows(IllegalArgumentException.class,()->old.rule(db,true));
    }

    @Test public void preserveMixedDatesAndCompileLocalDaysAcrossDaylightSaving(){
        var tree=new SmartRule();
        tree.conditions.add(new SmartRule.Condition("dateTaken","gte","2026-03-08"));
        tree.conditions.add(new SmartRule.Condition("dateCollected","lte","2026-03-10"));
        var mixed=new SearchSpec();mixed.replaceTree(tree);
        assertTrue(mixed.filters.isEmpty());assertEquals(2,SmartRule.fromJson(mixed.advanced).conditions.size());
        var clock=ZonedDateTime.of(2026,3,8,15,30,0,0,ZoneId.of("America/New_York"));
        for(String field:SmartRule.DATE_FIELDS){
            var one=new SmartRule();one.conditions.add(new SmartRule.Condition(field,"eq","2026-03-08"));
            assertEquals(0,AlbumRules.dependencies(one.conditions,one.groups));
            for(String op:List.of("eq","calendarDays","rollingDays")){
                var c=one.conditions.get(0);c.op=op;c.value="eq".equals(op)?"2026-03-08":"1";
                var sql=QueryDefinition.compile(one,clock);
                assertTrue(sql.where.contains(SmartRule.NUM.get(field)));
                assertFalse(sql.where.contains("date("));
                assertEquals((op.equals("rollingDays")?24L:23L)*3600000,
                        Long.parseLong(sql.args.get(1))-Long.parseLong(sql.args.get(0)));
            }
        }
    }

    private static View find(SearchFilters panel,String tag){
        View v=panel.sheet.findViewById(android.R.id.content).findViewWithTag(tag);
        assertNotNull(tag,v);return v;
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void singleDatePickerKeepsBoundsAcrossClockSwitchesAndRotation()throws Exception{
        try(var host=Robolectric.buildActivity(GlobalSearchActivity.class).setup()){
            var a=host.get();a.showFilters("Date");
            var p=a.panel;
            assertTrue(((RadioButton)find(p,"date:dateModified")).isChecked());
            assertNull(find(p,"filterCard").findViewWithTag("date:takenModified"));
            find(p,"date:dateTaken").performClick();
            assertFalse(p.draft.spec.active());
            find(p,"week").performClick();
            String from=p.draft.input("minDate");
            find(p,"date:dateCollected").performClick();
            assertEquals(from,p.draft.input("minDate"));
            assertEquals(1,p.draft.advanced());
            host.recreate();a=host.get();p=a.panel;
            assertTrue(((RadioButton)find(p,"date:dateCollected")).isChecked());
            View card=find(p,"filterCard"),frame=(View)card.getParent();
            GalleryInteractionTest.layout(frame,360,820);
            frame.getViewTreeObserver().dispatchOnPreDraw();
            assertEquals(7,((android.view.ViewGroup)find(p,"weekdays")).getChildCount());
            for(String field:SmartRule.DATE_FIELDS){
                var choice=(RadioButton)find(p,"date:"+field);
                assertEquals(SmartRule.fieldLabel(field),choice.getText().toString());
                assertNull(choice.getButtonDrawable());
                assertTrue(choice.getWidth()>0&&choice.getRight()<=((View)choice.getParent()).getWidth());
            }
            // Inspect the calendar at its section header even when rotation restored the
            // previous scroll position at the top of the complete filters sheet.
            android.widget.ScrollView scroll=ReflectionHelpers.getField(p,"scroll");
            scroll.scrollTo(0,SearchSection.top(scroll,find(p,"row:Date")));
            capture(card,"search-date");
            find(p,"apply").performClick();
            SearchSpec committed=ReflectionHelpers.getField(a,"spec");
            assertEquals("dateCollected",committed.dateField());
            a.showFilters("Date");p=a.panel;
            find(p,"clear:Date").performClick();
            assertFalse(p.draft.spec.active());
            assertTrue(((RadioButton)find(p,"date:dateModified")).isChecked());
            find(p,"cancel").performClick();assertEquals("dateCollected",committed.dateField());
        }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void smartDateFieldsReuseTheSameCalendarAndRelativeChoices()throws Exception{
        try(var host=Robolectric.buildActivity(SmartAlbumActivity.class).setup()){
            var a=host.get();a.name.setCursorVisible(false);a.name.clearFocus();
            for(String field:SmartRule.DATE_FIELDS){
                a.openCondition(a.editor,null,new SmartRule.Condition(field,"eq","2026-03-08"));
                var form=a.activeForm;
                assertEquals(SmartRule.fieldLabel(field),form.field.getSelectedItem());
                assertEquals("当天",form.op.getSelectedItem());
                assertEquals("选择日期",form.choose.getText().toString());
                form.selectOp("lastMonths");
                assertEquals("lastMonths",form.value().op);
                assertEquals(View.VISIBLE,form.relativeDate.getVisibility());
                form.dateQuantity.setCursorVisible(false);form.dateQuantity.clearFocus();
                GalleryInteractionTest.layout(a.activeDialog.root,360,820);
                if(field.equals("dateCollected"))capture(a.activeDialog.root,"smart-date");
                a.activeDialog.confirm.performClick();assertNull(a.activeForm);
            }
            assertEquals(3,a.collect().conditions.size());
        }
    }

    private static void capture(View root,String name)throws Exception{
        File output=new File("build/reports/collected364");
        assertTrue(output.isDirectory()||output.mkdirs());
        var bitmap=Bitmap.createBitmap(root.getWidth(),root.getHeight(),Bitmap.Config.ARGB_8888);
        try(var out=new FileOutputStream(new File(output,name+".png"))){
            root.jumpDrawablesToCurrentState();
            root.draw(new Canvas(bitmap));
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,out));
        }finally{bitmap.recycle();}
    }
}
