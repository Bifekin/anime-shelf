package com.animeshelf.app;

import android.Manifest;
import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.ProgressDialog;
import android.content.Intent;
import android.os.Looper;
import android.view.View;
import com.animeshelf.app.imagesearch.ImageSearchService;
import java.nio.file.Files;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowToast;
import org.robolectric.util.ReflectionHelpers;
import static org.robolectric.util.ReflectionHelpers.ClassParameter.from;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk={29,34})
public class FeedbackRoutingTest {
    private final GalleryApplication app=(GalleryApplication)RuntimeEnvironment.getApplication();
    private final NotificationManager notices=app.getSystemService(NotificationManager.class);
    private static final String CHANNEL="feedback_test";
    private static final int RESULT=301;

    @Before public void setup(){
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS);
        notices.createNotificationChannel(new NotificationChannel(CHANNEL,"任务",NotificationManager.IMPORTANCE_LOW));
        ShadowToast.reset();
    }

    private static void advance(long ms){
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms));
    }

    private Notification notice(String task,String text){
        Intent intent=new Intent(app,FileJobsActivity.class).setIdentifier(task).putExtra("task",task);
        return new Notification.Builder(app,CHANNEL).setSmallIcon(android.R.drawable.ic_menu_gallery)
                .setContentText(text).setOnlyAlertOnce(true)
                .setContentIntent(PendingIntent.getActivity(app,RESULT,intent,PendingIntent.FLAG_IMMUTABLE)).build();
    }

    private void finish(String task,String text,boolean review){
        TaskFeedback.result(app,"run-"+task,task,RESULT,text,notice(task,text),review);
    }

    private boolean notified(String task){
        return Arrays.stream(notices.getActiveNotifications()).anyMatch(n->n.getId()==RESULT&&task.equals(n.getTag()));
    }

    @Test public void hintsCollapseWhileVisibleWithoutMaskingDifferentErrors(){
        Ui.toast(app,"请先选择图片");
        Ui.toast(app,"请先选择图片");
        TaskFeedback.toast(app,"请先选择图片");
        assertEquals(1,ShadowToast.shownToastCount());
        Ui.toast(app,"无读取权限");
        assertEquals("无读取权限",ShadowToast.getTextOfLatestToast());
        advance(2001);
        Ui.toast(app,"无读取权限");
        assertEquals(3,ShadowToast.shownToastCount());
    }

    @Test public void foregroundResultIsNotAnnouncedAgainAfterRecreationOrBackground(){
        try(var screen=Robolectric.buildActivity(Activity.class).setup().visible()){
            finish("A","移动成功",false);
            finish("A","移动成功",false);
            assertEquals(1,ShadowToast.shownToastCount());
            assertFalse(notified("A"));
            screen.recreate();
            advance(2200);
            finish("A","移动成功",false);
            screen.pause().stop();
            finish("A","移动成功",false);
            assertFalse(notified("A"));
            assertEquals(1,ShadowToast.shownToastCount());
        }
    }

    @Test public void pausedTransitionWaitsForTheNextWindowOrRealBackground(){
        try(var screen=Robolectric.buildActivity(Activity.class).setup().visible()){
            screen.pause();
            finish("A","复制成功",false);
            assertFalse(notified("A"));
            assertNull(ShadowToast.getTextOfLatestToast());
            screen.resume();
            assertEquals("复制成功",ShadowToast.getTextOfLatestToast());
            finish("B","移动成功",false);
            screen.pause().stop();
            assertFalse(notified("A"));
            assertTrue(notified("B"));
            screen.restart().resume();
            advance(4000);
            assertEquals(1,ShadowToast.shownToastCount());
        }
    }

    @Test public void backgroundTasksKeepIndependentReceiptsAndOnlyRetryClearsItsOwn(){
        finish("A","部分完成",true);
        finish("B","部分完成",true);
        finish("A","部分完成",true);
        assertEquals(2,notices.getActiveNotifications().length);
        assertTrue(notified("A")&&notified("B"));
        assertNull(ShadowToast.getTextOfLatestToast());
        try(var screen=Robolectric.buildActivity(Activity.class).setup().visible()){
            TaskFeedback.retry(app,"A",RESULT);
            assertFalse(notified("A"));
            assertTrue(notified("B"));
            finish("A","部分完成",true);
            var root=screen.get().findViewById(android.R.id.content);
            assertNotNull(ActivitySmokeTest.text(root,"部分完成"));
            assertNotNull(ActivitySmokeTest.text(root,"查看"));
            assertFalse(notified("A"));
            assertNull(ShadowToast.getTextOfLatestToast());
        }
    }

    @Test public void blockedNotificationsDeliverOnceWhenResumed(){
        Shadows.shadowOf(notices).setNotificationsEnabled(false);
        finish("A","元数据已保存",false);
        finish("A","元数据已保存",false);
        assertFalse(notified("A"));
        assertNull(ShadowToast.getTextOfLatestToast());
        try(var screen=Robolectric.buildActivity(Activity.class).setup().visible()){
            assertEquals("元数据已保存",ShadowToast.getTextOfLatestToast());
            screen.pause().resume();
            advance(3000);
            assertEquals(1,ShadowToast.shownToastCount());
        }
    }

    @Test @Config(sdk=34) public void deniedNotificationPermissionDoesNotSwallowFailures(){
        Shadows.shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS);
        finish("A","保存失败",true);
        assertFalse(notified("A"));
        assertNull(ShadowToast.getTextOfLatestToast());
        try(var screen=Robolectric.buildActivity(Activity.class).setup().visible()){
            assertNotNull(ActivitySmokeTest.text(screen.get().findViewById(android.R.id.content),"保存失败"));
        }
    }

    @Test public void backgroundNeverReplaysProgressAndLargeBurstsKeepTheErrorAction(){
        Shadows.shadowOf(notices).setNotificationsEnabled(false);
        TaskFeedback.started(app,"A","正在准备");
        finish("A","文件任务失败",true);
        for(int n=0;n<12;n++)finish("other-"+n,"完成 "+n,false);
        assertNull(ShadowToast.getLatestToast());
        try(var screen=Robolectric.buildActivity(Activity.class).setup().visible()){
            var a=screen.get();
            assertNotNull(ActivitySmokeTest.text(a.findViewById(android.R.id.content),"文件任务失败"));
            assertNull(ShadowToast.getLatestToast());
            advance(26000);
            assertFalse(ShadowToast.showedToast("正在准备"));
            assertEquals(8,ShadowToast.shownToastCount());
            assertTrue(ShadowToast.getTextOfLatestToast().contains("另有 5 项任务"));
        }
    }

    @Test public void ordinaryConfirmationDoesNotCoverUndoAndCoalescesWhileWaiting(){
        try(var screen=Robolectric.buildActivity(Activity.class).setup().visible()){
            var a=screen.get();
            ActionSnackbar.showUndo(a,"已忽略",()->{});
            TaskFeedback.confirmation(a,"已收藏 3 张");
            TaskFeedback.confirmation(a,"已收藏 3 张");
            advance(4900);
            assertNull(ShadowToast.getLatestToast());
            assertTrue(ActionSnackbar.active(a));
            advance(3000);
            assertEquals(1,ShadowToast.shownToastCount());
            assertEquals("已收藏 3 张",ShadowToast.getTextOfLatestToast());
        }
    }

    @Test public void visibleDetailConsumesOnlyItsOwnTask(){
        try(var screen=Robolectric.buildActivity(DetailActivity.class).setup().visible()){
            finish("A","移动成功",false);
            assertNull(ShadowToast.getTextOfLatestToast());
            finish("B","移动成功",false);
            assertEquals(1,ShadowToast.shownToastCount());
            assertFalse(notified("A")||notified("B"));
        }
    }

    public static final class DetailActivity extends Activity implements TaskFeedback.Detail {
        private boolean ready;
        @Override protected void onResume(){super.onResume();ready=true;}
        @Override protected void onPause(){ready=false;super.onPause();}
        public boolean showingTask(String tag,boolean needsReview){return ready&&("A".equals(tag)||"42".equals(tag));}
        @Override public android.content.ComponentName startForegroundService(Intent request){
            throw new SecurityException("缺少权限");
        }
    }

    @Test public void detailIsReadyBeforeDeferredResultsAreRouted(){
        try(var screen=Robolectric.buildActivity(DetailActivity.class).setup().visible()){
            screen.pause();
            finish("A","移动成功",false);
            screen.resume();
            advance(2200);
            assertNull(ShadowToast.getLatestToast());
            assertFalse(notified("A"));
        }
    }

    @Test public void undoDoesNotMakeTheVisibleTaskReplayAsABackgroundNotification(){
        try(var screen=Robolectric.buildActivity(DetailActivity.class).setup().visible()){
            var undo=ActionSnackbar.showUndo(screen.get(),"已忽略",()->{});
            finish("A","移动成功",false);
            finish("B","复制失败",true);
            assertTrue(undo.isShown());
            assertNull(ShadowToast.getLatestToast());
            screen.pause().stop();
            assertFalse(notified("A"));
            assertTrue(notified("B"));
        }
    }

    @Test public void refusedRetryIsNotConsumedByThePreviousTaskDetail(){
        try(var screen=Robolectric.buildActivity(DetailActivity.class).setup().visible()){
            MetadataWriteService.start(screen.get(),42,true);
            assertTrue(String.valueOf(ShadowToast.getTextOfLatestToast()).contains("还原未启动"));
            FileWorkUi.restart(screen.get(),"A",false);
            assertTrue(String.valueOf(ShadowToast.getTextOfLatestToast()).contains("重试未启动"));
            assertEquals(0,notices.getActiveNotifications().length);
        }
    }

    @Test public void undoKeepsItsFullWindowWhenTaskFinishesAndErrorRemainsReachable(){
        try(var screen=Robolectric.buildActivity(Activity.class).setup().visible()){
            Activity a=screen.get();
            View root=a.findViewById(android.R.id.content);
            int[] calls={0};
            View undo=ActionSnackbar.showUndo(a,"已忽略",()->calls[0]++);
            finish("A","保存失败",true);
            finish("B","复制成功",false);
            advance(ActionSnackbar.DEFAULT_DURATION_MS-1);
            assertTrue(undo.isShown());
            assertNull(ActivitySmokeTest.text(root,"保存失败"));
            assertNull(ShadowToast.getTextOfLatestToast());
            assertTrue(ActivitySmokeTest.text(undo,a.getString(R.string.action_undo)).performClick());
            advance(1);
            assertEquals(1,calls[0]);
            assertNotNull(ActivitySmokeTest.text(root,"保存失败"));
            assertTrue(ActivitySmokeTest.text(root,"查看").performClick());
            advance(1);
            assertEquals("A",Shadows.shadowOf(app).getNextStartedActivity().getStringExtra("task"));
            assertEquals("复制成功",ShadowToast.getTextOfLatestToast());
        }
    }

    @Test public void expiredUndoDoesNotDelayOrDropAnUnrelatedResult(){
        try(var screen=Robolectric.buildActivity(Activity.class).setup().visible()){
            var a=screen.get();
            ActionSnackbar.show(a,"已忽略","撤销",3000,()->fail("expired undo ran"));
            advance(1200);
            finish("A","完成",false);
            advance(1799);
            assertTrue(ActionSnackbar.active(a));
            assertNull(ShadowToast.getLatestToast());
            advance(1);
            assertFalse(ActionSnackbar.active(a));
            assertEquals("完成",ShadowToast.getTextOfLatestToast());
        }
    }

    @Test public void progressRateIsPerRunAndNeverLimitsResults(){
        var a=new TaskFeedback.Updates();
        var b=new TaskFeedback.Updates();
        assertTrue(a.due("1"));
        for(int i=2;i<200;i++)assertFalse(a.due(Integer.toString(i)));
        assertTrue(b.due("1"));
        advance(750);
        assertFalse(a.due("1"));
        assertTrue(a.due("200"));
        finish("A","已取消",true);
        assertTrue(notified("A"));
    }

    @Test @Config(sdk=34) public void serviceProgressStaysInPlaceWithOriginalDestinationsAndPauseControls(){
        var scan=Robolectric.buildService(ScanService.class).create();
        var files=Robolectric.buildService(FileJobService.class).create();
        var metadata=Robolectric.buildService(MetadataWriteService.class).create();
        var assist=Robolectric.buildService(AssistScanService.class).create();
        var index=Robolectric.buildService(ImageSearchService.class).create();
        try{
            for(String text:java.util.List.of("准备","处理 50 / 100")){
                var message=from(String.class,text);
                var ongoing=from(boolean.class,true);
                checkProgress(18,MainActivity.class,ScanService.class,
                        ReflectionHelpers.callInstanceMethod(scan.get(),"progressNotice",message));
                checkProgress(29,FileJobsActivity.class,null,
                        ReflectionHelpers.callInstanceMethod(files.get(),"ordinaryNotification",from(String.class,"task"),message));
                checkProgress(41,MetadataStatusActivity.class,MetadataWriteService.class,
                        ReflectionHelpers.callInstanceMethod(metadata.get(),"notification",message));
                checkProgress(187,ModelTasksActivity.class,null,
                        ReflectionHelpers.callInstanceMethod(assist.get(),"notice",message,ongoing));
                checkProgress(190,ModelTasksActivity.class,null,
                        ReflectionHelpers.callInstanceMethod(index.get(),"notification",message,ongoing));
                assertEquals(5,notices.getActiveNotifications().length);
                for(var n:notices.getActiveNotifications())
                    assertEquals(text,n.getNotification().extras.getCharSequence(Notification.EXTRA_TEXT));
            }
            assertNull(ShadowToast.getLatestToast());
        }finally{
            index.destroy();assist.destroy();metadata.destroy();files.destroy();scan.destroy();
        }
    }

    private void checkProgress(int id,Class<?> screen,Class<?> pauseService,Notification notice){
        notices.createNotificationChannel(new NotificationChannel(notice.getChannelId(),"任务",NotificationManager.IMPORTANCE_LOW));
        assertNotEquals(0,notice.flags&Notification.FLAG_ONGOING_EVENT);
        assertNotEquals(0,notice.flags&Notification.FLAG_ONLY_ALERT_ONCE);
        Intent open=Shadows.shadowOf(notice.contentIntent).getSavedIntent();
        assertEquals(screen.getName(),open.getComponent().getClassName());
        if(screen==FileJobsActivity.class)assertEquals("task",open.getStringExtra("task"));
        if(pauseService!=null){
            Intent pause=Shadows.shadowOf(notice.actions[0].actionIntent).getSavedIntent();
            assertEquals("pause",pause.getAction());
            assertEquals(pauseService.getName(),pause.getComponent().getClassName());
        }
        assertTrue(TaskFeedback.post(app,null,id,notice));
    }

    @Test public void optionalProgressAppearsOnlyAwayFromTheDialogAndCannotOverwriteTheResult(){
        try(var screen=Robolectric.buildActivity(Activity.class).setup().visible()){
            MetadataWriteService.createChannel(app);
            MetadataWriteService.dialogProgress(app,"42","正在还原元数据");
            assertEquals(0,notices.getActiveNotifications().length);
            screen.pause().stop();
            assertEquals(1,notices.getActiveNotifications().length);
            MetadataWriteService.dialogProgress(app,"42","已处理 5 / 20");
            assertEquals(1,notices.getActiveNotifications().length);
            var active=notices.getActiveNotifications()[0];
            assertEquals("42",active.getTag());
            assertTrue(active.isOngoing());
            assertEquals("已处理 5 / 20",active.getNotification().extras.getCharSequence(Notification.EXTRA_TEXT));
            // performRestart(true) already calls onStart on these SDKs.
            screen.restart().resume();
            assertEquals(1,(int)ReflectionHelpers.getField(app,"startedActivities"));
            assertEquals(0,notices.getActiveNotifications().length);
            MetadataWriteService.showResult(app,"42","已还原","已还原",false);
            assertEquals("已还原",ShadowToast.getTextOfLatestToast());
            FileJobService.recoveryProgress(app,"recovery","正在核对文件记录");
            screen.pause().stop();
            assertEquals(1,notices.getActiveNotifications().length);
            FileJobService.recoveryNotice(app,"recovery","已核对 2 项操作",false);
            assertEquals(1,notices.getActiveNotifications().length);
            var completed=notices.getActiveNotifications()[0];
            assertFalse(completed.isOngoing());
            assertEquals("已核对 2 项操作",completed.getNotification().extras.getCharSequence(Notification.EXTRA_TEXT));
            screen.restart().resume();
            assertEquals(1,notices.getActiveNotifications().length);
            assertEquals(1,ShadowToast.shownToastCount());
        }
    }

    private String runScan(String action) throws Exception {
        var controller=Robolectric.buildService(ScanService.class).create();
        String before=ScanService.status;
        try{
            var service=controller.get();
            service.onStartCommand(new Intent(app,ScanService.class).setAction(action),0,1);
            // Wait for the real scanner, then deliver its posted progress and completion callbacks.
            ExecutorService worker=ReflectionHelpers.getField(service,"worker");
            worker.submit(()->{}).get(15,TimeUnit.SECONDS);
            advance(1);
            assertFalse(ScanService.libraryRunning());
            return ScanService.status;
        }finally{controller.destroy();ScanService.status=before;}
    }

    private void unreadableSidecar() throws Exception {
        var library=new LibraryDatabaseTest();
        library.setup();
        library.media("broken.png");
        Files.write(library.directory.toPath().resolve("broken.xmp"),"<broken>".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private void assertScanSurvivesSuccesses(String warning){
        for(int n=0;n<8;n++)finish("other-"+n,"成功 "+n,false);
        assertNull(ShadowToast.getLatestToast());
        assertEquals(0,notices.getActiveNotifications().length);
        try(var screen=Robolectric.buildActivity(Activity.class).setup().visible()){
            assertEquals(warning,ShadowToast.getTextOfLatestToast());
            assertFalse(ActionSnackbar.active(screen.get()));
            advance(20000);
            assertFalse(ShadowToast.showedToast("成功 0"));
            for(int n=1;n<8;n++)assertTrue(ShadowToast.showedToast("成功 "+n));
            assertEquals("另有 1 项任务已结束",ShadowToast.getTextOfLatestToast());
            assertEquals(9,ShadowToast.shownToastCount());
            screen.pause().stop().restart().resume();
            advance(20000);
            assertEquals(9,ShadowToast.shownToastCount());
        }
    }

    @Test @Config(sdk=34) public void scanBacklogKeepsXmpFailureWhenNotificationsAreOff() throws Exception {
        Shadows.shadowOf(notices).setNotificationsEnabled(false);
        unreadableSidecar();
        String status=runScan("full");
        assertTrue(status,status.contains("冲突 0 · 失败 1"));
        assertScanSurvivesSuccesses("全量扫描 · XMP 失败 1 项");
    }

    @Test @Config(sdk=34) public void scanBacklogKeepsXmpConflictWhenPermissionIsDenied() throws Exception {
        Shadows.shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS);
        var library=new LibraryDatabaseTest();
        library.setup();
        library.media("both.png");
        Files.write(library.directory.toPath().resolve("both.xmp"),XmpCodec.write(null,java.util.List.of("a"),1,false));
        Files.write(library.directory.toPath().resolve("both.png.xmp"),XmpCodec.write(null,java.util.List.of("b"),2,false));
        String status=runScan("full");
        assertTrue(status,status.contains("冲突 1 · 失败 0"));
        assertScanSurvivesSuccesses("全量扫描 · XMP 冲突 1 项");
    }

    @Test @Config(sdk=34) public void scanBacklogCountsOverflowingWarningsWithoutAnEmptyViewAction() throws Exception {
        Shadows.shadowOf(notices).setNotificationsEnabled(false);
        unreadableSidecar();
        for(int n=0;n<9;n++)assertTrue(runScan("full").contains("失败 1"));
        try(var screen=Robolectric.buildActivity(Activity.class).setup().visible()){
            assertEquals("全量扫描 · XMP 失败 1 项",ShadowToast.getTextOfLatestToast());
            assertFalse(ActionSnackbar.active(screen.get()));
            advance(20000);
            assertEquals(9,ShadowToast.shownToastCount());
            assertEquals("另有 1 项任务已结束，其中 1 项需核对",ShadowToast.getTextOfLatestToast());
            screen.recreate();
            advance(20000);
            assertEquals(9,ShadowToast.shownToastCount());
        }
    }

    @Test @Config(sdk=34) public void scanBacklogSkipsAutomaticSuccessAndDoesNotPromoteManualSuccess() throws Exception {
        Shadows.shadowOf(notices).setNotificationsEnabled(false);
        var library=new LibraryDatabaseTest();
        library.setup();
        assertTrue(runScan("quick").startsWith("快速刷新完成"));
        assertTrue(runScan("full").startsWith("全量扫描完成"));
        for(int n=0;n<8;n++)finish("other-"+n,"成功 "+n,false);
        try(var screen=Robolectric.buildActivity(Activity.class).setup().visible()){
            assertEquals("成功 0",ShadowToast.getTextOfLatestToast());
            advance(20000);
            assertEquals(9,ShadowToast.shownToastCount());
            assertEquals("另有 1 项任务已结束",ShadowToast.getTextOfLatestToast());
        }
    }

    @Test @Config(sdk=34) public void scanBacklogDoesNotDisplaceUndoOrOfferAHomeShortcut() throws Exception {
        unreadableSidecar();
        try(var screen=Robolectric.buildActivity(Activity.class).setup().visible()){
            var activity=screen.get();
            ActionSnackbar.showUndo(activity,"已忽略",()->{});
            assertTrue(runScan("full").contains("失败 1"));
            advance(4900);
            assertTrue(ActionSnackbar.active(activity));
            assertNull(ShadowToast.getLatestToast());
            advance(100);
            assertFalse(ActionSnackbar.active(activity));
            assertEquals("全量扫描 · XMP 失败 1 项",ShadowToast.getTextOfLatestToast());
            assertEquals(0,notices.getActiveNotifications().length);
        }
    }

    @Test @Config(sdk=34) public void collapsedScanNotificationKeepsTheWarningAndExpandedCounts(){
        var controller=Robolectric.buildService(ScanService.class).create();
        String before=ScanService.status;
        try{
            notices.createNotificationChannel(new NotificationChannel("scan","图库扫描",NotificationManager.IMPORTANCE_LOW));
            var service=controller.get();
            ReflectionHelpers.setField(service,"feedback","scan-A");
            ReflectionHelpers.setField(service,"showResult",true);
            String brief="全量扫描 · XMP 失败 1 项";
            ScanService.status="全量扫描 · 发现 1 项媒体\nXMP 更新 0 · 未找到 360 · 失败 1";
            ReflectionHelpers.callInstanceMethod(service,"finishScan",from(String.class,brief),from(boolean.class,true));
            var active=notices.getActiveNotifications();
            assertEquals(1,active.length);
            Notification notice=active[0].getNotification();
            assertEquals(brief,notice.extras.getCharSequence(Notification.EXTRA_TEXT));
            assertEquals(ScanService.status,notice.extras.getCharSequence(Notification.EXTRA_BIG_TEXT));
            assertEquals(MainActivity.class.getName(),Shadows.shadowOf(notice.contentIntent)
                    .getSavedIntent().getComponent().getClassName());
            assertFalse(active[0].isOngoing());
            assertNull(ShadowToast.getLatestToast());
            try(var screen=Robolectric.buildActivity(Activity.class).setup().visible()){
                advance(2500);
                assertNull(ShadowToast.getLatestToast());
                assertFalse(ActionSnackbar.active(screen.get()));
                assertEquals(1,notices.getActiveNotifications().length);
            }
        }finally{controller.destroy();ScanService.status=before;}
    }

    @Test @Config(sdk=34) public void scanConflictsAndPartialFailuresStayExplicit(){
        var scanner=new MediaScanner(app,AppDatabase.get(app));
        scanner.metadata.put(SidecarManager.ScanImport.UNCHANGED,200);
        assertEquals("",scanner.metadataIssues());
        scanner.metadata.put(SidecarManager.ScanImport.CONFLICT,3);
        scanner.metadata.put(SidecarManager.ScanImport.FAILED,2);
        assertEquals("XMP 冲突 3 项 · XMP 失败 2 项",scanner.metadataIssues());
    }

    @Test public void dialogRendersLatestUpdateButListenersSeeEveryCall() throws Exception {
        try(var screen=Robolectric.buildActivity(Activity.class).setup().visible()){
            var activity=screen.get();
            var updates=new ArrayList<String>();
            var dialog=new ProgressDialog(activity){
                @Override public void setMessage(CharSequence value){updates.add(value.toString());}
            };
            dialog.show();
            var progress=new TaskUi.Progress(activity,dialog);
            Thread producer=new Thread(()->{for(int n=1;n<=500;n++)progress.set(String.valueOf(n));});
            producer.start();producer.join();
            advance(1);
            assertEquals(java.util.List.of("500"),updates);
            progress.cancelled=true;
            progress.set("不应覆盖取消提示");
            assertEquals(1,updates.size());
            dialog.dismiss();
            var observer=new TaskUi.Progress(updates::add);
            observer.set("501");observer.set("501");
            assertEquals(3,updates.size());
        }
    }
}
