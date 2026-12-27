package com.animeshelf.app;

import static org.junit.Assert.*;

import android.graphics.Bitmap;
import android.os.CancellationSignal;
import android.widget.ImageView;

import com.animeshelf.app.grid.MediaRecyclerAdapter;
import com.animeshelf.app.grid.MediaRecyclerView;

import java.util.List;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

/** Downstream consumers must use the display dimensions stored by the scanner exactly once. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, qualifiers = "w480dp-h720dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class VideoDimensionsBrowseTest {
    private AppDatabase db;

    @Before public void setUp() throws Exception {
        new ActivitySmokeTest().setup();
        db = AppDatabase.get(RuntimeEnvironment.getApplication());
    }

    private long add(String name, int width, int height) {
        var item = new Models.MediaItem();
        item.uri = "content://rotation/" + name;
        item.name = name;
        item.volume = "primary";
        item.relativePath = "Movies/Test/";
        item.video = true;
        item.mime = "video/mp4";
        item.duration = 4000;
        item.dateModified = 1700000000000L;
        item.size = 123456;
        item.width = width;
        item.height = height;
        return db.upsertMedia(item);
    }

    @Test public void dimensionsOnlyRepairRefreshesSearchSavedAlbumCountsAndDetails() {
        long rotated = add("rotated.mp4", 1920, 1080);
        long landscape = add("landscape.mp4", 1920, 1080);
        var search = new SearchSpec();
        search.filters.put("type", "video");
        search.filters.put("orientation", "portrait");
        search.filters.put("minHeight", "1920");
        var album = new LibraryQuery();
        album.mode = "smart";
        album.id = search.saveAlbum(db, "竖屏视频", new CancellationSignal());
        assertTrue(search.query().ids(db).isEmpty());
        assertEquals(0, db.getAlbum(album.id).count);
        String before = BrowseIndexCache.revision(db);

        // Preserve identity and file revision, as when fixing an already indexed video.
        db.getWritableDatabase().execSQL("UPDATE media SET width=1080,height=1920 WHERE id=?",
                new Object[]{rotated});
        assertNotEquals(before, BrowseIndexCache.revision(db));
        assertEquals(List.of(rotated), SearchSpec.parse(search.json()).query().ids(db));
        assertEquals(List.of(rotated), album.ids(db));
        assertEquals(1, db.getAlbum(album.id).count);
        search.filters.remove("minHeight");
        search.filters.put("orientation", "landscape");
        assertEquals(List.of(landscape), search.query().ids(db));

        var details = MediaDetails.read(db.context(), db, db.getMedia(rotated));
        assertTrue(details.basicRows.stream().anyMatch(row ->
                row.key.equals("dimensions") && row.value.equals("1080 × 1920")));
    }

    @Test public void samePortraitPosterGetsTallBoxInBothGalleryLayouts() {
        var portrait = db.getMedia(add("portrait.mp4", 1080, 1920));
        var wide = db.getMedia(add("wide.mp4", 1920, 1080));
        var context = db.context();
        var items = List.of(portrait, wide);
        var loader = ThumbnailLoader.get(context);
        for (var item : items) {
            var poster = Bitmap.createBitmap(item.width / 10, item.height / 10, Bitmap.Config.ARGB_8888);
            for (int edge : new int[]{200, 320, 512}) {
                loader.memory.put(ThumbnailLoader.key(item.uri, edge, ThumbnailLoader.mediaVersion(item), true), poster);
            }
        }
        for (String mode : List.of(MediaRecyclerView.LAYOUT_WATERFALL, MediaRecyclerView.LAYOUT_JUSTIFIED)) {
            new MediaPresentation(mode, 3, false, false, 0, false).save(context);
            MediaPresentation.saveGalleryHeight(context, 208);
            var grid = new MediaRecyclerView(context);
            grid.setItemAnimator(null);
            var query = new LibraryQuery();
            query.grouping = "none";
            grid.configure(query);
            var data = new MediaAdapter(context);
            data.setItems(items);
            grid.setMediaAdapter(data);
            GalleryInteractionTest.layout(grid, 480, 720);
            GalleryInteractionTest.layout(grid, 480, 720);
            var holder = (MediaRecyclerAdapter.MediaHolder) grid.findViewHolderForAdapterPosition(0);
            assertNotNull(mode, holder);
            assertEquals(ImageView.ScaleType.FIT_CENTER, holder.image.getScaleType());
            assertTrue(mode, holder.itemView.getWidth() > 0);
            assertEquals(mode, 9.0 / 16, (double) holder.itemView.getWidth() / holder.itemView.getHeight(), .02);
            if (grid.isJustified()) {
                var next = grid.findViewHolderForAdapterPosition(1);
                assertNotNull(next);
                assertEquals(holder.itemView.getHeight(), next.itemView.getHeight());
                assertEquals(16.0 / 9, (double) next.itemView.getWidth() / next.itemView.getHeight(), .02);
            }
        }
    }
}
