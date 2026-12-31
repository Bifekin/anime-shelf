package com.animeshelf.app;

import android.content.Context;
import android.os.Looper;
import android.widget.Toast;
import java.time.Duration;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowToast;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk={29,34})
public class TaskFeedbackTest {
    private final Context app=RuntimeEnvironment.getApplication();
    private org.robolectric.android.controller.ActivityController<android.app.Activity> host;

    @org.junit.Before public void showApp(){
        host=org.robolectric.Robolectric.buildActivity(android.app.Activity.class).setup().visible();
    }

    @org.junit.After public void closeApp(){host.close();}

    @Test public void fastResultsCancelTheirOwnProgressAndReceiveAFullDisplayWindow(){
        TaskFeedback.started(app,"move","正在移动");
        Toast progress=ShadowToast.getLatestToast();
        advance(300);
        TaskFeedback.finished(app,"move","移动成功");
        assertTrue(Shadows.shadowOf(progress).isCancelled());
        Toast firstResult=ShadowToast.getLatestToast();
        assertEquals("移动成功",ShadowToast.getTextOfLatestToast());

        TaskFeedback.started(app,"copy","正在复制");
        TaskFeedback.finished(app,"copy","复制成功");
        advance(1999);
        assertSame(firstResult,ShadowToast.getLatestToast());
        assertFalse(Shadows.shadowOf(firstResult).isCancelled());
        advance(1);
        assertEquals("复制成功",ShadowToast.getTextOfLatestToast());
        assertFalse(ShadowToast.showedToast("正在复制"));
    }

    @Test public void anotherTasksCompletionDoesNotCancelTheCurrentProgress(){
        TaskFeedback.started(app,"save","正在保存元数据");
        Toast progress=ShadowToast.getLatestToast();
        TaskFeedback.finished(app,"rename","重命名成功");
        advance(1999);
        assertSame(progress,ShadowToast.getLatestToast());
        assertFalse(Shadows.shadowOf(progress).isCancelled());
        advance(1);
        assertEquals("重命名成功",ShadowToast.getTextOfLatestToast());
    }

    @Test public void stoppingAQueuedFileJobCannotBeUndoneByItsPendingStart()throws Exception{
        new ActivitySmokeTest().setup();
        AppDatabase library=AppDatabase.get(app);
        Models.MediaItem image=new Models.MediaItem();
        image.name="queued.png";image.uri="content://file-job/queued";
        long id=library.upsertMedia(image);
        FileJobs jobs=FileJobs.get(app);
        String task=jobs.create("TRASH",java.util.List.of(id),null);
        jobs.cancel(task);
        java.util.concurrent.CountDownLatch release=new java.util.concurrent.CountDownLatch(1);
        FileJobService.controlWorker.submit(()->{
            try{release.await();}catch(InterruptedException error){Thread.currentThread().interrupt();}
        });
        var controller=org.robolectric.Robolectric.buildService(FileJobService.class).create();
        try{
            FileJobService service=controller.get();
            service.onStartCommand(new android.content.Intent(app,FileJobService.class).putExtra("task",task),0,1);
            assertTrue(jobs.running(task));
            assertTrue(jobs.isWorking());
            assertFalse(jobs.deleteTask(task));
            FileJobService.cancelAsync(app,task,error->assertNull(error));
            assertTrue(jobs.stopRequested(task));
            var workerFinished=service.worker.submit(()->{});
            release.countDown();
            workerFinished.get(15,java.util.concurrent.TimeUnit.SECONDS);
            FileJobService.controlWorker.submit(()->{}).get(15,java.util.concurrent.TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();

            assertFalse(jobs.running(task));
            assertEquals("PAUSED",jobs.summary(task).status);
            assertEquals("PENDING",jobs.items(task).get(0).status);
            assertEquals(0,library.mediaState(id));
        }finally{
            release.countDown();
            controller.destroy();
        }
    }

    private void advance(long millis){
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis));
    }
}
