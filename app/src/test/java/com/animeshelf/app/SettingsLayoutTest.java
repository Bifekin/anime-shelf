package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.io.File;
import java.util.*;
import java.util.concurrent.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk={29,34},qualifiers="zh-rCN-w360dp-h800dp-mdpi") @GraphicsMode(GraphicsMode.Mode.LEGACY)
public class SettingsLayoutTest {
    LibraryDatabaseTest f;
    @Before public void setup()throws Exception{f=new LibraryDatabaseTest();f.setup();MetadataWriteService.running=false;}
    static void settle()throws Exception{for(int n=0;n<4;n++){TaskUi.worker.submit(()->{}).get(15,TimeUnit.SECONDS);TaskUi.interactionWorker.submit(()->{}).get(15,TimeUnit.SECONDS);FolderBrowser.filterWorker.submit(()->{}).get(15,TimeUnit.SECONDS);TaskUi.drainAlbumReads();Shadows.shadowOf(Looper.getMainLooper()).idle();}}
    static View text(View root,String label){if(root instanceof TextView&&label.contentEquals(((TextView)root).getText()))return root;if(root instanceof ViewGroup)for(int n=0;n<((ViewGroup)root).getChildCount();n++){View found=text(((ViewGroup)root).getChildAt(n),label);if(found!=null)return found;}return null;}
    static int images(View root){int count=root instanceof ImageView?1:0;if(root instanceof ViewGroup)for(int n=0;n<((ViewGroup)root).getChildCount();n++)count+=images(((ViewGroup)root).getChildAt(n));return count;}
    static List<View> actions(View root){List<View> rows=new ArrayList<>();if(root.isClickable())rows.add(root);if(root instanceof ViewGroup)for(int n=0;n<((ViewGroup)root).getChildCount();n++)rows.addAll(actions(((ViewGroup)root).getChildAt(n)));return rows;}
    @Test public void settingsRetainOnlyRequestedActionsAndUsePlainTextRows()throws Exception{
        try(ActivityController<ToolsActivity> host=Robolectric.buildActivity(ToolsActivity.class).setup()){
            ToolsActivity a=host.get();
            assertNotNull(text(a.body,a.getString(R.string.origin_title)));
            int expectedActions=26;
            assertNotNull(text(a.body,a.getString(R.string.performance_mode)));
            assertNotNull(text(a.body,a.getString(R.string.performance_balanced)));
            assertTrue(text(a.body,"Haruka Base 448 翻译词典")!=null);
            Switch outlines=(Switch)text(a.body,"原地展开堆叠高亮框");
            assertNotNull(outlines);
            assertTrue(outlines.isChecked());
            assertTrue(DisplayOptions.showInlineStackOutline(a));
            outlines.performClick();
            assertFalse(DisplayOptions.showInlineStackOutline(a));
            outlines.performClick();
            assertTrue(DisplayOptions.showInlineStackOutline(a));
            assertNotNull(text(a.body,"同名多格式自动堆叠"));
            assertTrue(text(a.body,a.getString(R.string.settings_similar))!=null);
            assertEquals(expectedActions,actions(a.body).size());assertEquals(0,images(a.body));
            assertNotNull(text(a.body,a.getString(R.string.settings_section_privacy)));
            assertNotNull(text(a.body,a.getString(R.string.settings_app_lock)));
            assertNotNull(text(a.body,a.getString(R.string.settings_screen_protection)));
            assertNotNull("模型管理",text(a.body,"模型管理"));
            for(String removed:new String[]{"应用语言","仅授权上级文件夹（包含全部子目录）","已授权目录","扫描图库并读取 XMP 元数据","暂停扫描","保存全部未保存改动","辅助标注","从同名 XMP 文件刷新图库数据","标签、别名与合并","标签组管理","相册管理","清理未使用标签","书签","回收站","永久清空回收站","显示与排序"})assertNull(removed,text(a.body,removed));
            for(String removed:new String[]{"主题","主题色","背景色调"})assertNull(removed,text(a.body,removed));
            for(String retained:new String[]{"统一文件授权","任务通知","排除、包含文件夹","查找完全相同的文件","大文件（20MB 以上）","备份和还原","启动画面","显示媒体分组标题","记住位置","评级后继续","快速打标自动切下一张","辅助震动","外观与主题","清理缩略图缓存","APP 指南","诊断与崩溃日志"})assertNotNull(retained,text(a.body,retained));
            assertNotNull(text(a.body,ThemeSpec.load(a).summary(a)));
            Switch shortcuts=(Switch)text(a.body,"隐藏首页底部快捷栏");
            assertFalse(shortcuts.isChecked());
            shortcuts.performClick();
            try(var home=Robolectric.buildActivity(MainActivity.class).setup()){
                assertEquals(View.GONE,home.get().findViewById(R.id.bottomNav).getVisibility());
                assertEquals(View.GONE,home.get().findViewById(R.id.bottomNavDivider).getVisibility());
                home.pause();
                shortcuts.performClick();
                home.resume();
                assertEquals(View.VISIBLE,home.get().findViewById(R.id.bottomNav).getVisibility());
                f.db.addTagToMedia(f.media("pending.jpg").id,"待写入","MANUAL",1);
                home.get().onFilesChanged();
                Shadows.shadowOf(Looper.getMainLooper()).idle();
                ExecutorService io=org.robolectric.util.ReflectionHelpers.getField(home.get(),"io");
                io.submit(()->{}).get(5,TimeUnit.SECONDS);
                Shadows.shadowOf(Looper.getMainLooper()).idle();
                TextView badge=home.get().findViewById(R.id.metadataShortcutCount);
                assertEquals("1",badge.getText().toString());
                assertEquals(View.VISIBLE,badge.getVisibility());
                View shortcut=home.get().findViewById(R.id.navTabMetadata);
                shortcut.performClick();
                assertEquals("pending",org.robolectric.util.ReflectionHelpers.getField(home.get(),"filter"));
                assertTrue(shortcut.isSelected());
                assertFalse(home.get().findViewById(R.id.navTabAll).isSelected());
                assertNull(new MetadataWriteBatch(f.context).latest());
                f.db.getWritableDatabase().execSQL("UPDATE sidecar_jobs SET status='SAVED'");
                home.get().onFilesChanged();
                Shadows.shadowOf(Looper.getMainLooper()).idle();
                io.submit(()->{}).get(5,TimeUnit.SECONDS);
                Shadows.shadowOf(Looper.getMainLooper()).idle();
                assertEquals(View.GONE,badge.getVisibility());
            }
            for(String moved:new String[]{"待保存与冲突处理","文件任务与未完成项目","元数据任务","文件任务","恢复未完成的文件操作","核对中断的文件操作"})assertNull(moved,text(a.body,moved));
            ((View)text(a.body,"排除、包含文件夹").getParent()).performClick();
            assertEquals(ExcludedFoldersActivity.class.getName(),Shadows.shadowOf(a).getNextStartedActivity().getComponent().getClassName());
            ((View)text(a.body,"任务通知").getParent()).performClick();
            Intent notifications=Shadows.shadowOf(a).getNextStartedActivity();
            assertEquals(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS,notifications.getAction());
            assertEquals(a.getPackageName(),notifications.getStringExtra(android.provider.Settings.EXTRA_APP_PACKAGE));
            ((View)text(a.body,"统一文件授权").getParent()).performClick();AlertDialog dialog=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();assertEquals(View.GONE,dialog.getButton(AlertDialog.BUTTON_NEUTRAL).getVisibility());
        }
    }

