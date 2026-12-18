package com.animeshelf.app;

import android.app.Dialog;
import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import java.io.File;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import javax.xml.parsers.DocumentBuilderFactory;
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
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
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

    private static File resFile(String relativePath) {
        File direct = new File("src/main/res/" + relativePath);
        if (direct.isFile()) return direct;
        File fromRoot = new File("app/src/main/res/" + relativePath);
        assertTrue("Expected resource file: " + relativePath, fromRoot.isFile());
        return fromRoot;
    }

    private static Map<String, String> parseStringKeys(File xml, boolean includeNonTranslatable) throws Exception {
        Document doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xml);
        NodeList nodes = doc.getElementsByTagName("string");
        Map<String, String> keys = new HashMap<>();
        for (int i = 0; i < nodes.getLength(); i++) {
            Element el = (Element) nodes.item(i);
            boolean translatable = !"false".equals(el.getAttribute("translatable"));
            if (!includeNonTranslatable && !translatable) continue;
            keys.put(el.getAttribute("name"), el.getTextContent());
        }
        return keys;
    }

    private static Set<String> parsePluralKeys(File xml) throws Exception {
        Document doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xml);
        NodeList nodes = doc.getElementsByTagName("plurals");
        Set<String> keys = new HashSet<>();
        for (int i = 0; i < nodes.getLength(); i++) {
            keys.add(((Element) nodes.item(i)).getAttribute("name"));
        }
        return keys;
    }

    @Test
    public void trilingualResourcePacksHaveCompleteKeyAndPluralParity() throws Exception {
        File zhFile = resFile("values/strings.xml");
        File enFile = resFile("values-en/strings.xml");
        File jaFile = resFile("values-ja/strings.xml");

        Map<String, String> zhStrings = parseStringKeys(zhFile, false);
        Map<String, String> enStrings = parseStringKeys(enFile, true);
        Map<String, String> jaStrings = parseStringKeys(jaFile, true);

        assertFalse("Default strings.xml should not be empty", zhStrings.isEmpty());
        assertEquals("English strings.xml must match default translatable keys", zhStrings.keySet(), enStrings.keySet());
        assertEquals("Japanese strings.xml must match default translatable keys", zhStrings.keySet(), jaStrings.keySet());

        for (Map.Entry<String, String> entry : enStrings.entrySet()) {
            assertNotNull(entry.getKey(), entry.getValue());
            assertFalse("Blank EN string: " + entry.getKey(), entry.getValue().trim().isEmpty());
        }
        for (Map.Entry<String, String> entry : jaStrings.entrySet()) {
            assertNotNull(entry.getKey(), entry.getValue());
            assertFalse("Blank JA string: " + entry.getKey(), entry.getValue().trim().isEmpty());
        }

        Set<String> zhPlurals = parsePluralKeys(zhFile);
        Set<String> enPlurals = parsePluralKeys(enFile);
        Set<String> jaPlurals = parsePluralKeys(jaFile);
        assertFalse("Default plurals should not be empty", zhPlurals.isEmpty());
        assertEquals("English plurals must match default plurals", zhPlurals, enPlurals);
        assertEquals("Japanese plurals must match default plurals", zhPlurals, jaPlurals);
    }

    @Test
    public void productNameIsStableAcrossDeviceLanguages() {
        Context app=RuntimeEnvironment.getApplication();
        for (Locale locale : new Locale[]{Locale.SIMPLIFIED_CHINESE,Locale.ENGLISH,Locale.JAPANESE}) {
            assertEquals("次元相册",LocaleFormat.forLocale(app,locale).getString(R.string.app_name));
        }
    }

    @Test
    public void localeFormatRendersLocalizedDatesSizesNumbersAndPlurals() {
        Context base = RuntimeEnvironment.getApplication();
        Context zh = LocaleFormat.forLocale(base, Locale.SIMPLIFIED_CHINESE);
        Context en = LocaleFormat.forLocale(base, Locale.ENGLISH);
        Context ja = LocaleFormat.forLocale(base, Locale.JAPANESE);

        long sampleEpoch = 1700000000000L;
        assertTrue(LocaleFormat.dateTime(zh, sampleEpoch).contains("-"));
        assertFalse(LocaleFormat.dateTime(en, sampleEpoch).trim().isEmpty());
        assertFalse(LocaleFormat.dateTime(ja, sampleEpoch).trim().isEmpty());
        assertEquals("未知", LocaleFormat.dateTime(zh, 0));
        assertEquals("Unknown", LocaleFormat.dateTime(en, 0));
        assertEquals("不明", LocaleFormat.dateTime(ja, 0));

        assertEquals("0 B", LocaleFormat.fileSize(zh, 0));
        assertEquals("0 B", LocaleFormat.fileSize(en, 0));
        assertEquals("0 B", LocaleFormat.fileSize(ja, 0));
        assertTrue(LocaleFormat.fileSize(zh, 2L * 1024 * 1024).contains("MB"));
        assertFalse(LocaleFormat.fileSize(en, 2L * 1024 * 1024).trim().isEmpty());
        assertFalse(LocaleFormat.fileSize(ja, 2L * 1024 * 1024).trim().isEmpty());

        assertEquals("1,234", LocaleFormat.integer(en, 1234));
        assertEquals("1,234", LocaleFormat.integer(ja, 1234));

        assertEquals("1 张", LocaleFormat.mediaCount(zh, 1));
        assertEquals("1 item", LocaleFormat.mediaCount(en, 1));
        assertEquals("5 items", LocaleFormat.mediaCount(en, 5));
        assertEquals("5 件", LocaleFormat.mediaCount(ja, 5));

        assertEquals("1 tag", LocaleFormat.tagCount(en, 1));
        assertEquals("3 tags", LocaleFormat.tagCount(en, 3));
        assertEquals("3 件のタグ", LocaleFormat.tagCount(ja, 3));

        assertEquals("1 album", LocaleFormat.albumCount(en, 1));
        assertEquals("2 albums", LocaleFormat.albumCount(en, 2));
        assertEquals("1 folder", LocaleFormat.folderCount(en, 1));
        assertEquals("4 folders", LocaleFormat.folderCount(en, 4));
        assertEquals("1 pending", LocaleFormat.pendingTasks(en, 1));
        assertEquals("1 offline crash/ANR log recorded", LocaleFormat.diagnosticLogs(en, 1));
        assertEquals("2 offline crash/ANR logs recorded", LocaleFormat.diagnosticLogs(en, 2));
        assertEquals("View diagnostic summary; no crash or ANR logs recorded", LocaleFormat.diagnosticLogs(en, 0));
        assertEquals("診断サマリーを表示（異常・フリーズ記録なし）", LocaleFormat.diagnosticLogs(ja, 0));
    }

    @Test
    @Config(sdk = 34, qualifiers = "zh-rCN-w360dp-h800dp-mdpi")
    public void coreScreensRenderCleanlyInSimplifiedChinese() throws Exception {
        verifyScreensForLocale("全部", "设置", "统一文件授权", "全部媒体");
    }

    @Test
    @Config(sdk = 34, qualifiers = "en-w360dp-h800dp-mdpi")
    public void coreScreensRenderCleanlyInEnglish() throws Exception {
        verifyScreensForLocale("All", "Settings", "All files access", "All media");
    }

    @Test
    @Config(sdk = 34, qualifiers = "ja-w360dp-h800dp-mdpi")
    public void coreScreensRenderCleanlyInJapanese() throws Exception {
        verifyScreensForLocale("すべて", "設定", "全ファイルアクセス権限", "すべてのメディア");
    }

    private static void verifyScreensForLocale(
            String expectedTabAll,
            String expectedSettingsTitle,
            String expectedAllFilesRow,
            String expectedNavAllMedia
    ) throws Exception {
        try (ActivityController<MainActivity> mainHost = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity main = mainHost.get();
            TextView tabAll = main.findViewById(R.id.navTabAll);
            assertNotNull(tabAll);
            assertEquals(expectedTabAll, tabAll.getText().toString());
            assertEquals(expectedNavAllMedia, NavigationMenu.label(main, NavigationMenu.ALL));

            NavigationMenu.show(main, NavigationMenu.ALL, idx -> {});
            TaskUi.worker.submit(() -> {}).get(10, TimeUnit.SECONDS);
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            Dialog drawer = ShadowDialog.getLatestDialog();
            assertNotNull("Navigation drawer should open", drawer);
            assertTrue(drawer.isShowing());
            assertNotNull(findText(drawer.findViewById(android.R.id.content), expectedNavAllMedia));
            drawer.dismiss();
        }

        try (ActivityController<ToolsActivity> toolsHost = Robolectric.buildActivity(ToolsActivity.class).setup()) {
            ToolsActivity tools = toolsHost.get();
            assertNotNull(findText(tools.findViewById(android.R.id.content), expectedSettingsTitle));
            assertNotNull(findText(tools.body, expectedAllFilesRow));
            assertNotNull(findText(tools.body, tools.getString(R.string.settings_section_privacy)));
            String summary=tools.buildDiagnosticSummary(null);
            String expectedLabel=switch(expectedTabAll) {
                case "All" -> "Media ";
                case "すべて" -> "メディア ";
                default -> "媒体 ";
            };
            assertTrue(summary,summary.contains(expectedLabel));
            assertTrue(summary.contains(tools.getString(R.string.diag_vault_off)));
            assertTrue(summary.contains(BuildConfig.VERSION_NAME));
            assertTrue(summary.contains(tools.getString(R.string.diag_logs,"0")));
            View lock = findText(tools.body, tools.getString(R.string.settings_app_lock));
            assertNotNull(lock);
            assertTrue(((View) lock.getParent()).isClickable());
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
