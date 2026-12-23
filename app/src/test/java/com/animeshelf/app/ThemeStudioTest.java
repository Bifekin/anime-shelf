package com.animeshelf.app;

import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Bundle;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.SeekBar;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowDialog;

import java.io.File;
import java.io.FileOutputStream;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {29, 34})
public class ThemeStudioTest {
    private Context app;

    @Before public void setup() {
        app = RuntimeEnvironment.getApplication();
        app.getSharedPreferences("display", 0).edit().clear().putString("theme", "dark")
                .putString(GalleryPalette.PREF, "graphite").putString(GalleryTone.PREF, "fstop").commit();
    }

    private static <T extends View> T find(View root, Class<T> type, String text) {
        if (type.isInstance(root) && (text == null || text.equals(root.getContentDescription())
                || root instanceof Button b && text.contentEquals(b.getText()))) return type.cast(root);
        if (root instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) {
            T result = find(group.getChildAt(i), type, text);
            if (result != null) return result;
        }
        return null;
    }

    private static Button button(ThemeStudioActivity a, String text) {
        Button result = find(a.findViewById(android.R.id.content), Button.class, text);
        assertNotNull(text, result);
        return result;
    }

    private static AlertDialog dialog() { return (AlertDialog) ShadowDialog.getLatestDialog(); }

    @Test public void draftContrastUsesActualBackgroundAndKeepsSelectionAndReboundColors() {
        ThemeSpec draft = ThemeSpec.defaults();
        draft.mask = 100;
        draft.opacity = 0;
        var colors = new android.content.res.ColorStateList(
                new int[][]{{android.R.attr.state_selected}, {}}, new int[]{0xffffc107, 0xffffffff});
        var title = new android.widget.TextView(app);
        title.setText("全部媒体");
        title.setTextColor(colors);
        ThemeInk.protect(title, draft, 0xff27334e, true, 0xff000000, 0xffffffff);
        assertNull(title.getBackground());
        ThemeInk.protect(title, draft, 0xff27334e, true, 0xffffffff, 0xffffffff);
        assertNotNull(title.getBackground());
        title.setSelected(true);
        assertEquals(0xffffc107, title.getCurrentTextColor());
        ThemeInk.restore(title);
        assertNull(title.getBackground());
        assertSame(colors, title.getTextColors());
        var icon = new android.widget.ImageView(app);
        ThemeInk.protect(icon, draft, 0xff27334e, true, 0xffffffff, 0xff000000);
        assertNull(icon.getBackground());
        draft.mask = 0;
        ThemeInk.protect(icon, draft, 0xff27334e, true, 0xffffffff, 0xff000000);
        assertNotNull(icon.getBackground());
        draft.enhance = false;
        ThemeInk.protect(icon, draft, 0xff27334e, true, 0xffffffff, 0xff000000);
        assertNull(icon.getBackground());
        draft.enhance = true;
        title.setTextColor(0xff999999);
        ThemeInk.protect(title, draft, 0xff27334e, true, 0xffffffff, 0xffffffff);
        title.setTextColor(0xffabc123);
        ThemeInk.restore(title);
        assertEquals(0xffabc123, title.getCurrentTextColor());
    }

