package com.animeshelf.app;

import android.app.Dialog;
import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import java.util.concurrent.TimeUnit;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowDialog;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, qualifiers = "w360dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class LocalizationTest {
    @Before
    public void resetDatabase() throws Exception {
        Context c = RuntimeEnvironment.getApplication();
        java.lang.reflect.Field singleton = AppDatabase.class.getDeclaredField("INSTANCE");
        singleton.setAccessible(true);
        AppDatabase old = (AppDatabase) singleton.get(null);
        if (old != null) old.close();
        singleton.set(null, null);
        c.deleteDatabase("anime_shelf.db");
    }

    @Test
    public void chineseDisplayFormattingRetainsDatesSizesAndCounts() {
        assertEquals("未知", Ui.date(0));
        assertTrue(Ui.date(1700000000000L).matches("[0-9]{4}-[0-9]{2}-[0-9]{2} [0-9]{2}:[0-9]{2}"));
        assertEquals("0 B", Ui.size(0));
        assertEquals("2.0 MB", Ui.size(2L * 1024 * 1024));
        assertEquals("1,234", Ui.integer(1234));
        Context app = RuntimeEnvironment.getApplication();
        assertEquals("已记录 2 份离线崩溃/卡顿诊断日志", app.getString(R.string.diagnostic_log_count, 2));
        assertEquals("后台文件任务进行中（1,234 项未完成）", app.getString(R.string.file_banner_running, Ui.integer(1234)));
    }

    @Test
    @Config(qualifiers = "zh-rCN-w360dp-h800dp-mdpi")
    public void chineseDeviceUsesSimplifiedChinese() throws Exception {
        verifyChineseScreens();
    }

    @Test
    @Config(qualifiers = "en-rUS-w360dp-h800dp-mdpi")
    public void englishDeviceUsesSimplifiedChinese() throws Exception {
        verifyChineseScreens();
    }

    @Test
    @Config(qualifiers = "ja-rJP-w360dp-h800dp-mdpi")
    public void japaneseDeviceUsesSimplifiedChinese() throws Exception {
        verifyChineseScreens();
    }

    private static void verifyChineseScreens() throws Exception {
        Context app = RuntimeEnvironment.getApplication();
        assertEquals("次元相册", app.getString(R.string.app_name));
        assertEquals("未知", app.getString(R.string.common_unknown));
        try (ActivityController<MainActivity> mainHost = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity main = mainHost.get();
            TextView tabAll = main.findViewById(R.id.navTabAll);
            assertNotNull(tabAll);
            assertEquals("全部", tabAll.getText().toString());
            assertEquals("全部媒体", NavigationMenu.label(main, NavigationMenu.ALL));

            NavigationMenu.show(main, NavigationMenu.ALL, idx -> {});
            TaskUi.worker.submit(() -> {}).get(10, TimeUnit.SECONDS);
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            Dialog drawer = ShadowDialog.getLatestDialog();
            assertNotNull("Navigation drawer should open", drawer);
            assertTrue(drawer.isShowing());
            assertNotNull(findText(drawer.findViewById(android.R.id.content), "全部媒体"));
            drawer.dismiss();
        }

        try (ActivityController<ToolsActivity> toolsHost = Robolectric.buildActivity(ToolsActivity.class).setup()) {
            ToolsActivity tools = toolsHost.get();
            assertNotNull(findText(tools.findViewById(android.R.id.content), "设置"));
            assertNotNull(findText(tools.body, "图库与存储"));
            assertNull(findText(tools.body, "应用语言"));
            assertNotNull(findText(tools.body, "安全与隐私"));
            SettingsLayoutTest.enter(tools,"图库与存储",ToolsActivity.Page.STORAGE);
            assertNotNull(findText(tools.body, "统一文件授权"));
            tools.onBackPressed();
            SettingsLayoutTest.enter(tools,"安全与隐私",ToolsActivity.Page.PRIVACY);
            String summary=tools.buildDiagnosticSummary(null);
            assertTrue(summary,summary.contains("媒体 "));
            assertTrue(summary.contains(tools.getString(R.string.diag_vault_off)));
            assertTrue(summary.contains(BuildConfig.VERSION_NAME));
            assertTrue(summary.contains(tools.getString(R.string.diag_logs,"0")));
            View lock = findText(tools.body, tools.getString(R.string.settings_app_lock));
            assertNotNull(lock);
            assertTrue(SettingsLayoutTest.action(tools,tools.getString(R.string.settings_app_lock)).isClickable());
        }

        try (ActivityController<GalleryActivity> galleryHost = Robolectric.buildActivity(GalleryActivity.class).setup()) {
            GalleryActivity gallery = galleryHost.get();
            TextView title = gallery.findViewById(R.id.title);
            TextView emptyHint = gallery.findViewById(R.id.emptyHint);
            assertNotNull(title);
            assertNotNull(emptyHint);
            assertFalse(emptyHint.getText().toString().trim().isEmpty());
        }
    }

    private static View findText(View root, String expected) {
        if (root == null) return null;
        if (root instanceof TextView && expected.contentEquals(((TextView) root).getText())) {
            return root;
        }
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = findText(group.getChildAt(i), expected);
                if (found != null) return found;
            }
        }
        return null;
    }

}
