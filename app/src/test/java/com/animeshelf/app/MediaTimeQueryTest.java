package com.animeshelf.app;

import android.app.Activity;
import android.database.sqlite.SQLiteDatabase;
import android.os.Looper;
import com.animeshelf.app.grid.MediaRecyclerView;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk={29,34})
public class MediaTimeQueryTest {
    private static final List<String> SORTS=List.of("modified","collected","taken","takenModified");
    private final StackRepositoryTest fixture=new StackRepositoryTest();
    private AppDatabase db;
    private SQLiteDatabase sql;

    @Before public void start()throws Exception{
        fixture.prepare();
        db=fixture.db;
        sql=db.getWritableDatabase();
    }
    @After public void close(){if(db!=null)db.close();}

    private long image(String name,long collected,Long modified,Long taken){
        long id=fixture.image(name+".png","A/",collected,9,9,8).id;
        sql.execSQL("UPDATE media SET date_modified=?,date_taken=? WHERE id=?",new Object[]{modified,taken,id});
        return id;
    }

    private static List<Long> ids(List<Models.MediaItem> data){
        var out=new ArrayList<Long>();
        for(var m:data)out.add(m.id);
        return out;
    }

    private void check(LibraryQuery q,List<Long> expected){
        assertEquals(q.json(),expected,q.ids(db));
        var page=q.page(db,0,expected.size()+2);
        assertEquals(expected,ids(page));
        for(int start=0;start<page.size();start++){
            var anchor=q.cursorFor(page.get(start));
            int next=start+1;
            assertEquals(q.json()+" after "+start,expected.subList(next,Math.min(next+2,page.size())),
                    ids(q.pageAfter(db,anchor,2)));
        }
        assertEquals(expected.subList(3,5),ids(q.pageAfter(db,q.cursorFor(page.get(0)),2,2)));
        assertEquals(expected.subList(2,6),ids(q.page(db,2,4)));
        var where=q.where(db);
        String cols="m.id,"+MediaSections.expression(q.sort)+(q.foldStacks?",m.stack_id,cards.visible_count":"");
        String index=q.orderedIndexSql(where,q.browse(where,q.foldStacks),cols);
        List<Long> ordered=new ArrayList<>();
        try(var c=sql.rawQuery(index,where.args.toArray(new String[0]))){
            while(c.moveToNext())ordered.add(c.getLong(0));
        }
        assertEquals(q.json(),expected,ordered);
    }

    @Test public void eachTimeKeepsUnknownLastAndCursorStableInBothDirections()throws Exception{
        long a=image("a",20,40L,0L),b=image("b",10,20L,70L),c=image("c",10,20L,50L);
        long d=image("d",0,null,null),e=image("e",0,-5L,-8L),f=image("f",0,0L,0L);
        long g=image("g",60,43L,25L);
        var asc=Map.of("modified",List.of(b,c,a,g,d,e,f),"taken",List.of(g,c,b,d,e,a,f),
                "collected",List.of(b,c,a,g,d,e,f),"takenModified",List.of(g,a,c,b,e,d,f));
        var desc=Map.of("modified",List.of(g,a,c,b,f,e,d),"taken",List.of(b,c,g,f,a,e,d),
                "collected",List.of(g,a,c,b,f,e,d),"takenModified",List.of(b,c,a,g,f,d,e));
        var q=new LibraryQuery();
        for(String sort:SORTS){
            q.sort=sort;
            for(boolean up:List.of(true,false)){
                q.ascending=up;
                var expected=(up?asc:desc).get(sort);
                check(q,expected);
                q.mode="folder";q.folder="A";
                check(q,expected);
                q.mode="filter";q.folder="";
            }
        }
        // This member was collected first, but the older modification still determines the cover.
        long extra=image("copy",1,999L,999L);
        long stack=fixture.stacks.group(List.of(a,extra),null);
        assertEquals(a,fixture.stacks.groups(List.of(stack),null).get(0).cover());
        q.foldStacks=true;
        for(String sort:SORTS){
            q.sort=sort;q.ascending=true;check(q,asc.get(sort));
            q.ascending=false;check(q,desc.get(sort));
        }
    }

