package com.animeshelf.app;

import android.database.sqlite.SQLiteDatabase;
import java.util.List;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {29, 34})
public class FoldedCardRulesTest {
    private AppDatabase db;
    private SQLiteDatabase sql;
    private final LibraryQuery query = new LibraryQuery();

    @Before public void setup() throws Exception {
        StackRepositoryTest fixture = new StackRepositoryTest();
        fixture.prepare();
        db = fixture.db;
        sql = db.getWritableDatabase();
        query.foldStacks = true;
    }

    private void media(long id, Long modified) {
        sql.execSQL("INSERT INTO media(id,uri,name,date_modified) VALUES(?,?,?,?)",
                new Object[]{id, "content://fold/" + id, id + ".jpg", modified});
    }

    private void stack(long group, long cover, long... members) {
        sql.execSQL("INSERT INTO media_stacks(id,cover_media_id,created_at,updated_at) VALUES(?,?,0,0)",
                new Object[]{group, cover});
        for (long id : members) {
            sql.execSQL("INSERT INTO media_stack_items(stack_id,media_id) VALUES(?,?)", new Object[]{group, id});
        }
    }

    @Test public void temporaryCoverMatchesSqlNullSignedDateAndLongIdOrder() {
        long base = Long.MAX_VALUE - 20;
        media(base, 0L);
        media(base + 1, -1L);
        media(base + 2, Long.MIN_VALUE);
        media(base + 3, Long.MAX_VALUE);
        media(base + 4, 5_000_000_000L);
        media(base + 5, 5_000_000_000L);
        media(base + 6, null);
        media(base + 7, 0L);
        stack(1, base + 7, base, base + 1, base + 2, base + 3, base + 4, base + 5, base + 6, base + 7);

        // Remove each winner from the scope without touching the stored primary.
        int remaining = 8;
        for (int offset : new int[]{7, 6, 4, 5, 3, 2, 1, 0}) {
            List<Models.MediaItem> page = query.page(db, 0, 2);
            assertEquals(1, page.size());
            assertEquals(base + offset, page.get(0).id);
            assertEquals(remaining--, page.get(0).stackVisibleCount);
            sql.execSQL("UPDATE media SET excluded=1 WHERE id=?", new Object[]{base + offset});
        }
        assertEquals(0, query.count(db));
    }

    @Test public void offlineReconcileAndCollidingSingletonStaySeparate() {
        for (long id = 1; id <= 6; id++) media(id, id);
        stack(1, 2, 2, 3, 4); // Media 1 is a singleton with the same numeric ID as the stack.
        stack(9, 6, 5, 6);
        sql.execSQL("UPDATE media SET offline=1 WHERE id=2");
        sql.execSQL("INSERT INTO stack_reconcile(stack_id) VALUES(9)");
        LibraryQuery search = LibraryQuery.forMediaIds(db, List.of(1L, 2L, 3L, 4L, 5L, 6L));
        search.foldStacks = true;
        assertPages(search, List.of(6L, 5L, 3L, 1L), 1, 1, 2, 1);
        LibraryQuery offline = new LibraryQuery();
        offline.filter = "offline";
        assertEquals(List.of(2L), offline.ids(db));
        sql.execSQL("UPDATE media SET offline=0 WHERE id=2");
        assertPages(search, List.of(6L, 5L, 2L, 1L), 1, 1, 3, 1);
    }

    @Test public void albumOrdersAndOffsetsUseOnlyTheFilteredRepresentative() {
        for (long id = 1; id <= 5; id++) media(id, id);
        stack(10, 3, 1, 2, 3);
        sql.execSQL("INSERT INTO albums(id,name) VALUES(7,'Subset')");
        sql.execSQL("INSERT INTO album_items(album_id,media_id,position) VALUES(7,2,0),(7,4,1),(7,1,2),(7,5,3)");
        query.mode = "album";
        query.id = 7;
        query.sort = "manual";
        assertPages(query, List.of(4L, 1L, 5L), 1, 2, 1);
        assertFalse(query.contains(db, 2));
        assertFalse(query.contains(db, 3));
        query.sort = "custom";
        CustomOrder.save(db, query, List.of(5L, 2L, 4L, 1L));
        assertPages(query, List.of(5L, 4L, 1L), 1, 1, 2);
    }

    @Test public void numericKeysetDistinguishesUnknownDatesFromZeroInBothDirections() {
        media(1, null);
        media(2, 0L);
        media(3, null);
        media(4, 2L);
        media(5, 4L);
        stack(1, 1, 1, 5);
        for(boolean ascending : new boolean[]{false, true}){
            query.ascending=ascending;
            List<Long> expected=ascending?List.of(1L,3L,2L,4L):List.of(4L,2L,3L,1L);
            LibraryQuery.PageCursor anchor=null;
            for(long id:expected){
                List<Models.MediaItem> page=query.pageAfter(db,anchor,1);
                assertEquals(1,page.size());
                assertEquals(id,page.get(0).id);
                anchor=query.cursorFor(page.get(0));
            }
            assertTrue(query.pageAfter(db,anchor,1).isEmpty());
        }
    }

    private void assertPages(LibraryQuery scope, List<Long> expected, int... counts) {
        assertEquals(expected, scope.ids(db));
        assertEquals(expected.size(), scope.count(db));
        for (int i = 0; i < expected.size(); i++) {
            Models.MediaItem row = scope.page(db, i, 1).get(0);
            assertEquals(expected.get(i).longValue(), row.id);
            assertEquals(counts[i], row.stackVisibleCount);
        }
        assertTrue(scope.page(db, expected.size(), 1).isEmpty());
    }
}
