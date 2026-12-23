package com.animeshelf.app;

import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.net.Uri;
import android.os.Looper;

import java.io.File;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowDialog;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,shadows={Feedback38Test.FolderEnvironment.class,GalleryScanUiTest.MediaState.class})
public class SettingsTransferTest {
    private final Migration58Test fixture=new Migration58Test();

    @Before public void setup()throws Exception{fixture.setup();}

    private static void finishWorker()throws Exception{
        TaskUi.worker.submit(()->{}).get(20,TimeUnit.SECONDS);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }

    @Test public void rotationRebindsTheSameCancelledRestoreWithoutReplayingIt()throws Exception{
        File archive=fixture.archive("retained");
        fixture.f.db.setRating(fixture.item.id,4);
        try(var host=Robolectric.buildActivity(ToolsActivity.class).setup()){
            ToolsActivity a=host.get();
            a.backupHome();
            SettingsLayoutTest.settle();
            SettingsTransfer transfer=(SettingsTransfer)a.onRetainNonConfigurationInstance();
            CountDownLatch gate=new CountDownLatch(1);
            TaskUi.worker.submit(()->gate.await(20,TimeUnit.SECONDS));
            try{
                transfer.restore(a,Uri.fromFile(archive),false);
                ProgressDialog old=(ProgressDialog)ShadowDialog.getLatestDialog();
                assertTrue(old.isShowing());
                old.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
                assertFalse(old.getButton(AlertDialog.BUTTON_NEGATIVE).isEnabled());
                host.recreate();
                assertNotSame(a,host.get());
                assertSame(transfer,host.get().onRetainNonConfigurationInstance());
                assertTrue(transfer.busy());
                assertFalse(old.isShowing());
                ProgressDialog next=(ProgressDialog)ShadowDialog.getLatestDialog();
                assertNotSame(old,next);
                assertTrue(next.isShowing());
                assertFalse(next.getButton(AlertDialog.BUTTON_NEGATIVE).isEnabled());
            }finally{gate.countDown();}
            finishWorker();
            assertFalse(transfer.busy());
            assertEquals(4,fixture.f.db.getMedia(fixture.item.id).rating);
            ShadowDialog.getLatestDialog().dismiss();
        }
    }

    @Test public void exportCompletedWhileDetachedIsReportedExactlyOnce()throws Exception{
        File zip=new File(fixture.f.dir,"settings-output.zip");
        File duplicate=new File(fixture.f.dir,"duplicate.zip");
        try(var host=Robolectric.buildActivity(ToolsActivity.class).setup()){
            ToolsActivity a=host.get();
            SettingsTransfer transfer=(SettingsTransfer)a.onRetainNonConfigurationInstance();
            LibraryBackup.Options options=new LibraryBackup.Options(false,false,false);
            transfer.export(a,Uri.fromFile(zip),options);
            transfer.export(a,Uri.fromFile(duplicate),options);
            transfer.detach();
            finishWorker();
            assertTrue(zip.length()>0);
            assertFalse(duplicate.exists());
            assertTrue(transfer.busy());
            transfer.attach(a);
            assertFalse(transfer.busy());
            var result=ShadowDialog.getLatestDialog();
            assertTrue(result.isShowing());
            result.dismiss();
            transfer.detach();
            transfer.attach(a);
            assertFalse(ShadowDialog.getLatestDialog().isShowing());
        }
    }
}
