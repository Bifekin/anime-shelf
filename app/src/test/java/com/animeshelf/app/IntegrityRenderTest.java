package com.animeshelf.app;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import com.animeshelf.app.Integrity.*;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowAlertDialog;

import java.io.File;
import java.io.FileOutputStream;
import java.util.List;

import static org.junit.Assert.*;

/** Layout fixtures only. No archive, gallery or XMP outside the test sandbox. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, qualifiers = "zh-rCN-w360dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class IntegrityRenderTest {
    private final LibraryDatabaseTest fixture = new LibraryDatabaseTest();
    @Before public void open() throws Exception { fixture.setup(); }
    @After public void close() { fixture.close(); }

    private ActivityController<IntegrityActivity> launch(String theme) {
        fixture.context.getSharedPreferences("display", 0).edit().putString("theme", theme).commit();
        return Robolectric.buildActivity(IntegrityActivity.class).setup();
    }

    private static View screen(IntegrityActivity a) {
        return ((ViewGroup)a.findViewById(android.R.id.content)).getChildAt(0);
    }

    private static void draw(IntegrityActivity a, String name) throws Exception {
        var config = a.getResources().getConfiguration();
        int width = Ui.dp(a, config.screenWidthDp), height = Ui.dp(a, config.screenHeightDp);
        draw(screen(a), name, width, height);
    }

    private static void draw(View v, String name, int width, int height) throws Exception {
        v.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        v.layout(0, 0, width, height);
        Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        File dir = new File("build/reports/integrity-previews");
        assertTrue(dir.isDirectory() || dir.mkdirs());
        try (var out = new FileOutputStream(new File(dir, name + ".png"))) {
            v.draw(new Canvas(bitmap));
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out));
        } finally { bitmap.recycle(); }
    }

    private static Progress sample(Phase phase) {
        var scope = new Scope(Kind.FOLDER, "primary|Art", true, null, "插画 / 夏日特辑 / 待整理");
        return new Progress(scope, true, false, phase, 2400, 2000, 8, 10, 32, 58, 1892,
                0, 0, 50, 1896, 1733400000000L, "");
    }

    private static void result(IntegrityActivity a) {
        a.render(sample(Phase.STOPPED));
        a.bindPage(new Page(List.of(
                new Issue(1, "原有 XMP 缺失", "Mita_夏日限定壁纸与早期版本差分_预览_2025.png",
                        "插画/夏日特辑/待整理/备选/完整版", "", State.REVIEW),
                new Issue(2, "共享 XMP 存在差异", "Blue.png", "插画/夏日特辑", "", State.REVIEW),
                new Issue(3, "暂无法核实", "受限或已变化的项目", "", "", State.BLOCKED)),
                false), false);
    }

    @Test public void compactActionsAndSummaryInBothThemes() throws Exception {
        for (String theme : List.of("dark", "light")) {
            try (var host = launch(theme)) {
                var a = host.get();
                assertFalse(IntegritySession.get(a).progress().active());
                assertTrue(a.themeArtRestricted());
                draw(a, theme + "-start");
                View root = screen(a);
                assertNotNull(SettingsLayoutTest.text(root, "开始检查"));
                assertTrue(SettingsLayoutTest.text(root, "标准检查").isSelected());
                assertTrue(SettingsLayoutTest.text(root, "快速检查").performClick());
                draw(a, theme + "-quick");
                assertTrue(SettingsLayoutTest.text(root, "快速检查").isSelected());
                assertFalse(IntegritySession.get(a).progress().active());
                assertTrue(SettingsLayoutTest.text(root, "标准检查").performClick());
                a.render(sample(Phase.RUNNING));
                draw(a, theme + "-running");
                assertNotNull(SettingsLayoutTest.text(root, "暂停"));
                a.render(sample(Phase.PAUSED));
                draw(a, theme + "-paused");
                assertNotNull(SettingsLayoutTest.text(root, "继续"));
                result(a);
                draw(a, theme + "-partial");
                assertNotNull(SettingsLayoutTest.text(root, "复查异常"));
                assertNull(SettingsLayoutTest.text(root, "全部正常"));
                a.render(new Progress(Scope.all(), false, false, Phase.DONE, 800, 800,
                        0,0,0,0,0,0,800,0,0,1733400000000L,""));
                draw(a, theme + "-complete");
                assertNull(SettingsLayoutTest.text(root, "复查异常"));
            }
        }
    }

    @Test public void issuesCanBeFilteredAndInspectedButNeverWritten() throws Exception {
        try (var host = launch("light")) {
            var a = host.get();
            result(a);
            draw(a, "issues");
            assertTrue(SettingsLayoutTest.text(screen(a), "筛选").performClick());
            var dialog = ShadowAlertDialog.getLatestAlertDialog();
            var filter = dialog.getWindow().getDecorView();
            assertTrue(SettingsLayoutTest.text(filter, "可选整理").performClick());
            assertTrue(SettingsLayoutTest.text(filter, "可选整理").isSelected());
            draw(filter, "filter-optional", 360, 372);
            dialog.dismiss();
            var issue = new Issue(1, "共享 XMP 差异", "Mita_夏日限定壁纸与早期版本差分_预览_2025.png",
                    "插画/夏日特辑/待整理/备选/完整版", "共享 XMP。标签不同 · 评分一致 · 收藏未提供", State.REVIEW);
            a.showDetail(issue);
            var detail = ShadowAlertDialog.getLatestAlertDialog();
            View body = detail.getWindow().getDecorView();
            assertNotNull(SettingsLayoutTest.text(body, "复查此项"));
            assertNull(SettingsLayoutTest.text(body, "用图库"));
            assertTrue(((TextView)body.findViewById(android.R.id.message)).getText().toString().contains(issue.title()));
            draw(body, "shared-detail", 360, 326);
            host.pause();
            assertFalse(detail.isShowing());
            assertNull(SettingsLayoutTest.text(screen(a), "更改设置"));
        }
    }

    @Test @Config(qualifiers = "zh-rCN-w320dp-h640dp-mdpi", fontScale = 1.4f)
    public void narrowControlsReflow() throws Exception {
        try (var host = launch("dark")) {
            var a = host.get();
            draw(a, "narrow-large");
            for (String label : List.of("全部图库", "文件夹", "相册", "选择图片", "标准检查", "快速检查", "开始检查")) {
                var view = (TextView)SettingsLayoutTest.text(screen(a), label);
                assertNotNull(label, view);
                assertTrue(label, view.getLineHeight() <= view.getHeight());
                assertTrue(label, view.getRight() <= ((View)view.getParent()).getWidth());
            }
            result(a);
            draw(a, "narrow-large-partial");
        }
    }

    @Test @Config(qualifiers = "zh-rCN-w1024dp-h700dp-land-mdpi")
    public void tabletLandscape() throws Exception {
        try (var host = launch("light")) {
            var a = host.get();
            draw(a, "landscape");
            result(a);
            draw(a, "landscape-partial");
            assertNotNull(SettingsLayoutTest.text(screen(a), "开始检查"));
        }
    }
}
