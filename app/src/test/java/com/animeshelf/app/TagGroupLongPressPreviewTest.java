package com.animeshelf.app;

import android.app.Activity;
import android.content.Intent;
import android.os.Looper;
import android.view.View;
import android.widget.TextView;
import java.util.Collections;
import java.util.concurrent.TimeUnit;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {29, 34}, qualifiers = "zh-rCN-w360dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class TagGroupLongPressPreviewTest {
    private LibraryDatabaseTest fixture;

    @Before
    public void setup() throws Exception {
        fixture = new LibraryDatabaseTest();
        fixture.setup();
    }

    @Test
    public void longPressingTagChipOpensTagGalleryAndPreservesUnsavedGroupEdits() {
        long tagA = fixture.db.createTag("初音未来");
        long tagB = fixture.db.createTag("镜音铃");
        long groupId = new TagGroups(fixture.db).saveDefinition(0, "原组名", Collections.singleton(tagA), 1, 2);

        try (ActivityController<Activity> host = Robolectric.buildActivity(Activity.class).setup()) {
            Activity activity = host.get();
            Ui.prepare(activity);
            TagGroupEditor editor = new TagGroupEditor(activity, groupId,
                    new TagGroupEditor.Data(fixture.db, groupId), id -> {});
            editor.show();
            editor.list.layout(0, 0, 320, 280);
            editor.render();

            // Stage unsaved edits: rename group, change sliders, toggle tagB, enter search query
            editor.name.setText("未保存的新组名");
            editor.recent.setProgress(7);
            editor.frequent.setProgress(9);
            editor.toggleChip(tagB);
            editor.search.setText("初音");
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(100, TimeUnit.MILLISECONDS);
            assertTrue(editor.dialog.isShowing());

            // Find the rendered chip for tagA and trigger long click
            TextView chipView = findChipView(editor, tagA);
            assertNotNull("Expected chip view for tagA", chipView);
            assertTrue(chipView.isLongClickable());
            assertTrue(chipView.performLongClick());

            // Verify GalleryActivity intent with tag query and "# <name>" title
            Intent started = Shadows.shadowOf(activity).getNextStartedActivity();
            assertNotNull("Long press should launch GalleryActivity", started);
            assertEquals(GalleryActivity.class.getName(), started.getComponent().getClassName());
            assertEquals("# 初音未来", started.getStringExtra("title"));
            LibraryQuery query = LibraryQuery.parse(started.getStringExtra("query"));
            assertEquals("tag", query.mode);
            assertEquals(tagA, query.id);

            // Verify the editor dialog is NOT dismissed and ALL unsaved progress stays intact
            assertTrue(editor.dialog.isShowing());
            assertEquals("未保存的新组名", editor.name.getText().toString());
            assertEquals(7, editor.recent.getProgress());
            assertEquals(9, editor.frequent.getProgress());
            assertTrue(editor.selected.contains(tagA));
            assertTrue(editor.selected.contains(tagB));
            assertEquals("初音", editor.search.getText().toString());
        }
    }

    @Test
    public void compactFlowPaddingAndGapMaximizeChipsPerRow() {
        for (int i = 0; i < 16; i++) {
            fixture.db.createTag("角色" + i);
        }
        try (ActivityController<Activity> host = Robolectric.buildActivity(Activity.class).setup()) {
            Activity activity = host.get();
            Ui.prepare(activity);
            TagGroupEditor editor = new TagGroupEditor(activity, 0,
                    new TagGroupEditor.Data(fixture.db, 0), id -> {});
            editor.show();
            editor.list.layout(0, 0, 336, 280);
            editor.render();

            assertEquals(0, editor.list.getPaddingRight());
            boolean checkedRow = false;
            for (int i = 0; i < editor.adapter.getCount(); i++) {
                TagChipAdapter.Row row = editor.adapter.getItem(i);
                if (row.header != null || row.chips.size() < 2) continue;
                View rowView = editor.adapter.getView(i, null, editor.list);
                assertEquals(Ui.dp(activity, 10), rowView.getPaddingLeft());
                assertEquals(Ui.dp(activity, 6), rowView.getPaddingRight());
                TagChipAdapter.Holder holder = (TagChipAdapter.Holder) rowView.getTag();
                TextView first = holder.chips.get(0);
                TextView last = holder.chips.get(row.chips.size() - 1);
                assertEquals(Ui.dp(activity, 7), first.getPaddingLeft());
                assertEquals(Ui.dp(activity, 4),
                        ((android.widget.LinearLayout.LayoutParams) first.getLayoutParams()).rightMargin);
                assertEquals(0,
                        ((android.widget.LinearLayout.LayoutParams) last.getLayoutParams()).rightMargin);
                checkedRow = true;
                break;
            }
            assertTrue(checkedRow);
        }
    }

    private static TextView findChipView(TagGroupEditor editor, long tagId) {
        for (int i = 0; i < editor.adapter.getCount(); i++) {
            TagChipAdapter.Row row = editor.adapter.getItem(i);
            if (row.header != null) continue;
            for (int c = 0; c < row.chips.size(); c++) {
                if (row.chips.get(c).id == tagId) {
                    View rowView = editor.adapter.getView(i, null, editor.list);
                    return ((TagChipAdapter.Holder) rowView.getTag()).chips.get(c);
                }
            }
        }
        return null;
    }
}
