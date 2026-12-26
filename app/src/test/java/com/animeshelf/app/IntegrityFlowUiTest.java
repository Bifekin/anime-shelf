package com.animeshelf.app;

import android.Manifest;
import android.app.AlertDialog;
import android.app.Application;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ListView;

import com.animeshelf.app.Integrity.*;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;

import java.io.File;
import java.nio.file.Files;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34, qualifiers="zh-rCN-w360dp-h800dp-mdpi", shadows=TrashDeletionTest.PermissionEnvironment.class)
public class IntegrityFlowUiTest {
    private static ListView list(View v) {
        if (v instanceof ListView l) return l;
        if (v instanceof ViewGroup group) for(int i=0; i<group.getChildCount(); i++) {
            ListView l = list(group.getChildAt(i));
            if (l != null) return l;
        }
        return null;
    }

    private static void await(String what, BooleanSupplier condition) throws Exception {
        for (int i=0; i<300; i++) {
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS);
            if (condition.getAsBoolean()) return;
            Thread.sleep(10);
        }
        fail(what);
    }

    @Test public void oneSelectionRunsQuickCheckAndChangesToAnonymousWhenReadPermissionEnds() throws Exception {
        TrashDeletionTest.PermissionEnvironment.allowed = false;
        var f = new LibraryDatabaseTest();
        f.setup();
        var app = Shadows.shadowOf((Application)f.context);
        app.grantPermissions(Manifest.permission.READ_MEDIA_IMAGES);
        f.media("另外一张.jpg");
        var image = f.media("授权示例.png");
        f.db.getWritableDatabase().execSQL("UPDATE media SET uri='content://media/external_primary/images/media/55' WHERE id=?",
                new Object[]{image.id});
        f.db.setRating(image.id,4);
        var session = IntegritySession.get(f.context);
        try (var host = Robolectric.buildActivity(IntegrityActivity.class).setup()) {
            var a = host.get();
            var root = a.getWindow().getDecorView();
            var results = list(root);
            await("picker button", () -> SettingsLayoutTest.text(root,"选择图片")!=null);
            SettingsLayoutTest.text(root,"选择图片").performClick();
            var dialog = ShadowAlertDialog.getLatestAlertDialog();
            var choices = list(dialog.getWindow().getDecorView());
            await("bounded picker", () -> choices.getCount()==2);
            assertEquals(image.name, ((Choice)choices.getItemAtPosition(0)).label());
            choices.performItemClick(choices.getChildAt(0), 0, 0);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            await("picked", () -> SettingsLayoutTest.text(root, "已选 1 张")!=null);
            assertTrue(SettingsLayoutTest.text(root,"快速检查").performClick());
            await("choice", () -> SettingsLayoutTest.text(root, "快速检查").isSelected());
            SettingsLayoutTest.text(root, "开始检查").performClick();
            await("quick result", () -> session.progress().phase()==Phase.DONE && results.getCount()==3);
            assertEquals(1, session.progress().total());
            assertEquals(1, session.progress().pending());
            assertEquals(0, session.progress().files());
            assertEquals(image.name, ((Issue)results.getItemAtPosition(1)).title());
            results.performItemClick(results.getChildAt(1),1,0);
            await("single detail", () -> ShadowAlertDialog.getLatestAlertDialog()!=dialog
                    && ShadowAlertDialog.getLatestAlertDialog().isShowing());
            var detail=ShadowAlertDialog.getLatestAlertDialog();
            assertNotNull(SettingsLayoutTest.text(detail.getWindow().getDecorView(), "复查此项"));
            host.pause().stop();
            assertFalse(detail.isShowing());
            try (var reopened = Robolectric.buildActivity(IntegrityActivity.class).setup()) {
                var again = reopened.get().getWindow().getDecorView();
                await("scope preserved", () -> SettingsLayoutTest.text(again,"下次检查 · 快速 · 已选 1 张") != null);
                SettingsLayoutTest.text(again, "更改设置").performClick();
                await("selection preserved", () -> SettingsLayoutTest.text(again,"选择图片") != null);
                assertTrue(SettingsLayoutTest.text(again, "选择图片").isSelected());
                assertTrue(SettingsLayoutTest.text(again, "快速检查").isSelected());
            }
            app.denyPermissions(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED);
            host.restart().start().resume();
            await("new permission check", () -> session.progress().phase()==Phase.IDLE ||
                    results.getCount()==3 && ((Issue)results.getItemAtPosition(1)).state()==State.BLOCKED);
            assertNull(SettingsLayoutTest.text(root, image.name));
            assertEquals("PENDING", f.state(image.id));
            assertEquals(4, f.db.getMedia(image.id).rating);
        } finally {
            session.invalidate();
            f.close();
        }
    }

    @Test public void filteredSelectionSurvivesRecreationWhileItsPageIsBeingRead() throws Exception {
        var f=new LibraryDatabaseTest();
        f.setup();
        var session=IntegritySession.get(f.context);
        try (var host=Robolectric.buildActivity(IntegrityActivity.class).setup()) {
            long id=f.media("retain.png").id;
            f.db.setRating(id,4);
            f.db.getWritableDatabase().execSQL("INSERT INTO albums(name,cover_media_id) VALUES('无关',99999)");
            var root=host.get().getWindow().getDecorView();
            var results=list(root);
            session.start(Scope.all(),false);
            await("two findings",()->session.progress().phase()==Phase.DONE && results.getCount()==4);
            click(root,"筛选");
            var filter=ShadowAlertDialog.getLatestAlertDialog();
            click(filter.getWindow().getDecorView(),"待保存");
            filter.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            await("pending only",()->results.getCount()==3 && ((Issue)results.getItemAtPosition(1)).id()==id);
            results.getOnItemLongClickListener().onItemLongClick(results,results.getChildAt(1),1,0);
            // Request a new page, detach the original screen before it can be published.
            session.refresh();
            host.recreate();
            var restored=host.get().getWindow().getDecorView();
            var list=list(restored);
            await("filtered selection",()->list.getCount()==3 &&
                    SettingsLayoutTest.text(restored,"核对已选 1")!=null);
            assertNotNull(SettingsLayoutTest.text(restored,"已筛选"));
            assertEquals(id,((Issue)list.getItemAtPosition(1)).id());
            assertEquals(2,session.progress().issues());
        } finally {
            session.invalidate();
            f.close();
        }
    }

    @Test public void selectedReviewVisitsOnlyNamedTargetsAndRequiresManualNavigation() throws Exception {
        var f = new LibraryDatabaseTest();
        f.setup();
        for (int i=0; i<102; i++) f.db.setRating(f.media("差分" + i + ".png").id, 3);
        var session=IntegritySession.get(f.context);
        try (var host=Robolectric.buildActivity(IntegrityActivity.class).setup()) {
            var root=host.get().getWindow().getDecorView();
            var results=list(root);
            session.start(Scope.all(), false);
            await("100 results with header and footer",
                    () -> session.progress().phase()==Phase.DONE && results.getCount()==102);
            Issue first=(Issue)results.getItemAtPosition(1);
            results.getOnItemLongClickListener().onItemLongClick(results, results.getChildAt(1),1,0);
            // Footer views host controls but cannot be selected by ListView.setSelection().
            View footer = results.getAdapter().getView(results.getCount()-1, null, results);
            assertNotNull(SettingsLayoutTest.text(footer, "下一页"));
            assertTrue(SettingsLayoutTest.text(footer,"下一页").performClick());
            await("two results with header and footer", () -> results.getCount()==4);
            Issue last=(Issue)results.getItemAtPosition(2);
            assertNotEquals(first.id(),last.id());
            results.performItemClick(results.getChildAt(2),2,0);
            await("explicit scope", () -> SettingsLayoutTest.text(root,"核对已选 2") != null);
            SettingsLayoutTest.text(root,"核对已选 2").performClick();
            await("queue opens", () -> ShadowAlertDialog.getLatestAlertDialog()!=null
                    && ShadowAlertDialog.getLatestAlertDialog().isShowing());
            var panel=ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView();
            assertNotNull(SettingsLayoutTest.text(panel,"已选 1 / 2"));
            assertNotNull(SettingsLayoutTest.text(panel,first.title()));
            assertNull(SettingsLayoutTest.text(panel,"处理此项"));
            SettingsLayoutTest.text(panel,"跳过").performClick();
            await("only second selected item", () -> SettingsLayoutTest.text(panel,last.title())!=null);
            assertFalse(SettingsLayoutTest.text(panel,"下一项").isEnabled());
            SettingsLayoutTest.text(panel,"上一项").performClick();
            await("back", () -> SettingsLayoutTest.text(panel,first.title())!=null);
            assertEquals("PENDING", f.state(first.id()));
            assertEquals("PENDING", f.state(last.id()));
            assertEquals(102, session.progress().pending());
        } finally {
            session.invalidate();
            f.close();
        }
    }

    private static void click(View root, String text) {
        var view=SettingsLayoutTest.text(root,text);
        assertNotNull(text,view);
        assertTrue(text,view.isEnabled() && view.performClick());
    }

    private static void conflict(LibraryDatabaseTest f,String name) throws Exception {
        var m=f.media(name+".png");
        f.db.getWritableDatabase().execSQL("UPDATE media SET date_modified=? WHERE id=?",
                new Object[]{new File(m.path).lastModified(),m.id});
        f.db.setRating(m.id,2);
        Files.write(new File(f.directory,name+".xmp").toPath(),XmpCodec.write(null,Set.of("星空"),5,true));
    }

    @Test public void externallyRestoredPhotoStaysOnScreenUntilReturnAndOnlyItLeavesSelection() throws Exception {
        var f=new LibraryDatabaseTest();
        f.setup();
        var session=IntegritySession.get(f.context);
        try (var host=Robolectric.buildActivity(IntegrityActivity.class).setup()) {
            var m=f.media("fixed.png");
            f.db.getWritableDatabase().execSQL("UPDATE media SET date_modified=? WHERE id=?",
                    new Object[]{new File(m.path).lastModified(),m.id});
            f.db.setRating(m.id,3);
            assertTrue(new SidecarManager(f.context,f.db).exportById(m.id));
            File side=new File(f.directory,"fixed.xmp");
            byte[] saved=Files.readAllBytes(side.toPath());
            Files.delete(side.toPath());
            conflict(f,"other");
            var root=host.get().getWindow().getDecorView();
            var results=list(root);
            session.start(Scope.all(),true);
            await("two findings",()->session.progress().phase()==Phase.DONE && results.getCount()==4);
            int focus=((Issue)results.getItemAtPosition(1)).id()==m.id ? 1 : 2;
            results.getOnItemLongClickListener().onItemLongClick(results,results.getChildAt(focus),focus,0);
            results.performItemClick(results.getChildAt(3-focus),3-focus,0);
            click(root,"核对已选 2");
            await("explicit detail",()->ShadowAlertDialog.getLatestAlertDialog()!=null
                    && ShadowAlertDialog.getLatestAlertDialog().isShowing());
            var panel=ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView();
            Files.write(side.toPath(),saved);
            var button=SettingsLayoutTest.text(panel,"复查此项");
            assertNotNull(button);
            button.performClick();
            button.performClick();
            await("one resolved",()->SettingsLayoutTest.text(panel,"已解决 · 已从清单移除")!=null);
            assertNull(SettingsLayoutTest.text(panel,"other.png"));
            assertNull(SettingsLayoutTest.text(panel,"处理此项"));
            assertEquals(1,session.progress().issues());
            assertArrayEquals(saved,Files.readAllBytes(side.toPath()));
            click(panel,"返回清单");
            await("keep other selection",()->results.getCount()==3 && SettingsLayoutTest.text(root,"核对已选 1")!=null);
            assertEquals("other.png",((Issue)results.getItemAtPosition(1)).title());
        } finally { session.invalidate(); f.close(); }
    }

    @Test public void resolvingTheFirstSelectionKeepsTheSecondPageAndRequiresAnotherDecision() throws Exception {
        var f=new LibraryDatabaseTest();
        f.setup();
        var session=IntegritySession.get(f.context);
        try (var host=Robolectric.buildActivity(IntegrityActivity.class).setup()) {
            for (int i=0;i<102;i++) conflict(f,"绘图"+i);
            var root=host.get().getWindow().getDecorView();
            var results=list(root);
            session.start(Scope.all(),true);
            await("100 findings", () -> session.progress().phase()==Phase.DONE && results.getCount()==102);
            Issue first=(Issue)results.getItemAtPosition(1);
            results.getOnItemLongClickListener().onItemLongClick(results,results.getChildAt(1),1,0);
            click(results.getAdapter().getView(results.getCount()-1,null,results),"下一页");
            await("two left on page two", () -> results.getCount()==4);
            Issue last=(Issue)results.getItemAtPosition(2);
            results.performItemClick(results.getChildAt(2),2,0);
            click(root,"核对已选 2");
            await("first comparison", () -> ShadowAlertDialog.getLatestAlertDialog()!=null
                    && ShadowAlertDialog.getLatestAlertDialog().isShowing());
            var dialog=ShadowAlertDialog.getLatestAlertDialog();
            var panel=dialog.getWindow().getDecorView();
            assertNotNull(SettingsLayoutTest.text(panel,first.title()));
            click(panel,"处理此项");
            click(panel,"合并保留");
            click(panel,"确认合并保留");
            await("first write verified", () -> session.progress().issues()==101);
            await("second selection stays open after merge", () -> dialog.isShowing()
                    && SettingsLayoutTest.text(panel,last.title())!=null);
            assertNull(SettingsLayoutTest.text(panel,"确认合并保留"));
            assertEquals(5,f.db.getMedia(first.id()).rating);
            assertEquals(2,f.db.getMedia(last.id()).rating);
            click(panel,"跳过");
            await("finished", () -> SettingsLayoutTest.text(panel,"已解决 1")!=null);
            assertNotNull(SettingsLayoutTest.text(panel,"跳过 1"));
            assertNotNull(SettingsLayoutTest.text(panel,"失败 0"));
            assertNotNull(SettingsLayoutTest.text(panel,"未处理 0"));
            click(panel,"返回清单");
            await("only skipped entry remains selected", () -> results.getCount()==3
                    && SettingsLayoutTest.text(root,"核对已选 1")!=null);
            assertEquals(last.id(),((Issue)results.getItemAtPosition(1)).id());
            assertEquals(101,session.progress().issues());
        } finally {
            session.invalidate();
            f.close();
        }
    }

    @Test public void changedEvidenceAndResumeRequireFreshConfirmationOnExactlyTheCurrentItem() throws Exception {
        var f=new LibraryDatabaseTest();
        f.setup();
        var session=IntegritySession.get(f.context);
        try (var host=Robolectric.buildActivity(IntegrityActivity.class).setup()) {
            conflict(f,"初版");
            conflict(f,"第二版");
            var root=host.get().getWindow().getDecorView();
            var results=list(root);
            session.start(Scope.all(),true);
            await("both eligible", () -> session.progress().phase()==Phase.DONE && results.getCount()==4);
            Issue first=(Issue)results.getItemAtPosition(1);
            Issue last=(Issue)results.getItemAtPosition(2);
            results.getOnItemLongClickListener().onItemLongClick(results,results.getChildAt(1),1,0);
            results.performItemClick(results.getChildAt(2),2,0);
            click(root,"核对已选 2");
            await("review appears", () -> ShadowAlertDialog.getLatestAlertDialog()!=null
                    && ShadowAlertDialog.getLatestAlertDialog().isShowing());
            var dialog=ShadowAlertDialog.getLatestAlertDialog();
            var panel=dialog.getWindow().getDecorView();
            click(panel,"跳过");
            await("second item", () -> SettingsLayoutTest.text(panel,last.title())!=null);
            click(panel,"处理此项");
            click(panel,"用外部");
            var side=new File(f.directory,last.title().replace(".png",".xmp")).toPath();
            Files.write(side,XmpCodec.write(null,Set.of("新内容"),4,false));
            click(panel,"确认用外部");
            await("changed bytes re-read", () -> SettingsLayoutTest.text(panel,"新内容")!=null);
            assertNotNull(SettingsLayoutTest.text(panel,last.title()));
            assertNotNull(SettingsLayoutTest.text(panel,"已选 2 / 2"));
            assertNull(SettingsLayoutTest.text(panel,"确认用外部"));
            assertEquals(2,f.db.getMedia(last.id()).rating);
            click(panel,"处理此项");
            click(panel,"用外部");
            assertNotNull(SettingsLayoutTest.text(panel,"确认用外部"));
            host.pause().stop();
            assertFalse(dialog.isShowing());
            Files.write(side,XmpCodec.write(null,Set.of("切回后"),3,false));
            host.restart().start().resume();
            await("new review in foreground", () -> ShadowAlertDialog.getLatestAlertDialog()!=dialog
                    && ShadowAlertDialog.getLatestAlertDialog().isShowing());
            var reopened=ShadowAlertDialog.getLatestAlertDialog();
            var fresh=reopened.getWindow().getDecorView();
            await("fresh data after resume", () -> SettingsLayoutTest.text(fresh,"切回后")!=null);
            assertNotNull(SettingsLayoutTest.text(fresh,"已选 2 / 2"));
            assertNull(SettingsLayoutTest.text(fresh,"确认用外部"));
            assertEquals(2,f.db.getMedia(last.id()).rating);
            click(fresh,"处理此项");
            click(fresh,"用外部");
            click(fresh,"确认用外部");
            await("resolved after fresh approval", () -> SettingsLayoutTest.text(fresh,"已解决 1")!=null);
            assertEquals(3,f.db.getMedia(last.id()).rating);
            assertEquals(2,f.db.getMedia(first.id()).rating);
            assertNotNull(SettingsLayoutTest.text(fresh,"跳过 1"));
            assertNotNull(SettingsLayoutTest.text(fresh,"失败 0"));
            assertEquals(1,session.progress().issues());
        } finally {
            session.invalidate();
            f.close();
        }
    }

    @Test public void navigateOnlyAfterRevalidationAndNeverFallBackToWholeLibrary() throws Exception {
        var f=new LibraryDatabaseTest();
        f.setup();
        var image=f.media("仅查看这一张.png");
        f.db.setRating(image.id,4);
        var session=IntegritySession.get(f.context);
        try (var host=Robolectric.buildActivity(IntegrityActivity.class).setup()) {
            var results=list(host.get().getWindow().getDecorView());
            var shadow=Shadows.shadowOf(host.get());
            session.start(Scope.all(),false);
            await("single pending", () -> session.progress().phase()==Phase.DONE && results.getCount()==3);
            for (String label : java.util.List.of("查看图片","定位目录","访问失效")) {
                AlertDialog previous=ShadowAlertDialog.getLatestAlertDialog();
                results.performItemClick(results.getChildAt(1),1,0);
                await("read latest issue", () -> ShadowAlertDialog.getLatestAlertDialog()!=previous
                        && ShadowAlertDialog.getLatestAlertDialog().isShowing());
                var dialog=ShadowAlertDialog.getLatestAlertDialog();
                var panel=dialog.getWindow().getDecorView();
                boolean expired=label.equals("访问失效");
                if (expired) f.db.getWritableDatabase().execSQL("UPDATE media SET offline=1 WHERE id=?",
                        new Object[]{image.id});
                assertTrue(SettingsLayoutTest.text(panel,expired ? "查看图片" : label).performClick());
                await("leave details", () -> !dialog.isShowing());
                var launch=shadow.getNextStartedActivity();
                if (expired) {
                    assertNull(launch);
                    continue;
                }
                assertNotNull(launch);
                assertTrue(launch.getBooleanExtra(IntegrityReviewUi.FROM_REVIEW,false));
                BaseGalleryActivity destination=label.equals("查看图片")
                        ? Robolectric.buildActivity(ViewerActivity.class,launch).get()
                        : Robolectric.buildActivity(GalleryActivity.class,launch).get();
                assertFalse(destination.allowsAutoScan());
                destination.setIntent(new android.content.Intent(launch).putExtra(IntegrityReviewUi.FROM_REVIEW,false));
                assertTrue(destination.allowsAutoScan());
                if (label.equals("查看图片")) {
                    assertEquals(ViewerActivity.class.getName(),launch.getComponent().getClassName());
                    assertArrayEquals(new long[]{image.id},launch.getLongArrayExtra("ids"));
                    assertTrue(launch.getBooleanExtra("readOnlyReview",false));
                    assertFalse(launch.hasExtra("query"));
                } else {
                    assertEquals(GalleryActivity.class.getName(),launch.getComponent().getClassName());
                    assertEquals("folder", launch.getStringExtra("mode"));
                    assertEquals("primary|Test",launch.getStringExtra("folderPath"));
                    assertFalse(launch.getBooleanExtra(GalleryActivity.NESTED_FOLDER,true));
                }
            }
        } finally {
            session.invalidate();
            f.close();
        }
    }

    @Test public void unpairedSearchRequiresAnExplicitFolderAndIsResetWhenScopeWidens() throws Exception {
        var f = new LibraryDatabaseTest();
        f.setup();
        f.media("选择范围.jpg");
        var session=IntegritySession.get(f.context);
        try (var host=Robolectric.buildActivity(IntegrityActivity.class).setup()) {
            var root=host.get().getWindow().getDecorView();
            String orphan="检查目录内未配对 XMP";
            await("deep option", () -> SettingsLayoutTest.text(root,"深度检查")!=null);
            SettingsLayoutTest.text(root,"深度检查").performClick();
            await("active", () -> SettingsLayoutTest.text(root,"深度检查").isSelected());
            assertNull(SettingsLayoutTest.text(root,orphan));
            SettingsLayoutTest.text(root,"文件夹").performClick();
            var folders=list(ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView());
            await("folder", () -> folders.getCount()>0);
            folders.performItemClick(folders.getChildAt(0),0,0);
            await("folder-only choice", () -> SettingsLayoutTest.text(root,orphan)!=null);
            var toggle=(android.widget.CheckBox)SettingsLayoutTest.text(root,orphan);
            assertFalse(toggle.isChecked());
            toggle.performClick();
            await("explicit opt in", () -> SettingsLayoutTest.text(root,orphan) instanceof android.widget.CheckBox b && b.isChecked());
            SettingsLayoutTest.text(root,"包含子目录").performClick();
            await("no discovery on subtrees", () -> SettingsLayoutTest.text(root,orphan)==null);
            SettingsLayoutTest.text(root,"包含子目录").performClick();
            await("scope change resets", () -> SettingsLayoutTest.text(root,orphan) instanceof android.widget.CheckBox b && !b.isChecked());
            SettingsLayoutTest.text(root,"快速检查").performClick();
            await("no disk access", () -> SettingsLayoutTest.text(root,orphan)==null);
            assertFalse(session.progress().active());
        } finally {
            session.invalidate();
            f.close();
        }
    }
}
