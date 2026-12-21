package com.animeshelf.app;

import android.Manifest;
import org.robolectric.Shadows;
import org.robolectric.RuntimeEnvironment;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk=34,shadows=TrashDeletionTest.PermissionEnvironment.class)
public class PersonalRankTest {
    private final AssistReviewTest fixture=new AssistReviewTest();
    private AssistStore store;
    private AppDatabase db;
    private List<AssistRank.Feature> vocabulary;
    private long tag;
    private int providerId;
    private Models.MediaItem first,second;
    @Before public void setup()throws Exception{
        fixture.setup();
        TrashDeletionTest.PermissionEnvironment.allowed=false;
        Shadows.shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.READ_MEDIA_IMAGES);
        db=fixture.db;
        store=fixture.store;
        vocabulary=AssistRank.load(fixture.context);
        tag=db.createTag("收藏风格");
        first=sample("上衣","serafuku=240","pleated_skirt=240");
        second=sample("领结","serafuku=240","bow=240");
    }
    @After public void finish(){fixture.stop();}

    private Models.MediaItem sample(String name,String... features)throws Exception{
        Models.MediaItem m=new Models.MediaItem();
        m.name=name+".png";m.relativePath="Pictures/";
        m.uri="content://media/external_primary/images/media/"+(++providerId);
        m.width=m.height=100;m.size=1024;m.dateModified=10;
        m=db.getMedia(db.upsertMedia(m));
        byte[] values=new byte[vocabulary.size()];
        for(String feature:features){
            String[] parts=feature.split("=");
            int i=vocabulary.stream().filter(x->x.key.equals(parts[0])).findFirst().orElseThrow().id;
            values[i]=(byte)Integer.parseInt(parts[1]);
        }
        assertTrue(store.cache(m,name,AssistStore.pack(values),"fixtures"));
        return m;
    }
    private void confirm(long target,Models.MediaItem... images){
        for(var image:images)db.addTagToMedia(image.id,target,"MANUAL",1);
    }
    private void enable(){
        confirm(tag,first,second);
        assertEquals(1,PersonalSettings.save(store,List.of(tag),true,null));
    }
    private AssistRank.Result rank(Models.MediaItem... images){
        return AssistRank.recommend(store,vocabulary,List.of(images),()->false);
    }
    private AssistRank.Row target(AssistRank.Result result){
        return result.known.stream().filter(r->r.tag==tag).findFirst().orElseThrow();
    }

    @Test public void selectionBoundariesAndDensePersonalResults()throws Exception{
        boolean full="1".equals(System.getenv("ANIMESHELF_PROFILE_FULL"));
        int size=full?50000:1000;
        var example=sample("待核对","serafuku=240");
        List<Long> targets=new ArrayList<>();
        for(int i=0;i<(full?100:10);i++){
            long id=db.createTag("着装风格"+i);
            confirm(id,first,second);
            targets.add(id);
        }
        assertEquals(targets.size(),PersonalSettings.save(store,targets,true,null));
        rank(example); // Generate one valid sparse cache, then clone it inside this sandbox.
        var sql=store.db();
        String scores=store.engine.table;
        sql.execSQL("WITH RECURSIVE items(n) AS (VALUES(1) UNION ALL SELECT n+1 FROM items WHERE n<"+size+")"
                +" INSERT INTO media(uri,name,size,width,height,date_modified)"
                +" SELECT 'content://media/external_primary/images/media/'||(n+1000),'look-'||n,1024,100,100,10 FROM items");
        sql.execSQL("INSERT INTO "+scores+"(media_id,model,uri,bytes,modified,width,height,scores)"
                +" SELECT m.id,w.model,m.uri,m.size,m.date_modified,m.width,m.height,w.scores FROM media m"
                +" JOIN "+scores+" w ON w.media_id=? WHERE m.id>?",new Object[]{example.id,example.id});
        sql.execSQL("INSERT INTO "+scores+"_candidates(media_id,format,payload)"
                +" SELECT m.id,c.format,c.payload FROM media m JOIN "+scores+"_candidates c ON c.media_id=?"
                +" WHERE m.id>?",new Object[]{example.id,example.id});
        var images=db.rawMedia("SELECT * FROM media WHERE id>"+example.id+" ORDER BY id",null);
        assertEquals(size,images.size());
        if(full)for(String join:List.of("JOIN","CROSS JOIN")){
            String query="SELECT r.tag_id,m.id,m.stack_id FROM media_tags r "+join+" media m ON m.id=r.media_id"
                    +store.join()+" WHERE r.tag_id=? AND "+AutoTagStore.visible()
                    +" AND m.hidden=0 AND w.media_id IS NOT NULL AND r.confirmed=1"
                    +" ORDER BY ((m.id*73856093)&2147483647),m.id LIMIT 24";
            String[] args={String.valueOf(targets.get(0))};
            try(var cursor=sql.rawQuery("EXPLAIN QUERY PLAN "+query,args)){
                while(cursor.moveToNext())System.out.println("Sample plan "+join+" "+cursor.getString(3));
            }
            long start=System.nanoTime();
            for(long id:targets)try(var cursor=sql.rawQuery(query,new String[]{String.valueOf(id)})){
                assertEquals(2,cursor.getCount());
            }
            System.out.println("Sample read "+join+" ms="+(System.nanoTime()-start)/1000000);
        }
        for(int limit:full?new int[]{100,511,512,513,1000,10000,size}:new int[]{100,511,512,513,1000}){
            var slice=images.subList(0,limit);
            for(int turn=0;turn<(full&&limit>=10000?6:2);turn++){
                if(turn%2==0)PersonalSettings.save(store,List.of(targets.get(targets.size()-1)),true,turn==2?2:0);
                long start=System.nanoTime();
                var snap=AssistRecommendationCache.sessionSnapshot(store,slice);
                AtomicInteger progress=new AtomicInteger();
                var read=AssistRecommendationCache.load(fixture.context,store,vocabulary,slice,snap,()->false,null,
                        n->progress.incrementAndGet());
                long elapsed=(System.nanoTime()-start)/1000000;
                assertNotNull(read.key());
                assertEquals(limit,read.result().indexed);
                assertEquals(4,read.result().known.size());
                for(var row:read.result().known){
                    assertTrue(row.scores.hasPersonal());
                    assertEquals(limit,row.scores.size());
                    assertEquals(0,row.scores.rawCount());
                }
                System.out.println("Personal pipeline images="+limit+" tags="+targets.size()+" turn="+turn
                        +" millis="+elapsed+" progress="+progress.get());
                if((limit<512||turn%2==0)!=(progress.get()>0)){
                    for(var log:org.robolectric.shadows.ShadowLog.getLogs())
                        if(log.tag.contains("AtomicFile")||log.tag.contains("AssistRecommendations"))
                            System.out.println("Summary diagnostic "+log.msg);
                    fail("Unexpected cache state "+limit+" turn "+turn);
                }
            }
        }
    }

    @Test public void emptyAndDuplicateGeneralProfilesDoNotUnlockAutomaticSuggestions()throws Exception{
        var empty=sample("角色","hatsune_miku=255");
        var duplicate=sample("同版","serafuku=240","pleated_skirt=240");
        var candidate=sample("单例候选","serafuku=240","pleated_skirt=240");
        confirm(tag,first,empty,duplicate);
        PersonalSettings.save(store,List.of(tag),true,null);
        assertEquals(1,AssistRank.references(store,tag,()->false).positive().size());
        assertTrue(rank(candidate).known.isEmpty());
        assertTrue(AssistRank.backfill(store,vocabulary,new LibraryQuery(),tag,List.of(),Set.of(),()->false)
                .scores().containsKey(candidate.id));
        confirm(tag,second);
        assertEquals(Set.of(candidate.id),target(rank(first,candidate,second)).scores.keySet());
        db.getWritableDatabase().execSQL("UPDATE media SET hidden=1 WHERE id=?",new Object[]{second.id});
        assertTrue(rank(candidate).known.isEmpty());
    }

    @Test public void mappedPersonalAndDualHitsStayIndependentAcrossSlicesAndDisk()throws Exception{
        store.link("blue_sky",tag);
        enable();
        var pure=sample("纯样例","serafuku=240");
        store.db().execSQL("WITH RECURSIVE seq(n) AS (VALUES(1) UNION ALL SELECT n+1 FROM seq WHERE n<1024)"
                +" INSERT INTO media(uri,name) SELECT 'content://personal/'||n,'pad-'||n FROM seq");
        var dual=sample("双命中","serafuku=240","pleated_skirt=240","blue_sky=220");
        var model=sample("仅模型","blue_sky=250");
        var images=db.rawMedia("SELECT * FROM media ORDER BY id",null);
        for(int turn=0;turn<3;turn++){
            AssistRank.Result result;
            if(turn==0)result=rank(pure,dual,model);
            else{
                var progress=new AtomicInteger();
                var snap=AssistRecommendationCache.snapshot(store,images);
                result=AssistRecommendationCache.load(fixture.context,store,vocabulary,images,snap,
                        ()->false,null,n->progress.incrementAndGet()).result();
                assertEquals(turn==1,progress.get()>0);
            }
            var row=target(result);
            assertEquals("blue_sky",row.feature.key());
            assertEquals(3,row.scores.size());
            assertEquals(2,row.scores.rawCount());
            assertEquals(235,row.scores.rawMean(),1e-6);
            assertEquals(220,row.scores.rawScore(dual.id));
            assertTrue(row.scores.fit(dual.id)>.60f);
            assertEquals(-1,row.scores.rawScore(pure.id));
            assertNull(row.scores.source(pure.id));
            assertEquals(Math.sqrt(.5),row.scores.fit(pure.id),1e-6);
            assertEquals(-1,row.scores.fit(model.id),0);
            assertEquals(Set.of(model.id,dual.id),row.filtered(1).scores.keySet());
            assertEquals(Set.of(pure.id,dual.id),row.filtered(2).scores.keySet());
            assertEquals("blue_sky",row.filtered(2).scores.source(dual.id));
            assertEquals(row.scores.fit(dual.id),row.filtered(1).scores.fit(dual.id),0);
        }
        // A revoked historical sample can no longer participate in the persisted summary.
        Shadows.shadowOf(RuntimeEnvironment.getApplication()).denyPermissions(Manifest.permission.READ_MEDIA_IMAGES);
        var refreshed=AssistRecommendationCache.recommend(fixture.context,store,vocabulary,images,()->false);
        assertFalse(target(refreshed).scores.hasPersonal());
        assertEquals(Set.of(model.id,dual.id),target(refreshed).scores.keySet());
    }

    @Test public void hundredAndFirstTargetCompetesByFitWithoutDisplacingMappedOrDualHits()throws Exception{
        var query=sample("组合","serafuku=240","pleated_skirt=240","blue_sky=220");
        List<Long> tags=new ArrayList<>();
        for(int i=0;i<105;i++)tags.add(db.createTag("风格候选-"+i));
        store.db().execSQL("INSERT INTO media_tags(media_id,tag_id,source,confidence,confirmed)"
                +" SELECT m.id,t.id,'MANUAL',1,1 FROM media m CROSS JOIN tags t WHERE m.id IN (?,?) AND t.name LIKE '风格候选-%'",
                new Object[]{first.id,second.id});
        long mapped=tags.get(104);
        store.link("blue_sky",mapped);
        List<Long> last=tags.subList(99,105);
        assertEquals(6,PersonalSettings.save(store,last,true,null));
        var hits=rank(query).known;
        assertEquals(Set.of(last.get(0),last.get(1),last.get(2),last.get(3),mapped),ids(hits));
        assertTrue(hits.stream().allMatch(r->r.scores.hasPersonal()));
        PersonalSettings.save(store,List.of(last.get(0)),false,null);
        assertEquals(new HashSet<>(last.subList(1,6)),ids(rank(query).known));
        PersonalSettings.save(store,last,false,null);
        var modelOnly=rank(query).known;
        assertEquals(Set.of(mapped),ids(modelOnly));
        assertFalse(modelOnly.get(0).scores.hasPersonal());
        var pools=PersonalSamples.rankPools(store,vocabulary,new TreeSet<>(tags.subList(1,105)),
                Set.of(tags.get(0)),()->false,null);
        var shared=pools.legacy().get(tags.get(0)).positive.get(0);
        for(var pool:pools.examples().values())assertSame(shared,pool.positive.get(0));
        assertEquals(105,PersonalSettings.save(store,tags,true,null));
        assertEquals(Set.of(tags.get(0),tags.get(1),tags.get(2),tags.get(3),mapped),ids(rank(query).known));
    }

    private static Set<Long> ids(List<AssistRank.Row> rows){
        Set<Long> out=new HashSet<>();
        for(var row:rows)out.add(row.tag);
        return out;
    }

    @Test public void exclusionAppliesToEveryPairEvenWhenSampleBudgetIsExceeded()throws Exception{
        store.link("blue_sky",tag);
        enable();
        List<Models.MediaItem> excluded=new ArrayList<>();
        for(int i=0;i<36;i++)excluded.add(sample("排除-"+i,"blue_sky=220"));
        var dual=sample("双来源","serafuku=240","pleated_skirt=240","blue_sky=220");
        assertEquals(36,store.reject(null,tag,excluded,false).size());
        assertEquals(1,AssistRank.references(store,tag,()->false).negative().size());
        assertTrue(AssistRank.recommend(store,vocabulary,excluded,()->false).known.isEmpty());
        assertTrue(AssistRank.backfill(store,vocabulary,new LibraryQuery(),tag,List.of(),Set.of(),()->false)
                .scores().keySet().stream().noneMatch(id->excluded.stream().anyMatch(m->m.id==id)));
        assertEquals(220,target(rank(dual)).scores.rawScore(dual.id));
        assertFalse(target(rank(dual)).scores.hasPersonal());
        assertEquals(36,store.reject(null,tag,excluded,true).size());
        assertTrue(target(rank(dual)).scores.hasPersonal());
        store.reject("blue_sky",0,List.of(dual),false);
        var personal=target(rank(dual));
        assertNull(personal.feature);
        assertTrue(personal.scores.hasPersonal());
        store.reject(null,tag,List.of(dual),false);
        assertTrue(rank(dual).known.isEmpty());
    }

    @Test public void prioritizeDistinctStacksButKeepDiverseSiblingsAndNeverAssumeCoverIsPositive()throws Exception{
        var third=sample("散图","night=255");
        var cover=sample("未标封面","kimono=220");
        enable();
        confirm(tag,third);
        var before=AssistRecommendationCache.revision(store.db());
        new StackRepository(db).group(List.of(first.id,second.id,cover.id),new LibraryQuery());
        assertNotEquals(before,AssistRecommendationCache.revision(store.db()));
        var ids=AssistRank.references(store,tag,()->false).positive();
        assertEquals(Set.of(first.id,second.id,third.id),new HashSet<>(ids));
        assertTrue(ids.indexOf(third.id)<2);
        assertFalse(ids.contains(cover.id));
        db.removeTagFromMedia(third.id,tag);
        assertEquals(Set.of(first.id,second.id),new HashSet<>(AssistRank.references(store,tag,()->false).positive()));
    }

    @Test public void boundedSamplingReportsInsufficientAndCanRecoverBeyondFirstPage()throws Exception{
        List<Models.MediaItem> pictures=new ArrayList<>();
        for(int i=0;i<96;i++)pictures.add(sample("差分-"+i,"serafuku=240"));
        confirm(tag,pictures.toArray(new Models.MediaItem[0]));
        var refs=AssistRank.references(store,tag,()->false);
        assertEquals(1,refs.positive().size());
        assertTrue(refs.limited());
        pictures.sort(Comparator.comparingLong(item->(item.id*73856093L)&2147483647L));
        var changed=pictures.get(47);
        assertTrue(store.cache(changed,changed.name.replace(".png",""),store.score(second.id),"fixtures"));
        refs=AssistRank.references(store,tag,()->false);
        assertEquals(List.of(pictures.get(0).id,changed.id),refs.positive());
        assertFalse(refs.limited());
    }

    @Test public void reorderedCandidatesKeepEvidenceAndConfidenceSortingIndependent(){
        var result=new AssistRank.Result();
        var f=vocabulary.stream().filter(x->x.key.equals("blue_sky")).findFirst().orElseThrow();
        var dual=new AssistRank.Row(tag,null,"混合");
        dual.add(3,196,-1,null,.96f);
        dual.add(2,134,134,f,-1);
        dual.add(3,150,150,f,-1);
        dual.add(1,186,-1,null,.91f);
        assertEquals(.935d,dual.scores.fitMean(),1e-6);
        assertEquals(142d,dual.scores.rawMean(),1e-6);
        assertEquals(Set.of(2L,3L),dual.filtered(1).scores.keySet());
        assertEquals(Set.of(1L,3L),dual.filtered(2).scores.keySet());
        var pure=new AssistRank.Row(tag+1,null,"纯示例");
        pure.add(1,205,-1,null,1);
        var model=new AssistRank.Row(tag+2,f,"纯模型");
        model.add(1,131,195,f,-1);
        result.known.addAll(List.of(pure,dual,model));
        AssistRank.order(result,AssistRank.SORT_CONFIDENCE);
        assertEquals(List.of(model,dual,pure),result.known);
    }

    @Test public void thresholdOnUnroundedFitAndOneTimeBackfillPreserveChoices()throws Exception{
        var query=sample("边界","serafuku=240","night=145");
        store.link("blue_sky",tag);
        enable();
        var current=target(rank(query));
        assertTrue(current.scores.fit(query.id)>.6f&&current.scores.fit(query.id)<.7f);
        PersonalSettings.save(store,List.of(tag),null,1);
        assertTrue(rank(query).known.isEmpty());
        PersonalSettings.save(store,List.of(tag),false,0);
        assertTrue(rank(query).known.isEmpty());
        assertFalse(AssistRank.backfill(store,vocabulary,new LibraryQuery(),tag,List.of(),Set.of(),()->false).scores().containsKey(query.id));
        assertTrue(AssistRank.backfill(store,vocabulary,new LibraryQuery(),tag,List.of(),Set.of(),()->false,true).scores().containsKey(query.id));
        assertFalse(PersonalSettings.load(store).get(tag).enabled());
        assertFalse(AssistRank.backfill(store,vocabulary,new LibraryQuery(),tag,List.of(query.id),Set.of(),()->false).scores().containsKey(query.id));
    }
}
