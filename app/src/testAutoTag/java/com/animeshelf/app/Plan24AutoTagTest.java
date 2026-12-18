package com.animeshelf.app;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.view.Menu;
import android.view.View;
import android.database.Cursor;
import android.widget.EditText;
import android.widget.PopupMenu;
import android.widget.TextView;
import com.animeshelf.app.imagesearch.SimilarImageClusters;
import com.animeshelf.app.imagesearch.SimilarImageMatcher;
import com.animeshelf.app.imagesearch.SimilarImagesActivity;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, qualifiers = "w400dp-h850dp-mdpi")
public class Plan24AutoTagTest {
    private Context context;
    private AppDatabase db;

    @Before
    public void setup() throws Exception {
        new ActivitySmokeTest().setup();
        context = RuntimeEnvironment.getApplication();
        db = AppDatabase.get(context);
    }

    @Test
    public void assistRankSupportsArtistAndCharacterPrefixesAndCaseInsensitivePrecedence() {
        // Hardcoded Chinese role/alias table removed: label is plain key with spaces
        AssistRank.Feature miku = new AssistRank.Feature(1, "hatsune_miku", 4);
        assertEquals("hatsune miku", miku.label);
        AssistRank.Feature kantoku = new AssistRank.Feature(2, "kantoku", 1);
        AssistRank.Feature spacedArtist = new AssistRank.Feature(3, "huan_xiang_hei_tu", 1);
        AssistRank.Feature blueSky = new AssistRank.Feature(4, "blue_sky", 0);

        assertTrue(AssistRank.artistPrefix("a-kantoku"));
        assertTrue(AssistRank.artistPrefix("A-Huan Xiang Hei Tu"));
        assertTrue(AssistRank.artistPrefix("artist:kantoku"));
        assertTrue(AssistRank.artistPrefix("画师:kantoku"));

        // Create library tags using a- and c- prefixes with mixed case
        long tMiku = db.createTag("C-Hatsune Miku");
        long tKantoku = db.createTag("a-kantoku");
        long tSpacedArtist = db.createTag("a-huan xiang hei tu");
        // Current name vs alias precedence: tCurrent has name "blue_sky", tOldAlias has alias "blue_sky"
        long tOldAlias = db.createTag("old_sky_tmp");
        assertTrue(db.renameTag(tOldAlias, "blue_sky", false));
        assertTrue(db.renameTag(tOldAlias, "renamed_sky", true)); // now "blue_sky" is alias of tOldAlias
        long tCurrent = db.createTag("BLUE_SKY"); // current name matches case-insensitively!

        List<AssistRank.Feature> features = List.of(miku, kantoku, spacedArtist, blueSky);
        AssistStore store = new AssistStore(db);
        TagDraft draft = TagDraft.load(db, List.of());

        Map<String, Long> mapped = ReflectionHelpers.callStaticMethod(
                AssistRank.class, "matched",
                ReflectionHelpers.ClassParameter.from(AssistStore.class, store),
                ReflectionHelpers.ClassParameter.from(TagDraft.class, draft),
                ReflectionHelpers.ClassParameter.from(List.class, features));
        assertEquals(Long.valueOf(tMiku), mapped.get("character:hatsune_miku"));
        assertEquals(Long.valueOf(tKantoku), mapped.get("artist:kantoku"));
        assertEquals(Long.valueOf(tSpacedArtist), mapped.get("artist:huan_xiang_hei_tu"));
        assertEquals("Current name must take precedence over alias",
                Long.valueOf(tCurrent), mapped.get("blue_sky"));

        // Manual mapping overrides automatic match
        store.map("blue_sky", tOldAlias);
        Map<String, Long> withManual = ReflectionHelpers.callStaticMethod(
                AssistRank.class, "matched",
                ReflectionHelpers.ClassParameter.from(AssistStore.class, store),
                ReflectionHelpers.ClassParameter.from(TagDraft.class, draft),
                ReflectionHelpers.ClassParameter.from(List.class, features));
        assertEquals(Long.valueOf(tOldAlias), withManual.get("blue_sky"));

        // Underscore character prefix c-hatsune_miku also matches when spaced tag is absent
        db.deleteTag(tMiku);
        long tMikuUnderscore = db.createTag("c-hatsune_miku");
        TagDraft draft2 = TagDraft.load(db, List.of());
        Map<String, Long> underMapped = ReflectionHelpers.callStaticMethod(
                AssistRank.class, "matched",
                ReflectionHelpers.ClassParameter.from(AssistStore.class, store),
                ReflectionHelpers.ClassParameter.from(TagDraft.class, draft2),
                ReflectionHelpers.ClassParameter.from(List.class, List.of(miku)));
        assertEquals(Long.valueOf(tMikuUnderscore), underMapped.get("character:hatsune_miku"));
    }

