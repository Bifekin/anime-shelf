package com.animeshelf.app;

import android.Manifest;
import android.database.sqlite.SQLiteDatabase;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.LongStream;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class MappingHitsTest {
    private final AssistReviewTest fixture = new AssistReviewTest();
    private AssistStore store;
    private SQLiteDatabase sql;
    private List<AssistRank.Feature> vocabulary;
    private MappingStore links;

    @Before public void start() throws Exception {
        fixture.setup();
        Shadows.shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.READ_MEDIA_IMAGES);
        store = fixture.store;
        sql = store.db();
        vocabulary = AssistRank.load(fixture.context);
        links = new MappingStore(store);
    }
    @After public void close() { fixture.stop(); }

    private List<Long> media(int n) {
        sql.execSQL("WITH RECURSIVE data(i) AS (SELECT 1 UNION ALL SELECT i+1 FROM data WHERE i<?)"
                + " INSERT INTO media(id,uri,name,size,date_modified) SELECT i,"
                + "'content://media/external_primary/images/media/'||i,i||'.jpg',1024,i FROM data", new Object[]{n});
        return LongStream.rangeClosed(1, n).boxed().toList();
    }

    private byte[] scores(String... keys) {
        byte[] raw = new byte[vocabulary.size()];
        for (var key : keys) {
            var f = vocabulary.stream().filter(x -> x.key().equals(key)).findFirst().orElseThrow();
            raw[f.id] = (byte) 211;
        }
        return raw;
    }

    private void cache(int from, int to, byte[] raw) throws Exception {
        sql.execSQL("INSERT INTO " + store.engine.table + "(media_id,model,uri,bytes,modified,width,height,scores)"
                        + " SELECT id,?,uri,size,date_modified,width,height,? FROM media WHERE id BETWEEN ? AND ?",
                new Object[]{store.engine.id, AssistStore.pack(raw), from, to});
        sql.execSQL("INSERT INTO " + store.engine.table + "_candidates(media_id,format,payload)"
                        + " SELECT id,2,? FROM media WHERE id BETWEEN ? AND ?",
                new Object[]{AssistRank.encodeCandidatesFromRaw(fixture.context, store.engine, raw), from, to});
    }

    private MappingHits load(List<Long> ids) throws Exception {
        return MappingHits.load(store, ids, links.snapshot(), () -> false, n -> {});
    }

    @Test public void separateFeaturesBeforeTagMergeAndNeverWidenSelection() throws Exception {
        var ids = media(39);
        cache(1,26,scores("sky"));
        cache(27,30,scores("sky","cloud"));
        cache(31,39,scores("cloud"));
        long tag = fixture.db.createTag("天空");
        store.map("sky",tag);
        store.map("cloud",tag);
        fixture.db.addTagToMedia(1, tag, "MANUAL", 1);
        var selection = new ArrayList<>(ids.subList(0,38));
        selection.add(30L);
        var hits = load(selection);
        assertTrue(hits.sameSelection(ids.subList(0,38)));
        assertFalse(hits.sameSelection(ids));
        assertEquals(38, hits.total);
        assertEquals(38, hits.recognized);
        assertEquals(30, hits.count("sky"));
        assertEquals(12, hits.count("cloud"));
        assertEquals(Set.of("sky","cloud"),hits.keys());
        assertTrue(hits.samples("sky",0,24,()->false).stream().anyMatch(i -> i.item().id == 1));
        assertEquals(ids.subList(26,38), hits.samples("cloud",0,24,()->false).stream().map(i -> i.item().id).toList());
        assertTrue(load(List.of()).keys().isEmpty());
        assertTrue(store.tagsFor(1,false).contains(tag));
    }

    @Test public void packedPredictionsMatchReferenceAtThresholdLimitsWithTiesAndRating() throws Exception {
        byte[] raw = new byte[vocabulary.size()];
        int ordinary = 0, roles = 0, artists = 0;
        for (var f : vocabulary) {
            if (AssistRank.selectable(f) && ordinary++ < 30) raw[f.id] = (byte) (89 + ordinary % 4);
            if (AssistRank.role(f) && roles++ < 9) raw[f.id] = (byte) (89 + roles % 3);
            if (AssistRank.artist(f) && artists++ < 2) raw[f.id] = (byte) 64;
            if (f.category == 9) raw[f.id] = (byte) 230;
        }
        var expected = AssistRank.predictions(store.engine,vocabulary,raw).stream()
                .filter(p -> AssistRank.linkable(p.feature())).toList();
        assertEquals(22, expected.size());
        var ids = media(2);
        cache(1,2,raw);
        sql.execSQL("DELETE FROM " + store.engine.table + "_candidates WHERE media_id=2");
        var hits = load(ids);
        assertEquals(expected.size(),hits.keys().size());
        for (var p : expected) {
            assertEquals(2, hits.count(p.feature().key()));
            assertEquals(List.of(p.score(),p.score()),hits.samples(p.feature().key(),0,2,()->false).stream()
                    .map(MappingHits.Sample::score).toList());
        }
    }

    @Test public void remapReappliesExclusionsAndRejectsStaleSamples() throws Exception {
        var ids = media(5);
        cache(1,5,scores("sky","cloud"));
        long tag = fixture.db.createTag("sky");
        var images = store.index.reviewMedia(ids);
        store.reject("sky",0,images.subList(0,1),false);
        store.reject(null,tag,images.subList(1,2),false);
        var hits = load(ids);
        assertEquals(3,hits.count("sky"));
        assertEquals(5,hits.count("cloud"));
        store.map("cloud",tag);
        assertFalse(hits.valid());
        assertThrows(IllegalStateException.class,()->hits.samples("cloud",0,2,()->false));
        var next = hits.remap(links.snapshot(),()->false);
        assertEquals(3,next.count("sky"));
        assertEquals(4,next.count("cloud"));
        store.ignore(new AssistStore.Ignore(0,"sky","sky"),true);
        var ignored = next.remap(links.snapshot(),()->false);
        assertEquals(Set.of("cloud"),ignored.keys());
        store.ignore(new AssistStore.Ignore(tag,null,"sky"),true);
        assertTrue(ignored.remap(links.snapshot(),()->false).keys().isEmpty());
        assertTrue(store.tagsFor(2,true).contains(tag));
        assertTrue(store.rejected("sky",1));
    }

    @Test public void hiddenInaccessibleStaleAndCorruptRowsDoNotLeakOrTriggerWrites() throws Exception {
        var ids = media(12);
        cache(1,11,scores("sky"));
        sql.execSQL("UPDATE media SET hidden=1 WHERE id=1");
        sql.execSQL("UPDATE media SET offline=1 WHERE id=2");
        sql.execSQL("UPDATE media SET deleted=1 WHERE id=3");
        sql.execSQL("UPDATE media SET excluded=1 WHERE id=4");
        sql.execSQL("UPDATE media SET is_video=1 WHERE id=5");
        sql.execSQL("UPDATE media SET size=2 WHERE id=6");
        sql.execSQL("UPDATE " + store.engine.table + "_candidates SET payload=X'00' WHERE media_id=7");
        sql.execSQL("UPDATE " + store.engine.table + " SET scores=X'00' WHERE media_id=8");
        sql.execSQL("UPDATE " + store.engine.table + " SET scores=900 WHERE media_id=10");
        sql.execSQL("UPDATE " + store.engine.table + "_candidates SET payload=900 WHERE media_id=11");
        String before = AssistRecommendationCache.revision(sql);
        var hits = load(ids);
        assertEquals(7,hits.total);
        assertEquals(3,hits.recognized);
        assertEquals(2,hits.damaged);
        assertEquals(List.of(7L,9L,11L),hits.samples("sky",0,24,()->false).stream().map(i->i.item().id).toList());
        assertEquals(before, AssistRecommendationCache.revision(sql));
        assertArrayEquals(new byte[]{0},store.score(8));
        sql.execSQL("UPDATE media SET hidden=1 WHERE id=7");
        assertThrows(IllegalStateException.class,()->hits.samples("sky",0,24,()->false));
        assertThrows(IllegalStateException.class,()->hits.remap(links.snapshot(),()->false));
        Shadows.shadowOf(RuntimeEnvironment.getApplication()).denyPermissions(Manifest.permission.READ_MEDIA_IMAGES);
        assertFalse(hits.current());
        assertEquals(0,load(ids).total);
    }

    @Test public void staleDefinitionsAndReplacedScoresCannotBeReused() throws Exception {
        var ids = media(3);
        cache(1,3,scores("sky","cloud"));
        var oldLinks = links.snapshot();
        store.ignore(new AssistStore.Ignore(0,"sky","sky"),true);
        assertThrows(IllegalStateException.class,()->MappingHits.load(store,ids,oldLinks,()->false,n->{}));
        var before = load(ids);
        assertEquals(Set.of("cloud"),before.keys());
        sql.execSQL("UPDATE " + store.engine.table + " SET scores=? WHERE media_id=1",
                new Object[]{AssistStore.pack(scores("sky"))});
        assertFalse(before.valid());
        assertThrows(IllegalStateException.class,()->before.remap(links.snapshot(),()->false));
        assertEquals(2,load(ids).count("cloud"));
    }

    @Test public void firstPageSamplesDifferentStacksThenCoversEveryMemberWithoutDuplicates() throws Exception {
        var ids = media(300);
        cache(1,300,scores("sky"));
        sql.execSQL("UPDATE media SET stack_id=1 WHERE id<=200");
        var hits = load(ids);
        var first = hits.samples("sky",0,24,()->false);
        assertEquals(24,first.size());
        assertTrue(first.stream().filter(i -> i.item().stackId == 1).count() < 10);
        var fallback = MappingHits.load(store,ids,links.snapshot(),()->false,n->{},0);
        assertEquals(hits.count("sky"),fallback.count("sky"));
        var unique = new HashSet<Long>();
        for (int start = 0; start < ids.size(); start += 128) {
            var page = hits.samples("sky",start,200,()->false);
            assertTrue(page.size() <= 128);
            assertEquals(page.stream().map(i->i.item().id).toList(),
                    fallback.samples("sky",start,128,()->false).stream().map(i->i.item().id).toList());
            for (var sample : page) assertTrue(unique.add(sample.item().id));
        }
        assertEquals(new HashSet<>(ids),unique);
        var progress = new AtomicInteger();
        assertThrows(CancellationException.class, () -> MappingHits.load(store,ids,links.snapshot(),
                () -> progress.get() > 0,progress::set));
        assertEquals(128,progress.get());
        assertThrows(CancellationException.class,()->hits.samples("sky",0,24,()->true));
    }

    @Test public void isolatedFiftyThousandMediaAndTwelveFeatures() throws Exception {
        var ids = media(50000);
        byte[] raw = new byte[vocabulary.size()];
        var words = vocabulary.stream().filter(AssistRank::selectable).limit(12).toList();
        for (var f : words) raw[f.id] = (byte) 217;
        cache(1,ids.size(),raw);
        var snapshot = links.snapshot();
        for (int n : new int[]{100,511,512,513,1000,10000,50000}) {
            long[] progress = new long[3], elapsed = new long[3], first = new long[3];
            for (int turn = 0; turn < elapsed.length; turn++) {
                int current = turn;
                long start = System.nanoTime();
                var hits = MappingHits.load(store,ids.subList(0,n),snapshot,()->false,done->{
                    if (done <= 128) progress[current] = (System.nanoTime()-start)/1000;
                });
                long end = System.nanoTime();
                elapsed[turn] = (end-start)/1000;
                assertEquals(n,hits.recognized);
                assertEquals(12,hits.keys().size());
                for (var word : words) assertEquals(n,hits.count(word.key()));
                assertEquals(24,hits.samples(words.get(0).key(),0,24,()->false).size());
                first[turn] = (System.nanoTime()-end)/1000;
            }
            System.out.println("MAPPING_HITS media="+n+" progress_us="+Arrays.toString(progress)
                    +" count_us="+Arrays.toString(elapsed)+" samples_us="+Arrays.toString(first));
        }
    }
}
