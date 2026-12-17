package com.animeshelf.app;

import android.app.AlertDialog;
import android.graphics.drawable.ColorDrawable;
import android.os.Looper;
import android.view.View;
import android.widget.EditText;
import android.widget.ScrollView;

import androidx.core.graphics.ColorUtils;
import java.util.List;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowDialog;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {29, 34})
public class GalleryToneTest {
    @Before public void setup() throws Exception {
        new ActivitySmokeTest().setup();
        RuntimeEnvironment.getApplication().getSharedPreferences("display", 0).edit()
                .remove(GalleryTone.PREF).putString(GalleryPalette.PREF, "graphite").commit();
    }

    @Test public void menuSettingsAndSearchFollowTheToneWithoutChangingAccent() {
        var prefs = RuntimeEnvironment.getApplication().getSharedPreferences("display", 0);
        for (String mode : List.of("dark", "light")) {
            prefs.edit().putString("theme", mode).putString(GalleryTone.PREF, "charcoal").commit();
            try (var host = Robolectric.buildActivity(MainActivity.class).setup()) {
                var a = host.get();
                GalleryTone tone = GalleryTone.of(a);
                assertEquals(mode.equals("dark") ? 0xff191919 : 0xffefefef, tone.page);
                assertEquals("graphite", GalleryPalette.of(a).key);
                assertEquals(tone.page, a.getWindow().getNavigationBarColor());
                assertEquals(tone.card, ((ColorDrawable) a.findViewById(R.id.bottomNav).getBackground()).getColor());
                assertEquals(tone.page, new SearchStyle(a).bg);
                NavigationMenu.show(a, NavigationMenu.FOLDERS, index -> {});
                var menu = ShadowDialog.getLatestDialog();
                View parent = menu.findViewById(R.id.navigationFolders);
                while (!(parent instanceof ScrollView)) parent = (View) parent.getParent();
                assertEquals(tone.drawer, ((ColorDrawable) parent.getBackground()).getColor());
                assertNotEquals(a.getColor(R.color.drawer_tile), tone.tile);
                menu.dismiss();
                for (String input : List.of("original", "fstop", "charcoal", "black", "pine", "warm",
                        "#FFAA22", "#FFFFFF", "#000000", "#00F0FF", "#101010")) {
                    GalleryTone candidate = new GalleryTone(a, input);
                    var colors = GalleryPalette.of(a);
                    if ("fstop".equals(input)) {
                        assertEquals(0xff303f79, candidate.viewerBar());
                        assertEquals("dark".equals(mode) ? 0xff303f79 : 0xffeef1fb, candidate.page);
                    } else assertEquals(candidate.page, candidate.viewerBar());
                    assertTrue(input, ColorUtils.calculateContrast(GalleryTone.barInk(candidate.viewerBar()),
                            candidate.viewerBar()) >= 4.5);
                    assertTrue(input, ColorUtils.calculateContrast(a.getColor(R.color.text), candidate.card) >= 4.5);
                    assertTrue(input, ColorUtils.calculateContrast(colors.menuAccent(a, candidate),
                            colors.menuFill(a, candidate, true)) >= 4.5);
                }
                assertTrue(new GalleryTone(a, "broken").original);
            }
        }
    }

    @Test public void previewCancelApplyAndRestoreAreIndependentOfButtonChoice() {
        try (var host = Robolectric.buildActivity(ToolsActivity.class).setup()) {
            var a = host.get();
            int fill = GalleryPalette.of(a).fill;
            GalleryTone.choose(a);
            AlertDialog dialog = (AlertDialog) ShadowDialog.getLatestDialog();
            View root = dialog.findViewById(android.R.id.content);
            root.findViewWithTag("fstop").performClick();
            android.widget.TextView preview = root.findViewWithTag("toneViewerPreview");
            assertEquals(android.graphics.Color.WHITE, preview.getCurrentTextColor());
            assertEquals(GalleryTone.FSTOP_BLUE,
                    ((android.graphics.drawable.GradientDrawable) preview.getBackground()).getColor().getDefaultColor());
            assertEquals(GalleryTone.DEFAULT, GalleryTone.stored(a));
            root.findViewWithTag("charcoal").performClick();
            assertTrue(root.findViewWithTag("charcoal").isSelected());
            dialog.cancel();
            assertEquals(GalleryTone.DEFAULT, GalleryTone.stored(a));
            GalleryTone.choose(a);
            dialog = (AlertDialog) ShadowDialog.getLatestDialog();
            EditText input = dialog.findViewById(android.R.id.content).findViewWithTag("customBackground");
            input.setText("x");
            dialog.getButton(-1).performClick();
            assertNotNull(input.getError());
            assertTrue(dialog.isShowing());
            input.setText("1e1c19");
            dialog.getButton(-1).performClick();
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertEquals("#1E1C19", GalleryTone.of(host.get()).key);
            assertEquals(fill, GalleryPalette.of(host.get()).fill);
            GalleryPalette.choose(host.get());
            dialog = (AlertDialog) ShadowDialog.getLatestDialog();
            dialog.findViewById(android.R.id.content).findViewWithTag("jade").performClick();
            dialog.getButton(-1).performClick();
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertEquals("#1E1C19", GalleryTone.of(host.get()).key);
            GalleryTone.choose(host.get());
            dialog = (AlertDialog) ShadowDialog.getLatestDialog();
            dialog.findViewById(android.R.id.content).findViewWithTag("original").performClick();
            dialog.getButton(-1).performClick();
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertTrue(GalleryTone.of(host.get()).original);
            assertEquals("jade", GalleryPalette.of(host.get()).key);
        }
    }
}
