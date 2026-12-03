package com.animeshelf.app;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {29, 34})
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class TagSearchIndexTest {
    private AppDatabase db;
    private SQLiteDatabase sql;

    @Before
    public void setUp() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        java.lang.reflect.Field singleton = AppDatabase.class.getDeclaredField("INSTANCE");
        singleton.setAccessible(true);
        AppDatabase old = (AppDatabase) singleton.get(null);
        if (old != null) old.close();
        singleton.set(null, null);
        context.deleteDatabase("anime_shelf.db");
        db = AppDatabase.get(context);
        sql = db.getWritableDatabase();
        TagSearchIndex.invalidate();
    }

    @Test
    public void syncImportGuardSuppressesPerRowRevisionBumpsAndBumpRevisionRefreshesIndex() {
        long rev0 = TagSearchIndex.readRevision(sql);
        long directId = db.createTag("alpha_direct");
        assertTrue(directId > 0);
        long revAfterDirect = TagSearchIndex.readRevision(sql);
        assertEquals("Normal tag insert must increment tag_index_rev once", rev0 + 1, revAfterDirect);
        assertArrayEquals(new long[]{directId}, TagSearchIndex.matchingTagIds(sql, "alpha_direct"));

        // Enter bulk sync_import mode: 20 tag inserts must not cause 20 revision bumps
        sql.execSQL("UPDATE library_settings SET value='1' WHERE key='sync_import'");
        List<Long> importedIds = new ArrayList<>();
        try {
            for (int i = 0; i < 20; i++) {
                importedIds.add(db.createTag("bulk_tag_" + i));
            }
            assertEquals("sync_import='1' must suppress per-row revision bumps",
                    revAfterDirect, TagSearchIndex.readRevision(sql));
        } finally {
            sql.execSQL("UPDATE library_settings SET value='0' WHERE key='sync_import'");
        }

        // Single explicit bump refreshes cache and makes all imported tags searchable
        TagSearchIndex.bumpRevision(sql);
        assertEquals(revAfterDirect + 1, TagSearchIndex.readRevision(sql));
        long[] hits = TagSearchIndex.matchingTagIds(sql, "bulk_tag_");
        assertEquals(20, hits.length);
        assertTrue(TagSearchIndex.matchingTagIdSet(sql, "bulk_tag_19").contains(importedIds.get(19)));
    }

    @Test
    public void concurrentReadsDuringTagWritesConvergeToLatestRevisionWithoutStaleCache() throws Exception {
        db.createTag("seed_initial");
        assertEquals(1, TagSearchIndex.matchingTagIds(sql, "seed_initial").length);

        int readerThreads = 4;
        ExecutorService pool = Executors.newFixedThreadPool(readerThreads + 1);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch writesDone = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        try {
            // Writer inserts 30 tags sequentially on its own thread
            futures.add(pool.submit(() -> {
                try {
                    assertTrue(start.await(5, TimeUnit.SECONDS));
                    for (int i = 0; i < 30; i++) {
                        db.createTag("race_tag_" + i);
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    writesDone.countDown();
                }
            }));

            // Readers continuously query TagSearchIndex concurrently with writes
            for (int r = 0; r < readerThreads; r++) {
                futures.add(pool.submit(() -> {
                    try {
                        assertTrue(start.await(5, TimeUnit.SECONDS));
                        while (writesDone.getCount() > 0) {
                            long[] found = TagSearchIndex.matchingTagIds(sql, "race_tag_");
                            assertNotNull(found);
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }));
            }

            start.countDown();
            for (Future<?> f : futures) {
                f.get(15, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        // After all writes complete, snapshot must reflect all 30 tags with zero stale cache
        long[] allHits = TagSearchIndex.matchingTagIds(sql, "race_tag_");
        assertEquals(30, allHits.length);
    }
}
