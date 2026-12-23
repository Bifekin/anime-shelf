package com.animeshelf.app;

import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageButton;
import android.widget.ListView;
import android.widget.PopupMenu;
import android.widget.TextView;
import com.animeshelf.app.imagesearch.ImageSearchModel;
import com.animeshelf.app.imagesearch.ImageSearchService;
import java.io.File;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowPopupMenu;
import org.robolectric.shadows.ShadowToast;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {29, 34}, qualifiers = "zh-rCN-w360dp-h800dp-mdpi")
public class ModelManagementActivityTest {
    private Context context;
    private final List<File> createdFiles = new ArrayList<>();

    @Before
    public void setup() throws Exception {
        new ActivitySmokeTest().setup();
        context = RuntimeEnvironment.getApplication();
        AssistEngine.HARUKA.select(context);
        resetRunningFlags();
        cleanupModelFiles();
    }

    @After
    public void tearDown() {
        resetRunningFlags();
        cleanupModelFiles();
    }

    private void resetRunningFlags() {
        AssistScanService.running = false;
        AssistScanService.pausing = false;
        AssistScanService.liveToken = null;
        ImageSearchService.liveToken = null;
        ImageSearchService.pausing = false;
    }

    private void cleanupModelFiles() {
        for (File f : createdFiles) {
            if (f.exists()) f.delete();
        }
        createdFiles.clear();
        for (File f : new File[]{
                AssistModel.file(context, AssistEngine.HARUKA),
                ImageSearchModel.Kind.DINO.file(context),
                ImageSearchModel.Kind.SSCD.file(context)
        }) {
            if (f.exists()) f.delete();
        }
    }

    private void createSparseFile(File file, long exactBytes) throws Exception {
        File parent = file.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        if (file.exists()) assertTrue(file.delete());
        try (FileChannel ch = FileChannel.open(file.toPath(),
                StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE,
                StandardOpenOption.SPARSE)) {
            ch.position(exactBytes - 1);
            ch.write(ByteBuffer.wrap(new byte[]{1}));
        }
        assertEquals(exactBytes, file.length());
        createdFiles.add(file);
    }

