package com.animeshelf.app;

import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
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

    @Test public void searchRestoresManualScopeWithoutOverwritingTheOtherModuleOrTemporaryEntry() throws Exception {
        var stack = ImageScope.stack(true, List.of("primary|Pictures/乙"));
        ImageScope.saveStack(db, stack);
        try (var host = Robolectric.buildActivity(ImageSearchActivity.class).setup()) {
            var picker = open(host.get(), R.string.image_search_scope_pick_folder);
            ListView list = picker.findViewById(android.R.id.list);
            int pos = find(list, "甲/精选");
            list.performItemClick(row(list, pos), pos, list.getItemIdAtPosition(pos));
            assertScope(host.get(), "甲/精选", Set.of(left, child));
        }
        LibraryQuery temporary = new LibraryQuery();
        temporary.mode = "folder";
        temporary.folder = "primary|Pictures/乙/精选";
        var intent = new Intent(RuntimeEnvironment.getApplication(), ImageSearchActivity.class)
                .putExtra("imageSearchScope", temporary.json());
        try (var host = Robolectric.buildActivity(ImageSearchActivity.class, intent).setup()) {
            assertScope(host.get(), "乙/精选", Set.of(right));
            host.recreate();
            assertScope(host.get(), "乙/精选", Set.of(right));
        }
        try (var host = Robolectric.buildActivity(ImageSearchActivity.class).setup()) {
            assertScope(host.get(), "甲/精选", Set.of(left, child));
            Button button = ReflectionHelpers.getField(host.get(), "scopeButton");
            button.performClick();
            AlertDialog menu = ReflectionHelpers.getField(host.get(), "scopeDialog");
            menu.getListView().performItemClick(null, 0, 0);
            settle(host.get());
            assertEquals("filter", ImageScope.loadSearch(db).mode);
        }
        assertEquals(stack.json(), ImageScope.loadStack(db).json());
    }

    @Test public void deletedAlbumBlocksIndexingUntilExplicitlyReplaced() throws Exception {
        long album = db.createAlbum("待删除", null, false, null);
        LibraryQuery q = new LibraryQuery();
        q.mode = "album";
        q.id = album;
        ImageScope.saveSearch(db, q);
        db.deleteAlbum(album);
        try (var host = Robolectric.buildActivity(ImageSearchActivity.class).setup()) {
            settle(host.get());
            assertFalse(host.get().showMenu().getMenu().getItem(0).isEnabled());
            Button button = ReflectionHelpers.getField(host.get(), "scopeButton");
            assertTrue(button.getText().toString().contains("重选"));
            assertTrue(button.isEnabled());
        }
    }

    @Test public void originalStackTaskScopeIsTemporaryAcrossRotationAndDoesNotReplaceSearch()throws Exception{
        var task=ImageScope.stack(false,List.of("primary|Pictures/甲"));
        var usual=ImageScope.stack(true,List.of("primary|Pictures/甲"));
        ImageScope.saveSearch(db,new LibraryQuery());
        ImageScope.saveStack(db,usual);
        Intent intent=new Intent(RuntimeEnvironment.getApplication(),ImageSearchActivity.class)
                .putExtra("fromIndexTask",true).putExtra("imageSearchScope",task.json());
        try(var host=Robolectric.buildActivity(ImageSearchActivity.class,intent).setup()){
            assertEquals(task.json(),assertScope(host.get(),"甲",Set.of(left,child)).json());
            host.recreate();
            assertEquals(task.json(),assertScope(host.get(),"甲",Set.of(left,child)).json());
        }
        assertEquals(3,index.coverage(ImageScope.loadSearch(db)).total());
        assertEquals(usual.json(),ImageScope.loadStack(db).json());
    }
    @Test public void taskRetryKeepsOriginalExclusionsAfterBothPreferencesChange() {
        String raw = ImageScope.stack(true, List.of("primary|Pictures/乙", "primary|DCIM/Camera")).json();
        var tasks = new ModelTasks(db);
        tasks.start(ModelTasks.IMAGE_SEARCH, "scope-1", raw);
        tasks.finish("scope-1", "PAUSED", "已暂停");
        ImageScope.saveStack(db, ImageScope.stack(false, List.of("primary|Pictures/乙")));
        ImageScope.saveSearch(db, new LibraryQuery());
        var latest = tasks.latest(ModelTasks.IMAGE_SEARCH);
        assertEquals("PAUSED", latest.state);
        var retry = ImageScope.task(db, latest.scope);
        assertEquals(raw, retry.json());
        assertEquals(2, index.coverage(retry).total());
        assertEquals(1, index.coverage(ImageScope.loadStack(db)).total());
        assertEquals(3, index.coverage(ImageScope.loadSearch(db)).total());
        tasks.start(ModelTasks.IMAGE_SEARCH, "scope-2", latest.scope);
        assertEquals(latest.id, tasks.latest(ModelTasks.IMAGE_SEARCH).id);
        tasks.finish("scope-2", "DONE", "");
        for (String damaged : List.of("{}", raw.replace("folders", "broken"),
                "{\"mode\":\"other\",\"filter\":\"all\"}")) {
            assertThrows(IllegalArgumentException.class, () -> ImageScope.task(db, damaged));
        }
    }

    @Test public void renameKeepsExclusionsAndTaskIdEvenIfCurrentPreferencesChanged() throws Exception {
        String old = "primary|Pictures/甲", target = "primary|Pictures/新版";
        String raw = ImageScope.stack(true, List.of(old, old + "2")).json();
        var tasks = new ModelTasks(db);
        tasks.start(ModelTasks.IMAGE_SEARCH, "before", raw);
        tasks.finish("before", "PAUSED", "已暂停");
        long paused = tasks.latest(ModelTasks.IMAGE_SEARCH).id;
        var single = new LibraryQuery();
        single.mode = "folder";
        single.descendants = true;
        single.folder = old + "/精选";
        tasks.start(ModelTasks.IMAGE_SEARCH, "running", single.json());
        ImageScope.saveStack(db, new LibraryQuery());
        var sql = db.getWritableDatabase();
        sql.beginTransaction();
        try {
            sql.execSQL("UPDATE media SET folder_key=replace(folder_key,'Pictures/甲','Pictures/新版'),"
                    + "relative_path=replace(relative_path,'Pictures/甲','Pictures/新版')");
            ImageScopeArchive.rename(sql, old, target);
            sql.setTransactionSuccessful();
        } finally {
            sql.endTransaction();
        }
        var moved = tasks.attempt(ModelTasks.IMAGE_SEARCH, "running");
        assertNotEquals(single.json(), moved.scope);
        assertEquals(target + "/精选", ImageScope.task(db, moved.scope).folder);
        tasks.finish("running", "PAUSED", "已暂停");

        String resumed = tasks.get(paused).scope;
        assertEquals(ImageScope.stack(true, List.of(target, old + "2")).json(), resumed);
        var candidate = ImageScope.task(db, resumed);
        assertEquals(1, index.coverage(candidate).total());
        assertEquals(right, index.media(candidate, List.of(left, child, right)).get(0).id);
        assertEquals(3, index.coverage(ImageScope.loadStack(db)).total());
        tasks.start(ModelTasks.IMAGE_SEARCH, "after", resumed);
        assertEquals(paused, tasks.attempt(ModelTasks.IMAGE_SEARCH, "after").id);
        tasks.finish("after", "DONE", "");
    }

    private static void settlePanel() throws Exception {
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(160, TimeUnit.MILLISECONDS);
        TaskUi.interactionWorker.submit(() -> {}).get(10, TimeUnit.SECONDS);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }

    @Test public void multiFolderDraftCoversChildrenAndSurvivesRotationWithoutEarlyApply() throws Exception {
        var applied = new java.util.ArrayList<LibraryQuery>();
        try (var host = Robolectric.buildActivity(ToolsActivity.class).setup()) {
            var panel = new StackScopePanel(host.get(), index, applied::add);
            panel.show(new LibraryQuery());
            AlertDialog sheet = ReflectionHelpers.getField(panel, "dialog");
            ActivitySmokeTest.text(sheet.getWindow().getDecorView(), "排除文件夹").performClick();
            assertFalse(sheet.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled());
            ActivitySmokeTest.text(sheet.getWindow().getDecorView(), "选择文件夹").performClick();
            settlePanel();
            AlertDialog childDialog = ReflectionHelpers.getField(panel, "child");
            ListView list = childDialog.findViewById(android.R.id.list);
            int childPos = find(list, "甲/精选/子目录"), parent = find(list, "甲/精选");
            list.performItemClick(row(list, childPos), childPos, list.getItemIdAtPosition(childPos));
            list.performItemClick(row(list, parent), parent, list.getItemIdAtPosition(parent));
            assertTrue(row(list, childPos).getContentDescription().toString().contains("覆盖"));
            Bundle saved = new Bundle();
            panel.save(saved);
            panel.close();
            host.recreate();
            panel = new StackScopePanel(host.get(), index, applied::add);
            panel.restore(saved);
            settlePanel();
            sheet = ReflectionHelpers.getField(panel, "dialog");
            assertEquals(android.view.Gravity.CENTER, sheet.getWindow().getAttributes().gravity);
            childDialog = ReflectionHelpers.getField(panel, "child");
            childDialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            settlePanel();
            assertTrue(applied.isEmpty());
            var apply = sheet.getButton(AlertDialog.BUTTON_POSITIVE);
            assertTrue(apply.isEnabled());
            apply.performClick();
            assertEquals(1, applied.size());
            assertTrue(ImageScope.excluded(applied.get(0)));
            assertEquals(List.of("primary|Pictures/甲/精选"), ImageScope.folders(applied.get(0)));
            assertEquals("排除 精选", StackScopePanel.label(applied.get(0)));
            assertEquals(1, index.coverage(applied.get(0)).total());
            panel.show(applied.get(0));
            sheet = ReflectionHelpers.getField(panel, "dialog");
            sheet.getButton(AlertDialog.BUTTON_NEUTRAL).performClick();
            sheet.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
            settlePanel();
            assertEquals(1, applied.size());
            panel.close();
        }
    }
}
