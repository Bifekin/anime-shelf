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
        int mode = v == v.getRootView() ? View.MeasureSpec.AT_MOST : View.MeasureSpec.EXACTLY;
        v.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, mode));
        height = v.getMeasuredHeight();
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
                assertNull(SettingsLayoutTest.text(root, "点按核对本页，长按可跨页选择图片"));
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

    @Test public void invalidRuleIsNotPresentedAsAnEmptyAlbumAndPageFailureHasRetry() throws Exception {
        try (var host=launch("light")) {
            var a=host.get();
            var scope=new Scope(Kind.ALBUM,"9",false,null,"演示");
            a.render(new Progress(scope,true,false,Phase.DONE,-1,0,
                    0,0,0,0,0,0,0,1,0,0,"条件已失效，未检查媒体。请核对所选智能相册的条件。",
                    new Extras(1,0,0,"")));
            a.bindPage(Page.unavailable(),false);
            draw(a,"rc2-retry");
            assertNotNull(SettingsLayoutTest.text(screen(a),"清单暂不可用，请重新读取。"));
            assertNull(SettingsLayoutTest.text(screen(a),"当前筛选下没有剩余问题"));
            var issue=new Issue(IntegrityRelationReview.id(0),"条件引用已失效","智能相册「演示」 · 第 1 项",
                    "","条件无法解析，或引用的对象已失效。",State.REVIEW,Flag.RELATION);
            a.bindPage(new Page(List.of(issue),false),false);
            draw(a,"rc2-invalid-rule");
            assertNotNull(SettingsLayoutTest.text(screen(a),"上一轮 · 检查完成 · 仅核对关系"));
            assertNotNull(SettingsLayoutTest.text(screen(a),"条件已失效，未检查媒体。请核对所选智能相册的条件。"));
            assertNull(SettingsLayoutTest.text(screen(a),"重新读取"));
        }
    }

    @Test public void issuesCanBeFilteredAndInspectedButNeverWritten() throws Exception {
        try (var host = launch("light")) {
            var a = host.get();
            result(a);
            draw(a, "issues");
            assertNotNull(SettingsLayoutTest.text(screen(a), "点按核对本页，长按可跨页选择图片"));
            assertTrue(SettingsLayoutTest.text(screen(a), "筛选").performClick());
            var dialog = ShadowAlertDialog.getLatestAlertDialog();
            var filter = dialog.getWindow().getDecorView();
            assertNotNull(SettingsLayoutTest.text(filter,"摘要变化"));
            assertNotNull(SettingsLayoutTest.text(filter,"待确认"));
            assertTrue(SettingsLayoutTest.text(filter, "可选整理").performClick());
            assertTrue(SettingsLayoutTest.text(filter, "可选整理").isSelected());
            assertTrue(SettingsLayoutTest.text(filter, "XMP 缺失").performClick());
            assertTrue(SettingsLayoutTest.text(filter, "XMP 缺失").isSelected());
            assertFalse(SettingsLayoutTest.text(filter, "可选整理").isSelected());
            draw(filter, "filter-missing", 360, 520);
            dialog.dismiss();
            var issue = new Issue(1, "共享 XMP 差异", "Mita_夏日限定壁纸与早期版本差分_预览_2025.png",
                    "插画/夏日特辑/待整理/备选/完整版", "共享 XMP。标签不同 · 评分一致 · 收藏未提供", State.REVIEW);
            a.showDetail(issue);
            var detail = ShadowAlertDialog.getLatestAlertDialog();
            View body = detail.getWindow().getDecorView();
            assertNull(SettingsLayoutTest.text(body, "复查此项"));
            assertNotNull(SettingsLayoutTest.text(body, "请用「复查异常」核实。"));
            assertNull(SettingsLayoutTest.text(body, "用图库"));
            assertNotNull(SettingsLayoutTest.text(body, issue.title()));
            assertNull(SettingsLayoutTest.text(body, "处理此项"));
            draw(body, "shared-detail", 360, 368);
            host.pause();
            assertFalse(detail.isShowing());
            assertNull(SettingsLayoutTest.text(screen(a), "更改设置"));
        }
    }


    @Test @Config(qualifiers="zh-rCN-w320dp-h640dp-night-mdpi",fontScale=1.3f)
    public void relationshipAndIncompleteDirectoryRemainSeparateFromPhotoTotals() throws Exception {
        try (var host=Robolectric.buildActivity(IntegrityActivity.class).setup()) {
            var a=host.get();
            a.render(new Progress(Scope.all(),true,false,Phase.DONE,10,10,
                    0,0,0,2,8,0,0,5,13,0,"",new Extras(2,3,1,"")));
            var relation=new Issue(IntegrityRelationReview.id(0),"固定封面失效","相册「夏日」 · 第 1 项",
                    "查看相册","固定封面指向的图片已不在图库中。",State.REVIEW,Flag.RELATION);
            a.bindPage(new Page(List.of(relation),false),false);
            draw(a,"summary-v2");
            assertNotNull(SettingsLayoutTest.text(screen(a),"图库关系异常 2 项\n疑似未配对 XMP 3 份"));
            a.showDetail(relation);
            var panel=ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView();
            draw(panel,"relation-v2",310,500);
            assertNotNull(SettingsLayoutTest.text(panel,"查看相册"));
            assertNull(SettingsLayoutTest.text(panel,"定位目录"));
            assertNull(SettingsLayoutTest.text(panel,"复查此项"));
            assertNull(SettingsLayoutTest.text(panel,"处理此项"));
        }
    }

    private static Issue difference(int flags) {
        var fields=List.of(
                new Field("标签差异", "蓝发、天空、JK", "短发、雨后", false),
                new Field("评分", "★★★★★", "★★★★", false),
                new Field("收藏", "已收藏", "已收藏", true));
        var decision=new Decision(1,null,"original","target","digest",java.util.Set.of());
        return new Issue(1,"已有冲突","蓝天与夏日_表情差分_02.png", "插画/原画/场景",
                "标签不同 · 评分不同 · 收藏一致",State.REVIEW,flags,fields,decision);
    }

    @Test public void comparisonFoldsMatchingFieldsAndConfirmationOnlyTargetsOneImage() throws Exception {
        for (String theme:List.of("light","dark")) try (var host=launch(theme)) {
            var a=host.get();
            draw(a, theme+"-methods");
            assertTrue(SettingsLayoutTest.text(screen(a),"深度检查").performClick());
            draw(a, theme+"-deep");
            var issue=difference(Flag.CONFLICT);
            a.showDetail(issue);
            var panel=ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView();
            assertNotNull(SettingsLayoutTest.text(panel,"图库"));
            assertNotNull(SettingsLayoutTest.text(panel,"磁盘 XMP"));
            assertNotNull(SettingsLayoutTest.text(panel, "蓝发、天空、JK"));
            assertNull(SettingsLayoutTest.text(panel,"已收藏"));
            draw(panel,theme+"-compare",360,470);
            var action=(android.widget.TextView)SettingsLayoutTest.text(panel,"处理此项");
            assertTrue(action.isEnabled());
            var face=Bitmap.createBitmap(action.getWidth(),action.getHeight(),Bitmap.Config.ARGB_8888);
            action.getBackground().draw(new android.graphics.Canvas(face));
            var palette=new SearchStyle(a);
            assertEquals(palette.fill,face.getPixel(face.getWidth()/2,face.getHeight()/2));
            assertEquals(palette.onFill,action.getCurrentTextColor());
            face.recycle();
            assertTrue(SettingsLayoutTest.text(panel,"展开相同字段（1）").performClick());
            assertNotNull(SettingsLayoutTest.text(panel,"已收藏"));
            draw(panel,theme+"-expanded",360,524);
            assertTrue(SettingsLayoutTest.text(panel,"处理此项").performClick());
            assertTrue(SettingsLayoutTest.text(panel,"用外部").performClick());
            assertNotNull(SettingsLayoutTest.text(panel,"确认用外部"));
            draw(panel,theme+"-confirm-one",360,370);
            assertTrue(SettingsLayoutTest.text(panel,"取消").performClick());
            assertNotNull(SettingsLayoutTest.text(panel,"处理此项"));
        }
    }

    @Test public void thirdPartyOnlyAndSummaryKeepExplicitBoundaries() throws Exception {
        for (var theme:List.of("light","dark")) try (var host=launch(theme)) {
            var owner=host.get();
            var item=difference(Flag.PARTIAL);
            var approval=new Decision(1,null,"original","target","digest",java.util.Set.of(),false);
            var thirdParty=new Issue(item.id(),"外部字段不全",item.title(),item.folder(),"仅第三方信息",
                    State.UNKNOWN,Flag.PARTIAL,List.of(),approval);
            owner.showDetail(thirdParty);
            var dialog=ShadowAlertDialog.getLatestAlertDialog();
            var panel=dialog.getWindow().getDecorView();
            assertTrue(SettingsLayoutTest.text(panel,"处理此项").performClick());
            assertNull(SettingsLayoutTest.text(panel,"用外部"));
            assertNotNull(SettingsLayoutTest.text(panel,"用图库"));
            assertNotNull(SettingsLayoutTest.text(panel,"XMP 中没有可采用的标注。"));
            draw(panel,theme+"-third-party",360,470);
            dialog.dismiss();
            var queue=new IntegrityReviewQueue(List.of(IntegrityReviewQueue.target(item),
                    new Issue(2,"已有冲突","","","",State.REVIEW),
                    new Issue(3,"已有冲突","","","",State.REVIEW)),0,true);
            queue.skip();
            queue.submitting=true;
            queue.completed(IntegrityScan.Outcome.failed());
            queue.at=2;
            queue.skip();
            var end=new IntegrityReviewUi(owner,IntegritySession.get(owner),new SearchStyle(owner),
                    queue,()->true).open(null);
            var summary=end.getWindow().getDecorView();
            assertNotNull(SettingsLayoutTest.text(summary,"已解决 0"));
            assertNotNull(SettingsLayoutTest.text(summary,"跳过 2"));
            assertNotNull(SettingsLayoutTest.text(summary,"失败 1"));
            assertNotNull(SettingsLayoutTest.text(summary,"未处理 0"));
            draw(summary,theme+"-review-summary",360,400);
            end.dismiss();
        }
    }

    @Test @Config(qualifiers="zh-rCN-w320dp-h620dp-night-mdpi",fontScale=1.35f)
    public void ambiguousFilesNeverExposeAnActionAndTagsAreCombined() throws Exception {
        try (var host=launch("dark")) {
            var a=host.get();
            var shared=difference(Flag.SHARED|Flag.DUAL|Flag.MISSING|Flag.CONFLICT);
            String reasons=IntegrityReviewUi.reasons(shared);
            for (String code:List.of("共享 XMP","双份 XMP","XMP 缺失","已有冲突")) assertTrue(reasons.contains(code));
            a.showDetail(shared);
            var dialog=ShadowAlertDialog.getLatestAlertDialog();
            var panel=dialog.getWindow().getDecorView();
            assertNull(SettingsLayoutTest.text(panel,"处理此项"));
            draw(panel,"narrow-combined",320,580);
            dialog.dismiss();
            var fields=List.of(new Field("规范名 · 标签","蓝色","天空",false),
                    new Field("规范名 · 评分","未评分","未提供",false),
                    new Field("旧名 · 标签","蓝色","明确为空",false),
                    new Field("旧名 · 评分","未评分","★★★★",false));
            a.showDetail(new Issue(1,"双份 XMP 内容不同","蓝色.png","插画/双份对照","两份文件均保留。",
                    State.REVIEW,Flag.DUAL,fields,null));
            var dual=ShadowAlertDialog.getLatestAlertDialog();
            panel=dual.getWindow().getDecorView();
            assertNotNull(SettingsLayoutTest.text(panel,"规范名"));
            assertNotNull(SettingsLayoutTest.text(panel,"旧名"));
            assertNull(SettingsLayoutTest.text(panel,"处理此项"));
            draw(panel,"narrow-dual",320,580);
            dual.dismiss();
            a.showDetail(new Issue(2,"存储离线","禁止展示.png","禁止展示","请连接存储后复查。",State.BLOCKED));
            panel=ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView();
            assertNotNull(SettingsLayoutTest.text(panel,"存储离线"));
            assertNull(SettingsLayoutTest.text(panel,"禁止展示.png"));
            assertNull(SettingsLayoutTest.text(panel,"禁止展示"));
            assertNull(SettingsLayoutTest.text(panel,"查看图片"));
            assertNull(SettingsLayoutTest.text(panel,"定位目录"));
            draw(panel,"narrow-offline",320,260);
            ShadowAlertDialog.getLatestAlertDialog().dismiss();
            a.showDetail(new Issue(-5,"疑似孤立","原画.xmp","插画","仅支持确认目录。",
                    State.REVIEW,Flag.ORPHAN));
            panel=ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView();
            assertNotNull(SettingsLayoutTest.text(panel,"定位目录"));
            assertNull(SettingsLayoutTest.text(panel,"查看图片"));
            assertNull(SettingsLayoutTest.text(panel,"处理此项"));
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
            a.showDetail(difference(Flag.CONFLICT));
            var panel = ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView();
            draw(panel, "tablet-compare", 560, 660);
            for (String label:List.of("查看图片","定位目录","处理此项")) {
                var button=SettingsLayoutTest.text(panel,label);
                assertNotNull(button);
                assertTrue(button.getRight()<=((View)button.getParent()).getWidth());
            }
            SettingsLayoutTest.text(panel, "处理此项").performClick();
            draw(panel, "tablet-methods", 560, 660);
        }
    }
}
