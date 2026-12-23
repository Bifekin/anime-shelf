package com.animeshelf.app;

import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowDialog;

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
        if (type.isInstance(root) && (text == null || root instanceof Button b
                && text.contentEquals(b.getText()))) return type.cast(root);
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
