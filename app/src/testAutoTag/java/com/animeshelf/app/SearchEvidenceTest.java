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
        q.term="";q.filters.put("rating","5");
        var pure=session(q,4);
        assertTrue(pure.summary(stop,x->{}).rows().isEmpty());
        assertEquals(4,pure.details(null,0,stop).get(0).size());
        pure.release();assertThrows(IllegalStateException.class,pure::check);
    }
}