    private static void adjust(SeekBar bar, int percent) {
        Bundle value = new Bundle();
        value.putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, percent);
        assertTrue(bar.performAccessibilityAction(
                AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.getId(), value));
    }

    private ThemeSpec legacyPaper() throws Exception {
        new ActivitySmokeTest().setup();
        File file = new File(app.getCacheDir(), "test-paper.png");
        Bitmap illustration = Bitmap.createBitmap(360, 640, Bitmap.Config.ARGB_8888);
        illustration.eraseColor(0xffa9b3eb);
        try (var stream = new FileOutputStream(file)) {
            assertTrue(illustration.compress(Bitmap.CompressFormat.PNG, 100, stream));
        }
        illustration.recycle();
        ThemeSpec old = ThemeSpec.load(app);
        old.background = ThemeImages.importImage(app, Uri.fromFile(file));
        old.enabled = true;
        old.mask = 68;
        old.opacity = 85;
        old.blur = 12;
        old.save(app);
        app.getSharedPreferences("display",0).edit().remove("themeWallpaperScope").commit();
        return old;
    }

    private static void drainPreview() throws Exception {
        ThemeStudioSession.IO.submit(() -> {}).get(15, TimeUnit.SECONDS);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }

    @Test @Config(sdk=34, qualifiers="zh-rCN-w360dp-h800dp-mdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void scopeShowsTheSameOrganizeSceneWithoutPublishingOrLosingSwatches() throws Exception {
        ThemeSpec previous = legacyPaper();
        try (var host = Robolectric.buildActivity(ThemeStudioActivity.class).setup()) {
            ThemeStudioActivity a = host.get();
            GalleryInteractionTest.layout(a.getWindow().getDecorView(), 360, 800);
            drainPreview();
            ThemePreview preview = find(a.getWindow().getDecorView(), ThemePreview.class, null);
            assertTrue(button(a, "仅浏览界面").isSelected());
            assertTrue(preview.colors.length > 0);
            int[] colors = preview.colors;
            long generated = ThemeImages.renderCount;
            button(a, "仅浏览界面").performClick();
            assertTrue(button(a, "预览整理").isSelected());
            assertNotEquals(View.VISIBLE, preview.getChildAt(0).getVisibility());
            assertSame(colors, preview.colors);
            assertFalse(preview.loading);
            button(a, "全部常规界面").performClick();
            drainPreview();
            assertTrue(button(a, "预览整理").isSelected());
            assertEquals(View.VISIBLE, preview.getChildAt(0).getVisibility());
            assertEquals(generated, ThemeImages.renderCount);
            assertTrue(previous.same(ThemeSpec.load(app)));
            assertFalse(ThemeSpec.hasScope(app));
            host.recreate();
            a = host.get();
            GalleryInteractionTest.layout(a.getWindow().getDecorView(), 360, 800);
            drainPreview();
            assertTrue(button(a, "全部常规界面").isSelected());
            assertTrue(button(a, "预览整理").isSelected());
            button(a, "应用").performClick();
            drainPreview();
            previous.allPages = true;
            assertTrue(previous.same(ThemeSpec.load(app)));
        } finally {
            ThemeSpec.defaults().save(app);
            ThemeImages.trim();
        }
    }

    @Test @Config(sdk=34) @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void transparencyIsInvertedOnlyAtTheSliderAndControlsSurviveRotation() throws Exception {
        ThemeSpec old = legacyPaper();
        try (var host = Robolectric.buildActivity(ThemeStudioActivity.class).setup()) {
            ThemeStudioActivity a = host.get();
            SeekBar transparency = find(a.editor, SeekBar.class, "面板透明度");
            SeekBar mask = find(a.editor, SeekBar.class, "背景遮罩");
            assertEquals(15, transparency.getProgress());
            assertEquals(68, mask.getProgress());
            assertEquals(0, mask.getMin());
            assertEquals(100, transparency.getMax());
            adjust(transparency, 100);
            adjust(mask, 0);
            assertEquals(0, a.draft().opacity);
            assertEquals(0, a.draft().mask);
            button(a, "展开高级设置").performClick();
            adjust(find(a.editor, SeekBar.class, "背景模糊"), 0);
            button(a, "自动增强文字可读性，开启").performClick();
            button(a, "F-Stop 经典").performClick();
            assertEquals(0, a.draft().blur);
            assertEquals(0, a.draft().opacity);
            assertFalse(a.draft().enhance);
            host.recreate();
            a = host.get();
            assertEquals(100, find(a.editor, SeekBar.class, "面板透明度").getProgress());
            assertTrue(button(a, "收起高级设置").isEnabled());
            assertFalse(a.draft().enhance);
            assertTrue(old.same(ThemeSpec.load(app)));
        } finally {
            ThemeSpec.defaults().save(app);
            ThemeImages.trim();
        }
    }

    @Test public void previewNeverPublishesAndResetCanBeDiscarded() {
        ThemeSpec old = ThemeSpec.load(app);
        try (var host = Robolectric.buildActivity(ThemeStudioActivity.class).setup()) {
            ThemeStudioActivity a = host.get();
            assertFalse(button(a, "应用").isEnabled());
            button(a, "浅色").performClick();
            for (int i = 0; i < ThemeSpec.NAMES.length; i++) {
                button(a, ThemeSpec.NAMES[i]).performClick();
                assertEquals(i, a.draft().selectedPreset());
                assertEquals("light", a.draft().mode);
                assertTrue(old.same(ThemeSpec.load(app)));
            }
            button(a, "主菜单").performClick();
            button(a, "设置").performClick();
            button(a, "图库").performClick();
            button(a, "恢复默认").performClick();
            assertTrue(a.draft().same(ThemeSpec.defaults()));
            assertTrue(button(a, "应用").isEnabled());
            button(a, "取消").performClick();
            dialog().getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertFalse(a.isFinishing());
            a.onBackPressed();
            dialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertTrue(a.isFinishing());
            assertTrue(old.same(ThemeSpec.load(app)));
        }
    }

    @Test public void modeAndManualColorSurviveRecreationAndApplyOnlyOnce() throws Exception {
        long old = ThemeSpec.revision(app);
        try (var host = Robolectric.buildActivity(ThemeStudioActivity.class).setup()) {
            ThemeStudioActivity a = host.get();
            button(a, "跟随系统").performClick();
            button(a, "樱雾粉").performClick();
            button(a, "主题色").performClick();
            AlertDialog picker = dialog();
            EditText input = find(picker.getWindow().getDecorView(), EditText.class, null);
            input.setText("123");
            picker.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            assertTrue(picker.isShowing());
            input.setText("5a7398");
            picker.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            assertEquals("#5A7398", a.draft().accent);
            assertEquals(-1, a.draft().selectedPreset());
            ThemeSpec expected = a.draft().copy();
            host.recreate();
            a = host.get();
            assertTrue(expected.same(a.draft()));
            assertEquals(old, ThemeSpec.revision(app));
            Button apply = button(a, "应用");
            apply.performClick();
            apply.performClick();
            assertFalse(apply.isEnabled());
            ThemeStudioSession.IO.submit(() -> {}).get(10, TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertTrue(a.isFinishing());
            assertTrue(expected.same(ThemeSpec.load(app)));
            assertEquals(old + 1, ThemeSpec.revision(app));
        }
    }

    @Test public void cancelledOrUntrustedPickerDoesNotReplaceDraft() {
        try (var host = Robolectric.buildActivity(ThemeStudioActivity.class).setup()) {
            ThemeStudioActivity a = host.get();
            button(a, "苍空青瓷").performClick();
            ThemeSpec before = a.draft().copy();
            a.onActivityResult(1, android.app.Activity.RESULT_CANCELED, null);
            assertTrue(before.same(a.draft()));
            a.onActivityResult(2, android.app.Activity.RESULT_OK,
                    new Intent().setData(Uri.parse("file:///data/user/0/private.png")));
            assertTrue(before.same(a.draft()));
            assertTrue(button(a, "应用").isEnabled());
        }
    }

    @Test public void adjustingMenuCropDoesNotChangeBackgroundFocus() {
        try (var host = Robolectric.buildActivity(ThemeStudioActivity.class).setup()) {
            ThemeStudioActivity a = host.get();
            ThemeSpec draft = a.draft();
            draft.bgY = .25f;
            AlertDialog popup = ThemeCrop.show(a, Bitmap.createBitmap(100, 400, Bitmap.Config.ARGB_8888),
                    true, .5f, .5f, (x, y) -> { draft.headX = x; draft.headY = y; });
            ThemeCrop view = find(popup.getWindow().getDecorView(), ThemeCrop.class, null);
            view.layout(0, 0, 300, 100);
            assertTrue(view.onKeyDown(KeyEvent.KEYCODE_DPAD_DOWN, null));
            popup.getButton(AlertDialog.BUTTON_NEUTRAL).performClick();
            assertTrue(popup.isShowing());
            assertTrue(view.onKeyDown(KeyEvent.KEYCODE_DPAD_UP, null));
            popup.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertEquals(.45f, draft.headY, .001f);
            assertEquals(.25f, draft.bgY, .001f);
            assertEquals(.5f, ThemeSpec.load(app).headY, .001f);
        }
    }
}
