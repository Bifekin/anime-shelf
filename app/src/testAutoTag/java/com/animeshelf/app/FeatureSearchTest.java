package com.animeshelf.app;

import android.Manifest;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.os.CancellationSignal;
import android.os.OperationCanceledException;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static com.animeshelf.app.GlobalSearch.Category.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class FeatureSearchTest {
    final AssistReviewTest fixture=new AssistReviewTest();
    AssistStore store;
    SQLiteDatabase sql;
    FeatureLexicon lex;
    final CancellationSignal stop=new CancellationSignal();
    @Before public void start()throws Exception{
        fixture.setup();
        Shadows.shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.READ_MEDIA_IMAGES);
        store=fixture.store;
        sql=store.db();
        lex=FeatureLexicon.get(fixture.context,stop);
    }
    @After public void close(){fixture.stop();}

    void media(int n){
        sql.execSQL("WITH RECURSIVE data(i) AS (SELECT 1 UNION ALL SELECT i+1 FROM data WHERE i<?)"
                +" INSERT INTO media(id,uri,name,size,date_modified) SELECT i,"
                +"'content://media/external_primary/images/media/'||i,i||'.jpg',1024,i FROM data",new Object[]{n});
    }
    byte[] raw(int... features){
        byte[] raw=new byte[lex.words.length];
        for(int id:features)raw[id]=(byte)211;
        return raw;
    }
    void recognize(int from,int to,int... features)throws Exception{
        byte[] raw=raw(features);
        sql.execSQL("INSERT OR REPLACE INTO "+store.engine.table+"(media_id,model,uri,bytes,modified,width,height,scores)"
                        +" SELECT id,?,uri,size,date_modified,width,height,? FROM media WHERE id BETWEEN ? AND ?",
                new Object[]{store.engine.id,AssistStore.pack(raw),from,to});
        sql.execSQL("INSERT OR REPLACE INTO "+store.engine.table+"_candidates(media_id,format,payload)"
                        +" SELECT id,2,? FROM media WHERE id BETWEEN ? AND ?",
                new Object[]{AssistRank.encodeCandidatesFromRaw(fixture.context,store.engine,raw),from,to});
    }
    long count(String table){return DatabaseUtils.longForQuery(sql,"SELECT count(*) FROM "+table,null);}
    SearchSpec request(String word,GlobalSearch.Category... fields){
        var q=new SearchSpec();q.term=word;q.fields.clear();q.fields.addAll(Arrays.asList(fields));return q;
    }
    void expect(SearchSpec q,Long... ids){
        var actual=q.raw(fixture.db,stop);Collections.sort(actual);assertEquals(Arrays.asList(ids),actual);
        LibraryQuery grid=q.query();grid.foldStacks=false;
        var displayed=grid.ids(fixture.db);
        Collections.sort(displayed);
        assertEquals(actual,displayed);
    }
    @Test public void unionAndExclusionUseIndividualImagesBeforeFolding()throws Exception{
        media(6);
        recognize(1,2,61);
        recognize(4,4,1564);
        recognize(5,5,61);
        long tag=fixture.db.createTag("蓝发");
        for(long id:new long[]{1,3})fixture.db.addTagToMedia(id,tag,"MANUAL",1);
        sql.execSQL("INSERT INTO assist_rejected(feature,media_id) VALUES('blue_hair',5)");
        expect(request("蓝发",TAGS),1L,3L);
        assertFalse(FeatureIndex.installed(sql));
        var mixed=request("蓝发",TAGS,MODEL_FEATURES);
        for(String word:List.of("蓝发","blue_hair"," Blue   Hair ","BLUE__HAIR"))
            expect(request(word,MODEL_FEATURES),1L,2L);
        expect(mixed,1L,2L,3L);
        mixed.filters.put("untagged","1");
        expect(mixed,2L);
        fixture.db.addTagToMedia(2,tag,"MANUAL",1);expect(mixed);
        var q=request("蓝发",MODEL_FEATURES);
        expect(q,1L,2L);
        sql.execSQL("DELETE FROM assist_rejected");expect(q,1L,2L,5L);
        var search=FeatureSearch.prepare(fixture.db,q,stop,null);
        assertTrue(search.explain(2,stop).contains("blue_hair"));
        assertEquals("",search.explain(4,stop));
        assertEquals(4,count("feature_posting"));
        sql.execSQL("UPDATE media SET rating=5 WHERE id=4");
        q.filters.put("rating","5");expect(q);
        sql.execSQL("UPDATE media SET rating=5 WHERE id=1");expect(q,1L);
        assertEquals(4,count("feature_posting"));
    }
    @Test public void persistentExclusionsFollowMappingsWithoutRebuilding() throws Exception{
        media(3);recognize(1,3,61);
        long t=fixture.db.createTag("blue hair");
        var q=request("蓝发",MODEL_FEATURES);
        expect(q,1L,2L,3L);
        sql.execSQL("INSERT INTO assist_ignore_tags VALUES("+t+")");expect(q);
        long other=fixture.db.createTag("冷色发型");
        store.map("blue_hair",other);expect(q,1L,2L,3L);
        expect(request("冷色发型",MODEL_FEATURES));
        sql.execSQL("INSERT INTO autotag_excluded(media_id,tag_id) VALUES(3,"+other+")");expect(q,1L,2L);
        sql.execSQL("INSERT INTO assist_ignore_features(feature,label) VALUES('blue_hair','蓝发')");expect(q);
        sql.execSQL("DELETE FROM assist_ignore_features");expect(q,1L,2L);
        assertEquals(3,count("feature_posting"));
        assertEquals(0,count("feature_state WHERE status<>1"));
    }
    @Test public void clearRebuildCorruptPayloadReplacementAndInterruption()throws Exception{
        media(300);recognize(1,300,61);
        sql.execSQL("UPDATE "+store.engine.table+"_candidates SET payload=x'01' WHERE media_id=3");
        var q=request("蓝发",MODEL_FEATURES);
        var cancel=new CancellationSignal();
        assertThrows(OperationCanceledException.class,()->FeatureIndex.ensure(store,lex,cancel,m->cancel.cancel()));
        assertFalse(FeatureIndex.ready(sql,"bad"));
        assertEquals(300,q.raw(fixture.db,stop).size());
        assertEquals(300,count("feature_posting"));
        recognize(2,2,1564);recognize(2,2,61);recognize(2,2,1564);
        assertEquals(1,count("feature_state WHERE status=0"));
        assertEquals(299,count("feature_posting"));
        expect(request("blue hairband",MODEL_FEATURES),2L);
        sql.execSQL("DELETE FROM "+store.engine.table+" WHERE media_id=2");
        expect(request("blue hairband",MODEL_FEATURES));
        recognize(2,2,1564);
        expect(request("blue hairband",MODEL_FEATURES),2L);
        sql.execSQL("UPDATE "+store.engine.table+" SET scores=? WHERE media_id=2",new Object[]{AssistStore.pack(raw())});
        expect(request("blue hairband",MODEL_FEATURES));
        assertEquals(300,count("feature_state WHERE status=1"));
        FeatureIndex.clear(sql);
        assertFalse(FeatureIndex.installed(sql));assertEquals(300,count(store.engine.table));
        assertEquals(299,q.raw(fixture.db,stop).size());
    }
    @Test public void visibilityFilesAndReplacementAtConstantCount()throws Exception{
        media(8);recognize(1,8,61);
        var q=request("蓝发",MODEL_FEATURES);
        sql.execSQL("UPDATE media SET hidden=(id=2),excluded=(id=3),deleted=(id=4),offline=(id=5),is_video=(id=6)");
        sql.execSQL("UPDATE media SET size=2048 WHERE id=7");
        sql.execSQL("UPDATE media SET uri='file:///does-not-exist.jpg' WHERE id=8");
        sql.execSQL("UPDATE "+store.engine.table+" SET uri='file:///does-not-exist.jpg' WHERE media_id=8");
        expect(q,1L);
        var current=FeatureSearch.prepare(fixture.db,q,stop,null);
        current.requireSame(List.of(1L));
        assertThrows(IllegalStateException.class,()->current.requireSame(List.of(2L)));
        sql.execSQL("UPDATE media SET hidden=(id=1) WHERE id IN(1,2)");
        expect(q,2L);assertThrows(IllegalStateException.class,current::check);
        sql.execSQL("UPDATE "+store.engine.table+" SET uri=? WHERE media_id=2",new Object[]{ModelRecommendationArchive.PENDING});
        expect(q);
        sql.execSQL("UPDATE "+store.engine.table+" SET uri=(SELECT uri FROM media WHERE id=2) WHERE media_id=2");expect(q,2L);
        Shadows.shadowOf(RuntimeEnvironment.getApplication()).denyPermissions(Manifest.permission.READ_MEDIA_IMAGES);
        expect(q);
    }
    @Test public void optInOnlyAndHistorySafeguards()throws Exception{
        media(2);
        var q=request("蓝发",MODEL_FEATURES);
        var copy=SearchSpec.parse(q.json());assertEquals(q.fields,copy.fields);
        assertThrows(IllegalArgumentException.class,()->q.rule(fixture.db,true));
        assertThrows(IllegalArgumentException.class,()->QueryDefinition.text("蓝发",q.fields));
        assertThrows(IllegalArgumentException.class,()->SearchSpec.parse(q.json().replace("MODEL_FEATURES","FUTURE")));
        assertFalse(new SearchSpec().fields.contains(MODELS));
        assertFalse(new SearchSpec().fields.contains(MODEL_FEATURES));
        var old=SearchSpec.parse(request("Haruka",MODELS).json());
        assertEquals(EnumSet.of(MODELS),old.fields);
        recognize(1,1,61);expect(old,1L);
        expect(request("蓝发",MODELS));expect(request("Haruka",MODEL_FEATURES));
        expect(request("我没有匹配的模型特征",MODEL_FEATURES));
        assertTrue(lex.find("女仆",stop).ids().length>=2);
        assertArrayEquals(new int[]{61},lex.find("blue hair",stop).ids());
        assertTrue(lex.find("a",stop).ids().length>FeatureLexicon.LIMIT);
        assertFalse(lex.find("a",stop).exact());
        assertTrue(lex.find("蓝",stop).ids().length>FeatureLexicon.LIMIT);
        assertFalse(lex.find("蓝",stop).exact());
        assertTrue(lex.find("白",stop).exact());
        assertTrue(lex.findNormalized("blue hair",stop).exact());
        assertTrue(lex.findNormalized("a",stop).ids().length>FeatureLexicon.LIMIT);
    }
    @Test public void fixedSnapshotAllowsEditsAndOnlyPrunesLostAccess()throws Exception{
        media(5);recognize(1,2,61);
        long tag=fixture.db.createTag("蓝发");
        fixture.db.addTagToMedia(4,tag,"MANUAL",1);
        var mixed=request("蓝发",TAGS,MODEL_FEATURES);
        var prepared=FeatureSearch.prepare(fixture.db,mixed,stop,null);
        var ids=mixed.raw(fixture.db,stop);
        prepared.requireSame(ids);
        var fixed=GlobalSearch.snapshotIds(fixture.db,ids,stop,prepared);
        assertTrue(FeatureSearch.fixed(fixed));
        recognize(1,1,1564);recognize(3,3,61);
        sql.execSQL("UPDATE media SET rating=5 WHERE id=1");
        FeatureSearch.prune(fixture.db,fixed.rule,stop);
        assertEquals(Set.of(1L,2L,4L),new HashSet<>(fixed.ids(fixture.db)));
        expect(mixed,2L,3L,4L);
        sql.execSQL("UPDATE media SET hidden=1 WHERE id=2");
        FeatureSearch.prune(fixture.db,fixed.rule,stop);
        sql.execSQL("UPDATE media SET hidden=0 WHERE id=2");
        assertEquals(Set.of(1L,4L),new HashSet<>(fixed.ids(fixture.db)));
        Shadows.shadowOf(RuntimeEnvironment.getApplication()).denyPermissions(Manifest.permission.READ_MEDIA_IMAGES);
        FeatureSearch.prune(fixture.db,fixed.rule,stop);
        assertEquals(List.of(4L),fixed.ids(fixture.db));
        GlobalSearch.discardSnapshot(fixture.db,fixed.rule);
        assertEquals(0,count("global_search_media"));
    }
    @Test public void partialStackNeverBorrowsSiblingEvidence()throws Exception{
        media(6);recognize(1,2,61);
        sql.execSQL("INSERT INTO media_stacks(id,cover_media_id,created_at,updated_at) VALUES(1,3,0,0)");
        sql.execSQL("INSERT INTO media_stack_items(media_id,stack_id,sort_order) SELECT id,1,id FROM media WHERE id<=3");
        sql.execSQL("UPDATE media SET rating=5 WHERE id=3");
        var q=request("蓝发",MODEL_FEATURES);
        assertEquals(List.of(1L),q.query().ids(fixture.db));
        q.filters.put("rating","5");expect(q);
        sql.execSQL("UPDATE media SET rating=5 WHERE id=2");expect(q,2L);
        assertEquals(List.of(2L),q.query().ids(fixture.db));
        q.filters.clear();q.fold=false;assertEquals(List.of(2L,1L),q.query().ids(fixture.db));
    }
    @Test public void damagedSourceDegradesMixedSearchAndStopsPureModelUntilReplaced()throws Exception{
        media(2);recognize(1,1,61);
        long tag=fixture.db.createTag("蓝发");
        sql.execSQL("INSERT INTO media_tags(media_id,tag_id,confirmed) VALUES(2,"+tag+",1)");
        sql.execSQL("UPDATE "+store.engine.table+" SET scores=x'ff' WHERE media_id=1");
        var pureModel=request("蓝发",MODEL_FEATURES);
        assertThrows(IllegalStateException.class,()->pureModel.raw(fixture.db,stop));
        assertEquals(1,count("feature_state WHERE status=2"));
        var mixed=request("蓝发",MODEL_FEATURES,TAGS);
        var degraded=FeatureSearch.prepare(fixture.db,mixed,stop,null);
        assertTrue(degraded.isDegraded());
        assertEquals(FeatureSearch.DEGRADED_NOTICE,degraded.notice);
        assertEquals(0,degraded.modelCount());
        assertEquals(List.of(2L),degraded.raw(stop));
        recognize(1,1,61);expect(mixed,1L,2L);
        assertEquals(0,count("feature_state WHERE status=2"));
        String stamp=AssistRecommendationCache.revision(sql);
        FeatureIndex.clear(sql);
        expect(mixed,1L,2L);
        assertEquals(stamp,AssistRecommendationCache.revision(sql));
        assertEquals(1,count("media_tags"));
    }
    @Test public void changedVocabularyAndInFlightReplacementCannotPublishStaleRows()throws Exception{
        media(200);recognize(1,199,61);
        FeatureIndex.ensure(store,lex,stop,null);
        sql.execSQL("UPDATE feature_meta SET fingerprint='discard me'");
        FeatureIndex.ensure(store,lex,stop,message->{
            try{recognize(1,1,1564);recognize(200,200,1564);}
            catch(Exception e){throw new AssertionError(e);}
        });
        expect(request("blue hairband",MODEL_FEATURES),1L,200L);
        assertEquals(200,count("feature_state WHERE status=1"));
        assertEquals(200,count("feature_posting"));
        assertEquals(0,count("feature_state WHERE status=0"));
    }
    @Test public void historyAndLegacyAlbumUseIndependentFields()throws Exception{
        media(2);recognize(1,2,61);
        var old=request("Haruka",MODELS);
        var rule=old.rule(fixture.db,true);
        old=request("蓝发",MODEL_FEATURES);
        old.advanced=rule.toJson();
        expect(old,1L,2L);
        var h=new SearchHistory(fixture.context);h.enabled=true;h.record(old);
        assertTrue(SearchSpec.parse(new SearchHistory(fixture.context).recent.get(0).query()).modelSearch());
        var fields=QueryDefinition.textSpec(QueryDefinition.text("Haruka",EnumSet.of(MODELS)));
        assertTrue(fields.choices(true).contains(MODELS));
        assertFalse(fields.choices(true).contains(MODEL_FEATURES));
        assertFalse(new SearchSpec().choices(false).contains(MODELS));
        expect(fields,1L,2L);
        assertTrue(FeatureIndex.usage(fixture.db).contains("条"));
    }
    @Test public void allNamesakesMatchButRejectionsArePerTypedKey()throws Exception{
        int[] words=lex.find("女仆",stop).ids();
        assertTrue(words.length>1);media(words.length+1);
        for(int i=0;i<words.length;i++)recognize(i+1,i+1,words[i]);
        recognize(words.length+1,words.length+1,words);
        var q=request("女仆",MODEL_FEATURES);
        assertEquals(words.length+1,q.raw(fixture.db,stop).size());
        String key=lex.words[words[0]].key();
        store.ignore(new AssistStore.Ignore(0,key,"女仆"),true);
        List<Long> expected=q.raw(fixture.db,stop);
        assertEquals(words.length,expected.size());assertFalse(expected.contains(1L));
        assertTrue(expected.contains(words.length+1L));
        assertEquals(new HashSet<>(expected),new HashSet<>(q.query().ids(fixture.db)));
        assertArrayEquals(lex.findNormalized("蓝色",stop).ids(),lex.find("蓝色",stop).ids());
        assertTrue(lex.find("蓝色",stop).ids().length>128);
        assertFalse(lex.find("蓝色",stop).exact());
        var artist=Arrays.stream(lex.words).filter(AssistRank::artist).findFirst().orElseThrow();
        assertTrue(Arrays.stream(lex.find(artist.key,stop).ids()).anyMatch(x->x==artist.id));
    }

    @Test public void cancelledInitialBuildResumesFromCommittedPage()throws Exception{
        media(500);recognize(1,500,61);
        // Force an interruption after one full page, inside a later transaction.
        FeatureIndex.ensure(store,lex,stop,null);
        sql.execSQL("DELETE FROM feature_posting");
        sql.execSQL("DELETE FROM feature_state");
        sql.execSQL("UPDATE feature_meta SET complete=0,cursor=0,processed=0");
        sql.execSQL("CREATE TRIGGER limited_space BEFORE INSERT ON feature_posting WHEN NEW.media_id=132"
                +" BEGIN SELECT RAISE(ABORT,'interrupted'); END");
        assertThrows(android.database.sqlite.SQLiteException.class,()->FeatureIndex.ensure(store,lex,stop,null));
        assertEquals(128,count("feature_posting"));
        assertEquals(1,count("feature_meta WHERE complete=0 AND cursor=128 AND processed=128"));
        sql.execSQL("DROP TRIGGER limited_space");
        assertEquals(500,request("蓝发",MODEL_FEATURES).raw(fixture.db,stop).size());
        assertEquals(500,count("feature_state WHERE status=1"));
        assertEquals(1,count("feature_meta WHERE complete=1 AND cursor=500 AND processed=500"));
        assertEquals(500,count(store.engine.table));
    }
    @Test public void largePartialSelectionIsBoundedAndKeepsLongIds(){
        var set=new FeatureSearch.Ids();
        for(long n=1;n<=1300;n++)set.add(5000000000L+n);
        var args=new ArrayList<String>();
        String rows=set.rows(args);
        assertEquals(6,args.size());
        assertEquals(1300,DatabaseUtils.longForQuery(sql,"SELECT count(*) FROM ("+rows+")",args.toArray(new String[0])));
        assertEquals(1,DatabaseUtils.longForQuery(sql,"SELECT 5000001300 IN ("+rows+")",args.toArray(new String[0])));
    }
}
