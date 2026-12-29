package com.animeshelf.app;

import com.animeshelf.app.grid.MediaRecyclerView;

import android.app.Dialog;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.ScrollView;
import android.widget.TextView;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.util.ReflectionHelpers;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {29, 34})
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class LightThemeConsistencyTest {
    @Before
    public void setup() throws Exception {
        new ActivitySmokeTest().setup();
    }

    private static void setTheme(String mode) {
        RuntimeEnvironment.getApplication()
                .getSharedPreferences("display", 0)
                .edit()
                .putString("theme", mode)
                .commit();
    }

    private static double contrast(int first, int second) {
        double a = Color.luminance(first);
        double b = Color.luminance(second);
        return (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05);
    }

    private static TextView findLabel(View root, String text) {
        if (root instanceof TextView && text.contentEquals(((TextView) root).getText())) {
            return (TextView) root;
        }
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                TextView found = findLabel(group.getChildAt(i), text);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static int tileFillColor(View tile) {
        Drawable bg = tile.getBackground();
        if (bg instanceof RippleDrawable) {
            Drawable content = ((RippleDrawable) bg).getDrawable(0);
            if (content instanceof GradientDrawable) {
                return ((GradientDrawable) content).getColor().getDefaultColor();
            }
        }
        if (bg instanceof GradientDrawable) {
            return ((GradientDrawable) bg).getColor().getDefaultColor();
        }
        throw new AssertionError("Unexpected tile background: " + bg);
    }

    @Test
    public void navigationMenuAdaptsCompletelyToLightAndDarkThemes() throws Exception {
        for (boolean light : new boolean[]{true, false}) {
            ReflectionHelpers.setStaticField(BookmarkPanel.class, "expandedInProcess", false);
            setTheme(light ? "light" : "dark");
            try (ActivityController<MainActivity> host = Robolectric.buildActivity(MainActivity.class).setup()) {
                MainActivity activity = host.get();
                assertEquals(light, Ui.isLight(activity));

                NavigationMenu.show(activity, NavigationMenu.FOLDERS, index -> {});
                Dialog drawer = ShadowDialog.getLatestDialog();
                assertNotNull(drawer);
                assertTrue(drawer.isShowing());

                View foldersTile = drawer.findViewById(R.id.navigationFolders);
                View albumsTile = drawer.findViewById(R.id.navigationAlbums);
                assertNotNull(foldersTile);
                assertNotNull(albumsTile);

                View current = foldersTile;
                ScrollView scroll = null;
                while (current.getParent() instanceof View) {
                    current = (View) current.getParent();
                    if (current instanceof ScrollView) {
                        scroll = (ScrollView) current;
                        break;
                    }
                }
                assertNotNull(scroll);
                int drawerBg = ((ColorDrawable) scroll.getBackground()).getColor();
                assertEquals(activity.getColor(R.color.drawer_bg), drawerBg);
                assertEquals(light, Color.luminance(drawerBg) > 0.8f);

                int activeFill = tileFillColor(foldersTile);
                int inactiveFill = tileFillColor(albumsTile);
                assertEquals(activity.getColor(R.color.drawer_tile_active), activeFill);
                assertEquals(activity.getColor(R.color.drawer_tile), inactiveFill);
                assertEquals(light, Color.luminance(inactiveFill) > 0.8f);

                TextView activeLabel = findLabel(foldersTile, "文件夹");
                TextView inactiveLabel = findLabel(albumsTile, "相册");
                TextView sectionHeading = findLabel(scroll, "集合");
                assertNotNull(activeLabel);
                assertNotNull(inactiveLabel);
                assertNotNull(sectionHeading);
                assertTrue("Active drawer tile contrast >= 4.5",
                        contrast(activeLabel.getCurrentTextColor(), activeFill) >= 4.5);
                assertTrue("Inactive drawer tile contrast >= 4.5",
                        contrast(inactiveLabel.getCurrentTextColor(), inactiveFill) >= 4.5);
                assertTrue("Section heading contrast >= 3.0",
                        contrast(sectionHeading.getCurrentTextColor(), drawerBg) >= 3.0);

                // Expand empty bookmark panel and verify helper note stays legible in light mode.
                View bookmarksRow = drawer.findViewById(R.id.navigationBookmarks);
                bookmarksRow.performClick();
                SettingsLayoutTest.settle();
                assertEquals("书签，已展开", bookmarksRow.getContentDescription().toString());
                TextView helpNote = findLabel(scroll, activity.getString(R.string.bookmark_empty_help));
                assertNotNull(helpNote);
                assertEquals(activity.getColor(R.color.drawer_muted), helpNote.getCurrentTextColor());
                assertTrue("Empty bookmark note contrast >= 3.0",
                        contrast(helpNote.getCurrentTextColor(), drawerBg) >= 3.0);

                drawer.dismiss();
            }
        }
    }

    @Test
    public void systemNavigationBarAndBottomNavAdaptToLightMode() {
        setTheme("light");
        try (ActivityController<MainActivity> host = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity activity = host.get();
            int vis = activity.getWindow().getDecorView().getSystemUiVisibility();
            assertEquals("Status bar stays dark-blue with light icons",
                    0, vis & View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
            assertNotEquals("Light ink navigation bar must request dark nav icons",
                    0, vis & View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
            assertEquals(activity.getColor(R.color.ink), activity.getWindow().getNavigationBarColor());

            View bottomNav = activity.findViewById(R.id.bottomNav);
            assertNotNull(bottomNav);
            int bottomBg = ((ColorDrawable) bottomNav.getBackground()).getColor();
            assertEquals(activity.getColor(R.color.surface), bottomBg);
            assertTrue(Color.luminance(bottomBg) > 0.9f);
        }

        setTheme("dark");
        try (ActivityController<MainActivity> host = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity activity = host.get();
            int vis = activity.getWindow().getDecorView().getSystemUiVisibility();
            assertEquals(0, vis & View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
            assertEquals(0, vis & View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        }
    }

    @Test
    public void rulePageFastScrollAndPlaceholdersFollowLightTheme() {
        setTheme("light");
        try (ActivityController<SmartAlbumActivity> host = Robolectric.buildActivity(SmartAlbumActivity.class).setup()) {
            SmartAlbumActivity activity = host.get();
            RulePage page = new RulePage(activity, "测试条件", new FrameLayout(activity));
            page.show();
            Drawable bg = page.root.getBackground();
            assertTrue(bg instanceof Ui.SystemBarBackground);
            int rootBg = ((Ui.SystemBarBackground) bg).base;
            assertEquals(activity.getColor(R.color.ink), rootBg);
            assertTrue(Color.luminance(rootBg) > 0.9f);
            assertNotNull(page.getWindow());
            int navFlags = page.getWindow().getDecorView().getSystemUiVisibility();
            assertNotEquals(0, navFlags & View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
            page.dismiss();

            MediaRecyclerView grid = new MediaRecyclerView(activity);
            MediaFastScroll fastScroll = new MediaFastScroll(grid, null);
            int handleDrag = ReflectionHelpers.getField(fastScroll, "handleColorDrag");
            assertEquals(activity.getColor(R.color.fastscroll_handle_drag), handleDrag);

            ImageView thumb = new ImageView(activity);
            ThumbnailLoader.get(activity).loadUri("content://light-theme/missing.png", false, thumb, 160);
            assertTrue(thumb.getDrawable() instanceof ColorDrawable);
            assertEquals(activity.getColor(R.color.media_placeholder),
                    ((ColorDrawable) thumb.getDrawable()).getColor());
        }
    }
}
