package com.animeshelf.app;

import static com.animeshelf.app.AssistRecyclerTestUi.*;

import android.content.Context;
import android.content.Intent;
import android.os.Looper;
import android.view.View;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import java.util.ArrayList;
import java.util.List;
import org.junit.After;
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
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {29, 34})
public class AssistActivityBroadcastFilterTest {
    private Context context;
    private AppDatabase db;
    private AssistStore store;
    private final List<Models.MediaItem> images = new ArrayList<>();

    @Before
    public void setup() throws Exception {
        new ActivitySmokeTest().setup();
        context = RuntimeEnvironment.getApplication();
        db = AppDatabase.get(context);
        store = new AssistStore(db);
        AssistEngine.HARUKA.select(context);
        store.start("fixtures", "fixtures");
        AssistScanService.running = false;
        AssistScanService.liveToken = null;
        AssistScanService.pausing = false;
    }

    @After
    public void tearDown() {
        AssistScanService.running = false;
        AssistScanService.liveToken = null;
        AssistScanService.pausing = false;
    }

    private Models.MediaItem image(String name, String... scores) throws Exception {
        Models.MediaItem image = new Models.MediaItem();
        image.name = name;
        image.uri = "content://test/" + name;
        image.width = 100;
        image.height = 100;
        image.size = 1024;
        image.dateModified = 10;
        image = db.getMedia(db.upsertMedia(image));
        byte[] raw = new byte[AssistEngine.HARUKA.outputs];
        List<AssistRank.Feature> vocabulary = AssistRank.load(context);
        for (String score : scores) {
            String[] parts = score.split("=");
            AssistRank.Feature f = vocabulary.stream()
                    .filter(x -> x.key.equals(parts[0]))
                    .findFirst()
                    .orElseThrow();
            raw[f.id] = (byte) Integer.parseInt(parts[1]);
        }
        assertTrue(store.cache(image, name, AssistStore.pack(raw), "fixtures"));
        images.add(image);
        return image;
    }

    private static void settle() {
        ActivitySmokeTest.drain();
        ActivitySmokeTest.drain();
    }

    @Test
    public void ignoresImageSearchAndVisualIndexBroadcastsWithoutRefreshingOrLockingButtons() throws Exception {
        long sky = db.createTag("蓝天");
        store.link("blue_sky", sky);
        image("a", "blue_sky=240");
        String selection = SelectionStore.save(context, images.stream().map(m -> m.id).toList());

        try (ActivityController<AssistActivity> host = Robolectric.buildActivity(
                AssistActivity.class,
                new Intent(context, AssistActivity.class).putExtra("selection", selection)).setup()) {
            settle();
            AssistActivity activity = host.get();
            View root = activity.findViewById(android.R.id.content);
            Rows rows = recommendationRows(root);

            // Stage one tag so the batch apply button is enabled and verifiable
            AssistReviewTest.row(rows, "蓝天 · ");
            settle();
            AssistReviewTest.action("加入本批");

            ImageButton apply = ReflectionHelpers.getField(activity, "apply");
            LinearLayout refreshBar = ReflectionHelpers.getField(activity, "refreshBar");
            assertTrue(apply.isEnabled());
            assertEquals(View.GONE, refreshBar.getVisibility());
            int generationBefore = ReflectionHelpers.getField(activity, "generation");

            // Image search index heartbeat must NOT trigger refresh() or show refreshBar
            AutoTagScanService.changed(context, ModelTasks.IMAGE_SEARCH);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertEquals(generationBefore, (int) ReflectionHelpers.getField(activity, "generation"));
            assertFalse((boolean) ReflectionHelpers.getField(activity, "refreshing"));
            assertEquals(View.GONE, refreshBar.getVisibility());
            assertTrue(apply.isEnabled());

            // Visual index heartbeat must NOT trigger refresh() or lock batch buttons
            AutoTagScanService.changed(context, ModelTasks.VISUAL_INDEX);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertEquals(generationBefore, (int) ReflectionHelpers.getField(activity, "generation"));
            assertFalse((boolean) ReflectionHelpers.getField(activity, "refreshing"));
            assertEquals(View.GONE, refreshBar.getVisibility());
            assertTrue(apply.isEnabled());

            // Assist scan broadcast MUST trigger normal refresh()
            AutoTagScanService.changed(context, ModelTasks.ASSIST);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            int generationAfterAssist = ReflectionHelpers.getField(activity, "generation");
            assertTrue("Expected Assist broadcast to trigger refresh()", generationAfterAssist > generationBefore);
            settle();
            assertEquals(View.GONE, refreshBar.getVisibility());
            assertTrue(apply.isEnabled());
        }
    }
}
