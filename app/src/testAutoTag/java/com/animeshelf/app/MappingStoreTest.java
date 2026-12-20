package com.animeshelf.app;

import com.animeshelf.app.MappingStore.Change;
import com.animeshelf.app.MappingStore.Link;
import com.animeshelf.app.MappingStore.Snapshot;
import com.animeshelf.app.MappingStore.Target;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class MappingStoreTest {
    private final AssistReviewTest fixture = new AssistReviewTest();
    private AssistStore store;
    private MappingStore edits;

    @Before public void start() throws Exception {
        fixture.setup();
        store = fixture.store;
        edits = new MappingStore(store);
    }
    @After public void close() { fixture.stop(); }

    private Target tag(String name) { return new Target(fixture.db.createTag(name), name); }
    private static Change edit(Snapshot state, String key, Target next) {
        return new Change(key, state.link(key), next);
    }

    private static void refused(Runnable op) {
        try { op.run(); fail("Expected edit to be refused"); }
        catch (IllegalArgumentException | IllegalStateException expected) { assertNotNull(expected.getMessage()); }
    }

    @Test public void exactSubsetNoOpAndUndoPreserveScoresAndLabels() throws Exception {
        Target a = tag("马尾"), b = tag("发型");
        Models.MediaItem image = fixture.image("sample","ponytail=238");
        fixture.db.addTagToMedia(image.id,a.id(),"MANUAL",1);
        store.ignore(new AssistStore.Ignore(0,"low_ponytail","低马尾"),true);
        byte[] scores = store.score(image.id);
        assertNotNull(scores);
        List<String> keys = List.of("ponytail","low_ponytail","high_ponytail","short_ponytail","side_ponytail");
        Snapshot initial = edits.snapshot();
        var batch = new ArrayList<Change>();
        for (String key : keys) batch.add(edit(initial,key,a));
        batch.add(batch.get(0));
        var saved = edits.save(batch,null);
        assertEquals(5,saved.undo().size());
        assertEquals(5,store.mappings().size());
        assertTrue(initial.explicit.isEmpty());
        assertTrue(saved.snapshot().ignoredFeatures.contains("low_ponytail"));
        String stamp = AssistRecommendationCache.revision(store.db());
        var same = edits.save(List.of(edit(saved.snapshot(),"ponytail",a)),null);
        assertTrue(same.undo().isEmpty());
        assertEquals(stamp,AssistRecommendationCache.revision(store.db()));
        var partial = edits.save(List.of(edit(saved.snapshot(),"high_ponytail",b),
                edit(saved.snapshot(),"low_ponytail",null)),null);
        assertEquals(b,partial.snapshot().link("high_ponytail").explicit());
        assertNull(partial.snapshot().link("low_ponytail").explicit());
        assertEquals(a,partial.snapshot().link("side_ponytail").explicit());
        assertEquals(saved.snapshot().explicit,edits.save(partial.undo(),null).snapshot().explicit);
        assertEquals(Set.of(a.id()),store.tagsFor(image.id,false));
        assertArrayEquals(scores,store.score(image.id));
        assertTrue(edits.snapshot().ignoredFeatures.contains("low_ponytail"));
    }

    @Test public void fallbackMatchesActualAliasesAndPrefixedNames() {
        var original = tag("Blue Sky");
        var alias = tag("短马尾");
        var artist = tag("画师：kantoku");
        var hero = tag("c-hatsune miku");
        fixture.db.addTagAlias(alias.id(),"short ponytail");
        store.map("blue_sky",alias.id());
        var state = edits.snapshot();
        assertEquals(new Link(alias,original),state.link("blue_sky"));
        assertEquals(alias,state.link("short_ponytail").effective());
        assertEquals(artist,state.link("artist:kantoku").effective());
        assertEquals(hero,state.link("character:hatsune_miku").effective());
        var removed = edits.save(List.of(edit(state,"blue_sky",null)),null);
        assertEquals(original,removed.snapshot().link("blue_sky").effective());
        assertNull(removed.snapshot().link("blue_sky").explicit());
        assertEquals(alias,edits.save(removed.undo(),null).snapshot().link("blue_sky").explicit());
        refused(() -> edits.save(List.of(edit(state,"low_ponytail",new Target(0,"short ponytail"))),"short ponytail"));
    }

    @Test public void staleSourceDestinationAndUndoRefuseTheEntireBatch() {
        var a = tag("A"); var b = tag("B");
        store.map("sky",a.id());
        var state = edits.snapshot();
        var batch = List.of(edit(state,"cloud",b),edit(state,"sky",b));
        store.map("sky",b.id());
        refused(() -> edits.save(batch,null));
        assertEquals(Map.of("sky",b.id()),store.mappings());
        store.map("sky",a.id());
        var changed = edits.save(batch,null);
        store.map("cloud",a.id());
        refused(() -> edits.save(changed.undo(),null));
        assertEquals(Map.of("sky",b.id(),"cloud",a.id()),store.mappings());
        var latest = edits.snapshot();
        fixture.db.renameTag(a.id(),"A2");
        refused(() -> edits.save(List.of(edit(latest,"sky",a)),null));
        refused(() -> edits.save(List.of(edit(latest,"cloud",null)),null));
        fixture.db.deleteTag(b.id());
        refused(() -> edits.save(List.of(edit(latest,"sunset",b)),null));
        assertEquals(Map.of("cloud",a.id()),store.mappings());
        var implicit = edits.snapshot();
        tag("sunset");
        refused(() -> edits.save(List.of(edit(implicit,"sunset",implicit.tags.get(a.id()))),null));
    }

    @Test public void validationUsesAllFinalRelationshipsRegardlessOfOrder() {
        var a = tag("人物"); var reserved = tag("R-18");
        var state = edits.snapshot();
        var artist = edit(state,"artist:kantoku",a);
        var role = edit(state,"character:hatsune_miku",a);
        var normal = edit(state,"ponytail",a);
        refused(() -> edits.save(List.of(artist,role),null));
        refused(() -> edits.save(List.of(role,artist),null));
        refused(() -> edits.save(List.of(normal,artist),null));
        refused(() -> edits.save(List.of(edit(state,"sky",reserved)),null));
        refused(() -> edits.save(List.of(edit(state,"rating:R18",a)),null));
        assertTrue(store.mappings().isEmpty());
        assertNotNull(state.warning(List.of(role,normal)));
        var applied = edits.save(List.of(normal,role),null);
        assertNotNull(applied.snapshot().warning("low_ponytail",a));
        assertNotNull(applied.snapshot().typeConflict("artist:kantoku",a));
        refused(() -> edits.save(List.of(artist),null));
        assertEquals(2,store.mappings().size());
        var switched = edits.save(List.of(artist,applied.undo().get(0),applied.undo().get(1)),null);
        assertEquals(Map.of("artist:kantoku",a),switched.snapshot().explicit);
        assertEquals(applied.snapshot().explicit,edits.save(switched.undo(),null).snapshot().explicit);
    }

    @Test public void failedNewTargetRollsBackTagGroupMappingsAndRevision() {
        var state = edits.snapshot();
        var target = new Target(0,"新角色");
        var batch = List.of(edit(state,"character:one",target),edit(state,"character:two",target));
        String stamp = AssistRecommendationCache.revision(store.db());
        store.db().execSQL("CREATE TRIGGER fail_mapping BEFORE INSERT ON assist_mapping WHEN NEW.feature='character:two'"
                + " BEGIN SELECT RAISE(ABORT,'test failure'); END");
        try {
            edits.save(batch,target.name());
            fail("Expected second insert to fail");
        } catch (android.database.sqlite.SQLiteException expected) {
            assertTrue(expected.getMessage().contains("test failure"));
        } finally {
            store.db().execSQL("DROP TRIGGER fail_mapping");
        }
        assertEquals(stamp,AssistRecommendationCache.revision(store.db()));
        assertEquals(state.tags,edits.snapshot().tags);
        assertTrue(store.mappings().isEmpty());
        var created = edits.save(batch,target.name());
        assertTrue(AssistRank.characterTags(store).contains(created.created().id()));
        assertEquals(2,created.undo().size());
        var undone = edits.save(created.undo(),null);
        assertTrue(undone.snapshot().explicit.isEmpty());
        assertEquals(target.name(),fixture.db.getTag(created.created().id()).name);
    }

    @Test public void creatingAnInferredNameThenUndoingOnlyClearsTheManualLink() {
        var target = new Target(0,"blue sky");
        var created = edits.save(List.of(edit(edits.snapshot(),"blue_sky",target)),target.name());
        assertEquals(created.created(),created.snapshot().link("blue_sky").inferred());
        var removed = edits.save(created.undo(),null);
        assertEquals(new Link(null,created.created()),removed.snapshot().link("blue_sky"));
        assertTrue(store.mappings().isEmpty());
    }

    /** Isolated SQLite cost only, excluding UI layout, dictionary loading and refresh. */
    @Test public void compareOneHundredMovesAgainstLegacyPerFeatureChecks() throws Exception {
        if (System.getProperty("assistScreens") == null) return;
        var first = tag("原目标");
        var second = tag("新目标");
        var db = store.db();
        List<String> keys = new ArrayList<>();
        for (var feature : AssistRank.load(fixture.context)) {
            if (AssistRank.selectable(feature)) keys.add(feature.key());
            if (keys.size() == 100) break;
        }
        assertEquals(100,keys.size());
        db.beginTransactionNonExclusive();
        try {
            for (int i=2; i<1000; i++) fixture.db.createTag("收藏-"+i);
            for (String key : keys) store.map(key,first.id());
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        long[] oldUs = new long[3], newUs = new long[3];
        for (int i=-1; i<3; i++) {
            for (int pass=0; pass<2; pass++) {
                boolean legacy = (i & 1) == pass;
                var target = pass == 0 ? second : first;
                Snapshot before = edits.snapshot();
                var changes = new ArrayList<Change>();
                for (String key : keys) changes.add(edit(before,key,target));
                long started = System.nanoTime();
                if (legacy) {
                    db.beginTransactionNonExclusive();
                    try {
                        for (String key : keys) store.link(key,target.id());
                        db.setTransactionSuccessful();
                    } finally {
                        db.endTransaction();
                    }
                } else edits.save(changes,null);
                if (i >= 0) (legacy ? oldUs : newUs)[i] = (System.nanoTime() - started)/1000;
                var actual = store.mappings();
                assertEquals(keys.size(),actual.size());
                for (String key : keys) assertEquals(Long.valueOf(target.id()),actual.get(key));
            }
        }
        System.out.println("MAPPING_SAVE tags=1000 features=100 legacy_us=" + Arrays.toString(oldUs)
                + " batch_us=" + Arrays.toString(newUs));
    }

    @Test public void thousandFeatureBatchUsesStableKeysBeyondSqlArgumentLimit() {
        var target = tag("套系");
        var state = edits.snapshot();
        List<Change> batch = new ArrayList<>();
        for (int i=0; i<1000; i++) batch.add(edit(state,"test_key_"+i,target));
        var result = edits.save(batch,null);
        assertEquals(1000,result.undo().size());
        assertEquals(1000,store.mappings().size());
        assertTrue(edits.save(result.undo(),null).snapshot().explicit.isEmpty());
        assertTrue(store.mappings().isEmpty());
    }
}
