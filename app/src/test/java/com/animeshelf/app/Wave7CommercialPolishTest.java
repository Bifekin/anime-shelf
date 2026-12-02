package com.animeshelf.app;

import android.app.Activity;
import android.content.Context;
import android.content.res.Configuration;
import android.os.Looper;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.animeshelf.app.grid.MediaRecyclerAdapter;
import com.animeshelf.app.grid.MediaRecyclerView;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, qualifiers = "zh-rCN-w360dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class Wave7CommercialPolishTest {

    @Test
    public void actionSnackbarShowsUndoAndInvokesCallback() {
        try (ActivityController<Activity> host = Robolectric.buildActivity(Activity.class).setup()) {
            Activity activity = host.get();
            Ui.prepare(activity);
            activity.setContentView(new LinearLayout(activity));
            boolean[] undone = {false};

            View bar = ActionSnackbar.showUndo(activity, "已提交移入回收站（2 项）", () -> undone[0] = true);
            assertNotNull(bar);
            assertNotNull(bar.getParent());

            View undoBtn = ActivitySmokeTest.text(bar, activity.getString(R.string.action_undo));
            assertNotNull(undoBtn);
            assertTrue(undoBtn.performClick());
            assertTrue(undone[0]);
            assertNull("Snackbar must dismiss after Undo is clicked", bar.getParent());
        }
    }

    @Test
    public void fileTaskBannerRendersWhenActiveAndHidesWhenZero() {
        try (ActivityController<Activity> host = Robolectric.buildActivity(Activity.class).setup()) {
            Activity activity = host.get();
            Ui.prepare(activity);
            LinearLayout root = new LinearLayout(activity);
            root.setOrientation(LinearLayout.VERTICAL);
            activity.setContentView(root);

            LinearLayout banner = FileTaskBanner.render(activity, root, 0, 3);
            assertNotNull(banner);
            assertEquals(1, root.getChildCount());
            assertNotNull(ActivitySmokeTest.text(banner, activity.getString(R.string.file_banner_view)));

            assertNull(FileTaskBanner.render(activity, root, 0, 0));
            assertEquals(0, root.getChildCount());
        }
    }

    @Test
    public void galleryLayoutModesAndAdaptiveColumnsBehaveProperly() {
        Context base = RuntimeEnvironment.getApplication();
        assertEquals(3, MediaRecyclerView.adaptiveColumns(base, 3));
        assertEquals(1, MediaRecyclerView.adaptiveColumns(base, 1));

        Configuration foldable = new Configuration(base.getResources().getConfiguration());
        foldable.screenWidthDp = 680;
        Context foldableCtx = base.createConfigurationContext(foldable);
        assertEquals(4, MediaRecyclerView.adaptiveColumns(foldableCtx, 3));

        Configuration tablet = new Configuration(base.getResources().getConfiguration());
        tablet.screenWidthDp = 960;
        Context tabletCtx = base.createConfigurationContext(tablet);
        assertEquals(5, MediaRecyclerView.adaptiveColumns(tabletCtx, 3));

        Models.MediaItem portrait = new Models.MediaItem();
        portrait.width = 800;
        portrait.height = 1600; // ratio 2.0 -> clamped to 1.85
        assertEquals(300, MediaRecyclerAdapter.cellHeightFor(portrait, 300, MediaRecyclerView.LAYOUT_GRID));
        assertEquals(300, MediaRecyclerAdapter.cellHeightFor(portrait, 300, MediaRecyclerView.LAYOUT_BORDERLESS));
        assertEquals(555, MediaRecyclerAdapter.cellHeightFor(portrait, 300, MediaRecyclerView.LAYOUT_WATERFALL));

        Models.MediaItem wide = new Models.MediaItem();
        wide.width = 2400;
        wide.height = 800; // ratio 0.33 -> clamped to 0.65
        assertEquals(195, MediaRecyclerAdapter.cellHeightFor(wide, 300, MediaRecyclerView.LAYOUT_WATERFALL));

        try (ActivityController<Activity> host = Robolectric.buildActivity(Activity.class).setup()) {
            Activity activity = host.get();
            Ui.prepare(activity);
            MediaRecyclerView grid = new MediaRecyclerView(activity);
            assertEquals(MediaRecyclerView.LAYOUT_GRID, grid.layoutMode());
            assertTrue(grid.effectiveGapPx() > 0);

            grid.setLayoutMode(MediaRecyclerView.LAYOUT_BORDERLESS);
            assertEquals(MediaRecyclerView.LAYOUT_BORDERLESS, grid.layoutMode());
            assertEquals(0, grid.effectiveGapPx());

            grid.setLayoutMode(MediaRecyclerView.LAYOUT_WATERFALL);
            assertEquals(MediaRecyclerView.LAYOUT_WATERFALL, grid.layoutMode());
            assertTrue(grid.effectiveGapPx() > 0);
        }
    }

    @Test
    public void photoPagerPullDownDismissCommitsBeyondThresholdAndResetsBelow() {
        try (ActivityController<Activity> host = Robolectric.buildActivity(Activity.class).setup()) {
            Activity activity = host.get();
            Ui.prepare(activity);
            PhotoPager pager = new PhotoPager(activity);
            activity.setContentView(pager);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            pager.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY));
            pager.layout(0, 0, 360, 800);
            boolean[] dismissed = {false};
            pager.setOnDismissListener(() -> dismissed[0] = true);

            assertFalse(pager.shouldCommitDismiss(20f, 100f, 800));
            assertTrue(pager.shouldCommitDismiss(180f, 100f, 800));
            assertTrue(pager.shouldCommitDismiss(40f, 1200f, 800));

            pager.applyDismissOffset(150f);
            assertEquals(150f, pager.image.getTranslationY(), 0.5f);
            assertTrue(pager.image.getScaleX() < 1f);
            assertTrue(pager.getAlpha() < 1f);

            pager.settleDismiss(true);
            if (pager.animator != null) pager.animator.end();
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertTrue("Pull-down commit must trigger dismiss listener", dismissed[0]);
        }
    }

    @Test
    public void diagnosticBundleExportProducesSanitizedZip() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        File crashDir = new File(context.getFilesDir(), "crashes");
        crashDir.mkdirs();
        File fakeLog = new File(crashDir, "crash-wave7-test.log");
        try (FileOutputStream fos = new FileOutputStream(fakeLog)) {
            fos.write("Error reading /storage/emulated/0/Pictures/Secret/a.png".getBytes(StandardCharsets.UTF_8));
        }

        File zipFile = GalleryApplication.exportDiagnosticBundle(
                context, "Path: /Users/dev/Desktop/private.png\nMedia: 1200");
        try {
            assertTrue(zipFile.isFile());
            assertTrue(zipFile.length() > 0);
            Map<String, String> entries = new HashMap<>();
            try (ZipFile zip = new ZipFile(zipFile)) {
                var en = zip.entries();
                while (en.hasMoreElements()) {
                    ZipEntry entry = en.nextElement();
                    byte[] bytes = zip.getInputStream(entry).readAllBytes();
                    entries.put(entry.getName(), new String(bytes, StandardCharsets.UTF_8));
                }
            }
            assertTrue(entries.containsKey("summary.txt"));
            assertTrue(entries.containsKey("device.txt"));
            assertTrue(entries.containsKey("logs/crash-wave7-test.log"));
            assertFalse("Summary must sanitize user home path", entries.get("summary.txt").contains("/Users/dev"));
            assertTrue(entries.get("summary.txt").contains("<storage>/Desktop/private.png"));
            assertFalse("Crash log must sanitize storage path",
                    entries.get("logs/crash-wave7-test.log").contains("/storage/emulated/0"));
        } finally {
            fakeLog.delete();
            zipFile.delete();
        }
    }

    @Test
    public void vectorIconHelperAndFullscreenWorkWithoutErrors() {
        try (ActivityController<Activity> host = Robolectric.buildActivity(Activity.class).setup()) {
            Activity activity = host.get();
            Ui.prepare(activity);
            TextView btn = new TextView(activity);
            Ui.setVectorIcon(btn, R.drawable.ic_nav_menu);
            assertEquals("", btn.getText().toString());
            assertNotNull(btn.getCompoundDrawablesRelative()[1]);

            Ui.setFullscreen(activity.getWindow(), true);
            Ui.setFullscreen(activity.getWindow(), false);
        }
    }

    @Test
    public void dominantPaletteExtractsDistinctColorsFromBitmap() {
        android.graphics.Bitmap bmp = android.graphics.Bitmap.createBitmap(
                60, 40, android.graphics.Bitmap.Config.ARGB_8888);
        for (int y = 0; y < 40; y++) {
            for (int x = 0; x < 60; x++) {
                int color = x < 30 ? android.graphics.Color.rgb(220, 40, 60)
                        : x < 48 ? android.graphics.Color.rgb(30, 110, 230)
                        : android.graphics.Color.rgb(240, 210, 50);
                bmp.setPixel(x, y, color);
            }
        }
        int[] palette = DominantPalette.extract(bmp, 5);
        assertEquals(3, palette.length);
        assertTrue(android.graphics.Color.red(palette[0]) > 200);
        assertTrue(android.graphics.Color.blue(palette[1]) > 200);
        assertTrue(android.graphics.Color.red(palette[2]) > 200 && android.graphics.Color.green(palette[2]) > 180);
        bmp.recycle();
    }

    @Test
    public void parsesNovelAiAndComfyUiJsonMetadataWithAndroidJson() {
        String naiJson = "{\"prompt\":\"sakura trees, sunset\",\"uc\":\"blurry\",\"steps\":28,\"sampler\":\"k_euler_ancestral\",\"seed\":987654,\"scale\":5.5,\"width\":832,\"height\":1216}";
        AiMetadataParser.AiParams nai = AiMetadataParser.parseRawParameters(naiJson);
        assertNotNull(nai);
        assertEquals("sakura trees, sunset", nai.positivePrompt);
        assertEquals("blurry", nai.negativePrompt);
        assertEquals("987654", nai.seed);
        assertEquals("832x1216", nai.size);

        String comfyJson = "{\"1\":{\"class_type\":\"CheckpointLoaderSimple\",\"inputs\":{\"ckpt_name\":\"illustrious_v2.safetensors\"}},"
                + "\"2\":{\"class_type\":\"CLIPTextEncode\",\"inputs\":{\"text\":\"cyberpunk city, neon rain\"}},"
                + "\"3\":{\"class_type\":\"CLIPTextEncode\",\"inputs\":{\"text\":\"text, logo\"}},"
                + "\"4\":{\"class_type\":\"KSampler\",\"inputs\":{\"steps\":30,\"cfg\":6.5,\"seed\":424242,\"sampler_name\":\"euler\"}}}";
        AiMetadataParser.AiParams comfy = AiMetadataParser.parseRawParameters(comfyJson);
        assertNotNull(comfy);
        assertEquals("ComfyUI", comfy.generator);
        assertEquals("illustrious_v2.safetensors", comfy.model);
        assertEquals("cyberpunk city, neon rain", comfy.positivePrompt);
        assertEquals("text, logo", comfy.negativePrompt);
        assertEquals("424242", comfy.seed);
        assertEquals("30", comfy.steps);
    }
}