    @Test public void taskHistoryCanUseWallpaperButNeverAVaultTaskDetail() throws Exception {
        try(var host=Robolectric.buildActivity(FileJobsActivity.class).setup()){
            FileJobsActivity activity=host.get();
            settle();
            assertFalse(activity.themeArtRestricted());
            FileJobs.Summary task=new FileJobs.Summary();
            task.id="private";task.operation=VaultMoveJobs.OPERATION;task.status="COMPLETE";
            activity.selected=task.id;
            activity.display(List.of(),task,List.of(),Map.of(),false,1,0,false);
            assertTrue(activity.themeArtRestricted());
            activity.selected=null;
            activity.display(List.of(task),null,List.of(),Map.of(),false,1,0,false);
            assertFalse(activity.themeArtRestricted());
        }
    }
    @Test public void emptyFileTasksStillOfferRecoveryUntilTheJournalIsCleared()throws Exception{
        ActivitySmokeTest.resetFileJobs(f.context);
        Models.MediaItem image=f.media("interrupted.jpg");
        File source=new File(image.path);
        File destination=new File(f.directory,"destination");
        assertTrue(destination.mkdir());
        var target=new StorageAccess.Ref(null,destination);
        FileJobs jobs=FileJobs.get(f.context);
        f.db.getWritableDatabase().execSQL("INSERT INTO file_journal(operation,status) VALUES('MOVE','BACKUP_HISTORY'),('OTHER','STAGING')");
        try(ActivityController<FileJobsActivity> host=Robolectric.buildActivity(FileJobsActivity.class).setup()){
            FileJobsActivity activity=host.get();
            settle();
            assertNotNull(text(activity.body,"还没有文件任务"));
            assertNull(text(activity.body,"核对中断的文件操作（0 项）"));

            String task=jobs.create("MOVE",Collections.singletonList(image.id),target);
            FileOperations files=new FileOperations(f.context);
            files.taskItem=jobs.items(task).get(0).id;
            files.checkpoint=(point,id)->{if("COMMITTED".equals(point))throw new AssertionError("simulated interruption");};
            AssertionError interruption=assertThrows(AssertionError.class,
                    ()->files.transfer(image,target,image.name,true,false,null));
            assertEquals("simulated interruption",interruption.getMessage());
            assertTrue(jobs.deleteTask(task));
            f.db.getWritableDatabase().execSQL("INSERT INTO file_journal(operation,status,payload) VALUES('COPY','STAGING','{}')");

            f.context.sendBroadcast(new Intent(f.context.getPackageName()+".FILES_CHANGED").setPackage(f.context.getPackageName()));
            settle();
            assertNotNull(text(activity.body,"还没有文件任务"));
            View recovery=text(activity.body,"核对中断的文件操作（2 项）");
            assertNotNull(recovery);
            assertTrue(((View)recovery.getParent()).performClick());
            AlertDialog confirm=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            assertEquals("开始恢复",confirm.getButton(AlertDialog.BUTTON_POSITIVE).getText());
            assertNull(Shadows.shadowOf(activity).getNextStartedActivity());
            confirm.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            settle();

            assertEquals("已核对 2 项操作",org.robolectric.shadows.ShadowToast.getTextOfLatestToast());
            assertEquals(0,FileOperations.recoverableCount(f.context));
            assertFalse(source.exists());
            assertTrue(new File(destination,image.name).isFile());
            assertNotNull(text(activity.body,"还没有文件任务"));
            assertNull(text(activity.body,"核对中断的文件操作（2 项）"));
            assertNull(text(activity.body,"核对中断的文件操作（0 项）"));
        }
    }
    @Test public void removedDedicatedApisAreAbsentWhileSharedManagementRemains()throws Exception{
        for(String method:new String[]{"tree","grants","cleanTags"})for(java.lang.reflect.Method declared:ToolsActivity.class.getDeclaredMethods())assertNotEquals(method,declared.getName());
        for(java.lang.reflect.Method method:TagAndAlbumTools.class.getDeclaredMethods())assertFalse(method.getName(),Arrays.asList("tags","groups").contains(method.getName()));
        for(java.lang.reflect.Method method:LibraryOps.class.getDeclaredMethods())assertFalse(method.getName(),Arrays.asList("alias","mergeTag").contains(method.getName()));
        TagGroupUi.class.getDeclaredMethod("manage",Activity.class,Runnable.class);
        assertThrows(NoSuchMethodException.class,()->TagAndAlbumTools.class.getDeclaredMethod("albums",Activity.class,Runnable.class));
        long tag=f.db.createTag("保留的标签");
        try(ActivityController<Activity> host=Robolectric.buildActivity(Activity.class).setup()){
            Activity activity=host.get();
            TagGroupUi.tagMenu(activity,activity.getWindow().getDecorView(),f.db.getTag(tag),()->{});
            PopupMenu menu=org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu();
            assertEquals(3,menu.getMenu().size());
            assertEquals("所属标签组",menu.getMenu().getItem(1).getTitle());
            menu.dismiss();
        }
    }
    @Test public void savingFromToolbarCoversAllPendingRecordsAndOverflowHasNoDuplicateSave()throws Exception{
        for(int n=0;n<205;n++){Models.MediaItem m=new Models.MediaItem();m.uri="content://settings-test/"+n;m.name="pending-"+n+".jpg";m.relativePath="Test/";long id=f.db.upsertMedia(m);f.db.setRating(id,3);}
        try(ActivityController<MetadataStatusActivity> host=Robolectric.buildActivity(MetadataStatusActivity.class).setup()){
            MetadataStatusActivity a=host.get();settle();View root=a.getWindow().getDecorView();assertNull(text(root,"查看失败原因"));assertNull(text(root,"授权文件写入"));assertNull(text(root,"保存全部未保存改动"));assertNull(text(root,"继续保存"));assertEquals(0,images(a.body));assertEquals(205,a.pending);
            PopupMenu menu=a.menu();assertNull(menu.getMenu().findItem(0));assertEquals(2,menu.getMenu().size());assertEquals("清理空 XMP",menu.getMenu().findItem(20).getTitle());assertEquals("说明",menu.getMenu().findItem(30).getTitle());menu.dismiss();
            a.more.performClick();AlertDialog confirm=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();assertNotNull(confirm);confirm.getButton(AlertDialog.BUTTON_POSITIVE).performClick();settle();MetadataWriteBatch.Run run=new MetadataWriteBatch(f.context).latest();assertNotNull(run);assertEquals(205,run.total);assertEquals(205,f.scalar("SELECT COUNT(*) FROM metadata_save_items"));Intent service=Shadows.shadowOf(a).getNextStartedService();assertEquals(MetadataWriteService.class.getName(),service.getComponent().getClassName());assertEquals(run.id,service.getLongExtra("run",0));
        }
    }
    @Test public void pausedBatchMenuResumesSameRunAndEndingItPreservesPendingChanges()throws Exception{
        Models.MediaItem m=f.media("paused.jpg");f.db.setRating(m.id,4);MetadataWriteBatch batch=new MetadataWriteBatch(f.context);long id=batch.create(null,false).id;batch.finish(id,"PAUSED",null);
        try(ActivityController<MetadataStatusActivity> host=Robolectric.buildActivity(MetadataStatusActivity.class).setup()){
            MetadataStatusActivity a=host.get();settle();PopupMenu menu=a.menu();assertNull(menu.getMenu().findItem(0));assertNotNull(menu.getMenu().findItem(1));menu.getMenu().performIdentifierAction(1,0);settle();assertEquals(id,Shadows.shadowOf(a).getNextStartedService().getLongExtra("run",0));
            menu=a.menu();menu.getMenu().performIdentifierAction(3,0);AlertDialog confirmation=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();confirmation.getButton(AlertDialog.BUTTON_POSITIVE).performClick();settle();assertEquals("CANCELLED",batch.get(id).status);assertEquals("PENDING",f.state(m.id));assertNotNull(f.db.getMedia(m.id));
        }
    }
    @Test public void failureRowsOpenExistingConflictResolutionAndEmptyPageHasNoExtraControls()throws Exception{
        Models.MediaItem m=f.media("conflict.jpg");f.db.setRating(m.id,4);f.db.getWritableDatabase().execSQL("UPDATE sidecar_jobs SET status='CONFLICT',error='外部文件与图库同时有修改' WHERE media_id=?",new Object[]{m.id});
        try(ActivityController<MetadataStatusActivity> host=Robolectric.buildActivity(MetadataStatusActivity.class).setup()){
            MetadataStatusActivity a=host.get();settle();assertNotNull(text(a.body,m.name));((View)text(a.body,m.name).getParent().getParent()).performClick();settle();AlertDialog dialog=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();assertNotNull(dialog);assertNotNull(dialog.getWindow().getDecorView().findViewWithTag("btn_merge"));dialog.dismiss();settle();assertNull(Shadows.shadowOf(a).getNextStartedActivity());
            f.db.getWritableDatabase().execSQL("UPDATE sidecar_jobs SET status='SAVED'");a.reload();settle();assertEquals(0,a.pending);assertEquals(0,actions(a.body).size());assertNull(text(a.body,"上一页"));assertNull(text(a.body,"下一页"));
        }
    }
}
