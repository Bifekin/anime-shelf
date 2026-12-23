package com.animeshelf.app;

import android.app.AlertDialog;
import android.content.Intent;
import android.database.sqlite.SQLiteDatabase;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ListPopupWindow;
import android.widget.ScrollView;
import android.widget.TextView;
import com.animeshelf.app.rename.BatchRenameActivity;
import com.animeshelf.app.rename.RenamePlan;
import com.animeshelf.app.rename.RenameSpec;
import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowListPopupWindow;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, qualifiers = "zh-rCN-w360dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class UiPolishAndBackupStatsTest {
    private LibraryDatabaseTest fixture;

    @Before
    public void setUp() throws Exception {
        fixture = new LibraryDatabaseTest();
        fixture.setup();
    }

    @Test
    @Config(qualifiers = "en-rUS-w360dp-h800dp-mdpi")
    public void staleLanguagePreferenceIsIgnoredAndThemeStillApplies() {
        fixture.context.getSharedPreferences("display", 0).edit()
                .putString("language", "ja").putString("theme", "light").apply();
        try (ActivityController<ToolsActivity> host = Robolectric.buildActivity(ToolsActivity.class).setup()) {
            ToolsActivity tools = host.get();
            assertNull(SettingsLayoutTest.text(tools.body, "应用语言"));
            SettingsLayoutTest.enter(tools,"图库与存储",ToolsActivity.Page.STORAGE);
            assertNotNull(SettingsLayoutTest.text(tools.body, "统一文件授权"));
            assertTrue(Ui.isLight(tools));
        }
    }

    @Test
    public void topBarVectorIconsAreVerticallyCenteredToMatchImageButtons() {
        try (ActivityController<MainActivity> host = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity main = host.get();
            View nav = main.findViewById(R.id.btnNavigation);
            View badge = main.findViewById(R.id.topBadge);
            View search = main.findViewById(R.id.btnSearch);
            int expected48 = Ui.dp(main, 48);
            int expectedPadTop = Ui.dp(main, 12);

            assertEquals(expected48, nav.getLayoutParams().width);
            assertEquals(expected48, nav.getLayoutParams().height);
            assertEquals(expected48, badge.getLayoutParams().width);
            assertEquals(expected48, badge.getLayoutParams().height);
            assertEquals(expected48, search.getLayoutParams().height);

            assertEquals(expectedPadTop, nav.getPaddingTop());
            assertEquals(0, nav.getPaddingLeft());
            assertEquals(0, nav.getPaddingRight());
            assertEquals(expectedPadTop, badge.getPaddingTop());
            assertEquals(0, badge.getPaddingLeft());
            assertEquals(0, badge.getPaddingRight());
        }
    }

    @Test
    public void renameSpecWritesMetadataTagsAndSafelyFitsLongTagListsWithin255Bytes() {
        Models.MediaItem item = new Models.MediaItem();
        item.name = "illust_01.png";
        item.relativePath = "Pictures/Anime/";

        RenameSpec spec = new RenameSpec();
        spec.pattern = "{name}_{tags}";
        assertTrue(spec.usesTags());
        assertEquals("illust_01_初音未来_赛博朋克_蓝发.png",
                spec.name(item, 0, Arrays.asList("初音未来", "赛博朋克", "初音未来", "蓝发")));

        // Unsafe characters in tags are sanitized
        assertEquals("illust_01_a_b_c_d.png",
                spec.name(item, 0, Arrays.asList("a/b", "c:d")));

        // Very long tag list safely fits whole tags under 255 UTF-8 bytes
        List<String> manyTags = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            manyTags.add("长标签名称示例" + i);
        }
        String fitted = spec.name(item, 0, manyTags);
        assertTrue("Fitted filename must stay <= 255 UTF-8 bytes",
                fitted.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 255);
        assertTrue("Fitted filename must include first tag", fitted.contains("长标签名称示例0"));
        assertTrue(fitted.endsWith(".png"));
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void batchRenameVariableMenuAlignsWithTemplateAndWrapsLabels() throws Exception {
        Models.MediaItem a = fixture.media("pic_a.png");
        Models.MediaItem b = fixture.media("pic_b.png");
        fixture.db.addTagToMedia(a.id, "初音", "MANUAL", 1f);
        fixture.db.addTagToMedia(a.id, "壁纸", "MANUAL", 1f);
        fixture.db.addTagToMedia(b.id, "风景", "MANUAL", 1f);

        Intent intent = new Intent(fixture.context, BatchRenameActivity.class)
                .putExtra("selection", SelectionStore.save(fixture.context, Arrays.asList(a.id, b.id)));
        try (ActivityController<BatchRenameActivity> host = Robolectric.buildActivity(BatchRenameActivity.class, intent).setup()) {
            BatchRenameActivity activity = host.get();
            SettingsLayoutTest.settle();

            // Toolbar has ONLY back + check (no moreHorizontal "插入变量" icon in toolbar)
            View root = ((ViewGroup) activity.findViewById(android.R.id.content)).getChildAt(0);
            LinearLayout toolbar = (LinearLayout) ((LinearLayout) root).getChildAt(0);
            assertEquals("Toolbar should only contain back, title, and check", 3, toolbar.getChildCount());
            for (int i = 0; i < toolbar.getChildCount(); i++) {
                CharSequence desc = toolbar.getChildAt(i).getContentDescription();
                assertFalse("Toolbar must not contain old 插入变量 button",
                        desc != null && desc.toString().contains("插入变量"));
            }

            assertSame(activity.pattern.getParent(), activity.insertVariableButton.getParent().getParent());
            assertEquals(-1, activity.pattern.getLayoutParams().width);
            activity.insertVariableButton.performClick();
            ListPopupWindow popup = ShadowListPopupWindow.getLatestListPopupWindow();
            assertSame(activity.pattern, popup.getAnchorView());
            assertEquals(activity.pattern.getWidth(), popup.getWidth());
            ListView options = popup.getListView();
            assertNotNull(options);
            assertEquals(BatchRenameActivity.KEYS.length, options.getCount());
            int dateIndex = Arrays.asList(BatchRenameActivity.KEYS).indexOf("{takenDate}");
            View dateOption = options.getAdapter().getView(dateIndex, null, options);
            dateOption.measure(View.MeasureSpec.makeMeasureSpec(Ui.dp(activity, 200), View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.UNSPECIFIED);
            dateOption.layout(0, 0, dateOption.getMeasuredWidth(), dateOption.getMeasuredHeight());
            TextView dateLabel = (TextView) SettingsLayoutTest.text(dateOption, BatchRenameActivity.LABELS[dateIndex]);
            assertTrue(dateLabel.getLineCount() > 1);
            assertEquals(dateLabel.length(), dateLabel.getLayout().getLineEnd(dateLabel.getLineCount()-1));
            int tagsIndex = Arrays.asList(BatchRenameActivity.KEYS).indexOf("{tags}");
            View option = options.getAdapter().getView(tagsIndex, null, options);
            assertNotNull(SettingsLayoutTest.text(option,"元数据标签"));
            assertNotNull(SettingsLayoutTest.text(option,"{tags}"));
            activity.pattern.setText("{name}_");
            activity.pattern.setSelection(activity.pattern.getText().length());
            popup.performItemClick(tagsIndex);
            assertEquals("{name}_{tags}", activity.pattern.getText().toString());
            assertTrue("Live preview should include sample tags",
                    activity.livePreview.getText().toString().contains("初音"));

            // Preview dialog renders a ListView with explicit 1dp divider between entries
            activity.preview();
            SettingsLayoutTest.settle();
            AlertDialog previewDialog = ShadowAlertDialog.getLatestAlertDialog();
            assertNotNull(previewDialog);
            ListView list = findFirst(previewDialog.getWindow().getDecorView(), ListView.class);
            assertNotNull("Preview dialog should use custom ListView", list);
            assertTrue("Preview ListView must have visible divider", list.getDividerHeight() > 0);
            assertEquals(2, list.getAdapter().getCount());
            RenamePlan.Entry firstEntry = (RenamePlan.Entry) list.getAdapter().getItem(0);
            assertTrue("Renamed entry must embed metadata tags: " + firstEntry.after,
                    firstEntry.after.contains("初音") && firstEntry.after.contains("壁纸"));
            RenamePlan.Entry secondEntry = (RenamePlan.Entry) list.getAdapter().getItem(1);
            assertTrue("Second entry must embed its own tags: " + secondEntry.after,
                    secondEntry.after.contains("风景"));
        }
    }

    @Test
    public void diagnosticsCopiesOnlyStructuredLogsAndOpensNewZipDocumentPicker() throws Exception {
        File logs=new File(fixture.context.getFilesDir(),"crashes");
        assertTrue(logs.isDirectory() || logs.mkdirs());
        File log=new File(logs,"crash-UnlistedArtist.log");
        java.nio.file.Files.write(log.toPath(),("java.io.IOException: content://x/Secret/Name03.jpg\n"
                +"  at com.animeshelf.app.Reader.read(Reader.java:90)\n"
                +"<storage>/Copy Secret/UnlistedArtist.jpg\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
        try (ActivityController<ToolsActivity> host=Robolectric.buildActivity(ToolsActivity.class).setup()) {
            ToolsActivity tools=host.get();
            SettingsLayoutTest.settle();
            SettingsLayoutTest.enter(tools,"帮助与诊断",ToolsActivity.Page.HELP);
            SettingsLayoutTest.action(tools,tools.getString(R.string.settings_diagnostics)).performClick();
            SettingsLayoutTest.settle();
            AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
            View root=dialog.getWindow().getDecorView();
            assertNull(SettingsLayoutTest.text(root,log.getName()));
            String summary=tools.buildDiagnosticSummary(new File[]{log});
            DiagnosticPrivacyTest.noPrivateData(summary);
            assertTrue(summary.contains("Reader.java:90"));
            SettingsLayoutTest.text(root,"复制摘要").performClick();
            var clipboard=tools.getSystemService(android.content.ClipboardManager.class);
            String copied=clipboard.getPrimaryClip().getItemAt(0).getText().toString();
            DiagnosticPrivacyTest.noPrivateData(copied);
            assertTrue(copied.contains("java.io.IOException"));
            SettingsLayoutTest.text(root,"导出诊断包").performClick();
            var launch=org.robolectric.Shadows.shadowOf(tools).getNextStartedActivityForResult();
            assertNotNull(launch);
            assertEquals(ToolsActivity.CREATE_DIAGNOSTICS,launch.requestCode);
            assertEquals(Intent.ACTION_CREATE_DOCUMENT,launch.intent.getAction());
            assertEquals("application/zip",launch.intent.getType());
            assertTrue(launch.intent.hasCategory(Intent.CATEGORY_OPENABLE));
            assertTrue(launch.intent.getStringExtra(Intent.EXTRA_TITLE).endsWith(".zip"));
            tools.onActivityResult(launch.requestCode,android.app.Activity.RESULT_CANCELED,
                    new Intent().setData(android.net.Uri.fromFile(log)));
            SettingsLayoutTest.settle();
            assertTrue(log.length()>0);
            assertTrue(dialog.isShowing());
            dialog.dismiss();
        } finally {
            java.nio.file.Files.deleteIfExists(log.toPath());
        }
    }

    @Test
    public void diagnosticsDialogWrapsContentCleanlyAndShowsCacheStatsInBackupUi() throws Exception {
        Models.MediaItem img = fixture.media("cache_test.png");
        SQLiteDatabase sql = fixture.db.getWritableDatabase();
        AssistStore.installScores(sql);
        ImageSearchIndex.install(sql);
        byte[] fakeScores = new byte[12_345];
        sql.execSQL("INSERT INTO " + AssistEngine.HARUKA.table
                        + "(media_id,model,uri,bytes,modified,width,height,digest,scores) VALUES(?,?,?,?,?,?,?,?,?)",
                new Object[]{img.id, AssistEngine.HARUKA.id, img.uri, img.size, img.dateModified, img.width, img.height,
                        "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef", fakeScores});
        byte[] summaryBlob = new byte[144];
        byte[] dinoGlobal = new byte[ImageSearchIndex.DINO_DIMS];
        byte[] sscd = new byte[ImageSearchIndex.SSCD_DIMS];
        byte[] dino = new byte[6 * ImageSearchIndex.DINO_DIMS];
        byte[] local = new byte[200];
        sql.execSQL("INSERT INTO image_search_features(media_id,version,uri,bytes,modified,width,height,digest,summary,dino_global,sscd,dino,local)"
                        + " VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)",
                new Object[]{img.id, ImageSearchIndex.VERSION, img.uri, img.size, img.dateModified, img.width, img.height,
                        "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
                        summaryBlob, dinoGlobal, sscd, dino, local});

        File fakeMmap = new File(fixture.context.getNoBackupFilesDir(), "image-search-vectors-test.bin");
        java.nio.file.Files.write(fakeMmap.toPath(), new byte[4096]);
        try (ActivityController<ToolsActivity> host = Robolectric.buildActivity(ToolsActivity.class).setup()) {
            ToolsActivity tools = host.get();
            SettingsLayoutTest.settle();

            // 1. Verify cache stats calculation
            ToolsActivity.CacheStats stats = tools.computeCacheStats();
            assertEquals(1, stats.modelCount);
            assertTrue("Model cache bytes should include scores blob", stats.modelBytes >= fakeScores.length);
            assertEquals(1, stats.imageSearchCount);
            assertTrue("Image search DB bytes should include feature blobs",
                    stats.imageSearchDbBytes >= summaryBlob.length + dino.length + sscd.length);
            assertTrue("Image search mmap bytes should include local vector cache file",
                    stats.imageSearchMmapBytes >= 4096);

            // 2. Verify diagnostics dialog layout (wrap_content ScrollView, no fixed blank height, clean buttons)
            SettingsLayoutTest.enter(tools,"帮助与诊断",ToolsActivity.Page.HELP);
            SettingsLayoutTest.action(tools,tools.getString(R.string.settings_diagnostics)).performClick();
            SettingsLayoutTest.settle();
            AlertDialog diagDialog = ShadowAlertDialog.getLatestAlertDialog();
            assertNotNull(diagDialog);
            View diagRoot = diagDialog.getWindow().getDecorView();
            assertNull(SettingsLayoutTest.text(diagRoot, tools.getString(R.string.common_close)));
            ScrollView scroller = findFirst(diagRoot, ScrollView.class);
            assertNotNull(scroller);
            assertEquals("Diagnostics ScrollView should wrap content to avoid blank void",
                    ViewGroup.LayoutParams.WRAP_CONTENT, scroller.getLayoutParams().height);
            assertNotNull("Diagnostics should have compact copy button",
                    SettingsLayoutTest.text(diagRoot, "复制摘要"));
            assertNotNull("Diagnostics should have export ZIP button",
                    SettingsLayoutTest.text(diagRoot, "导出诊断包"));
            String diagSummary = tools.buildDiagnosticSummary(null);
            assertTrue(diagSummary.contains("模型推荐数据缓存："));
            assertTrue(diagSummary.contains("以图识图数据缓存："));
            diagDialog.dismiss();

            // 3. Verify backup home shows cache size reference card
            tools.onBackPressed();
            SettingsLayoutTest.enter(tools,"备份与还原",ToolsActivity.Page.BACKUP);
            SettingsLayoutTest.settle();
            assertNotNull(SettingsLayoutTest.text(tools.body, "缓存数据占用参考（辅助决定备份勾选项）"));

            // 4. Verify backup dialog checkboxes display computed cache sizes
            tools.backupDialog();
            SettingsLayoutTest.settle();
            AlertDialog backupDialog = ShadowAlertDialog.getLatestAlertDialog();
            assertNotNull(backupDialog);
            List<CheckBox> boxes = findAll(backupDialog.getWindow().getDecorView(), CheckBox.class);
            assertEquals(3, boxes.size());
            assertTrue("Model checkbox should show computed size: " + boxes.get(1).getText(),
                    boxes.get(1).getText().toString().contains("1 项"));
            assertTrue("Image search checkbox should show computed size: " + boxes.get(2).getText(),
                    boxes.get(2).getText().toString().contains("1 项"));
            backupDialog.dismiss();
        } finally {
            fakeMmap.delete();
        }
    }

    public static final class CountingTools extends ToolsActivity {
        final java.util.concurrent.atomic.AtomicInteger scans = new java.util.concurrent.atomic.AtomicInteger();
        volatile boolean fail;
        @Override CacheStats computeCacheStats() {
            int n = scans.incrementAndGet();
            if (fail) throw new IllegalStateException("stats unavailable");
            return new CacheStats(1024, n, 2048, n, 4096, n, 0);
        }
    }

    @Test public void unfinishedExportDraftSurvivesRotationWithoutStartingThePicker() throws Exception {
        try(var host=Robolectric.buildActivity(ToolsActivity.class).setup()){
            ToolsActivity a=host.get();
            SettingsLayoutTest.enter(a,"备份与还原",ToolsActivity.Page.BACKUP);
            SettingsLayoutTest.action(a,"备份").performClick();
            SettingsLayoutTest.settle();
            AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
            View root=dialog.getWindow().getDecorView();
            findFirst(root,android.widget.EditText.class).setText("自定义备份");
            List<CheckBox> choices=findAll(root,CheckBox.class);
            assertEquals(3,choices.size());
            choices.get(0).setChecked(true);
            choices.get(1).setChecked(false);
            choices.get(2).setChecked(true);
            host.recreate();
            a=host.get();
            SettingsLayoutTest.settle();
            assertEquals(ToolsActivity.Page.BACKUP,a.page);
            AlertDialog restored=ShadowAlertDialog.getLatestAlertDialog();
            assertNotSame(dialog,restored);
            assertTrue(restored.isShowing());
            root=restored.getWindow().getDecorView();
            assertEquals("自定义备份",findFirst(root,android.widget.EditText.class).getText().toString());
            choices=findAll(root,CheckBox.class);
            assertEquals(3,choices.size());
            assertTrue(choices.get(0).isChecked());
            assertFalse(choices.get(1).isChecked());
            assertTrue(choices.get(2).isChecked());
            assertNull(org.robolectric.Shadows.shadowOf(a).getNextStartedActivityForResult());
            assertTrue(restored.getButton(AlertDialog.BUTTON_POSITIVE).performClick());
            // AlertDialog dispatches the positive action through its UI handler.
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            var launch=org.robolectric.Shadows.shadowOf(a).getNextStartedActivityForResult();
            assertNotNull(launch);
            assertEquals(Intent.ACTION_CREATE_DOCUMENT,launch.intent.getAction());
            assertEquals("自定义备份.zip",launch.intent.getStringExtra(Intent.EXTRA_TITLE));
            a.onActivityResult(launch.requestCode,android.app.Activity.RESULT_CANCELED,null);
            SettingsLayoutTest.settle();
            assertEquals(ToolsActivity.Page.BACKUP,a.page);
            assertNull(org.robolectric.Shadows.shadowOf(a).getNextStartedActivityForResult());
        }
    }

    @Test public void backupPageAndOptionsShareOneScanPerVisit() throws Exception {
        try (ActivityController<CountingTools> host = Robolectric.buildActivity(CountingTools.class).setup()) {
            CountingTools tools = host.get();
            SettingsLayoutTest.settle();
            assertEquals(0, tools.scans.get());
            tools.backupHome();
            View retry = SettingsLayoutTest.text(tools.body, "重新统计");
            assertNotNull(retry);
            assertFalse(retry.isEnabled());
            tools.backupDialog();
            SettingsLayoutTest.settle();
            AlertDialog first = ShadowAlertDialog.getLatestAlertDialog();
            List<CheckBox> boxes = findAll(first.getWindow().getDecorView(), CheckBox.class);
            assertEquals(3, boxes.size());
            for (CheckBox box : boxes) assertTrue(box.getText().toString().contains("1 项"));
            assertEquals(1, tools.scans.get());
            first.dismiss();
            tools.backupDialog();
            AlertDialog second = ShadowAlertDialog.getLatestAlertDialog();
            boxes = findAll(second.getWindow().getDecorView(), CheckBox.class);
            assertTrue(boxes.get(0).getText().toString().contains("1 项"));
            second.dismiss();
            SettingsLayoutTest.settle();
            assertEquals(1, tools.scans.get());
            retry.performClick();
            assertFalse(retry.isEnabled());
            SettingsLayoutTest.settle();
            assertTrue(retry.isEnabled());
            assertEquals(2, tools.scans.get());
            tools.onBackPressed();
            SettingsLayoutTest.settle();
            assertEquals(2, tools.scans.get());
            tools.backupHome();
            SettingsLayoutTest.settle();
            assertEquals(3, tools.scans.get());
        }
    }

    @Test public void abandonedScanIsSkippedAndFailureCanBeRetried() throws Exception {
        try (ActivityController<CountingTools> host = Robolectric.buildActivity(CountingTools.class).setup()) {
            CountingTools tools = host.get();
            SettingsLayoutTest.settle();
            java.util.concurrent.CountDownLatch gate = new java.util.concurrent.CountDownLatch(1);
            TaskUi.worker.execute(() -> {
                try { gate.await(10, java.util.concurrent.TimeUnit.SECONDS); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
            });
            try {
                tools.backupHome();
                tools.onBackPressed();
            } finally { gate.countDown(); }
            SettingsLayoutTest.settle();
            assertEquals(0, tools.scans.get());
            tools.fail = true;
            tools.backupHome();
            SettingsLayoutTest.settle();
            assertNotNull(SettingsLayoutTest.text(tools.body, "暂时无法统计，请重试"));
            tools.fail = false;
            SettingsLayoutTest.text(tools.body, "重新统计").performClick();
            SettingsLayoutTest.settle();
            assertEquals(2, tools.scans.get());
            assertNull(SettingsLayoutTest.text(tools.body, "暂时无法统计，请重试"));
            host.pause().stop().restart().start().resume();
            SettingsLayoutTest.settle();
            assertEquals(3, tools.scans.get());
        }
    }

    private static <T extends View> T findFirst(View root, Class<T> type) {
        if (type.isInstance(root)) return type.cast(root);
        if (root instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) root;
            for (int i = 0; i < vg.getChildCount(); i++) {
                T found = findFirst(vg.getChildAt(i), type);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static <T extends View> List<T> findAll(View root, Class<T> type) {
        List<T> out = new ArrayList<>();
        if (type.isInstance(root)) out.add(type.cast(root));
        if (root instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) root;
            for (int i = 0; i < vg.getChildCount(); i++) {
                out.addAll(findAll(vg.getChildAt(i), type));
            }
        }
        return out;
    }
}
