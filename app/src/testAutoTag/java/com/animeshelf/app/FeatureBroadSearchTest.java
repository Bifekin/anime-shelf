package com.animeshelf.app;

import android.Manifest;
import android.database.Cursor;
import android.os.CancellationSignal;
import android.os.OperationCanceledException;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static com.animeshelf.app.GlobalSearch.Category.*;
import static org.junit.Assert.*;

/**
 * Comprehensive F01-F12 verification for local-valid model feature search.
 * Uses an independent brute-force reference oracle on isolated synthetic datasets.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class FeatureBroadSearchTest {
    final FeatureSearchTest f=new FeatureSearchTest();
    private String[] zhRefs;

    @Before public void start()throws Exception{
        f.start();
        zhRefs=HarukaTranslations.load(f.fixture.context);
    }
    @After public void close(){f.close();}

    /** Independent brute-force dictionary matcher (no production lookup code). */
    private List<Integer> refDict(String term,boolean exactOnly){
        String norm=term.replaceAll("[_\\s\\p{Z}]+"," ").trim().toLowerCase(Locale.ROOT);
        List<Integer> out=new ArrayList<>();
        for(var w:f.lex.words){
            if(!AssistRank.linkable(w))continue;
            String l=w.label.replaceAll("[_\\s\\p{Z}]+"," ").trim().toLowerCase(Locale.ROOT);
            String z=zhRefs!=null&&zhRefs[w.id]!=null
                    ?zhRefs[w.id].replaceAll("[_\\s\\p{Z}]+"," ").trim().toLowerCase(Locale.ROOT):null;
            boolean isExact=norm.equals(l)||norm.equals(z);
            if(exactOnly){
                if(isExact)out.add(w.id);
            }else if(!isExact&&(l.contains(norm)||(z!=null&&z.contains(norm)))){
                out.add(w.id);
            }
        }
        return out;
    }

    /** Independent brute-force reference oracle over (mediaId -> set of recognized featureIds). */
    private Map<Integer,Set<Long>> refEvaluate(Map<Long,Set<Integer>> recognized,List<Integer> dictIds,
                                               Set<Long> visibleScope,Set<String> ignoredFeatures,
                                               Map<Long,Set<String>> rejected,Map<String,Long> targets,
                                               Set<Long> ignoredTags,Map<Long,Set<Long>> excluded){
        Set<Integer> allowedDict=new HashSet<>(dictIds);
        Map<Integer,Set<Long>> byFeature=new TreeMap<>();
        for(var entry:recognized.entrySet()){
            long mid=entry.getKey();
            if(!visibleScope.contains(mid))continue;
            for(int fid:entry.getValue()){
                if(!allowedDict.contains(fid))continue;
                String key=f.lex.words[fid].key();
                if(ignoredFeatures.contains(key))continue;
                if(rejected.getOrDefault(mid,Set.of()).contains(key))continue;
                Long target=targets.get(key);
                if(target!=null&&(ignoredTags.contains(target)||excluded.getOrDefault(mid,Set.of()).contains(target)))continue;
                byFeature.computeIfAbsent(fid,k->new TreeSet<>()).add(mid);
            }
        }
        return byFeature;
    }

    /** F01: Real Haruka dictionary broad terms + 40-image recognized library + cache bounds. */
    @Test public void f01RealDictionaryBroadTermsAndReferenceOracle()throws Exception{
        List<Integer> blueIds=refDict("蓝",false);
        assertTrue("Expected >256 dictionary matches for 蓝",blueIds.size()>256);
        f.media(50);
        Map<Long,Set<Integer>> rec=new HashMap<>();
        for(int i=0;i<36;i++){
            int f1=blueIds.get(i%12);
            int f2=blueIds.get((i+1)%12);
            f.recognize(i+1,i+1,f1,f2);
            rec.put((long)(i+1),new HashSet<>(List.of(f1,f2)));
        }
        int ignoredFid=blueIds.get(12);
        f.recognize(37,40,ignoredFid);
        for(long id=37;id<=40;id++)rec.put(id,Set.of(ignoredFid));
        String ignoredKey=f.lex.words[ignoredFid].key();
        f.store.ignore(new AssistStore.Ignore(0,ignoredKey,"ignored"),true);

        long tag=f.fixture.db.createTag("蓝色天空");
        for(long id:new long[]{1,2,41,42,43})f.fixture.db.addTagToMedia(id,tag,"MANUAL",1);
        Set<Long> allScope=new HashSet<>();
        for(long i=1;i<=50;i++)allScope.add(i);

        // Compare against independent brute-force oracle for "蓝"
        var refBlue=refEvaluate(rec,blueIds,allScope,Set.of(ignoredKey),Map.of(),Map.of(),Set.of(),Map.of());
        Set<Long> refMedia=new TreeSet<>();
        refBlue.values().forEach(refMedia::addAll);
        assertEquals(12,refBlue.size());
        assertEquals(36,refMedia.size());

        var qBlue=f.request("蓝",MODEL_FEATURES);
        var prepared=FeatureSearch.prepare(f.fixture.db,qBlue,f.stop,null);
        assertEquals("",prepared.notice);
        assertEquals(new ArrayList<>(refMedia),prepared.raw(f.stop));
        assertEquals(36,prepared.modelCount());
        var ev=new SearchEvidence(f.fixture.db,qBlue,BrowseIndexCache.revision(f.fixture.db),prepared,36);
        var details=ev.details(MODEL_FEATURES,0,f.stop);
        assertEquals(12,details.size());
        for(var row:details){
            int fid=Integer.parseInt(row.value());
            assertEquals(refBlue.get(fid).size(),row.size());
        }
        for(long id:refMedia){
            String why=prepared.explain(id,f.stop);
            for(int fid:rec.get(id))assertTrue(why.contains(f.lex.words[fid].key));
        }
        assertEquals("",prepared.explain(37,f.stop));

        // Union with ordinary tag search: 36 model + 5 tag - 2 overlap = 39
        var qMixed=f.request("蓝",TAGS,MODEL_FEATURES);
        var mixed=FeatureSearch.prepare(f.fixture.db,qMixed,f.stop,null);
        assertEquals(36,mixed.modelCount());
        assertEquals(39,mixed.raw(f.stop).size());
        f.expect(qMixed,concatSorted(refMedia,List.of(41L,42L,43L)));

        // All required real-dictionary broad terms succeed with zero exception
        for(String term:List.of("蓝","蓝色","白","黑","少女","制服","a")){
            var q=f.request(term,MODEL_FEATURES);
            List<Long> actual=q.raw(f.fixture.db,f.stop);
            List<Integer> exactRef=refDict(term,true);
            var exactHits=refEvaluate(rec,exactRef,allScope,Set.of(ignoredKey),Map.of(),Map.of(),Set.of(),Map.of());
            Map<Integer,Set<Long>> expectedMap=exactHits;
            if(exactHits.isEmpty()){
                expectedMap=refEvaluate(rec,refDict(term,false),allScope,Set.of(ignoredKey),Map.of(),Map.of(),Set.of(),Map.of());
            }
            Set<Long> expectedIds=new TreeSet<>();
            expectedMap.values().forEach(expectedIds::addAll);
            Collections.sort(actual);
            assertEquals("Mismatch for term: "+term,new ArrayList<>(expectedIds),actual);
        }

        // Verify dictionary cache remains strictly bounded even after "a" (67k+) and 50 terms
        for(int i=0;i<50;i++)f.lex.find("term_cache_check_"+i,f.stop);
        f.lex.find("a",f.stop);
        assertTrue(f.lex.cachedEntryCount()<=32);
        assertTrue(f.lex.cachedIdTotal()<=8192);
    }

    /** F02: Local valid feature counts 0, 1, 255, 256, 257, 512, 1000, 1001 + cross-batch dedup + pagination. */
    @Test public void f02FeatureCountBoundariesUpTo1001()throws Exception{
        List<Integer> blueIds=refDict("蓝",false);
        assertTrue("Need >=1001 dictionary matches for 蓝",blueIds.size()>=1001);
        for(int k:new int[]{0,1,255,256,257,512,1000,1001}){
            f.sql.execSQL("DELETE FROM "+f.store.engine.table);
            f.sql.execSQL("DELETE FROM "+f.store.engine.table+"_candidates");
            f.sql.execSQL("DELETE FROM media");
            FeatureIndex.clear(f.sql);
            int totalMedia=k==0?5:k+2;
            f.media(totalMedia);
            if(k>0){
                // Media 1..k each uniquely has blueIds[i-1] (so 257th and 1001st features have unique media)
                for(int i=0;i<k;i++){
                    f.recognize(i+1,i+1,blueIds.get(i));
                }
                // Media k+1 spans batch boundaries (first, 256th, 257th, last feature) -> must count ONCE!
                List<Integer> cross=new ArrayList<>();
                cross.add(blueIds.get(0));
                if(k>=256)cross.add(blueIds.get(255));
                if(k>=257)cross.add(blueIds.get(256));
                if(k>=1001)cross.add(blueIds.get(1000));
                else if(k>1)cross.add(blueIds.get(k-1));
                f.recognize(k+1,k+1,cross.stream().mapToInt(Integer::intValue).toArray());
            }
            LibrarySchema.bumpLibraryRevision(f.sql);
            var q=f.request("蓝",MODEL_FEATURES);
            var search=FeatureSearch.prepare(f.fixture.db,q,f.stop,null);
            int expectedMedia=k==0?0:k+1;
            assertEquals("k="+k+" raw count",expectedMedia,search.raw(f.stop).size());
            assertEquals("k="+k+" model count",expectedMedia,search.modelCount());
            LibraryQuery grid=q.query();grid.foldStacks=false;
            assertEquals("k="+k+" grid count",expectedMedia,grid.ids(f.fixture.db).size());
            if(k>0){
                assertTrue("k="+k+" must contain unique last media",search.hasModel(k));
                assertTrue("k="+k+" must contain cross-batch media",search.hasModel(k+1));
                if(k>=257)assertTrue("k="+k+" must contain 257th unique media",search.hasModel(257));
                String whyCross=search.explain(k+1,f.stop);
                assertTrue(whyCross.contains(f.lex.words[blueIds.get(0)].key));
                if(k>=257)assertTrue(whyCross.contains(f.lex.words[blueIds.get(256)].key));
                if(k>=1001)assertTrue(whyCross.contains(f.lex.words[blueIds.get(1000)].key));
            }
            if(k==1001){
                var ev=new SearchEvidence(f.fixture.db,q,BrowseIndexCache.revision(f.fixture.db),search,expectedMedia);
                List<SearchEvidence.Row> allRows=new ArrayList<>();
                for(int offset=0;;offset+=40){
                    var page=ev.details(MODEL_FEATURES,offset,f.stop);
                    int take=Math.min(40,page.size());
                    allRows.addAll(page.subList(0,take));
                    if(page.size()<=40)break;
                }
                assertEquals("All 1001 distinct features must appear in details",1001,allRows.size());
                // Open subset for the 257th feature and the 1001st feature
                int fid257=blueIds.get(256), fid1001=blueIds.get(1000);
                var row257=allRows.stream().filter(r->r.value().equals(""+fid257)).findFirst().orElseThrow();
                var row1001=allRows.stream().filter(r->r.value().equals(""+fid1001)).findFirst().orElseThrow();
                assertEquals(2,row257.size());
                assertEquals(2,row1001.size());
                var sub257=ev.open(row257,f.stop);
                assertEquals(Set.of(257L,1002L),new HashSet<>(sub257.ids(f.fixture.db)));
                GlobalSearch.discardSnapshot(f.fixture.db,sub257.rule);
                var sub1001=ev.open(row1001,f.stop);
                assertEquals(Set.of(1001L,1002L),new HashSet<>(sub1001.ids(f.fixture.db)));
                GlobalSearch.discardSnapshot(f.fixture.db,sub1001.rule);
            }
        }
    }

    /** F03: Exact priority, normalization, homonyms, single-char role notice, artist/character/zh. */
    @Test public void f03ExactPriorityHomonymsAndSingleCharRole()throws Exception{
        List<Integer> blueHairContains=refDict("蓝发",false);
        assertFalse(blueHairContains.isEmpty());
        int containsFid=blueHairContains.get(0);
        List<Integer> whiteExact=refDict("白",true);
        List<Integer> whiteContains=refDict("白",false);
        assertEquals(1,whiteExact.size());
        assertTrue(whiteContains.size()>256);
        List<Integer> maidExact=refDict("女仆",true);
        assertTrue(maidExact.size()>=2);

        f.media(8);
        f.recognize(1,1,61); // exact blue_hair
        f.recognize(2,2,1564); // blue_hairband
        f.recognize(3,3,containsFid); // contains "蓝发"
        f.recognize(4,4,whiteExact.get(0)); // exact role "白"
        f.recognize(5,5,whiteContains.get(0)); // contains "白"
        f.recognize(6,6,maidExact.get(0));
        f.recognize(7,7,maidExact.get(1));

        // Exact "蓝发" present -> does NOT mix in blue_hairband or containsFid
        for(String w:List.of("蓝发","blue_hair","Blue Hair","BLUE__HAIR")){
            var s=FeatureSearch.prepare(f.fixture.db,f.request(w,MODEL_FEATURES),f.stop,null);
            assertEquals(List.of(1L),s.raw(f.stop));
            assertEquals("",s.notice);
        }
        // Single-char exact role "白" present -> stays exact-only and keeps role notice
        var white=FeatureSearch.prepare(f.fixture.db,f.request("白",MODEL_FEATURES),f.stop,null);
        assertEquals(List.of(4L),white.raw(f.stop));
        assertTrue(white.notice.startsWith("匹配角色 · "));
        // Homonyms "女仆" -> preserves all exact IDs with homonym notice
        var maid=FeatureSearch.prepare(f.fixture.db,f.request("女仆",MODEL_FEATURES),f.stop,null);
        assertEquals(List.of(6L,7L),maid.raw(f.stop));
        assertTrue(maid.notice.contains("同名特征"));
    }

    /** F04: Fallback matrix — dict-only, folder scope, ignored, rejected, hidden, permission-denied, damaged. */
    @Test public void f04ExactToContainsFallbackAndSecurityGuards()throws Exception{
        List<Integer> whiteExact=refDict("白",true);
        List<Integer> whiteContains=refDict("白",false);
        assertEquals(1,whiteExact.size());
        int exactFid=whiteExact.get(0);
        int containsFid1=whiteContains.get(0);
        int containsFid2=whiteContains.get(1);

        f.media(6);
        f.sql.execSQL("UPDATE media SET volume='primary',relative_path='Pictures/A',folder_key='Pictures/A' WHERE id IN (1,2,3)");
        f.sql.execSQL("UPDATE media SET volume='primary',relative_path='Pictures/B',folder_key='Pictures/B' WHERE id IN (4,5,6)");

        // Case 1: Exact only in dictionary, local library only has contains -> fallback + notice
        f.recognize(4,4,containsFid1);
        var s1=FeatureSearch.prepare(f.fixture.db,f.request("白",MODEL_FEATURES),f.stop,null);
        assertEquals(List.of(4L),s1.raw(f.stop));
        assertEquals(FeatureSearch.FALLBACK_NOTICE,s1.notice);
        assertEquals(0,s1.exactCount());assertEquals(1,s1.relatedCount());
        assertEquals("精确 0 · 相关 1",s1.matchLabel());
        List<Long> locked=new ArrayList<>();
        s1.eachPostForFeature(exactFid,f.stop,locked::add);
        assertTrue("The exact ID must not capture a related posting",locked.isEmpty());
        s1.eachPostForFeature(containsFid1,f.stop,locked::add);
        assertEquals(List.of(4L),locked);

        // Case 2: Exact exists in Folder A, searching inside Folder B -> fallback + notice
        f.recognize(1,1,exactFid);
        var exact=FeatureSearch.prepare(f.fixture.db,f.request("白",MODEL_FEATURES),f.stop,null);
        assertEquals(1,exact.exactCount());assertEquals(0,exact.relatedCount());
        assertEquals("精确 1",exact.matchLabel());
        var qFolderB=f.request("白",MODEL_FEATURES);
        qFolderB.filters.put("folder:primary|Pictures/B","Pictures/B");
        var s2=FeatureSearch.prepare(f.fixture.db,qFolderB,f.stop,null);
        assertEquals(List.of(4L),s2.raw(f.stop));
        assertEquals(FeatureSearch.FALLBACK_NOTICE,s2.notice);

        // Case 3: Exact globally ignored -> fallback to contains, exact never re-enters
        f.store.ignore(new AssistStore.Ignore(0,f.lex.words[exactFid].key(),"白"),true);
        var s3=FeatureSearch.prepare(f.fixture.db,f.request("白",MODEL_FEATURES),f.stop,null);
        assertEquals(List.of(4L),s3.raw(f.stop));
        assertEquals(FeatureSearch.FALLBACK_NOTICE,s3.notice);
        f.sql.execSQL("DELETE FROM assist_ignore_features");

        // Case 4: Exact rejected on image 1, image 1 also has containsFid2 -> fallback matches image 1 via containsFid2 + image 4
        f.recognize(1,1,exactFid,containsFid2);
        f.sql.execSQL("INSERT INTO assist_rejected(feature,media_id) VALUES(?,1)",new Object[]{f.lex.words[exactFid].key()});
        var s4=FeatureSearch.prepare(f.fixture.db,f.request("白",MODEL_FEATURES),f.stop,null);
        assertEquals(List.of(1L,4L),s4.raw(f.stop));
        assertEquals(FeatureSearch.FALLBACK_NOTICE,s4.notice);
        String why1=s4.explain(1,f.stop);
        assertTrue(why1.contains(f.lex.words[containsFid2].key));
        assertFalse(why1.contains(f.lex.words[exactFid].key));
        f.sql.execSQL("DELETE FROM assist_rejected");

        // Case 5: Exact only on hidden image -> hidden excluded, falls back without leaking hidden existence
        f.recognize(1,1,exactFid);
        f.sql.execSQL("UPDATE media SET hidden=1 WHERE id=1");
        var s5=FeatureSearch.prepare(f.fixture.db,f.request("白",MODEL_FEATURES),f.stop,null);
        assertEquals(List.of(4L),s5.raw(f.stop));
        assertEquals(FeatureSearch.FALLBACK_NOTICE,s5.notice);
        f.sql.execSQL("UPDATE media SET hidden=0 WHERE id=1");

        // Case 6: Exact on unreadable/permission-denied image -> MUST NOT fall back!
        f.sql.execSQL("UPDATE media SET uri='file:///unreadable-exact.jpg' WHERE id=1");
        f.sql.execSQL("UPDATE "+f.store.engine.table+" SET uri='file:///unreadable-exact.jpg' WHERE media_id=1");
        var s6=FeatureSearch.prepare(f.fixture.db,f.request("白",MODEL_FEATURES),f.stop,null);
        assertTrue("Must not silently fall back when exact hit is unreadable",s6.raw(f.stop).isEmpty());
        assertEquals("匹配图片暂不可读",s6.notice);

        // Case 7: Damaged score in scope -> throws, MUST NOT fall back!
        f.sql.execSQL("UPDATE media SET uri='content://media/external_primary/images/media/1' WHERE id=1");
        f.sql.execSQL("UPDATE "+f.store.engine.table+" SET uri='content://media/external_primary/images/media/1',scores=x'ff' WHERE media_id=1");
        assertThrows(IllegalStateException.class,()->FeatureSearch.prepare(f.fixture.db,f.request("白",MODEL_FEATURES),f.stop,null));
    }

    /** F05: 5 model + 3 tag overlapping 1 => 7 raw, 6 folded when 2 stacked; zero model + ordinary keeps ordinary clean. */
    @Test public void f05UnionDeduplicationAndFoldingCounts()throws Exception{
        List<Integer> blueIds=refDict("蓝",false);
        f.media(10);
        // 5 model hits across 2 batches (1..5), 3 tag hits (1, 6, 7) => union 7 (1..7); stack (2,3) => 6 displayed
        f.recognize(1,3,blueIds.get(0));
        f.recognize(4,5,blueIds.get(300));
        long tag=f.fixture.db.createTag("蓝色星光");
        for(long id:new long[]{1,6,7})f.fixture.db.addTagToMedia(id,tag,"MANUAL",1);
        f.sql.execSQL("INSERT INTO media_stacks(id,cover_media_id,created_at,updated_at) VALUES(1,2,0,0)");
        f.sql.execSQL("INSERT INTO media_stack_items(media_id,stack_id,sort_order) VALUES(2,1,0),(3,1,1)");
        LibrarySchema.bumpLibraryRevision(f.sql);
        LibrarySchema.bumpStackRevision(f.sql);

        var mixed=f.request("蓝",TAGS,MODEL_FEATURES);
        var prepared=FeatureSearch.prepare(f.fixture.db,mixed,f.stop,null);
        assertEquals(5,prepared.modelCount());
        assertEquals(7,prepared.raw(f.stop).size());
        LibraryQuery folded=mixed.query();folded.foldStacks=true;
        assertEquals(6,folded.ids(f.fixture.db).size());

        var ev=new SearchEvidence(f.fixture.db,mixed,BrowseIndexCache.revision(f.fixture.db),prepared,7);
        var sum=ev.summary(f.stop,r->{});
        assertTrue(sum.overlap());
        assertEquals(2,sum.rows().size());
        assertEquals(5,sum.rows().get(0).size()); // MODEL_FEATURES
        assertEquals(3,sum.rows().get(1).size()); // TAGS

        // Exclusive model IDs are {2,3,4,5} (image 1 also matched TAGS)
        assertEquals(Set.of(2L,3L,4L,5L),prepared.exclusive(f.stop));

        // Ordinary hit when no model hits exist -> ordinary works, modelCount == 0, no empty model row
        long ordTag=f.fixture.db.createTag("极光专用词");
        f.fixture.db.addTagToMedia(9,ordTag,"MANUAL",1);
        var qOrd=f.request("极光专用词",TAGS,MODEL_FEATURES);
        var sOrd=FeatureSearch.prepare(f.fixture.db,qOrd,f.stop,null);
        assertEquals(0,sOrd.modelCount());
        assertEquals(List.of(9L),sOrd.raw(f.stop));
        var evOrd=new SearchEvidence(f.fixture.db,qOrd,BrowseIndexCache.revision(f.fixture.db),sOrd,1);
        var sumOrd=evOrd.summary(f.stop,r->{});
        assertEquals(1,sumOrd.rows().size());
        assertEquals(TAGS,sumOrd.rows().get(0).field());
    }

    /** F06: Cross-batch ignores, mappings, mapped tag ignores, autotag_excluded, assist_rejected vs reference oracle. */
    @Test public void f06CrossBatchExclusionsAndMappingsMatchOracle()throws Exception{
        List<Integer> blueIds=refDict("蓝",false);
        int k=300; // Spans 2 batches (256 + 44)
        f.media(k+5);
        Map<Long,Set<Integer>> rec=new HashMap<>();
        for(int i=0;i<k;i++){
            f.recognize(i+1,i+1,blueIds.get(i));
            rec.put((long)(i+1),new HashSet<>(List.of(blueIds.get(i))));
        }
        // Media k+1 has feature 0 (batch 1, rejected on k+1) + feature 270 (batch 2, valid)
        int fBatch1=blueIds.get(0), fBatch2=blueIds.get(270);
        f.recognize(k+1,k+1,fBatch1,fBatch2);
        rec.put((long)(k+1),new HashSet<>(List.of(fBatch1,fBatch2)));

        // Media k+2 has feature 5 (batch 1, globally ignored) + feature 280 (batch 2, mapped tag excluded on k+2)
        int fIgn=blueIds.get(5), fExc=blueIds.get(280);
        f.recognize(k+2,k+2,fIgn,fExc);
        rec.put((long)(k+2),new HashSet<>(List.of(fIgn,fExc)));

        // Media k+3 has feature 290 (batch 2, mapped to ignored tag) + feature 10 (batch 1, valid)
        int fIgnTag=blueIds.get(290), fValid=blueIds.get(10);
        f.recognize(k+3,k+3,fIgnTag,fValid);
        rec.put((long)(k+3),new HashSet<>(List.of(fIgnTag,fValid)));

        long mappedExcTag=f.fixture.db.createTag("排除目标标签");
        long mappedIgnTag=f.fixture.db.createTag("忽略目标标签");
        f.store.map(f.lex.words[fExc].key(),mappedExcTag);
        f.store.map(f.lex.words[fIgnTag].key(),mappedIgnTag);
        f.store.ignore(new AssistStore.Ignore(0,f.lex.words[fIgn].key(),"ign"),true);
        f.sql.execSQL("INSERT INTO assist_ignore_tags VALUES("+mappedIgnTag+")");
        f.sql.execSQL("INSERT INTO assist_rejected(feature,media_id) VALUES(?,?)",new Object[]{f.lex.words[fBatch1].key(),k+1});
        f.sql.execSQL("INSERT INTO autotag_excluded(media_id,tag_id) VALUES(?,?)",new Object[]{k+2,mappedExcTag});

        Set<Long> scope=new HashSet<>();
        for(long i=1;i<=k+5;i++)scope.add(i);
        Map<String,Long> targets=Map.of(f.lex.words[fExc].key(),mappedExcTag,f.lex.words[fIgnTag].key(),mappedIgnTag);
        var ref=refEvaluate(rec,blueIds,scope,Set.of(f.lex.words[fIgn].key()),
                Map.of((long)(k+1),Set.of(f.lex.words[fBatch1].key())),
                targets,Set.of(mappedIgnTag),Map.of((long)(k+2),Set.of(mappedExcTag)));
        Set<Long> expectedMedia=new TreeSet<>();
        ref.values().forEach(expectedMedia::addAll);

        var q=f.request("蓝",MODEL_FEATURES);
        var search=FeatureSearch.prepare(f.fixture.db,q,f.stop,null);
        assertEquals(new ArrayList<>(expectedMedia),search.raw(f.stop));
        assertTrue(search.hasModel(k+1));
        assertFalse(search.hasModel(k+2));
        assertTrue(search.hasModel(k+3));

        // Explain on k+1 must show fBatch2 and NEVER show rejected fBatch1
        String why1=search.explain(k+1,f.stop);
        assertTrue(why1.contains(f.lex.words[fBatch2].key));
        assertFalse(why1.contains(f.lex.words[fBatch1].key));

        // Explain on k+3 must show fValid and NEVER show mapped-ignored fIgnTag
        String why3=search.explain(k+3,f.stop);
        assertTrue(why3.contains(f.lex.words[fValid].key));
        assertFalse(why3.contains(f.lex.words[fIgnTag].key));

        // Details counts match reference oracle for every single feature!
        Map<Integer,Integer> actualCounts=new HashMap<>();
        search.eachPost(f.stop,(mid,fid)->actualCounts.merge(fid,1,Integer::sum));
        assertEquals(ref.size(),actualCounts.size());
        for(var e:ref.entrySet())assertEquals("fid="+e.getKey(),e.getValue().size(),(int)actualCounts.get(e.getKey()));
    }

    /** F07: Visibility, offline, pending, replaced, revoked permissions, and stack sibling non-borrowing. */
    @Test public void f07VisibilityStatesAndStackSiblingExplain()throws Exception{
        List<Integer> blueIds=refDict("蓝",false);
        f.media(10);
        for(int i=1;i<=8;i++)f.recognize(i,i,blueIds.get(i));
        // Stack: 1 (hit, cover) and 9 (not recognized, sibling)
        f.sql.execSQL("INSERT INTO media_stacks(id,cover_media_id,created_at,updated_at) VALUES(1,1,0,0)");
        f.sql.execSQL("INSERT INTO media_stack_items(media_id,stack_id,sort_order) VALUES(1,1,0),(9,1,1)");
        f.sql.execSQL("UPDATE media SET hidden=(id=2),excluded=(id=3),deleted=(id=4),offline=(id=5),is_video=(id=6)");
        f.sql.execSQL("UPDATE media SET size=9999 WHERE id=7"); // file replaced
        f.sql.execSQL("UPDATE "+f.store.engine.table+" SET uri=? WHERE media_id=8",new Object[]{ModelRecommendationArchive.PENDING});
        LibrarySchema.bumpLibraryRevision(f.sql);
        LibrarySchema.bumpStackRevision(f.sql);

        var q=f.request("蓝",MODEL_FEATURES);
        var prepared=FeatureSearch.prepare(f.fixture.db,q,f.stop,null);
        assertEquals(List.of(1L),prepared.raw(f.stop));
        var ev=new SearchEvidence(f.fixture.db,q,BrowseIndexCache.revision(f.fixture.db),prepared,1);
        assertTrue(ev.explain(1,f.stop).contains(f.lex.words[blueIds.get(1)].key));
        assertEquals(SearchEvidence.STACK_SIBLING,ev.explain(9,f.stop));

        // Revoke permission -> 0 hits & security notice
        Shadows.shadowOf(RuntimeEnvironment.getApplication()).denyPermissions(Manifest.permission.READ_MEDIA_IMAGES);
        var denied=FeatureSearch.prepare(f.fixture.db,q,f.stop,null);
        assertTrue(denied.raw(f.stop).isEmpty());
        assertEquals("匹配图片暂不可读",denied.notice);
    }

    /** F08: Same-generation incremental recognition, last-candidate removal, clear/rebuild/discard. */
    @Test public void f08IncrementalRecognitionAndInvalidationWithinSameGeneration()throws Exception{
        List<Integer> blueIds=refDict("蓝",false);
        f.media(5);
        f.recognize(1,1,blueIds.get(0));
        var q=f.request("蓝",MODEL_FEATURES);
        assertEquals(List.of(1L),q.raw(f.fixture.db,f.stop));
        String genBefore=queryGeneration();

        // Incremental recognition of a brand-new feature in SAME generation -> immediately searchable!
        f.recognize(2,2,blueIds.get(500));
        assertEquals(List.of(1L,2L),q.raw(f.fixture.db,f.stop));
        assertEquals("Generation should remain unchanged across incremental dirty update",genBefore,queryGeneration());

        // Remove the last candidate for blueIds[500] -> immediately disappears!
        f.sql.execSQL("DELETE FROM "+f.store.engine.table+" WHERE media_id=2");
        assertEquals(List.of(1L),q.raw(f.fixture.db,f.stop));

        // Exact <-> Fallback transition in same generation ("白")
        int whiteExact=refDict("白",true).get(0);
        int whiteContains=refDict("白",false).get(0);
        f.recognize(3,3,whiteContains);
        var fb=FeatureSearch.prepare(f.fixture.db,f.request("白",MODEL_FEATURES),f.stop,null);
        assertEquals(List.of(3L),fb.raw(f.stop));
        assertEquals(FeatureSearch.FALLBACK_NOTICE,fb.notice);
        // Recognize exact "白" in same generation -> switches to exact-only!
        f.recognize(4,4,whiteExact);
        var ex=FeatureSearch.prepare(f.fixture.db,f.request("白",MODEL_FEATURES),f.stop,null);
        assertEquals(List.of(4L),ex.raw(f.stop));
        assertTrue(ex.notice.startsWith("匹配角色 · "));
        // Remove exact -> returns to fallback!
        f.sql.execSQL("DELETE FROM "+f.store.engine.table+" WHERE media_id=4");
        var fb2=FeatureSearch.prepare(f.fixture.db,f.request("白",MODEL_FEATURES),f.stop,null);
        assertEquals(List.of(3L),fb2.raw(f.stop));
        assertEquals(FeatureSearch.FALLBACK_NOTICE,fb2.notice);

        // Clear & discard rebuild
        FeatureIndex.clear(f.sql);
        assertFalse(FeatureIndex.installed(f.sql));
        assertEquals(List.of(1L),q.raw(f.fixture.db,f.stop));
        FeatureIndex.discard(f.sql);
        assertFalse(FeatureIndex.installed(f.sql));
        assertEquals(List.of(1L),q.raw(f.fixture.db,f.stop));
    }

    /** F09: Cancellation during lexicon scan, probing, batch evaluation, and eachPost. */
    @Test public void f09CancellationPropagatesCleanly()throws Exception{
        List<Integer> blueIds=refDict("蓝",false);
        f.media(10);
        for(int i=1;i<=10;i++)f.recognize(i,i,blueIds.get(i));
        FeatureIndex.ensure(f.store,f.lex,f.stop,null);

        var canceled=new CancellationSignal();
        canceled.cancel();
        assertThrows(OperationCanceledException.class,()->f.lex.find("蓝",canceled));
        assertThrows(OperationCanceledException.class,()->f.lex.findContains("白",canceled));
        assertThrows(OperationCanceledException.class,()->FeatureSearch.prepare(f.fixture.db,f.request("蓝",MODEL_FEATURES),canceled,null));

        // Cancel during progress callback before matching completes
        var mid=new CancellationSignal();
        assertThrows(OperationCanceledException.class,()->FeatureSearch.prepare(
                f.fixture.db,f.request("蓝",MODEL_FEATURES),mid,msg->{
                    if(msg.contains("匹配本地模型特征"))mid.cancel();
                }));

        // Cancel inside eachPost
        var ready=FeatureSearch.prepare(f.fixture.db,f.request("蓝",MODEL_FEATURES),f.stop,null);
        var postCancel=new CancellationSignal();
        assertThrows(OperationCanceledException.class,()->ready.eachPost(postCancel,(m,fid)->postCancel.cancel()));
    }

    /** F10: Tight parameter budget near 900 with ignores/mappings + model-off zero model SQL. */
    @Test public void f10TightParameterBudgetAndModelOffZeroCost()throws Exception{
        List<Integer> blueIds=refDict("蓝",false);
        // Verify model field OFF never installs FeatureIndex
        f.media(305);
        var off=f.request("蓝",FILES,TAGS);
        off.raw(f.fixture.db,f.stop);
        assertFalse("Model field off must never install feature index",FeatureIndex.installed(f.sql));

        // Put 270 local features + an ignore entry so matchingPosts uses bound word params
        for(int i=0;i<270;i++)f.recognize(i+1,i+1,blueIds.get(i));
        f.store.ignore(new AssistStore.Ignore(0,"nonexistent_feature","dummy"),true);

        // Build a heavy scope with ~851 bind parameters within SmartRule's 200-condition cap
        // (leaving only ~49 param slots per batch -> forces 6 batches for 270 features with exclusions!)
        var rule=new SmartRule();
        rule.match="any";
        var allTextFields=EnumSet.of(FILES,PATHS,TAGS,METADATA,STATUS);
        for(int i=0;i<170;i++){
            rule.conditions.add(new SmartRule.Condition("mediaText","eq",QueryDefinition.text("z"+i,allTextFields)));
        }
        rule.conditions.add(new SmartRule.Condition("mediaText","eq",QueryDefinition.text(".jpg",EnumSet.of(FILES))));
        var q=f.request("蓝",MODEL_FEATURES);
        q.advanced=rule.toJson();
        var scopeCheck=SearchSpec.parse(q.json());
        scopeCheck.term="";
        int scopeArgCount=scopeCheck.compile(f.fixture.db,f.stop).args.size();
        assertTrue("Expected heavy scope with >=700 args, was "+scopeArgCount,scopeArgCount>=700);
        assertTrue("Expected scope args < 900, was "+scopeArgCount,scopeArgCount<900);
        var prepared=FeatureSearch.prepare(f.fixture.db,q,f.stop,null);
        assertTrue("Final SQL args must stay <= 900, was "+prepared.sql.args.size(),prepared.sql.args.size()<=900);
        // Must include the 270th (last) feature media — no dropped tail batch!
        assertEquals(270,prepared.raw(f.stop).size());
        assertTrue(prepared.hasModel(270));
        LibraryQuery grid=q.query();grid.foldStacks=false;
        assertEquals(270,grid.ids(f.fixture.db).size());
    }

    /** F11/F12: EXPLAIN QUERY PLAN checks for probe, loose scan, reverse explain + stale snapshot guard. */
    @Test public void f12QueryPlansAndRecheckGuards()throws Exception{
        List<Integer> blueIds=refDict("蓝",false);
        f.media(50);
        for(int i=0;i<30;i++)f.recognize(i+1,i+1,blueIds.get(i));
        FeatureIndex.ensure(f.store,f.lex,f.stop,null);

        // Verify EXPLAIN QUERY PLAN on VALUES EXISTS probe uses PRIMARY KEY
        String probeSql="WITH c(fid) AS (VALUES ("+blueIds.get(0)+"),("+blueIds.get(1)+"))"
                +" SELECT c.fid FROM c WHERE EXISTS(SELECT 1 FROM feature_posting p WHERE p.feature_id=c.fid)";
        String probePlan=plan(probeSql,null);
        assertTrue("Probe must use PRIMARY KEY: "+probePlan,probePlan.contains("PRIMARY KEY")&&!probePlan.contains("SCAN feature_posting"));

        // Verify EXPLAIN QUERY PLAN on loose index scan uses PRIMARY KEY
        String looseSql="WITH RECURSIVE present(fid,step) AS ("
                +"SELECT min(feature_id),1 FROM feature_posting WHERE feature_id>? "
                +"UNION ALL "
                +"SELECT (SELECT min(p.feature_id) FROM feature_posting p WHERE p.feature_id>present.fid),step+1 "
                +"FROM present WHERE present.fid IS NOT NULL AND step<256"
                +") SELECT fid FROM present WHERE fid IS NOT NULL";
        String loosePlan=plan(looseSql,new String[]{"-1"});
        assertTrue("Loose scan must use PRIMARY KEY: "+loosePlan,loosePlan.contains("PRIMARY KEY")&&!loosePlan.contains("SCAN feature_posting"));

        // Verify EXPLAIN QUERY PLAN on reverse single-item explain uses feature_reverse covering index
        String reversePlan=plan("SELECT p.feature_id FROM feature_posting p WHERE p.media_id=? ORDER BY p.feature_id",new String[]{"1"});
        assertTrue("Reverse explain must use feature_reverse: "+reversePlan,
                reversePlan.contains("feature_reverse")&&!reversePlan.contains("SCAN feature_posting"));

        // Broad search snapshot recheck detects scope change and never widens frozen snapshot
        var q=f.request("蓝",MODEL_FEATURES);
        var prepared=FeatureSearch.prepare(f.fixture.db,q,f.stop,null);
        var ids=prepared.raw(f.stop);
        var snap=GlobalSearch.snapshotIds(f.fixture.db,ids,f.stop,prepared);
        f.recognize(40,40,blueIds.get(400)); // new hit arrives after snapshot
        assertThrows(IllegalStateException.class,()->prepared.recheck(q,f.stop));
        FeatureSearch.prune(f.fixture.db,snap.rule,f.stop);
        assertEquals(30,snap.ids(f.fixture.db).size());
        assertFalse(snap.ids(f.fixture.db).contains(40L));
        GlobalSearch.discardSnapshot(f.fixture.db,snap.rule);
    }

    /** P1 (alpha.7): Damaged model data degrades mixed search to verified ordinary hits without partial model leaks. */
    @Test public void p1DamagedModelDegradesMixedSearchAndPreservesOrdinaryResults()throws Exception{
        f.media(4);
        f.recognize(1,1,61); // model hit (will be corrupted)
        f.recognize(4,4,61); // undamaged model hit (must NOT leak during degraded mode!)
        f.sql.execSQL("UPDATE media SET name='蓝发_filename.jpg' WHERE id=2");
        long tagId=f.fixture.db.createTag("蓝发");
        f.sql.execSQL("INSERT INTO media_tags(media_id,tag_id,confirmed) VALUES(3,"+tagId+",1)");
        LibrarySchema.bumpLibraryRevision(f.sql);

        var mixed=f.request("蓝发",MODEL_FEATURES,FILES,TAGS);
        var ordinaryOnly=f.request("蓝发",FILES,TAGS);
        var pureModel=f.request("蓝发",MODEL_FEATURES);

        // Healthy baseline: mixed hits all 4 images (1, 2, 3, 4)
        var healthy=FeatureSearch.prepare(f.fixture.db,mixed,f.stop,null);
        assertFalse(healthy.isDegraded());
        assertEquals(List.of(1L,2L,3L,4L),healthy.raw(f.stop));
        assertEquals(2,healthy.modelCount());

        // Corrupt image 1's model score
        f.sql.execSQL("UPDATE "+f.store.engine.table+" SET scores=x'ff' WHERE media_id=1");
        LibrarySchema.bumpLibraryRevision(f.sql);

        // Pure model search still throws corruption error
        assertThrows(IllegalStateException.class,()->FeatureSearch.prepare(f.fixture.db,pureModel,f.stop,null));
        assertEquals(1,f.count("feature_state WHERE status=2"));

        // Ordinary search still returns [2, 3]
        assertEquals(List.of(2L,3L),ordinaryOnly.raw(f.fixture.db,f.stop));

        // Mixed search degrades gracefully: returns ONLY verified ordinary [2, 3], NO partial model hit (4)!
        var degraded=FeatureSearch.prepare(f.fixture.db,mixed,f.stop,null);
        assertTrue(degraded.isDegraded());
        assertEquals(FeatureSearch.DEGRADED_NOTICE,degraded.notice);
        assertEquals(0,degraded.modelCount());
        assertEquals(0,degraded.activeFeatureCount());
        assertEquals(List.of(2L,3L),degraded.raw(f.stop));
        assertTrue(degraded.exclusive(f.stop).isEmpty());
        assertEquals("",degraded.snapshotPrefix());
        assertEquals("",degraded.explain(4,f.stop));

        // Grid query, SearchEvidence summary/explain, and managed snapshot only include verified ordinary [2, 3]
        LibraryQuery grid=mixed.query();grid.feature=degraded;grid.foldStacks=false;
        assertEquals(Set.of(2L,3L),new HashSet<>(grid.ids(f.fixture.db)));
        var ev=new SearchEvidence(f.fixture.db,mixed,BrowseIndexCache.revision(f.fixture.db),degraded,2);
        var sum=ev.summary(f.stop,r->{});
        for(var row:sum.rows())assertNotEquals("Degraded summary must not expose model row",MODEL_FEATURES,row.field());
        assertEquals(2,sum.rows().size());
        assertFalse(ev.explain(2,f.stop).contains("模型特征"));
        assertFalse(ev.explain(3,f.stop).contains("模型特征"));
        ev.release();

        var snap=GlobalSearch.snapshotSubset(f.fixture.db,degraded.raw(f.stop),f.stop,degraded.exclusive(f.stop));
        assertFalse(FeatureSearch.fixed(snap));
        assertEquals(Set.of(2L,3L),new HashSet<>(snap.ids(f.fixture.db)));
        GlobalSearch.discardSnapshot(f.fixture.db,snap.rule);

        // Repair image 1: old degraded session invalidates on recheck; fresh search recovers all 4!
        f.recognize(1,1,61);
        LibrarySchema.bumpLibraryRevision(f.sql);
        assertThrows(IllegalStateException.class,()->degraded.recheck(mixed,f.stop));
        var recovered=FeatureSearch.prepare(f.fixture.db,mixed,f.stop,null);
        assertFalse(recovered.isDegraded());
        assertEquals(List.of(1L,2L,3L,4L),recovered.raw(f.stop));
        assertEquals(2,recovered.modelCount());
    }

    /** P2 (alpha.7): Exactly 900 scope bind args with ignores/exclusions AND mixed ordinary search. */
    @Test public void p2Exact900ScopeArgsWithIgnoresAndMixedOrdinary()throws Exception{
        List<Integer> blueIds=refDict("蓝",false);
        f.media(60);
        for(int i=0;i<40;i++)f.recognize(i+1,i+1,blueIds.get(i));
        f.sql.execSQL("UPDATE media SET name='蓝_extra_file.jpg' WHERE id=50");
        LibrarySchema.bumpLibraryRevision(f.sql);

        // Build a SmartRule with EXACTLY 900 scope bind parameters (180 mediaText conditions * 5 fields = 900 args)
        var rule=new SmartRule();
        rule.match="any";
        var fiveFields=EnumSet.of(FILES,PATHS,TAGS,METADATA,STATUS);
        for(int i=0;i<179;i++){
            rule.conditions.add(new SmartRule.Condition("mediaText","eq",QueryDefinition.text("nomatch"+i,fiveFields)));
        }
        rule.conditions.add(new SmartRule.Condition("mediaText","eq",QueryDefinition.text(".jpg",fiveFields)));

        var qModel=f.request("蓝",MODEL_FEATURES);
        qModel.advanced=rule.toJson();
        var scopeCheck=SearchSpec.parse(qModel.json());
        scopeCheck.term="";
        assertEquals(900,scopeCheck.compile(f.fixture.db,f.stop).args.size());

        // Without ignores: works
        var noIgn=FeatureSearch.prepare(f.fixture.db,qModel,f.stop,null);
        assertEquals(40,noIgn.modelCount());
        assertTrue(noIgn.sql.args.size()<=900);

        // Add unrelated ignore AND tag exclusion -> previously threw "条件过多"!
        f.store.ignore(new AssistStore.Ignore(0,"nonexistent_feature","dummy"),true);
        long exTag=f.fixture.db.createTag("exclude_900");
        f.store.map(f.lex.words[blueIds.get(0)].key(),exTag);
        f.sql.execSQL("INSERT INTO autotag_excluded(media_id,tag_id) VALUES(1,"+exTag+")");
        LibrarySchema.bumpLibraryRevision(f.sql);

        var withIgn=FeatureSearch.prepare(f.fixture.db,qModel,f.stop,null);
        assertEquals(39,withIgn.modelCount());
        assertFalse(withIgn.hasModel(1));
        assertTrue(withIgn.hasModel(40));
        assertTrue(withIgn.sql.args.size()<=900);
        LibraryQuery grid=qModel.query();grid.feature=withIgn;grid.foldStacks=false;
        assertEquals(39,grid.ids(f.fixture.db).size());

        // Also test mixed (MODEL_FEATURES + FILES) on 900-arg scope (900 + 1 > 900 combined!)
        var qMixed=f.request("蓝",MODEL_FEATURES,FILES);
        qMixed.advanced=rule.toJson();
        var mixed900=FeatureSearch.prepare(f.fixture.db,qMixed,f.stop,null);
        assertEquals(39,mixed900.modelCount());
        assertEquals(40,mixed900.raw(f.stop).size());
        assertTrue(mixed900.hasMember(50));
        assertTrue(mixed900.sql.args.size()<=900);
    }

    /** P2 (alpha.7): Mapping precedence (explicit > name > alias, lowest ID wins) preserved across multi-batch reuse. */
    @Test public void p2MappingPrecedencePreservedAcrossBatches()throws Exception{
        List<Integer> blueIds=refDict("蓝",false);
        assertTrue(blueIds.size()>=600);
        f.media(600);
        for(int i=0;i<600;i++)f.recognize(i+1,i+1,blueIds.get(i));

        // Feature at index 5 (batch 1): name wins over alias, lowest ID wins
        String keyBatch1=f.lex.words[blueIds.get(5)].key();
        String rawName1=keyBatch1.contains(":")?keyBatch1.substring(keyBatch1.indexOf(':')+1):keyBatch1;
        long tagName=f.fixture.db.createTag(rawName1);
        long tagAlias=f.fixture.db.createTag("alias_holder_1");
        f.sql.execSQL("INSERT INTO tag_aliases(alias,tag_id) VALUES(?,?)",new Object[]{rawName1,tagAlias});
        // Exclude ONLY the alias tag on media 6 -> since name (tagName) wins over alias, media 6 MUST remain!
        f.sql.execSQL("INSERT INTO autotag_excluded(media_id,tag_id) VALUES(6,"+tagAlias+")");

        // Feature at index 400 (batch 2): explicit mapping overrides name match
        String keyBatch2=f.lex.words[blueIds.get(400)].key();
        String rawName2=keyBatch2.contains(":")?keyBatch2.substring(keyBatch2.indexOf(':')+1):keyBatch2;
        long tagAuto2=f.fixture.db.createTag(rawName2);
        long tagExplicit2=f.fixture.db.createTag("explicit_override_400");
        f.store.map(keyBatch2,tagExplicit2);
        f.sql.execSQL("INSERT INTO autotag_excluded(media_id,tag_id) VALUES(401,"+tagExplicit2+")");
        // Exclude tagAuto2 on media 401 would NOT be needed since explicit wins; verify 401 IS excluded by tagExplicit2!
        assertNotEquals(tagAuto2,tagExplicit2);

        // Feature at index 550 (batch 3): alias match excludes when no name match exists
        String keyBatch3=f.lex.words[blueIds.get(550)].key();
        String rawName3=keyBatch3.contains(":")?keyBatch3.substring(keyBatch3.indexOf(':')+1):keyBatch3;
        long tagAliasLow=f.fixture.db.createTag("alias_low_550");
        long tagAliasHigh=f.fixture.db.createTag("alias_high_550");
        f.sql.execSQL("INSERT INTO tag_aliases(alias,tag_id) VALUES(?,?)",new Object[]{rawName3.replace('_',' '),tagAliasLow});
        // Exclude tagAliasLow on media 551 -> media 551 MUST be excluded!
        f.sql.execSQL("INSERT INTO autotag_excluded(media_id,tag_id) VALUES(551,"+tagAliasLow+")");
        assertTrue(tagAliasLow<tagAliasHigh);
        LibrarySchema.bumpLibraryRevision(f.sql);

        var q=f.request("蓝",MODEL_FEATURES);
        var prepared=FeatureSearch.prepare(f.fixture.db,q,f.stop,null);
        assertTrue("Name wins over alias -> media 6 must stay",prepared.hasModel(6));
        assertFalse("Explicit wins over name -> media 401 must be excluded",prepared.hasModel(401));
        assertFalse("Alias match -> media 551 must be excluded",prepared.hasModel(551));
        assertEquals(598,prepared.modelCount());
        assertFalse(prepared.explain(6,f.stop).isEmpty());
        assertEquals("",prepared.explain(401,f.stop));
        assertEquals("",prepared.explain(551,f.stop));
    }

    private String queryGeneration(){
        try(Cursor c=f.sql.rawQuery("SELECT generation FROM feature_meta WHERE id=1",null)){
            assertTrue(c.moveToFirst());
            return c.getString(0);
        }
    }

    private String plan(String sql,String[] args){
        StringBuilder sb=new StringBuilder();
        try(Cursor c=f.sql.rawQuery("EXPLAIN QUERY PLAN "+sql,args)){
            while(c.moveToNext())sb.append(c.getString(c.getColumnCount()-1)).append('\n');
        }
        return sb.toString();
    }

    private static Long[] concatSorted(Set<Long> base,List<Long> extra){
        Set<Long> all=new TreeSet<>(base);
        all.addAll(extra);
        return all.toArray(new Long[0]);
    }
}
