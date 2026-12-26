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
}
