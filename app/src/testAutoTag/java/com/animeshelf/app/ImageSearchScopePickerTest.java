package com.animeshelf.app;

import android.app.AlertDialog;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import com.animeshelf.app.imagesearch.ImageSearchActivity;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.util.ReflectionHelpers;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {29, 34}, qualifiers = "w360dp-h760dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class ImageSearchScopePickerTest {
    private AppDatabase db;
    private ImageSearchIndex index;
    private long left, child, right;

    @Before public void setup() throws Exception {
        org.junit.Assume.assumeTrue(BuildConfig.IMAGE_SEARCH);
        new ActivitySmokeTest().setup();
        db = AppDatabase.get(RuntimeEnvironment.getApplication());
        index = new ImageSearchIndex(db);
        left = image("left", "Pictures/甲/精选/");
        child = image("child", "Pictures/甲/精选/子目录/");
        right = image("right", "Pictures/乙/精选/");
    }

    private long image(String name, String directory) {
        Models.MediaItem item = new Models.MediaItem();
        item.uri = "content://scope/" + name;
        item.name = name + ".jpg";
        item.relativePath = directory;
        return db.upsertMedia(item);
    }

    private static void settle(ImageSearchActivity activity) throws Exception {
        ExecutorService worker = ReflectionHelpers.getField(activity, "metaWorker");
        for (int i = 0; i < 3; i++) {
            worker.submit(() -> {}).get(10, TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
        }
    }

    private static AlertDialog open(ImageSearchActivity activity, int option) throws Exception {
        settle(activity);
        Button button = ReflectionHelpers.getField(activity, "scopeButton");
        assertTrue(button.performClick());
        AlertDialog menu = ReflectionHelpers.getField(activity, "scopeDialog");
        ListView actions = menu.getListView();
        for (int i = 0; i < actions.getCount(); i++) {
            if (activity.getString(option).equals(actions.getItemAtPosition(i).toString())) {
                actions.performItemClick(null, i, actions.getItemIdAtPosition(i));
                settle(activity);
                AlertDialog picker = ReflectionHelpers.getField(activity, "scopeDialog");
                assertNotSame(menu, picker);
                assertTrue(picker.isShowing());
                return picker;
            }
        }
        throw new AssertionError("Missing search scope option");
    }

    private static LinearLayout row(ListView list, int i) {
        return (LinearLayout) list.getAdapter().getView(i, null, list);
    }

    private static int find(ListView list, String label) {
        for (int i = 0; i < list.getCount(); i++)
            if (row(list, i).getContentDescription().toString().contains(label)) return i;
        throw new AssertionError("Missing path " + label);
    }

    private LibraryQuery assertScope(ImageSearchActivity activity, String label, Set<Long> expected) throws Exception {
        settle(activity);
        LibraryQuery query = ReflectionHelpers.getField(activity, "scope");
        Button button = ReflectionHelpers.getField(activity, "scopeButton");
        TextView status = ReflectionHelpers.getField(activity, "indexProgress");
        assertTrue(button.getText().toString(), button.getText().toString().contains(label));
        assertEquals(View.VISIBLE, status.getVisibility());
        assertTrue(status.getText().toString(), status.getText().toString().contains(label));
        assertTrue(ImageSearchIndex.scopeLabel(db, query).contains(label));
        assertEquals(expected.size(), index.coverage(query).total());
        Set<Long> actual = new HashSet<>();
        for (Models.MediaItem item : index.media(query, List.of(left, child, right))) actual.add(item.id);
        assertEquals(expected, actual);
        return query;
    }

    @Test public void collapsedFolderSearchRetainsParentsAndRestoresNestedScope() throws Exception {
        try (var host = Robolectric.buildActivity(ImageSearchActivity.class).setup()) {
            AlertDialog picker = open(host.get(), R.string.image_search_scope_pick_folder);
            EditText search = picker.findViewById(android.R.id.edit);
            ListView list = picker.findViewById(android.R.id.list);
            int original = list.getCount();
            assertTrue(original >= 7);
            assertTrue(row(list, 0).getChildAt(0).performClick());
            assertEquals(1, list.getCount());
            search.setText("精选");
            assertEquals(2, list.getCount());
            assertNotEquals(find(list, "甲/精选"), find(list, "乙/精选"));
            search.setText("");
            assertEquals(1, list.getCount());
            row(list, 0).getChildAt(0).performClick();
            assertEquals(original, list.getCount());
            int pick = find(list, "甲/精选");
            list.performItemClick(row(list, pick), pick, list.getItemIdAtPosition(pick));
            LibraryQuery scope = assertScope(host.get(), "甲/精选", Set.of(left, child));
            assertEquals("primary|Pictures/甲/精选", scope.folder);
            assertTrue(scope.descendants);
            host.recreate();
            assertScope(host.get(), "甲/精选", Set.of(left, child));
        }
    }

    @Test public void albumSearchDistinguishesSameNamesAndUsesLiveSmartParent() throws Exception {
        long parentA = db.createAlbum("插画", null, false, null);
        long parentB = db.createAlbum("海报", null, false, null);
        long a = db.createAlbum("精选", parentA, false, null);
        long b = db.createAlbum("精选", parentB, false, null);
        db.addToAlbum(a, List.of(left));
        db.addToAlbum(b, List.of(child, right));
        db.setRating(left, 5);
        db.setRating(right, 5);
        SmartRule rule = new SmartRule();
        rule.parentOnly = true;
        rule.conditions.add(new SmartRule.Condition("rating", "gte", "4"));
        long smart = db.createAlbum("五星", b, true, rule.toJson());
        try (var host = Robolectric.buildActivity(ImageSearchActivity.class).setup()) {
            AlertDialog picker = open(host.get(), R.string.image_search_scope_pick_album);
            EditText search = picker.findViewById(android.R.id.edit);
            ListView list = picker.findViewById(android.R.id.list);
            int parent = find(list, "插画");
            int before = list.getCount();
            row(list, parent).getChildAt(0).performClick();
            assertEquals(before - 1, list.getCount());
            search.setText("精选");
            assertEquals(2, list.getCount());
            int pick = find(list, "插画 / 精选");
            assertEquals(a, list.getItemIdAtPosition(pick));
            list.performItemClick(row(list, pick), pick, a);
            assertEquals(a, assertScope(host.get(), "插画 / 精选", Set.of(left)).id);

            picker = open(host.get(), R.string.image_search_scope_pick_album);
            list = picker.findViewById(android.R.id.list);
            assertTrue(row(list, find(list, "插画 / 精选")).isActivated());
            search = picker.findViewById(android.R.id.edit);
            search.setText("海报/精选/五星");
            assertEquals(1, list.getCount());
            String label = host.get().getString(R.string.image_search_scope_smart_album, "海报 / 精选 / 五星");
            assertEquals(0, find(list, label));
            list.performItemClick(row(list, 0), 0, smart);
            LibraryQuery scope = assertScope(host.get(), label, Set.of(right));
            assertEquals("smart", scope.mode);
            assertEquals(smart, scope.id);
            db.renameAlbum(parentB, "新海报");
            db.setRating(child, 5);
            host.recreate();
            assertScope(host.get(), "新海报 / 精选 / 五星", Set.of(right, child));
        }
    }
}