    @Test
    public void modelPinsAndCoversRoundTripBackupAndQuerySupportsCategoryCover() throws Exception {
        Models.MediaItem media = new Models.MediaItem();
        media.name = "model-cover.jpg";
        media.uri = "content://plan24/model-cover.jpg";
        media.relativePath = "Pictures/Model";
        media.size = 2048;
        media.width = 512;
        media.height = 512;
        long mediaId = db.upsertMedia(media);
        String hex = String.format("%064x", mediaId);
        db.getWritableDatabase().execSQL("UPDATE media SET hash=? WHERE id=?", new Object[]{hex, mediaId});

        LibraryQuery q = ModelRecommendationBrowser.query(AssistEngine.HARUKA);
        assertTrue(q.categoryCover);
        assertEquals("设为当前模型推荐缩略图", CategoryCovers.currentAction(q));
        assertEquals("设置为模型推荐的缩略图", SelectionActions.coverLabel(q));

        CategoryCovers.pinModels(db, List.of(AssistEngine.HARUKA.id), true);
        assertEquals(Set.of(AssistEngine.HARUKA.id), CategoryCovers.modelPins(db));

        // Seed cached recommendation so modelCover validation succeeds
        db.getWritableDatabase().execSQL(
                "INSERT INTO " + AssistEngine.HARUKA.table + " VALUES(?,?,?,?,?,?,?,?,?)",
                new Object[]{mediaId, AssistEngine.HARUKA.id, media.uri, media.size, media.dateModified,
                        media.width, media.height, hex, AssistStore.pack(new byte[AssistEngine.HARUKA.outputs])});
        CategoryCovers.modelCover(db, AssistEngine.HARUKA.id, mediaId);

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        LibraryBackup.write(db.getReadableDatabase(), out, context);
        File zip = new File(context.getCacheDir(), "plan24-model-backup.zip");
        Files.write(zip.toPath(), out.toByteArray());

        CategoryCovers.pinModels(db, List.of(AssistEngine.HARUKA.id), false);
        CategoryCovers.modelCover(db, AssistEngine.HARUKA.id, 0);
        assertTrue(CategoryCovers.modelPins(db).isEmpty());

        LibraryBackup.restore(context, LibraryBackup.inspect(context, Uri.fromFile(zip)));
        assertEquals(Set.of(AssistEngine.HARUKA.id), CategoryCovers.modelPins(db));
        String storedCover = "";
        try (Cursor c = db.getReadableDatabase().rawQuery(
                "SELECT value FROM library_settings WHERE key=?",
                new String[]{CategoryCovers.MODEL_COVER_PREFIX + AssistEngine.HARUKA.id})) {
            if (c.moveToFirst()) storedCover = c.getString(0);
        }
        assertEquals(Long.toString(mediaId), storedCover);
    }