    private static void settle() throws Exception {
        for (int i = 0; i < 4; i++) {
            TaskUi.worker.submit(() -> {}).get(15, TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
        }
    }

    private static String allText(View root) {
        StringBuilder sb = new StringBuilder();
        collectText(root, sb);
        return sb.toString();
    }

    private static void collectText(View root, StringBuilder sb) {
        if (root instanceof TextView tv) {
            sb.append(tv.getText()).append('\n');
        }
        if (root instanceof ViewGroup vg) {
            for (int i = 0; i < vg.getChildCount(); i++) {
                collectText(vg.getChildAt(i), sb);
            }
        }
    }

    private static View findByDescription(View root, String desc) {
        if (desc.equals(String.valueOf(root.getContentDescription()))) return root;
        if (root instanceof ViewGroup vg) {
            for (int i = 0; i < vg.getChildCount(); i++) {
                View found = findByDescription(vg.getChildAt(i), desc);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static List<String> dialogItems(AlertDialog dialog) {
        ListView list = dialog.getListView();
        assertNotNull(list);
        List<String> items = new ArrayList<>();
        for (int i = 0; i < list.getCount(); i++) {
            items.add(String.valueOf(list.getAdapter().getItem(i)));
        }
        return items;
    }

    private static void clickDialogItem(AlertDialog dialog, String label) {
        ListView list = dialog.getListView();
        assertNotNull(list);
        for (int i = 0; i < list.getCount(); i++) {
            if (label.equals(String.valueOf(list.getAdapter().getItem(i)))) {
                list.performItemClick(null, i, list.getAdapter().getItemId(i));
                return;
            }
        }
        fail("Missing dialog action: " + label);
    }

    @Test
    public void displaysOnlyCurrentModelsAndNoSelectorWhenHarukaIsTheOnlyRecommender() throws Exception {
        context.getSharedPreferences("assist", 0).edit().putString("model", "pixai-v1-71b78283-rgb1008-v1").commit();
        try (ActivityController<ModelManagementActivity> host =
                     Robolectric.buildActivity(ModelManagementActivity.class).setup()) {
            ModelManagementActivity activity = host.get();
            settle();
            String page = allText(activity.body);

            assertTrue(page.contains("一、标签推荐与辅助打标"));
            assertFalse(page.contains("视觉索引与自动分类"));
            assertFalse(page.contains("当前默认"));
            assertEquals(AssistEngine.HARUKA, AssistEngine.selected(context));
            assertTrue(page.contains("已就绪 0 / 3 个模型"));
            assertNull(activity.body.findViewWithTag("model_pixai"));
            assertNull(activity.body.findViewWithTag("model_clip"));
            assertNull(activity.body.findViewWithTag("cleanup_old_models"));
            activity.body.findViewWithTag("model_haruka").performClick();
            AlertDialog haruka = ShadowAlertDialog.getLatestAlertDialog();
            assertEquals(List.of("在线下载（Hugging Face）", "使用镜像下载（hf-mirror）", "本地导入模型文件"),
                    dialogItems(haruka));
            haruka.dismiss();

            {
                View qnn = activity.body.findViewWithTag("model_haruka_qnn");
                assertNotNull(qnn);
                assertTrue(allText(qnn).contains("已内置"));
            }

            {
                assertTrue(page.contains("二、以图搜图与相似图查找"));
                assertNotNull(activity.body.findViewWithTag("model_dino"));
                View sscd = activity.body.findViewWithTag("model_sscd");
                assertNotNull(sscd);
                assertTrue(allText(sscd).contains("sscd-mixup-224.onnx"));
                sscd.performClick();
                AlertDialog sscdDialog = ShadowAlertDialog.getLatestAlertDialog();
                assertNotNull(sscdDialog);
                List<String> items = dialogItems(sscdDialog);
                assertEquals(1, items.size());
                assertTrue(items.get(0).contains("本地导入"));
                assertTrue(items.get(0).contains("sscd-mixup-224.onnx"));
                sscdDialog.dismiss();
            }

            View more = findByDescription(activity.getWindow().getDecorView(), "更多选项");
            assertTrue(more instanceof ImageButton);
            more.performClick();
            PopupMenu menu = ShadowPopupMenu.getLatestPopupMenu();
            assertNotNull(menu);
            assertEquals(1, menu.getMenu().size());
            assertEquals("说明", menu.getMenu().getItem(0).getTitle());
            menu.dismiss();
        }
    }

    @Test
    public void detectsInstalledStatusAndGuardsDeleteWhenBusy() throws Exception {
        createSparseFile(AssistModel.file(context, AssistEngine.HARUKA), AssistModel.HARUKA_SIZE);
        createSparseFile(ImageSearchModel.Kind.DINO.file(context), ImageSearchModel.Kind.DINO.bytes);

        int expectedTotal = 3;
        int expectedReady = 2;

        try (ActivityController<ModelManagementActivity> host =
                     Robolectric.buildActivity(ModelManagementActivity.class).setup()) {
            ModelManagementActivity activity = host.get();
            settle();

            View summaryCard = activity.body.findViewWithTag("model_summary");
            assertNotNull(summaryCard);
            assertTrue(allText(summaryCard).contains("已就绪 " + expectedReady + " / " + expectedTotal + " 个模型"));

            View harukaRow = activity.body.findViewWithTag("model_haruka");
            assertTrue(allText(harukaRow).contains("已就绪"));
            harukaRow.performClick();
            AlertDialog importAgain = ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(dialogItems(importAgain).contains("重新导入并校验模型"));
            importAgain.dismiss();
            activity.body.findViewWithTag("model_dino").performClick();
            AlertDialog repairDino=ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(dialogItems(repairDino).contains("重新导入并校验模型"));
            repairDino.dismiss();

            // Block deletion when a background model scan is running
            AssistScanService.running = true;
            harukaRow.performClick();
            clickDialogItem(ShadowAlertDialog.getLatestAlertDialog(), "删除本地模型");
            settle();
            assertEquals("请先在模型任务中暂停当前扫描后再删除模型", ShadowToast.getTextOfLatestToast());
            assertTrue(AssistModel.file(context, AssistEngine.HARUKA).exists());

            // Allow deletion once idle and verify immediate state refresh
            AssistScanService.running = false;
            harukaRow.performClick();
            clickDialogItem(ShadowAlertDialog.getLatestAlertDialog(), "删除本地模型");
            AlertDialog confirm = ShadowAlertDialog.getLatestAlertDialog();
            assertNotNull(confirm);
            assertTrue(((TextView) confirm.findViewById(android.R.id.message)).getText().toString()
                    .contains("推荐标签与搜图索引数据会被保留"));
            confirm.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            settle();

            assertFalse(AssistModel.file(context, AssistEngine.HARUKA).exists());
            assertTrue(allText(activity.body.findViewWithTag("model_haruka")).contains("未安装"));
            assertTrue(allText(activity.body.findViewWithTag("model_summary"))
                    .contains("已就绪 " + (expectedReady - 1) + " / " + expectedTotal + " 个模型"));
        }
    }

    @Test
    public void cleanupOnlyRemovesConfirmedRetiredPrivateWeights() throws Exception {
        File pixai = new File(context.getFilesDir(), "pixai-v1-71b78283-rgb1008-v1.onnx");
        File clip = new File(context.getFilesDir(), "clip-vit-b32-q8-583fd111-prep1.onnx");
        File imported = new File(context.getCacheDir(), pixai.getName());
        File other = new File(context.getFilesDir(), "clip-custom.onnx");
        File haruka = AssistModel.file(context, AssistEngine.HARUKA);
        createSparseFile(pixai, 1024L * 1024);
        createSparseFile(clip, 2L * 1024 * 1024);
        createSparseFile(imported, 1024);
        createSparseFile(other, 1024);
        createSparseFile(haruka, AssistModel.HARUKA_SIZE);
        try (ActivityController<ModelManagementActivity> host =
                     Robolectric.buildActivity(ModelManagementActivity.class).setup()) {
            ModelManagementActivity activity = host.get();
            settle();
            assertTrue(ModelManagementActivity.summary(context).contains("已就绪 1 / 3 个模型"));
            TextView cleanup = activity.body.findViewWithTag("cleanup_old_models");
            assertTrue(cleanup.getText().toString().contains("3.0 MiB"));
            cleanup.performClick();
            ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
            settle();
            assertTrue(pixai.isFile());
            assertTrue(clip.isFile());

            cleanup.performClick();
            createSparseFile(pixai, 4L * 1024 * 1024);
            ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            settle();
            assertFalse(clip.exists());
            assertTrue(pixai.isFile());
            cleanup = activity.body.findViewWithTag("cleanup_old_models");
            assertTrue(cleanup.getText().toString().contains("4.0 MiB"));
            cleanup.performClick();
            ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            settle();
            assertFalse(pixai.exists());
            assertNull(activity.body.findViewWithTag("cleanup_old_models"));
            assertTrue(imported.isFile());
            assertTrue(other.isFile());
            assertTrue(haruka.isFile());
        }
    }

    @Test
    public void settingsEntryShowsAsyncSummaryAndLaunchesModelManagement() throws Exception {
        createSparseFile(ImageSearchModel.Kind.SSCD.file(context), ImageSearchModel.Kind.SSCD.bytes);
        String expectedSummary = ModelManagementActivity.summary(context);
        assertTrue(expectedSummary.contains("已就绪 1 / 3 个模型"));

        try (ActivityController<ToolsActivity> host = Robolectric.buildActivity(ToolsActivity.class).setup()) {
            ToolsActivity tools = host.get();
            settle();
            assertNotNull(SettingsLayoutTest.text(tools.body,"模型与词典"));
            assertFalse(allText(tools.body).contains(expectedSummary));
            SettingsLayoutTest.enter(tools,"模型与词典",ToolsActivity.Page.MODEL);
            settle();
            String bodyText = allText(tools.body);
            assertNotNull(SettingsLayoutTest.text(tools.findViewById(android.R.id.content),"模型与词典"));
            assertTrue(bodyText.contains("模型管理"));
            assertTrue(bodyText.contains(expectedSummary));

            assertNotNull(tools.modelRow);
            tools.modelRow.performClick();
            Intent launched = Shadows.shadowOf(tools).getNextStartedActivity();
            assertNotNull(launched);
            assertEquals(ModelManagementActivity.class.getName(), launched.getComponent().getClassName());
        }
    }
}
