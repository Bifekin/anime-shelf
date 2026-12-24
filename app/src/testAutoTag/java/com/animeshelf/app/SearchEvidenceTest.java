package com.animeshelf.app;

import android.os.CancellationSignal;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static com.animeshelf.app.GlobalSearch.Category.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk=34)
public class SearchEvidenceTest {
    final FeatureSearchTest f=new FeatureSearchTest();
    final CancellationSignal stop=f.stop;
    @Before public void start()throws Exception{f.start();}
    @After public void close(){f.close();}
    SearchEvidence session(SearchSpec q,int n){
        var db=f.fixture.db;
        return new SearchEvidence(db,q,BrowseIndexCache.revision(db),q.modelSearch()?FeatureSearch.prepare(db,q,stop,null):null,n);
    }
    @Test public void mixedGroupsAndPermissions()throws Exception{
        f.media(8);f.recognize(1,5,61);
        long tag=f.fixture.db.createTag("发型");
        f.sql.execSQL("INSERT INTO tag_aliases(alias,tag_id) VALUES('蓝发',"+tag+"),('蓝发角色',"+tag+")");
        for(long id:new long[]{1,6,7})f.fixture.db.addTagToMedia(id,tag,"MANUAL",1);
        var e=session(f.request("蓝发",TAGS,MODEL_FEATURES),7);
        var summary=e.summary(stop,x->{});
        assertEquals(Set.of(2L,3L,4L,5L),e.features.exclusive(stop));
        assertTrue(summary.overlap());
        assertEquals(2,summary.rows().size());
        var m=e.details(MODEL_FEATURES,0,stop).get(0);
        assertEquals(5,m.size());
        var t=e.details(TAGS,0,stop).get(0);
        assertEquals(3,t.size());assertTrue(t.title().contains("别名"));
        var tq=e.open(t,stop);
        assertFalse(FeatureSearch.fixed(tq));
        assertEquals(Set.of(1L,6L,7L),new HashSet<>(tq.ids(f.fixture.db)));
        var mq=e.open(m,stop);
        assertTrue(mq.rule.startsWith("features:"));
        assertEquals(5,mq.ids(f.fixture.db).size());
        var d=e.details(null,0,stop).get(0);
        var mixed=e.open(d,stop);
        assertTrue(mixed.rule.startsWith("mixed:"));
        assertEquals(4,f.count("global_search_media WHERE token='"+mixed.rule+"#model'"));
        assertTrue(e.explain(1,stop).contains("别名"));assertFalse(e.explain(2,stop).contains("别名"));
        f.recognize(2,2,1564);f.recognize(8,8,61);
        assertThrows(IllegalStateException.class,()->e.open(m,stop));
    }
    @Test public void distributionPagesAndCancellation(){
        f.media(87);
        f.sql.execSQL("UPDATE media SET extension='type_'||id");
        var e=session(f.request(".jpg",FILES),87);
        var seen=new HashSet<String>();
        for(int offset=0;offset<=80;offset+=40){
            var page=e.details(null,offset,stop);
            for(var row:page.subList(0,Math.min(40,page.size())))assertTrue(seen.add(row.value()));
        }
        assertEquals(88,seen.size());
        var canceled=new CancellationSignal();canceled.cancel();
        assertThrows(android.os.OperationCanceledException.class,()->e.summary(canceled,x->fail()));
    }
    @Test public void extensionIsNotEvidence(){
        f.media(5);
        f.sql.execSQL("UPDATE media SET name=CASE WHEN id=4 THEN 'demo.mp4.jpg' ELSE id||'.mp4' END,"
                +" extension=CASE WHEN id=4 THEN 'jpg' ELSE 'mp4' END,is_video=id<>4 WHERE id<=4");
        var e=session(f.request(".mp4",FILES),4);
        assertEquals(4,e.summary(stop,x->{}).rows().get(0).size());
        var distribution=e.details(null,0,stop);
        assertEquals(4,distribution.size());
        for(var row:distribution){
            assertEquals(row.title().equals("视频")||row.title().equals("MP4")?3:1,row.size());
            assertEquals(row.size(),e.open(row,stop).ids(f.fixture.db).size());
        }
        assertTrue(e.explain(4,stop).contains("demo.mp4.jpg"));
        assertFalse(FeatureIndex.installed(f.sql));
    }
    @Test public void statusAndPureFilters(){
        f.media(10);
        f.sql.execSQL("UPDATE media SET rating=5 WHERE id<=4");
        var q=f.request("五星",STATUS,FILES);
        var e=session(q,4);
        assertEquals(4,e.summary(stop,x->{}).rows().get(0).size());
        assertTrue(e.explain(2,stop).contains("评分"));
        assertNull(e.explain(9,stop));
        q.term="";q.filters.put("rating","5");
        var pure=session(q,4);
        assertTrue(pure.summary(stop,x->{}).rows().isEmpty());
        assertEquals(4,pure.details(null,0,stop).get(0).size());
        assertEquals("",pure.explain(2,stop));
        assertNull(pure.explain(9,stop));
        pure.release();assertThrows(IllegalStateException.class,pure::check);
    }
    @Test public void stackSiblingAndPathAndCrossTypeOffset()throws Exception{
        f.media(6);
        f.sql.execSQL("INSERT INTO media_stacks(id,cover_media_id,created_at,updated_at) VALUES(1,1,1,1)");
        f.sql.execSQL("INSERT INTO media_stack_items(media_id,stack_id,sort_order) VALUES(1,1,0),(2,1,1)");
        f.sql.execSQL("UPDATE media SET volume='primary',relative_path='Pictures/Cosplay',path='/storage/emulated/0/Pictures/Cosplay/1.jpg',extension='jpg',is_video=0 WHERE id=1");
        f.sql.execSQL("UPDATE media SET extension='gif',is_video=0 WHERE id=2");
        f.sql.execSQL("UPDATE media SET extension='mp4',is_video=1 WHERE id=3");
        f.recognize(1,1,61);
        var modelSearch=session(f.request("蓝发",MODEL_FEATURES),1);
        assertTrue(modelSearch.explain(1,stop).contains("blue_hair"));
        assertEquals(SearchEvidence.STACK_SIBLING,modelSearch.explain(2,stop));
        assertNull(modelSearch.explain(3,stop));

        var pathSearch=session(f.request("Cosplay",PATHS),1);
        String pathReason=pathSearch.explain(1,stop);
        assertEquals("文件夹和路径　primary/Pictures/Cosplay",pathReason);
        assertEquals(SearchEvidence.STACK_SIBLING,pathSearch.explain(2,stop));
        assertNull(pathSearch.explain(3,stop));

        var pure=f.request("",FILES);pure.filters.put("extension","jpg");
        var pureEvidence=session(pure,4);
        assertEquals("",pureEvidence.explain(1,stop));
        assertEquals(SearchEvidence.STACK_SIBLING,pureEvidence.explain(2,stop));
        assertNull(pureEvidence.explain(3,stop));

        var allSpec=f.request("",FILES);allSpec.filters.put("minSize","0");
        var all=session(allSpec,6);
        var full=all.details(null,0,stop);
        assertTrue(full.size()>=6);
        assertEquals(full.subList(1,full.size()),all.details(null,1,stop));
        assertEquals(full.subList(2,full.size()),all.details(null,2,stop));
        assertEquals(full.subList(3,full.size()),all.details(null,3,stop));
    }

