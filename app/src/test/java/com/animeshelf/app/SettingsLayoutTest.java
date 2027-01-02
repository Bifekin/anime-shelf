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
    static View action(ToolsActivity a,String title){
        for(View row:actions(a.body)){
            if(text(row,title)!=null)return row;
            if(row instanceof Switch control&&control.getText().toString().startsWith(title+"\n"))return row;
        }
        throw new AssertionError("Missing action "+title+" on "+a.page);
    }

    static void enter(ToolsActivity a,String title,ToolsActivity.Page destination){
        assertEquals(ToolsActivity.Page.HOME,a.page);
        assertTrue(title,action(a,title).performClick());
        assertEquals(title,destination,a.page);
    }

    private static void checkHome(ToolsActivity a){
        String[] titles={"外观与主题","浏览与操作","性能模式","图库与存储","文件整理","模型与词典","以图搜图",
                "备份与还原","加密保险箱","安全与隐私","任务通知","帮助与诊断"};
        String[] icons={"appearance","browse","performance","storage","organize","model","imageSearch",
                "backup","lock","security","notifications","help"};
        List<View> rows=actions(a.body);
        assertEquals(titles.length,rows.size());
        assertEquals(2*titles.length,images(a.body));
        for(String section:new String[]{"个性化与体验","图库管理","数据与安全","应用"}){
            View heading=text(a.body,section);
            assertNotNull(section,heading);
            assertTrue(section,heading.isAccessibilityHeading());
        }
        for(int i=0;i<rows.size();i++){
            View row=rows.get(i);
            assertTrue(titles[i],row instanceof SettingsRows.Nav);
            assertSame(row,action(a,titles[i]));
            assertTrue(row.isFocusable());
            assertEquals(1,actions(row).size());
            ViewGroup nav=(ViewGroup)row;
            ImageView icon=(ImageView)nav.getChildAt(0);
            assertEquals(icons[i],((ToolbarIcons.Icon)icon.getDrawable()).type);
            ImageView tail=(ImageView)nav.getChildAt(nav.getChildCount()-1);
            assertNotNull(tail.getDrawable());
            assertFalse(icon.isFocusable());
            assertFalse(tail.isFocusable());
        }
        assertNotNull(text(a.body,a.getString(R.string.performance_balanced)));
        assertNotNull(text(a.body,ThemeSpec.load(a).summary(a)));
        assertRemoved(a);
    }

    private static void assertRemoved(ToolsActivity a){
        for(String removed:new String[]{"应用语言","仅授权上级文件夹（包含全部子目录）","已授权目录",
                "扫描图库并读取 XMP 元数据","暂停扫描","保存全部未保存改动","辅助标注","从同名 XMP 文件刷新图库数据",
                "标签、别名与合并","标签组管理","相册管理","清理未使用标签","书签","回收站","永久清空回收站",
                "显示与排序","主题","主题色","背景色调","待保存与冲突处理","文件任务与未完成项目","元数据任务",
                "文件任务","恢复未完成的文件操作","核对中断的文件操作"})assertNull(removed,text(a.body,removed));
    }

    private static int pageActions(ToolsActivity a,String entry,ToolsActivity.Page page,String... names){
        enter(a,entry,page);
        assertRemoved(a);
        Set<View> distinct=new HashSet<>();
        for(String name:names)assertTrue(name,distinct.add(action(a,name)));
        assertEquals(entry,names.length,actions(a.body).stream().filter(v->!(v instanceof ContextHelp)).count());
        a.onBackPressed();
        assertEquals(ToolsActivity.Page.HOME,a.page);
        return distinct.size();
    }

    @Test public void settingsReachEveryOriginalOperationAndNetworkPreferences()throws Exception{
        try(ActivityController<ToolsActivity> host=Robolectric.buildActivity(ToolsActivity.class).setup()){
            ToolsActivity a=host.get();
            checkHome(a);
            // Includes the direct network preference panel. Category rows only navigate.
            int total=6;
            total+=pageActions(a,"浏览与操作",ToolsActivity.Page.BROWSE,"启动画面","显示首页底部快捷栏",
                    "显示分组标题","原地展开堆叠高亮","记住浏览位置","评级后自动切换下一张","快速打标后自动切换下一张","触控震动");
            total+=pageActions(a,"图库与存储",ToolsActivity.Page.STORAGE,"统一文件授权","排除、包含文件夹","清理缩略图缓存");
            total+=pageActions(a,"文件整理",ToolsActivity.Page.ORGANIZE,a.getString(R.string.origin_title),
                    "同名多格式自动堆叠","查找完全相同的文件","图片堆叠","大文件（20MB 以上）");
            total+=pageActions(a,"模型与词典",ToolsActivity.Page.MODEL,"模型管理","Haruka Base 448 翻译词典");
            total+=pageActions(a,"帮助与诊断",ToolsActivity.Page.HELP,"APP 指南","诊断与崩溃日志");
            int privacy=pageActions(a,"安全与隐私",ToolsActivity.Page.PRIVACY,
                    a.getString(R.string.settings_app_lock),a.getString(R.string.settings_screen_protection));
            assertEquals(28,total+privacy);
            enter(a,"备份与还原",ToolsActivity.Page.BACKUP);
            assertNotNull(text(a.findViewById(android.R.id.content),"备份和还原"));
            assertRemoved(a);
            a.onBackPressed();
            settle();
            com.animeshelf.app.security.AppLockManager.enablePin(a,"2468");
            a.home();
            checkHome(a);
            int locked=pageActions(a,"安全与隐私",ToolsActivity.Page.PRIVACY,
                    a.getString(R.string.settings_app_lock),a.getString(R.string.settings_screen_protection),
                    a.getString(R.string.settings_app_lock_change_pin),a.getString(R.string.settings_app_lock_biometric),
                    a.getString(R.string.settings_app_lock_timeout));
            assertEquals(31,total+locked);
        }finally{com.animeshelf.app.security.AppLockManager.disable(f.context);}
    }

    @Test public void encryptedVaultOpensFromSettings(){
        try(var host=Robolectric.buildActivity(ToolsActivity.class).setup()){
            var settings=host.get();
            assertTrue(action(settings,"加密保险箱").performClick());
            assertEquals(VaultActivity.class.getName(),Shadows.shadowOf(settings).getNextStartedActivity().getComponent().getClassName());
        }
    }
    @Test public void openingTheBrowserKeepsOldValuesAndShortcutsInvertExactlyOnce(){
        SharedPreferences prefs=f.context.getSharedPreferences("display",0);
        for(Boolean hidden:new Boolean[]{null,false,true}){
            prefs.edit().clear().commit();
            if(hidden!=null)prefs.edit().putBoolean("hideHomeShortcuts",hidden).commit();
            Map<String,?> before=prefs.getAll();
            try(var host=Robolectric.buildActivity(ToolsActivity.class).setup()){
                ToolsActivity a=host.get();
                enter(a,"浏览与操作",ToolsActivity.Page.BROWSE);
                assertEquals(before,prefs.getAll());
                Switch shortcuts=(Switch)action(a,"显示首页底部快捷栏");
                boolean wasHidden=Boolean.TRUE.equals(hidden);
                assertEquals(!wasHidden,shortcuts.isChecked());
                shortcuts.performClick();
                assertEquals(wasHidden,shortcuts.isChecked());
                assertEquals(!wasHidden,prefs.getBoolean("hideHomeShortcuts",wasHidden));
                shortcuts.performClick();
                assertEquals(wasHidden,prefs.getBoolean("hideHomeShortcuts",!wasHidden));
                host.recreate();
                assertEquals(ToolsActivity.Page.BROWSE,host.get().page);
                assertEquals(!wasHidden,((Switch)action(host.get(),"显示首页底部快捷栏")).isChecked());
            }
        }
    }

    @Test public void browseTogglesChangeOnlyTheirOwnExistingPreferences(){
        SharedPreferences prefs=f.context.getSharedPreferences("display",0);
        prefs.edit().clear().commit();
        try(var host=Robolectric.buildActivity(ToolsActivity.class).setup()){
            ToolsActivity a=host.get();
            enter(a,"浏览与操作",ToolsActivity.Page.BROWSE);
            String[] titles={"显示分组标题","原地展开堆叠高亮","记住浏览位置","评级后自动切换下一张","快速打标后自动切换下一张","触控震动"};
            String[] keys={"showMediaGroupHeaders",DisplayOptions.PREF_INLINE_STACK_OUTLINE,"rememberFolderPosition",
                    "advanceRating","autoAdvanceQuickTag",Haptics.PREF_ENABLED};
            boolean[] defaults={true,true,false,false,false,true};
            for(int i=0;i<keys.length;i++){
                View body=a.body;
                Switch toggle=(Switch)action(a,titles[i]);
                assertEquals(titles[i],defaults[i],toggle.isChecked());
                Map<String,Object> expected=new HashMap<>(prefs.getAll());
                toggle.performClick();
                expected.put(keys[i],!defaults[i]);
                assertEquals(expected,prefs.getAll());
                assertSame(body,a.body);
                assertEquals(ToolsActivity.Page.BROWSE,a.page);
                if(i==0)assertFalse(DisplayOptions.showGroupHeaders(a));
                if(i==1)assertFalse(DisplayOptions.showInlineStackOutline(a));
                toggle.performClick();
                assertEquals(defaults[i],toggle.isChecked());
                assertEquals(defaults[i],prefs.getBoolean(keys[i],!defaults[i]));
            }
            assertTrue(DisplayOptions.showInlineStackOutline(a));
            assertTrue(DisplayOptions.showGroupHeaders(a));
        }
    }

    @Test public void shortcutVisibilityControlsShuffleWithoutChangingPendingNavigation()throws Exception{
        try(ActivityController<ToolsActivity> host=Robolectric.buildActivity(ToolsActivity.class).setup()){
            ToolsActivity a=host.get();
            enter(a,"浏览与操作",ToolsActivity.Page.BROWSE);
            Switch shortcuts=(Switch)action(a,"显示首页底部快捷栏");
            assertTrue(shortcuts.isChecked());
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
                settle();
                View shortcut=home.get().findViewById(R.id.navTabShuffle);
                shortcut.performClick();
                assertNull(Shadows.shadowOf(home.get()).getNextStartedActivity());
                assertTrue(shortcut.isSelected());
                assertNotNull(home.get().shuffle);
                assertEquals(1,LibraryQuery.pendingHomeCount(f.db));
                ActivitySmokeTest.choose(home.get(),R.id.navigationPending);
                assertEquals("pending",org.robolectric.util.ReflectionHelpers.getField(home.get(),"filter"));
                assertFalse(shortcut.isSelected());
                assertFalse(home.get().findViewById(R.id.navTabAll).isSelected());
                assertNull(new MetadataWriteBatch(f.context).latest());
                f.db.getWritableDatabase().execSQL("UPDATE sidecar_jobs SET status='SAVED'");
                home.get().onFilesChanged();
                Shadows.shadowOf(Looper.getMainLooper()).idle();
                settle();
                assertEquals(0,LibraryQuery.pendingHomeCount(f.db));
            }
        }
    }

    @Test public void storageAndNotificationsStillOpenTheOriginalDestinations()throws Exception{
        try(var host=Robolectric.buildActivity(ToolsActivity.class).setup()){
            ToolsActivity a=host.get();
            enter(a,"图库与存储",ToolsActivity.Page.STORAGE);
            action(a,"排除、包含文件夹").performClick();
            assertEquals(ExcludedFoldersActivity.class.getName(),Shadows.shadowOf(a).getNextStartedActivity().getComponent().getClassName());
            host.pause().resume();
            assertEquals(ToolsActivity.Page.STORAGE,a.page);
            action(a,"统一文件授权").performClick();
            AlertDialog dialog=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            assertEquals(View.GONE,dialog.getButton(AlertDialog.BUTTON_NEUTRAL).getVisibility());
            dialog.dismiss();
            a.onActivityResult(FilePermissionUi.REQUEST,Activity.RESULT_CANCELED,null);
            assertEquals(ToolsActivity.Page.STORAGE,a.page);
            a.onBackPressed();
            action(a,"任务通知").performClick();
            Intent notifications=Shadows.shadowOf(a).getNextStartedActivity();
            assertEquals(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS,notifications.getAction());
            assertEquals(a.getPackageName(),notifications.getStringExtra(android.provider.Settings.EXTRA_APP_PACKAGE));
        }
    }

    public static class ConflictProbe extends ToolsActivity {
        final List<Long> opened=new ArrayList<>();
        @Override void resolve(long id,String name){opened.add(id);}
    }

    @Test public void metadataConflictEntryIsConsumedOnlyOnceAcrossRecreation() throws Exception {
        long id=f.media("review-once.jpg").id;
        Intent intent=new Intent(f.context,ConflictProbe.class).putExtra("resolveMetadata",id);
        try(var host=Robolectric.buildActivity(ConflictProbe.class,intent).setup()){
            settle();
            assertEquals(List.of(id),host.get().opened);
            host.recreate();
            settle();
            assertTrue(host.get().opened.isEmpty());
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
            PopupMenu menu=a.menu();
            assertNull(menu.getMenu().findItem(0));
            assertEquals(3,menu.getMenu().size());
            assertEquals("完整性检查",menu.getMenu().getItem(0).getTitle());
            assertEquals("清理空 XMP",menu.getMenu().findItem(20).getTitle());
            assertEquals("说明",menu.getMenu().findItem(30).getTitle());
            assertTrue(menu.getMenu().performIdentifierAction(19,0));
            assertEquals(IntegrityActivity.class.getName(),Shadows.shadowOf(a).getNextStartedActivity().getComponent().getClassName());
            assertNull(Shadows.shadowOf(a).getNextStartedService());
            menu.dismiss();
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
