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

    static void assertPointLookupPlan(String plan,String requiredMediaAccess){
        assertFalse("Unexpected table scan:\n"+plan,
                java.util.regex.Pattern.compile("(?i)\\bSCAN\\s+(TABLE\\s+)?(media|m|media_tags|mt|tag_group_items|gi|album_items|ai|media_origin|o)\\b")
                        .matcher(plan).find());
        assertFalse("Unexpected table-backed LIST SUBQUERY:\n"+plan,
                java.util.regex.Pattern.compile("(?i)LIST\\s+SUBQUERY[^\\n]*\\n\\s*(SEARCH|SCAN)\\b")
                        .matcher(plan).find());
        assertFalse("Unexpected tag-wide index lookup:\n"+plan,
                plan.contains("idx_media_tags_tag_media"));
        assertTrue("Expected "+requiredMediaAccess+" access on media:\n"+plan,
                java.util.regex.Pattern.compile("(?i)SEARCH\\s+(TABLE\\s+)?media\\b.*"+java.util.regex.Pattern.quote(requiredMediaAccess))
                        .matcher(plan).find());
    }

    private void assertParityAndPlan(SearchSpec query,int count,long[] ids,String label){
        var uncached=session(query,count);
        assertFalse(label+" uncached must not have cached ids",uncached.hasCachedMembers());
        var bounds=uncached.boundsSql(stop);
        var boundsArgs=new ArrayList<String>();boundsArgs.add("1");boundsArgs.addAll(bounds.args);
        assertPointLookupPlan(
                queryPlan("SELECT 1 FROM media m WHERE m.id=? AND ("+bounds.where+") LIMIT 1",boundsArgs),
                "INTEGER PRIMARY KEY");
        var cached=session(query,count);
        cached.details(null,0,stop);
        assertTrue(label+" cached must populate ids",cached.hasCachedMembers());
        for(long id:ids){
            assertEquals(label+" id="+id,cached.explain(id,stop),uncached.explain(id,stop));
        }
        uncached.release();
        cached.release();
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
        long tag2=f.fixture.db.createTag("双马尾");
        long accented=f.fixture.db.createTag("Éclair");
        f.fixture.db.addTagToMedia(1,tag,"MANUAL",1);
        f.fixture.db.addTagToMedia(1,tag2,"MANUAL",1);
        f.fixture.db.addTagToMedia(5,tag2,"MANUAL",1);
        f.fixture.db.addTagToMedia(1,accented,"MANUAL",1);
        f.sql.execSQL("INSERT INTO tag_groups(id,name) VALUES(1,'蓝发组')");
        f.sql.execSQL("INSERT INTO tag_group_items(group_id,tag_id) VALUES(1,"+tag+")");
        long album=f.fixture.db.createAlbum("测试相册",null,false,null);
        f.fixture.db.addToAlbum(album,List.of(1L));

        long[] probeIds={1,2,3,4,5};
        var fileQuery=f.request(".j",FILES);
        assertParityAndPlan(fileQuery,1,probeIds,"files");
        var uncached=session(fileQuery,1);
        var bounds=uncached.boundsSql(stop);
        var text=uncached.itemTextPredicate(stop);
        var sibArgs=new ArrayList<String>();sibArgs.add("1");sibArgs.add("2");sibArgs.addAll(bounds.args);sibArgs.addAll(text.args);
        assertPointLookupPlan(
                queryPlan("SELECT 1 FROM media m WHERE m.stack_id=? AND m.stack_id>0 AND m.id<>? AND ("
                        +bounds.where+") AND ("+text.where+") LIMIT 1",sibArgs),
                "idx_media_stack");
        assertPointLookupPlan(
                queryPlan("SELECT m.id FROM media m WHERE m.stack_id=? AND m.stack_id>0 AND m.id<>?",List.of("1","2")),
                "idx_media_stack");
        assertEquals("文件名　cover.jpg",uncached.explain(1,stop));
        assertEquals(SearchEvidence.STACK_SIBLING,uncached.explain(2,stop));
        assertNull(uncached.explain(3,stop));
        assertNull(uncached.explain(4,stop));
        assertNull(uncached.explain(5,stop));
        uncached.release();

        var allTagsQuery=f.request(".j",FILES);
        allTagsQuery.filters.put("tag:"+tag,"蓝发");
        allTagsQuery.filters.put("tag:"+tag2,"双马尾");
        allTagsQuery.filters.put("rating","5");
        assertParityAndPlan(allTagsQuery,1,probeIds,"allTags");

        var anyTagsQuery=f.request("",FILES);
        anyTagsQuery.filters.put("tag:"+tag,"蓝发");
        anyTagsQuery.filters.put("tag:"+tag2,"双马尾");
        anyTagsQuery.filters.put("any","1");
        assertParityAndPlan(anyTagsQuery,2,probeIds,"anyTags");

        var tagGroupQuery=f.request("",FILES);
        tagGroupQuery.filters.put("tagGroup:1","蓝发组");
        assertParityAndPlan(tagGroupQuery,1,probeIds,"tagGroup");

        var albumQuery=f.request("",FILES);
        albumQuery.filters.put("album:"+album,"测试相册");
        assertParityAndPlan(albumQuery,1,probeIds,"album");

        var advancedText=new SmartRule();
        advancedText.conditions.add(new SmartRule.Condition("mediaText","eq",
                QueryDefinition.text(".j",EnumSet.of(FILES))));
        var mediaTextQuery=new SearchSpec();
        mediaTextQuery.replaceTree(advancedText);
        assertParityAndPlan(mediaTextQuery,1,probeIds,"mediaText");

        var accentedQuery=f.request("éclair",TAGS);
        assertParityAndPlan(accentedQuery,1,probeIds,"accented");

        var legacyQuery=f.request("蓝发",GROUPS,TAGS);
        legacyQuery.legacy=true;
        legacyQuery.filters.put("tagGroup:1","蓝发组");
        assertParityAndPlan(legacyQuery,1,probeIds,"legacy");
        var uncachedLegacy=session(legacyQuery,1);
        assertTrue(uncachedLegacy.explain(1,stop).contains("标签组"));
        uncachedLegacy.release();
    }

    @Test public void nonAsciiMetadataExplainMatchesGlobalSearchPerFieldSemantics(){
        f.media(3);
        f.sql.execSQL("UPDATE media SET camera_make='佳能 EOS',camera_model='',stack_id=1 WHERE id=1");
        f.sql.execSQL("UPDATE media SET camera_make='佳能',camera_model='EOS',stack_id=1 WHERE id=2");
        f.sql.execSQL("INSERT INTO media_stacks(id,cover_media_id,created_at,updated_at) VALUES(1,1,1,1)");
        f.sql.execSQL("INSERT INTO media_stack_items(media_id,stack_id,sort_order) VALUES(1,1,0),(2,1,1)");

        var metaQuery=f.request("佳能 EOS",METADATA);
        assertEquals(List.of(1L),metaQuery.raw(f.fixture.db,stop));
        assertParityAndPlan(metaQuery,1,new long[]{1,2,3},"nonAsciiMeta");
        var uncachedMeta=session(metaQuery,1);
        assertEquals("媒体属性　佳能 EOS",uncachedMeta.explain(1,stop));
        assertEquals(SearchEvidence.STACK_SIBLING,uncachedMeta.explain(2,stop));
        assertNull(uncachedMeta.explain(3,stop));
        uncachedMeta.release();

        var advancedMeta=new SmartRule();
        advancedMeta.conditions.add(new SmartRule.Condition("mediaText","eq",
                QueryDefinition.text("佳能 EOS",EnumSet.of(METADATA))));
        var mediaTextMeta=new SearchSpec();
        mediaTextMeta.replaceTree(advancedMeta);
        assertEquals(List.of(1L),mediaTextMeta.raw(f.fixture.db,stop));
        assertParityAndPlan(mediaTextMeta,1,new long[]{1,2,3},"nonAsciiMediaText");
        var uncachedAdv=session(mediaTextMeta,1);
        assertEquals("",uncachedAdv.explain(1,stop));
        assertEquals(SearchEvidence.STACK_SIBLING,uncachedAdv.explain(2,stop));
        assertNull(uncachedAdv.explain(3,stop));
        uncachedAdv.release();
    }

    @Test public void negatedMetadataMediaTextHandlesNullAndEmptyColumns(){
        f.media(4);
        f.sql.execSQL("UPDATE media SET camera_make='佳能',camera_model=NULL,lens=NULL,stack_id=1 WHERE id=1");
        f.sql.execSQL("UPDATE media SET camera_make='索尼',camera_model=NULL,lens=NULL,stack_id=1 WHERE id=2");
        f.sql.execSQL("UPDATE media SET camera_make='索尼',camera_model='',lens='',stack_id=1 WHERE id=3");
        f.sql.execSQL("UPDATE media SET camera_make=NULL,camera_model=NULL,lens=NULL,relative_path=NULL WHERE id=4");
        f.sql.execSQL("INSERT INTO media_stacks(id,cover_media_id,created_at,updated_at) VALUES(1,1,1,1)");
        f.sql.execSQL("INSERT INTO media_stack_items(media_id,stack_id,sort_order) VALUES(1,1,0),(2,1,1),(3,1,2)");

        var excludeCanon=new SmartRule();
        excludeCanon.not=true;
        excludeCanon.conditions.add(new SmartRule.Condition("mediaText","eq",
                QueryDefinition.text("佳能",EnumSet.of(METADATA))));
        var query=new SearchSpec();
        query.replaceTree(excludeCanon);

        assertEquals(List.of(2L,3L,4L),query.raw(f.fixture.db,stop));
        assertParityAndPlan(query,3,new long[]{1,2,3,4},"negatedNonAsciiMeta");
        var uncached=session(query,3);
        assertEquals(SearchEvidence.STACK_SIBLING,uncached.explain(1,stop));
        assertEquals("",uncached.explain(2,stop));
        assertEquals("",uncached.explain(3,stop));
        assertEquals("",uncached.explain(4,stop));
        uncached.release();
    }
}
