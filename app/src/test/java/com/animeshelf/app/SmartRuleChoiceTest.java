package com.animeshelf.app;

import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ListView;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowAlertDialog;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {29, 34}, qualifiers = "w320dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class SmartRuleChoiceTest {
    @Before public void setup() throws Exception { new MediaBrowseTest().setup(); }

    @Test public void addPickReopenAndRestoreLeaveChangesStaged() {
        Bundle saved = new Bundle();
        try (var host = Robolectric.buildActivity(SmartAlbumActivity.class).setup()) {
            SmartAlbumActivity a = host.get();
            ActivitySmokeTest.text(a.editor.mode, "任意满足").performClick();
            assertEquals("any", a.draft().match);
            a.editor.add.performClick();
            var f = a.activeForm;
            assertTrue(f.field.expanded());
            ViewGroup groups = (ViewGroup) f.field.getChildAt(1);
            assertEquals(16, checkButtons(groups, true));
            f.field.measure(View.MeasureSpec.makeMeasureSpec(296, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            f.field.layout(0, 0, 296, f.field.getMeasuredHeight());
            assertEquals(16, checkButtons(groups, false));
            ActivitySmokeTest.text(groups, "文件名").performClick();
            assertFalse(f.field.expanded());
            assertEquals("name", f.value().field);
            ActivitySmokeTest.text(f.op, "开头是").performClick();
            assertEquals("startsWith", f.value().op);
            f.value.setText("holiday");
            f.field.getChildAt(0).performClick();
            ActivitySmokeTest.text(groups, "文件名").performClick();
            assertEquals("holiday", f.value().value);
            f.field.getChildAt(0).performClick();
            assertTrue(a.draft().conditions.isEmpty());
            host.saveInstanceState(saved);
        }
        try (var host = Robolectric.buildActivity(SmartAlbumActivity.class).setup(saved)) {
            SmartAlbumActivity a = host.get();
            var f = a.activeForm;
            assertTrue(f.field.expanded());
            assertEquals("holiday", f.value().value);
            assertEquals("startsWith", f.value().op);
            ActivitySmokeTest.text(f.field, "标签").performClick();
            assertEquals("", f.value().value);
            a.activeDialog.close.performClick();
            assertTrue(a.draft().conditions.isEmpty());
        }
    }

    private static int checkButtons(ViewGroup parent, boolean enlarge) {
        int count = 0;
        for (int i = 0; i < parent.getChildCount(); i++) {
            View child = parent.getChildAt(i);
            if (child instanceof Button button) {
                count++;
                if (enlarge) button.setTextSize(21);
                else {
                    assertEquals(Math.max(30,button.getLineHeight()+6),button.getHeight());
                    assertTrue(button.getLeft() >= 0 && button.getRight() <= parent.getWidth());
                    assertTrue(button.getBottom() <= parent.getHeight());
                }
            } else if (child instanceof ViewGroup nested) count += checkButtons(nested, enlarge);
        }
        return count;
    }

    @Test public void longCatalogIsBoundedAndKeepsOriginalIndexAfterFiltering() {
        try (var host = Robolectric.buildActivity(SmartAlbumActivity.class).setup()) {
            SmartAlbumActivity a = host.get();
            String[] labels = new String[1000];
            for (int i = 0; i < labels.length; i++) labels[i] = "分组 " + i;
            var selector = RuleChoice.catalog(new SearchStyle(a), "标签分组", labels);
            a.body.addView(selector);
            selector.setSelection(10);
            selector.getChildAt(0).performClick();
            var dialog = ShadowAlertDialog.getLatestAlertDialog();
            ListView list = dialog.findViewById(android.R.id.list);
            View frame = (View) list.getParent();
            assertTrue(frame.getLayoutParams().height <= 640 / 3);
            assertEquals(1000, list.getCount());
            EditText search = (EditText) ((ViewGroup) frame.getParent()).getChildAt(0);
            search.setText("分组 978");
            assertEquals(1, list.getCount());
            list.performItemClick(null, 0, list.getItemIdAtPosition(0));
            assertEquals(978, selector.getSelectedItemPosition());
            assertFalse(dialog.isShowing());
            selector.getChildAt(0).performClick();
            ShadowAlertDialog.getLatestAlertDialog().cancel();
            assertEquals(978, selector.getSelectedItemPosition());
        }
    }
}