    private String queryPlan(String sql,List<String> args){
        var lines=new ArrayList<String>();
        try(var c=f.sql.rawQuery("EXPLAIN QUERY PLAN "+sql,args.toArray(new String[0]))){
            while(c.moveToNext())lines.add(c.getString(c.getColumnCount()-1));
        }
        return String.join("\n",lines);
    }

    @Test public void uncachedExplainAvoidsFullScanAndMatchesCached(){
        f.media(8);
        f.sql.execSQL("UPDATE media SET name=CASE WHEN id=1 THEN 'cover.jpg' WHEN id=2 THEN 'alt.png'"
                +" WHEN id=3 THEN 'hidden.png' WHEN id=4 THEN 'offline.png' ELSE id||'.png' END,"
                +" rating=CASE WHEN id=1 THEN 5 ELSE 1 END,"
                +" hidden=CASE WHEN id=3 THEN 1 ELSE 0 END,"
                +" offline=CASE WHEN id=4 THEN 1 ELSE 0 END");
        f.sql.execSQL("INSERT INTO media_stacks(id,cover_media_id,created_at,updated_at) VALUES(1,1,1,1)");
        f.sql.execSQL("INSERT INTO media_stack_items(media_id,stack_id,sort_order) VALUES(1,1,0),(2,1,1),(3,1,2),(4,1,3)");
        long tag=f.fixture.db.createTag("蓝发");
        f.fixture.db.addTagToMedia(1,tag,"MANUAL",1);
        f.sql.execSQL("INSERT INTO tag_groups(id,name) VALUES(1,'蓝发组')");
        f.sql.execSQL("INSERT INTO tag_group_items(group_id,tag_id) VALUES(1,"+tag+")");

        var fileQuery=f.request(".j",FILES);
        var uncached=session(fileQuery,1);
        var bounds=uncached.boundsSql(stop);
        var boundsArgs=new ArrayList<String>();boundsArgs.add("1");boundsArgs.addAll(bounds.args);
        String boundsPlan=queryPlan("SELECT 1 FROM media m WHERE m.id=? AND ("+bounds.where+") LIMIT 1",boundsArgs);
        assertFalse(boundsPlan,boundsPlan.contains("SCAN media")||boundsPlan.contains("SCAN m"));
        assertTrue(boundsPlan,boundsPlan.contains("INTEGER PRIMARY KEY"));

        var text=uncached.itemTextPredicate(stop);
        var sibArgs=new ArrayList<String>();sibArgs.add("1");sibArgs.add("2");sibArgs.addAll(bounds.args);sibArgs.addAll(text.args);
        String siblingPlan=queryPlan("SELECT 1 FROM media m WHERE m.stack_id=? AND m.stack_id>0 AND m.id<>? AND ("
                +bounds.where+") AND ("+text.where+") LIMIT 1",sibArgs);
        assertFalse(siblingPlan,siblingPlan.contains("SCAN media")||siblingPlan.contains("SCAN m"));
        assertTrue(siblingPlan,siblingPlan.contains("idx_media_stack"));

        String cachedSiblingPlan=queryPlan("SELECT m.id FROM media m WHERE m.stack_id=? AND m.stack_id>0 AND m.id<>?",
                List.of("1","2"));
        assertFalse(cachedSiblingPlan,cachedSiblingPlan.contains("SCAN media")||cachedSiblingPlan.contains("SCAN m"));
        assertTrue(cachedSiblingPlan,cachedSiblingPlan.contains("idx_media_stack"));

        var cached=session(fileQuery,1);
        cached.summary(stop,x->{});
        for(long id:new long[]{1,2,3,4,5}){
            assertEquals("id="+id,cached.explain(id,stop),uncached.explain(id,stop));
        }
        assertEquals("文件名　cover.jpg",uncached.explain(1,stop));
        assertEquals(SearchEvidence.STACK_SIBLING,uncached.explain(2,stop));
        assertNull(uncached.explain(3,stop));
        assertNull(uncached.explain(4,stop));
        assertNull(uncached.explain(5,stop));

        var taggedQuery=f.request(".j",FILES);
        taggedQuery.filters.put("tag:"+tag,"蓝发");
        taggedQuery.filters.put("rating","5");
        var uncachedFiltered=session(taggedQuery,1);
        var fBounds=uncachedFiltered.boundsSql(stop);
        var fArgs=new ArrayList<String>();fArgs.add("1");fArgs.addAll(fBounds.args);
        String filteredPlan=queryPlan("SELECT 1 FROM media m WHERE m.id=? AND ("+fBounds.where+") LIMIT 1",fArgs);
        assertFalse(filteredPlan,filteredPlan.contains("SCAN media")||filteredPlan.contains("SCAN m"));
        assertFalse(filteredPlan,filteredPlan.contains("LIST SUBQUERY"));
        assertTrue(filteredPlan,filteredPlan.contains("INTEGER PRIMARY KEY"));

        var cachedFiltered=session(taggedQuery,1);
        cachedFiltered.summary(stop,x->{});
        for(long id:new long[]{1,2,3,4,5}){
            assertEquals("filtered id="+id,cachedFiltered.explain(id,stop),uncachedFiltered.explain(id,stop));
        }

        var legacyQuery=f.request("蓝发",GROUPS,TAGS);
        legacyQuery.legacy=true;
        var uncachedLegacy=session(legacyQuery,1);
        var cachedLegacy=session(legacyQuery,1);
        cachedLegacy.summary(stop,x->{});
        for(long id:new long[]{1,2,3,4,5}){
            assertEquals("legacy id="+id,cachedLegacy.explain(id,stop),uncachedLegacy.explain(id,stop));
        }
        assertTrue(uncachedLegacy.explain(1,stop).contains("标签组"));
    }
}