    @Test
    public void similarImagesSupportsFilenameSearchMultiSelectTopbarAndHiddenUnsupportedActions() throws Exception {

        ImageSearchIndex index = new ImageSearchIndex(db);
        long id1 = addIndexed(index, 1, "alpha_01.png", 100, 0);
        long id2 = addIndexed(index, 2, "beta_02.png", 100, 0);
        new SimilarImageClusters(context).refresh(() -> false, p -> {});

        try (ActivityController<SimilarImagesActivity> host =
                     Robolectric.buildActivity(SimilarImagesActivity.class).setup().visible()) {
            SimilarImagesActivity activity = host.get();
            drainSimilar(activity);
            PagedGrid pager = ReflectionHelpers.getField(activity, "pager");
            assertEquals(2, pager.total);

            // Title count displays (2)
            TextView titleCount = activity.findViewById(R.id.titleCount);
            assertEquals(" (2)", titleCount.getText().toString());
            assertEquals(14*activity.getResources().getDisplayMetrics().scaledDensity,titleCount.getTextSize(),0.01f);
            assertEquals(View.VISIBLE, activity.findViewById(R.id.btnSort).getVisibility());

            // Filename search filters clusters
            activity.findViewById(R.id.btnSearch).performClick();
            EditText input = activity.findViewById(R.id.mediaFilenameFilter);
            assertEquals(View.VISIBLE, input.getVisibility());
            input.setText("alpha");
            drainSimilar(activity);
            assertEquals(1, pager.total);
            activity.onBackPressed(); // collapses search
            drainSimilar(activity);
            assertEquals(2, pager.total);
            assertFalse(activity.isFinishing());

            // Selection mode updates topbar to x / y ▾ and bottom bar opens SelectionActions with hidden customOrder/cover
            MediaAdapter adapter = ReflectionHelpers.getField(activity, "adapter");
            SelectionDrag drag = ReflectionHelpers.getField(activity, "drag");
            drag.begin(0);
            drag.tapped(0);
            assertTrue(adapter.isSelectionMode());
            assertEquals("1 / 2 ▾", ((TextView) activity.findViewById(R.id.title)).getText().toString());
            assertEquals(View.GONE, titleCount.getVisibility());
            assertEquals(View.GONE, activity.findViewById(R.id.btnSort).getVisibility());

            // M5: tapping topbar toggleAll selects all and resets drag anchor
            activity.findViewById(R.id.title).performClick();
            assertEquals(2, adapter.getSelected().size());
            assertEquals(-1L, drag.anchor);

            View bottomMore = activity.findViewById(R.id.selectionBar).findViewById(R.id.btnMoreViewer);
            assertNotNull(bottomMore);
            assertTrue(bottomMore.performClick());
            PopupMenu selMenu = org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu();
            assertNotNull(selMenu);
            Menu m = selMenu.getMenu();
            assertNull(m.findItem(2)); // no customOrder
            assertNull(m.findItem(6)); // no cover
            assertNotNull(m.findItem(7)); // details present
            selMenu.dismiss();

            // Back exits selection mode first
            activity.onBackPressed();
            assertFalse(adapter.isSelectionMode());
            assertFalse(activity.isFinishing());
            assertTrue(id1 > 0 && id2 > 0);
        }
    }

    @Test
    public void appGuideExplainsHarukaMappingAndBothTranslationTools() {

        try (ActivityController<AppGuideActivity> host =
                     Robolectric.buildActivity(AppGuideActivity.class).setup().visible()) {
            AppGuideActivity guide = host.get();
            View root = guide.findViewById(android.R.id.content);
            ((View) ActivitySmokeTest.text(root, "模型推荐标签").getParent()).performClick();
            assertNotNull(ActivitySmokeTest.text(root, "自动映射与手动关联"));
            assertNotNull(ActivitySmokeTest.text(root, "新建标签与调整映射"));
            assertNotNull(ActivitySmokeTest.text(root, "Haruka 翻译词典"));
            assertNotNull(ActivitySmokeTest.text(root, "Haruka · 中文参考翻译"));
        }
    }

    private long addIndexed(ImageSearchIndex index, int n, String name, int x, int y) {
        Models.MediaItem media = new Models.MediaItem();
        media.uri = "content://plan24-sim/" + n;
        media.name = name;
        media.relativePath = "Pictures/Sim/";
        media.path = "/storage/emulated/0/Pictures/Sim/" + name;
        media.dateModified = n;
        media.size = 100;
        media.width = 100;
        media.height = 100;
        long id = db.upsertMedia(media);
        byte[] header = new byte[SimilarImageMatcher.HEADER];
        ByteBuffer.wrap(header).putInt(n);
        byte[] dino = new byte[6 * ImageSearchIndex.DINO_DIMS];
        dino[0] = (byte) x;
        dino[1] = (byte) y;
        assertTrue(index.save(db.getMedia(id),
                new ImageSearchIndex.Features("dig-" + n, header, new byte[0], dino, new byte[ImageSearchIndex.SSCD_DIMS])));
        return id;
    }

    private void drainSimilar(SimilarImagesActivity activity) throws Exception {
        ExecutorService reader = ReflectionHelpers.getField(activity, "reader");
        reader.submit(() -> {}).get(5, TimeUnit.SECONDS);
        new MediaBrowseTest().drain(ReflectionHelpers.getField(activity, "pager"));
    }
}
