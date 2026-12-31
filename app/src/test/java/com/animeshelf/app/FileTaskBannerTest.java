package com.animeshelf.app;

import android.app.Activity;
import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import java.io.File;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.util.UUID;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class FileTaskBannerTest {
    private Context context;
    private AppDatabase db;
    private FileJobs jobs;

    @Before
    public void setUp() throws Exception {
        context = RuntimeEnvironment.getApplication();
        resetSingleton(AppDatabase.class, "INSTANCE");
        resetSingleton(FileJobs.class, "instance");
        context.deleteDatabase("anime_shelf.db");
        context.deleteDatabase("file_tasks.db");
        db = AppDatabase.get(context);
        jobs = FileJobs.get(context);
        FileTaskBanner.resetStateForTest();
    }

    @After
    public void tearDown() {
        FileTaskBanner.resetStateForTest();
    }

    private static void resetSingleton(Class<?> cls, String fieldName) throws Exception {
        Field field = cls.getDeclaredField(fieldName);
        field.setAccessible(true);
        field.set(null, null);
    }

    @Test
    public void partialAndPausedHistoryNeverReportAsRunning() {
        SQLiteDatabase sql = jobs.getWritableDatabase();
        long now = System.currentTimeMillis();
        sql.execSQL("INSERT INTO tasks(id,operation,status,epoch,created,updated,cancelled) VALUES('t-partial','MOVE','PARTIAL',?,?,?,0)",
                new Object[]{FileJobs.epoch(context), now, now});
        sql.execSQL("INSERT INTO items(id,task_id,position,media_id,source_uri,source_name,source_path,source_proof,target_dir,target_name,status,error) "
                + "VALUES('i-1','t-partial',0,1,'file:///a.jpg','a.jpg','/a.jpg','','','a.jpg','FAILED','目标已有同名文件')");
        sql.execSQL("INSERT INTO tasks(id,operation,status,epoch,created,updated,cancelled) VALUES('t-paused','COPY','PAUSED',?,?,?,0)",
                new Object[]{FileJobs.epoch(context), now, now});
        sql.execSQL("INSERT INTO items(id,task_id,position,media_id,source_uri,source_name,source_path,source_proof,target_dir,target_name,status,error) "
                + "VALUES('i-2','t-paused',0,2,'file:///b.jpg','b.jpg','/b.jpg','','','b.jpg','PENDING','')");

        FileJobs.BannerState state = jobs.queryBannerState();
        assertEquals("PARTIAL and PAUSED must not show running spinner", 0, state.runningTaskCount);
        assertEquals(1, state.fileConflictTaskCount);
        assertEquals(1, state.fileFailedItemCount);
        assertEquals("t-partial", state.firstConflictTaskId);
    }

    @Test
    public void quietDelayHidesShortRunningTasksUnder700msAndShowsAfterThreshold() {
        Activity activity = Robolectric.buildActivity(Activity.class).create().get();
        LinearLayout container = new LinearLayout(activity);
        FileJobs.BannerState running = new FileJobs.BannerState();
        running.runningTaskCount = 1;

        FileTaskBanner.testClockMs = 1000L;
        LinearLayout initial = FileTaskBanner.renderState(activity, container, 0, running, () -> {});
        assertNull("Task running < 700ms must not flash banner", initial);
        assertNull(container.findViewWithTag(FileTaskBanner.BANNER_TAG));

        FileTaskBanner.testClockMs = 1500L;
        LinearLayout stillShort = FileTaskBanner.renderState(activity, container, 0, running, () -> {});
        assertNull("Task at 500ms must remain hidden", stillShort);

        FileTaskBanner.testClockMs = 1750L;
        LinearLayout visible = FileTaskBanner.renderState(activity, container, 0, running, () -> {});
        assertNotNull("Task >= 700ms must display running banner", visible);
        assertTrue(visible.getChildAt(0) instanceof ProgressBar);

        // Once task finishes, banner disappears and timer resets.
        FileJobs.BannerState idle = new FileJobs.BannerState();
        assertNull(FileTaskBanner.renderState(activity, container, 0, idle, null));
        assertNull(container.findViewWithTag(FileTaskBanner.BANNER_TAG));
    }

    @Test
    public void conflictAlertOverridesRunningSpinnerDismissesAndReappearsOnChange() {
        Activity activity = Robolectric.buildActivity(Activity.class).create().get();
        LinearLayout container = new LinearLayout(activity);

        FileJobs.BannerState both = new FileJobs.BannerState();
        both.runningTaskCount = 1;
        both.fileConflictTaskCount = 1;
        both.fileFailedItemCount = 2;
        both.firstConflictTaskId = "task-1";

        FileTaskBanner.testClockMs = 5000L;
        LinearLayout conflictBanner = FileTaskBanner.renderState(activity, container, 0, both, null);
        assertNotNull(conflictBanner);
        TextView label = conflictBanner.findViewWithTag("label");
        assertNotNull(label);
        assertTrue(label.getText().toString().contains("2 项冲突/失败"));
        assertFalse("Conflict banner must not contain spinner", conflictBanner.getChildAt(0) instanceof ProgressBar);
        assertSame("Unchanged conflict must keep focus and controls", conflictBanner,
                FileTaskBanner.renderState(activity, container, 0, both, null));

        // Clicking dismiss hides the conflict banner for the same conflict key.
        View dismiss = conflictBanner.findViewWithTag("dismiss");
        assertNotNull(dismiss);
        dismiss.performClick();
        // Since runningFirstSeenAt wasn't older than 700ms yet, banner is currently hidden.
        assertNull(container.findViewWithTag(FileTaskBanner.BANNER_TAG));

        // When conflict count changes, conflict alert reappears immediately.
        both.fileFailedItemCount = 3;
        LinearLayout reappeared = FileTaskBanner.renderState(activity, container, 0, both, null);
        assertNotNull(reappeared);
        assertTrue(((TextView) reappeared.findViewWithTag("label")).getText().toString().contains("3 项冲突/失败"));

        // When conflicts are cleared to 0 and no running task exists, banner disappears completely.
        FileJobs.BannerState clear = new FileJobs.BannerState();
        assertNull(FileTaskBanner.renderState(activity, container, 0, clear, null));
        assertNull(container.findViewWithTag(FileTaskBanner.BANNER_TAG));
    }

    @Test
    public void matchingConflictUsesExistingGalleryBannerWhileAnotherTaskKeepsItsOwnAction() {
        try(var host=Robolectric.buildActivity(GalleryActivity.class).setup().visible()){
            GalleryActivity activity=host.get();
            ActivitySmokeTest.drain();
            var root=(android.view.ViewGroup)((android.view.ViewGroup)activity.findViewById(android.R.id.content)).getChildAt(0);
            var state=new FileJobs.BannerState();
            state.firstConflictTaskId="failed-1";
            state.fileFailedItemCount=state.fileConflictTaskCount=1;
            var manager=activity.getSystemService(android.app.NotificationManager.class);
            manager.createNotificationChannel(new android.app.NotificationChannel("files","文件任务",
                    android.app.NotificationManager.IMPORTANCE_LOW));
            var open=android.app.PendingIntent.getActivity(activity,1,
                    new android.content.Intent(activity,FileJobsActivity.class),android.app.PendingIntent.FLAG_IMMUTABLE);
            var notice=new android.app.Notification.Builder(activity,"files").setContentIntent(open)
                    .setSmallIcon(android.R.drawable.ic_menu_gallery).setContentText("移动失败").build();
            var main=org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper());
            TaskFeedback.result(activity,"a","failed-1",FileJobService.RESULT_NOTIFICATION,"移动失败",notice,true);
            FileTaskBanner.renderState(activity,root,1,state,null);
            main.idleFor(java.time.Duration.ofMillis(400));
            assertTrue(FileTaskBanner.showingFailure(activity,"failed-1"));
            assertFalse(ActionSnackbar.active(activity));
            TaskFeedback.result(activity,"b","failed-2",FileJobService.RESULT_NOTIFICATION,"复制失败",notice,true);
            main.idleFor(java.time.Duration.ofMillis(400));
            assertTrue(ActionSnackbar.active(activity));
            assertNotNull(ActivitySmokeTest.text(activity.findViewById(android.R.id.content),"复制失败"));
        }
    }

    @Test
    public void metadataConflictSurfacesWhenNoFileConflictsExist() throws Exception {
        File dir = new File(context.getFilesDir(), "banner-meta-" + UUID.randomUUID());
        assertTrue(dir.mkdirs());
        File img = new File(dir, "m.jpg");
        Files.write(img.toPath(), new byte[]{1, 2, 3});
        Models.MediaItem m = new Models.MediaItem();
        m.name = "m.jpg";
        m.path = img.getAbsolutePath();
        m.uri = android.net.Uri.fromFile(img).toString();
        m.mime = "image/jpeg";
        m.volume = "primary";
        m.relativePath = "banner-meta/";
        m.size = 3;
        m.dateModified = img.lastModified();
        long id = db.upsertMedia(m);
        db.setRating(id, 5);
        db.getWritableDatabase().execSQL("UPDATE sidecar_jobs SET status='CONFLICT' WHERE media_id=?", new Object[]{id});

        FileJobs.BannerState state = jobs.queryBannerState();
        assertEquals(0, state.fileFailedItemCount);
        assertEquals(1, state.metaConflictCount);

        Activity activity = Robolectric.buildActivity(Activity.class).create().get();
        LinearLayout container = new LinearLayout(activity);
        LinearLayout banner = FileTaskBanner.renderState(activity, container, 0, state, null);
        assertNotNull(banner);
        TextView label = banner.findViewWithTag("label");
        assertTrue(label.getText().toString().contains("元数据有 1 项冲突"));
        TextView action = banner.findViewWithTag("action");
        assertEquals("去核对", action.getText().toString());
    }
}
