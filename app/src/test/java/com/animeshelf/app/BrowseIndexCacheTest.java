package com.animeshelf.app;

import android.app.Activity;
import android.os.Looper;

import com.animeshelf.app.grid.MediaRecyclerView;
import com.animeshelf.app.hidden.HiddenRepository;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

import java.util.List;
import java.util.Map;
import java.util.TimeZone;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class BrowseIndexCacheTest {
    private final StackRepositoryTest fixture = new StackRepositoryTest();
    private ActivityController<Activity> host;
    private PagedGrid pager;
    private AppDatabase db;
    private long first, second, stack;

    @Before public void setUp() throws Exception {
        fixture.prepare();
        db = fixture.db;
        first = fixture.image("one.jpg", "A/", 1000, 8, 8, 10).id;
        second = fixture.image("two.jpg", "A/", 2000, 8, 8, 10).id;
        stack = fixture.stacks.group(List.of(first, second), null);
        fixture.image("three.jpg", "B/", 3000, 8, 8, 10);
        host = Robolectric.buildActivity(Activity.class).setup();
        Activity activity = host.get();
        MediaRecyclerView grid = new MediaRecyclerView(activity);
        MediaAdapter adapter = new MediaAdapter(activity);
        grid.setMediaAdapter(adapter);
        activity.setContentView(grid);
        pager = new PagedGrid(activity, grid, adapter, ignored -> {});
    }

    @After public void tearDown() {
        if (pager != null) pager.close();
        if (host != null) host.close();
    }

    private PagedGrid.ScrollIndex load(LibraryQuery query) throws Exception {
        pager.load(query);
        pager.worker.submit(() -> {}).get(15, TimeUnit.SECONDS);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        PagedGrid.ScrollIndex index = ReflectionHelpers.getField(pager, "index");
        assertFalse(index.isEmpty());
        return index;
    }

    @Test public void unrelatedEditsReuseOnlyOrderWhileKeepingTheFullSelectionRevision() throws Exception {
        var all = new LibraryQuery();
        var index = load(all);
        var sorted = new LibraryQuery(); sorted.sort = "rating";
        var byRating = load(sorted);
        db.setRating(first, 5);
        var refreshed = load(all);
        assertSame(index.ids, refreshed.ids);
        assertNotEquals(index.browseRevision, refreshed.browseRevision);
        assertEquals(BrowseIndexCache.revision(db), refreshed.browseRevision);
        assertNull(BrowseIndexCache.get(db, all, index.browseRevision));
        assertNotSame(byRating.ids, load(sorted).ids);

        db.setFavorite(second, true);
        var favorites = new LibraryQuery(); favorites.filter = "favorites";
        assertEquals(List.of(second), load(favorites).idList());
        db.setFavorite(first, true);
        var favoriteIndex = load(favorites);
        assertEquals(List.of(first), favoriteIndex.idList());
        assertEquals(new StackSelection.Card(stack, 2), favoriteIndex.stacks.get(first));
        assertSame(index.ids, load(all).ids);
    }

    @Test public void tagMembershipAndVisibilityOnlyReuseSafeFoldedIndexes() throws Exception {
        var all = new LibraryQuery();
        var before = load(all);
        var untagged = new LibraryQuery(); untagged.filter = "untagged";
        assertEquals(new StackSelection.Card(stack, 2), load(untagged).stacks.get(first));
        long tag = db.createTag("测试标签");
        db.addTagToMedia(second, tag, "MANUAL", 1);
        var tagged = new LibraryQuery(); tagged.mode = "tag"; tagged.id = tag;
        assertEquals(List.of(second), load(tagged).idList());
        assertTrue(load(untagged).stacks.isEmpty());
        db.addTagToMedia(first, tag, "MANUAL", 1);
        assertEquals(List.of(first), load(tagged).idList());
        assertSame(before.ids, load(all).ids);
        db.getWritableDatabase().execSQL("UPDATE media SET hidden=1 WHERE id=?", new Object[]{first});
        var hidden = load(all);
        assertNotSame(before.ids, hidden.ids);
        assertFalse(hidden.idList().contains(first));
        assertTrue(hidden.idList().contains(second));
    }

    @Test public void repeatedAlbumLoadReusesOrderButNotUiStateAndInvalidatesBothRevisions() throws Exception {
        LibraryQuery query = new LibraryQuery();
        query.mode = "album";
        query.id = db.createAlbum("A", null, false, null);
        query.sort = "manual";
        db.addToAlbum(query.id, List.of(second, first));
        PagedGrid.ScrollIndex cold = load(query);
        assertEquals(List.of(first), cold.idList());
        cold.formattedAnchorCache[0] = "old UI";
        cold.formattedLastCache = "old UI";
        PagedGrid.ScrollIndex warm = load(query);
        assertNotSame(cold, warm);
        assertSame(cold.ids, warm.ids);
        assertNotSame(cold.formattedAnchorCache, warm.formattedAnchorCache);
        assertNotEquals("old UI", warm.formattedLastCache);
        assertEquals(0, warm.position(first));
        assertEquals(new StackSelection.Card(stack, 2), warm.stacks.get(first));

        fixture.stacks.covers(Map.of(stack, second), null);
        PagedGrid.ScrollIndex changed = load(query);
        assertEquals(List.of(second), changed.idList());
        db.removeFromAlbum(query.id, List.of(second));
        PagedGrid.ScrollIndex removed = load(query);
        assertEquals(List.of(first), removed.idList());
        assertTrue(removed.stacks.isEmpty());
    }

    @Test public void hiddenCycleTimeZoneAndReopenedDatabaseRejectOldIndexes() throws Exception {
        LibraryQuery query = new LibraryQuery();
        PagedGrid.ScrollIndex cold = load(query);
        query.foldStacks = true;
        String old = cold.browseRevision;
        assertNotNull(BrowseIndexCache.get(db, query, old));
        HiddenRepository.toggleInAppVisibility();
        try {
            assertNull(BrowseIndexCache.get(db, query, old));
        } finally {
            HiddenRepository.toggleInAppVisibility();
        }
        BrowseIndexCache.put(db, query, old, cold);
        assertNull(BrowseIndexCache.get(db, query, old));
        assertNotEquals(old, BrowseIndexCache.revision(db));

        TimeZone original = TimeZone.getDefault();
        String before = BrowseIndexCache.revision(db);
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("UTC".equals(original.getID()) ? "Asia/Tokyo" : "UTC"));
            assertNotEquals(before, BrowseIndexCache.revision(db));
        } finally {
            TimeZone.setDefault(original);
        }
        String sameData = BrowseIndexCache.revision(db);
        db.close();
        assertNotEquals(sameData, BrowseIndexCache.revision(db));
    }

    @Test public void skipsTransientQueriesAndEvictsLeastRecentlyUsedIndexes() throws Exception {
        LibraryQuery query = new LibraryQuery();
        PagedGrid.ScrollIndex index = load(query);
        String revision = index.browseRevision;
        query.foldStacks = true;
        for (String mode : List.of("smart", "globalSearch", "tagGroup", "similarClusters")) {
            LibraryQuery transientQuery = LibraryQuery.parse(query.json());
            transientQuery.mode = mode;
            BrowseIndexCache.put(db, transientQuery, revision, index);
            assertNull(BrowseIndexCache.get(db, transientQuery, revision));
        }
        LibraryQuery large = LibraryQuery.parse(query.json());
        large.sort = "path";
        PagedGrid.ScrollIndex oversized = index.freshView();
        oversized.stackExtras = 250_000;
        BrowseIndexCache.put(db, large, revision, oversized);
        assertNull(BrowseIndexCache.get(db, large, revision));

        for (String sort : List.of("name", "rating", "size", "modified")) {
            LibraryQuery alternate = LibraryQuery.parse(query.json());
            alternate.sort = sort;
            load(alternate);
        }
        assertNull(BrowseIndexCache.get(db, query, revision));
        assertNotNull(BrowseIndexCache.get(db, pager.query, revision));
    }
}