    @Test public void trashClockIsLocalAndStableAcrossEqualTimesAndUnknowns(){
        long a=image("a",10,11L,0L),b=image("b",20,22L,0L),c=image("c",30,33L,0L);
        long d=image("d",40,44L,0L),e=image("e",50,55L,0L),f=image("f",60,66L,0L);
        sql.execSQL("UPDATE media SET deleted=1,trashed_at=CASE id WHEN "+a+" THEN 300000000 WHEN "+b
                +" THEN 100000000 WHEN "+c+" THEN 300000000 WHEN "+d+" THEN 0 WHEN "+e+" THEN NULL ELSE 200000000 END");
        var q=new LibraryQuery();q.filter="trash";
        var order=new MediaSort(db.context(),q);
        order.read(q);
        assertEquals("trashed",q.sort);assertFalse(q.isAscending());
        check(q,List.of(c,a,f,b,d,e));
        try(var plan=sql.rawQuery("EXPLAIN QUERY PLAN SELECT m.id FROM media m WHERE m.deleted=1 AND m.hidden=0 ORDER BY "+q.order()+" LIMIT 240",null)){
            StringBuilder details=new StringBuilder();
            while(plan.moveToNext())details.append(plan.getString(3));
            assertTrue(details.toString(),details.toString().contains("idx_media_trash_time"));
            assertFalse(details.toString().contains("TEMP B-TREE"));
        }
        assertEquals(4,MediaSections.counts(db,q).size());
        var normal=new MediaSort(db.context(),new LibraryQuery());
        assertNotEquals(order.key("sort"),normal.key("sort"));
        order.prefs.edit().putBoolean(order.key("sortAscending"),true).apply();
        new MediaSort(db.context(),q).read(q);
        check(q,List.of(b,f,a,c,e,d));
        assertNotEquals("trashed",normal.sort());
        assertEquals("删除时间",SortControls.mediaFields(false,false,false,true,true).labels()[0]);
        assertFalse(Arrays.asList(SortControls.mediaFields(false,false,false,true).keys()).contains("trashed"));
    }

    @Test public void headingsCountsAndGroupSelectionUseTheSameLocalDate()throws Exception{
        ZoneId zone=ZoneId.systemDefault();
        long monday=LocalDate.of(2025,12,29).atStartOfDay(zone).toInstant().toEpochMilli();
        long january=LocalDate.of(2026,1,1).atStartOfDay(zone).toInstant().toEpochMilli();
        image("monday",monday,january-1,0L);
        image("sunday",monday-1,january,monday);
        image("new-year",january,monday-1,january-1);
        image("unknown",0,0L,0L);
        LibraryQuery q=new LibraryQuery();
        for(String sort:SORTS)for(String unit:List.of("day","week","month","year")){
            q.sort=sort;q.grouping=unit;
            var page=q.page(db,0,10);
            var counts=MediaSections.counts(db,q);
            var dates=new MediaSections.DateCounts(unit,zone);
            for(var item:page)dates.add(MediaSections.timestamp(item,sort));
            assertEquals(sort+"/"+unit,counts,dates.finish());
            var rows=MediaSections.rows(page,3,unit,sort,1,counts,TimeZone.getDefault());
            int headers=0;
            for(var row:rows)if(row.header){
                headers++;
                assertEquals(row.end-row.start,row.count);
                assertEquals(ids(page.subList(row.start,row.end)),MediaSections.groupIds(db,q,row.key));
            }
            assertEquals(counts.size(),headers);
        }
    }

    @Test @Config(sdk=34)
    public void foldedIndexAndFastScrollRespectTheSelectedClockAndCache()throws Exception{
        long a=image("one",1000,9000L,0L),b=image("two",2000,12000L,2000L);
        long c=image("three",4000,500L,7000L);
        long stack=fixture.stacks.group(List.of(a,b),null);
        try(var host=Robolectric.buildActivity(Activity.class).setup()){
            var activity=host.get();
            var grid=new MediaRecyclerView(activity);var adapter=new MediaAdapter(activity);
            grid.setMediaAdapter(adapter);activity.setContentView(grid);
            var pager=new PagedGrid(activity,grid,adapter,ignored->{});
            try{
                var q=new LibraryQuery();q.sort="collected";
                var first=load(pager,q);
                assertEquals(List.of(c,a),first.idList());
                assertEquals(4000,first.anchorNumeric[0]);
                assertEquals(new StackSelection.Card(stack,2),first.stacks.get(a));
                q.sort="modified";assertEquals(List.of(a,c),load(pager,q).idList());
                q.sort="taken";assertEquals(List.of(c,a),load(pager,q).idList());
                assertEquals("时间未知",pager.label(1));
                q.sort="collected";assertSame(first.ids,load(pager,q).ids);
                sql.execSQL("UPDATE media SET date_collected=10000 WHERE id="+a);
                assertEquals(List.of(a,c),load(pager,q).idList());
            }finally{pager.close();}
        }
    }

    private static PagedGrid.ScrollIndex load(PagedGrid pager,LibraryQuery q)throws Exception{
        pager.load(q);
        pager.worker.submit(()->{}).get(20,TimeUnit.SECONDS);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        return ReflectionHelpers.getField(pager,"index");
    }
}
