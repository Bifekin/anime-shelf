package com.animeshelf.app;

import com.animeshelf.app.grid.MediaRecyclerView;
import android.app.*;
import android.content.*;
import android.view.*;
import android.widget.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk={29,34})
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class ActivitySmokeTest {
    @Before public void setup()throws Exception{
        Context c=RuntimeEnvironment.getApplication();java.lang.reflect.Field singleton=AppDatabase.class.getDeclaredField("INSTANCE");singleton.setAccessible(true);
        AppDatabase old=(AppDatabase)singleton.get(null);if(old!=null)old.close();singleton.set(null,null);c.deleteDatabase("anime_shelf.db");
        resetFileJobs(c);
    }
    static void resetFileJobs(Context c)throws Exception{
        java.lang.reflect.Field tasks=FileJobs.class.getDeclaredField("instance");tasks.setAccessible(true);FileJobs previous=(FileJobs)tasks.get(null);if(previous!=null)previous.close();tasks.set(null,null);c.deleteDatabase("file_tasks.db");
    }
    public static class FileUpdateProbe extends BaseGalleryActivity {
        int updates;
        String publisherPermission;
        int registrationFlags;
        @Override public Intent registerReceiver(BroadcastReceiver receiver,IntentFilter filter,String permission,android.os.Handler scheduler){
            publisherPermission=permission;
            return super.registerReceiver(receiver,filter,permission,scheduler);
        }
        @Override public Intent registerReceiver(BroadcastReceiver receiver,IntentFilter filter,String permission,android.os.Handler scheduler,int flags){
            publisherPermission=permission;
            registrationFlags=flags;
            return super.registerReceiver(receiver,filter,permission,scheduler,flags);
        }
        @Override protected void onFilesChanged(){updates++;}
    }

    @Test public void editingAGlobalSearchCancelsThePendingResultScreen()throws Exception{
        Context context=RuntimeEnvironment.getApplication();
        AppDatabase db=AppDatabase.get(context);
        Models.MediaItem item=new Models.MediaItem();
        item.name="previous-query.png";item.uri="content://search/previous";
        db.upsertMedia(item);
        try(ActivityController<GlobalSearchActivity> host=Robolectric.buildActivity(GlobalSearchActivity.class).setup()){
            GlobalSearchActivity activity=host.get();
            View root=activity.findViewById(android.R.id.content);
            EditText input=org.robolectric.util.ReflectionHelpers.getField(activity,"input");
            Button open=org.robolectric.util.ReflectionHelpers.getField(activity,"open");
            PagedGrid pager=org.robolectric.util.ReflectionHelpers.getField(activity,"pager");
            java.util.concurrent.ExecutorService worker=pager.worker;
            input.setText("previous-query");
            input.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
            worker.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            assertEquals(1,pager.total);
            assertTrue(open.isEnabled());

            java.util.concurrent.CountDownLatch release=new java.util.concurrent.CountDownLatch(1);
            worker.execute(()->{
                try{release.await();}catch(InterruptedException ignored){Thread.currentThread().interrupt();}
            });
            try{
                open.performClick();
                android.os.CancellationSignal pending=org.robolectric.util.ReflectionHelpers.getField(activity,"opening");
                assertNotNull(pending);
                input.setText("another-query");
                assertTrue(pending.isCanceled());
                assertFalse(open.isEnabled());
            }finally{release.countDown();}
            worker.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            assertNull(Shadows.shadowOf(activity).getNextStartedActivity());
            assertEquals(0,db.getReadableDatabase().compileStatement("SELECT COUNT(*) FROM global_search_media").simpleQueryForLong());
        }
    }

    @Test public void libraryUpdatesUseAnAppSignedPublisherOnEverySupportedVersion()throws Exception{
        try(ActivityController<FileUpdateProbe> host=Robolectric.buildActivity(FileUpdateProbe.class).setup()){
            FileUpdateProbe activity=host.get();
            String permission=activity.getPackageName()+".permission.LIBRARY_EVENTS";
            android.content.pm.PermissionInfo info=activity.getPackageManager().getPermissionInfo(permission,0);
            assertEquals(android.content.pm.PermissionInfo.PROTECTION_SIGNATURE,info.getProtection());
            assertEquals(permission,activity.publisherPermission);
            if(android.os.Build.VERSION.SDK_INT>=33)
                assertTrue((activity.registrationFlags&Context.RECEIVER_NOT_EXPORTED)!=0);
            activity.sendBroadcast(new Intent(activity.getPackageName()+".FILES_CHANGED").setPackage(activity.getPackageName()));
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            assertEquals(1,activity.updates);
        }
    }
    @Test public void startupOpensTheRequestedSectionAfterPendingFolderRecovery()throws Exception{
        Context context=RuntimeEnvironment.getApplication();
        AppDatabase db=AppDatabase.get(context);
        java.io.File root=android.os.Environment.getExternalStorageDirectory();
        java.io.File oldDirectory=new java.io.File(root,"恢复前");
        java.io.File newDirectory=new java.io.File(root,"恢复后");
        assertTrue(newDirectory.mkdirs()||newDirectory.isDirectory());
        java.io.File oldFile=new java.io.File(oldDirectory,"example.jpg");
        java.io.File newFile=new java.io.File(newDirectory,"example.jpg");
        java.nio.file.Files.write(newFile.toPath(),new byte[]{1,2,3});
        Models.MediaItem item=new Models.MediaItem();
        item.name=oldFile.getName();
        item.path=oldFile.getAbsolutePath();
        item.uri=android.net.Uri.fromFile(oldFile).toString();
        item.relativePath=oldDirectory.getName()+"/";
        long mediaId=db.upsertMedia(item);
        org.json.JSONObject journal=new org.json.JSONObject()
                .put("oldKey","primary|"+oldDirectory.getName()).put("newKey","primary|"+newDirectory.getName())
                .put("oldPath",oldDirectory.getAbsolutePath()).put("newPath",newDirectory.getAbsolutePath());
        db.getWritableDatabase().execSQL("INSERT OR REPLACE INTO library_settings(key,value) VALUES('folderRename',?)",
                new Object[]{journal.toString()});

        java.util.concurrent.CountDownLatch release=new java.util.concurrent.CountDownLatch(1);
        TaskUi.worker.execute(()->{
            try{release.await();}catch(InterruptedException interrupted){Thread.currentThread().interrupt();}
        });
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class,
                new Intent(context,MainActivity.class).putExtra("section",0)).setup()){
            MainActivity activity=host.get();
            try{
                assertFalse(activity.allowsAutoScan());
                assertFalse(activity.findViewById(R.id.btnNavigation).isEnabled());
                assertNotNull(text(activity.findViewById(R.id.content),"正在恢复文件夹位置…"));
                assertEquals(oldFile.getAbsolutePath(),db.getMedia(mediaId).path);
            }finally{release.countDown();}
            drain();
            assertTrue(activity.allowsAutoScan());
            assertTrue(activity.findViewById(R.id.btnNavigation).isEnabled());
            assertEquals("全部媒体",((TextView)activity.findViewById(R.id.title)).getText().toString().split(" ")[0]);
            assertEquals(newFile.getAbsolutePath(),db.getMedia(mediaId).path);
            assertFalse(FolderOps.needsRecovery(context));
        }finally{release.countDown();}
    }

    @Test public void mainToolsAndNestedEditorCanOpen(){
        try(ActivityController<MainActivity> main=Robolectric.buildActivity(MainActivity.class).setup()){
            choose(main.get(),R.id.navigationAll);assertNotNull(main.get().findViewById(R.id.bottomNav));
            choose(main.get(),R.id.navigationMetadataTasks);
            assertEquals(MetadataStatusActivity.class.getName(),Shadows.shadowOf(main.get()).getNextStartedActivity().getComponent().getClassName());
            choose(main.get(),R.id.navigationFileTasks);
            assertEquals(FileJobsActivity.class.getName(),Shadows.shadowOf(main.get()).getNextStartedActivity().getComponent().getClassName());
            try{
                java.lang.reflect.Field grid=MainActivity.class.getDeclaredField("photosGrid");grid.setAccessible(true);Object before=grid.get(main.get());
                main.pause().stop().start().resume();assertSame(before,grid.get(main.get()));
            }catch(ReflectiveOperationException e){throw new AssertionError(e);}
        }
        try(ActivityController<ToolsActivity> tools=Robolectric.buildActivity(ToolsActivity.class).setup()){
            assertNotNull(tools.get().getWindow().getDecorView());
        }
        try(ActivityController<SmartAlbumActivity> editor=Robolectric.buildActivity(SmartAlbumActivity.class).setup()){
            assertNotNull(editor.get().editor);assertTrue(editor.get().draft().conditions.isEmpty());try{editor.get().collect();fail("New smart album needs an explicit condition");}catch(IllegalArgumentException expected){}
        }
    }
    @Test public void lightThemeAndNestedNegationSurviveEditorRoundTrip(){
        Context c=RuntimeEnvironment.getApplication();c.getSharedPreferences("display",0).edit().putString("theme","light").commit();
        SmartRule r=new SmartRule();SmartRule.Group outer=new SmartRule.Group();outer.not=true;SmartRule.Group inner=new SmartRule.Group();
        inner.conditions.add(new SmartRule.Condition("rating","gte","4"));outer.groups.add(inner);r.groups.add(outer);
        long album=AppDatabase.get(c).createAlbum("嵌套排除",null,true,r.toJson());
        Intent intent=new Intent(c,SmartAlbumActivity.class).putExtra("id",album);
        try(ActivityController<SmartAlbumActivity> editor=Robolectric.buildActivity(SmartAlbumActivity.class,intent).setup()){
            SmartRule result=editor.get().collect();assertTrue(result.groups.get(0).not);assertEquals(1,result.groups.get(0).groups.size());
            assertEquals(0xff0f172a,editor.get().getColor(R.color.text));
        }
    }
    @Test public void backCancelsSelectionAndReloadDoesNotLeaveAnEmptyActionBar()throws Exception{
        try(ActivityController<MainActivity> main=Robolectric.buildActivity(MainActivity.class).setup()){
            choose(main.get(),R.id.navigationAll);java.lang.reflect.Field field=MainActivity.class.getDeclaredField("photosAdapter");field.setAccessible(true);MediaAdapter adapter=(MediaAdapter)field.get(main.get());
            adapter.setSelectionMode(true);adapter.toggle(123);main.get().onBackPressed();assertFalse(adapter.isSelectionMode());assertFalse(main.get().isFinishing());
            adapter.setSelectionMode(true);java.lang.reflect.Method load=MainActivity.class.getDeclaredMethod("loadPhotos");load.setAccessible(true);load.invoke(main.get());assertFalse(adapter.isSelectionMode());
        }
        try(ActivityController<GalleryActivity> gallery=Robolectric.buildActivity(GalleryActivity.class).setup()){
            MediaRecyclerView grid=gallery.get().findViewById(R.id.grid);MediaAdapter adapter=grid.mediaAdapter();adapter.setSelectionMode(true);adapter.toggle(123);gallery.get().findViewById(R.id.btnBack).performClick();assertFalse(adapter.isSelectionMode());assertFalse(gallery.get().isFinishing());
        }
    }
    @Test public void folderSearchSurvivesRecreationAndReturningFromACollection()throws Exception{
        android.os.Bundle saved=new android.os.Bundle();
        try(ActivityController<MainActivity> main=Robolectric.buildActivity(MainActivity.class).setup()){
            java.lang.reflect.Field field=MainActivity.class.getDeclaredField("folderBrowser");field.setAccessible(true);FolderBrowser browser=(FolderBrowser)field.get(main.get());browser.text="Camera";browser.reload();main.pause().stop().start().resume();assertSame(browser,field.get(main.get()));assertEquals("Camera",browser.text);main.saveInstanceState(saved);
        }
        try(ActivityController<MainActivity> main=Robolectric.buildActivity(MainActivity.class).create(saved).start().resume().visible()){
            java.lang.reflect.Field field=MainActivity.class.getDeclaredField("folderBrowser");field.setAccessible(true);assertEquals("Camera",((FolderBrowser)field.get(main.get())).text);assertEquals("文件夹",((TextView)main.get().findViewById(R.id.title)).getText().toString());
        }
    }
    static void choose(MainActivity a,int id){a.findViewById(R.id.btnNavigation).performClick();android.app.Dialog drawer=org.robolectric.shadows.ShadowDialog.getLatestDialog();drawer.findViewById(id).performClick();}
    @Test public void savingTheTagEditorDoesNotWriteSidecarsWhenReturningToTheGallery()throws Exception{
        Context c=RuntimeEnvironment.getApplication();java.io.File image=new java.io.File(c.getFilesDir(),"manual-editor.png"),xmp=new java.io.File(c.getFilesDir(),"manual-editor.xmp");java.nio.file.Files.write(image.toPath(),new byte[]{1,2,3});Models.MediaItem item=new Models.MediaItem();item.name=image.getName();item.path=image.getAbsolutePath();item.uri=android.net.Uri.fromFile(image).toString();item.mime="image/png";item.relativePath="Test/";long id=AppDatabase.get(c).upsertMedia(item);String token=SelectionStore.save(c,java.util.Collections.singletonList(id));
        try(ActivityController<TagEditorActivity> editor=Robolectric.buildActivity(TagEditorActivity.class,new Intent(c,TagEditorActivity.class).putExtra("selection",token)).setup()){drain();assertNotNull(editor.get().draft);editor.get().draft.add("待手动写入");editor.get().commit();drain();assertTrue(editor.get().isFinishing());assertFalse(xmp.exists());}
        try(ActivityController<MainActivity> main=Robolectric.buildActivity(MainActivity.class).setup()){main.pause().stop().start().resume();choose(main.get(),R.id.navigationPending);assertNull(text(main.get().getWindow().getDecorView(),"保存全部未保存改动"));LibraryQuery pending=new LibraryQuery();pending.filter="pending";assertEquals(java.util.Collections.singletonList(id),pending.ids(AppDatabase.get(c)));assertFalse(xmp.exists());assertEquals("待手动写入",AppDatabase.get(c).getTagsForMedia(id).get(0).name);}
    }
    @Test public void pendingMetadataHasSaveAllAndFailureDetailsOnlyInMenu(){
        try(ActivityController<MainActivity> main=Robolectric.buildActivity(MainActivity.class).setup()){choose(main.get(),R.id.navigationPending);View root=main.get().getWindow().getDecorView();assertNull(text(root,"保存全部未保存改动"));assertNull(text(root,"查看失败原因"));main.get().findViewById(R.id.topBadge).performClick();PopupMenu menu=org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu();assertNull(menu.getMenu().findItem(4));menu.getMenu().performIdentifierAction(5,0);Intent intent=Shadows.shadowOf(main.get()).getNextStartedActivity();assertEquals(MetadataStatusActivity.class.getName(),intent.getComponent().getClassName());}
    }
    static java.util.List<Long> readSelection(Context c,Intent intent){try{return SelectionStore.read(c,intent.getStringExtra("selection"));}catch(Exception error){throw new AssertionError(error);}}
    @Test public void filePickerSelectionSurvivesActivityRecreation(){
        try(ActivityController<Activity> h=Robolectric.buildActivity(Activity.class).setup()){Activity a=h.get();FileActionUi.perform(a,java.util.Collections.singletonList(123L),"move");Intent picker=Shadows.shadowOf(a).getNextStartedActivity();assertEquals(DestinationPickerActivity.class.getName(),picker.getComponent().getClassName());h.recreate();FileActionUi controller=FileActionUi.get(h.get());assertEquals("move",controller.action);assertEquals(java.util.Collections.singletonList(123L),controller.ids);assertTrue(controller.pending);controller.onActivityResult(FileActionUi.DIRECTORY,Activity.RESULT_CANCELED,null);assertFalse(controller.pending);assertNull(Shadows.shadowOf(h.get()).getNextStartedActivity());}
    }
    @Test public void deleteButtonsOpenOnlyTheTrashConfirmation()throws Exception{
        try(ActivityController<MainActivity> main=Robolectric.buildActivity(MainActivity.class).setup()){
            choose(main.get(),R.id.navigationPending);java.lang.reflect.Field field=MainActivity.class.getDeclaredField("photosAdapter");field.setAccessible(true);MediaAdapter adapter=(MediaAdapter)field.get(main.get());adapter.setSelectionMode(true);adapter.toggle(123);main.get().findViewById(R.id.btnDelete).performClick();
            AlertDialog dialog=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();assertEquals("移入回收站",org.robolectric.Shadows.shadowOf(dialog).getTitle());assertNull("Delete must not open the general batch menu",dialog.getListView());dialog.dismiss();
        }
        try(ActivityController<GalleryActivity> gallery=Robolectric.buildActivity(GalleryActivity.class).setup()){
            MediaAdapter adapter=((MediaRecyclerView)gallery.get().findViewById(R.id.grid)).mediaAdapter();adapter.setSelectionMode(true);adapter.toggle(123);gallery.get().findViewById(R.id.btnDelete).performClick();AlertDialog dialog=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();assertEquals("移入回收站",org.robolectric.Shadows.shadowOf(dialog).getTitle());assertNull(dialog.getListView());dialog.dismiss();
        }
    }
    static void drain(){
        try{
            for(var executor:java.util.List.of(TaskUi.worker,TaskUi.associationWorker,TaskUi.annotationWorker,TaskUi.recommendationWorker,TaskUi.interactionWorker,TaskUi.presentationWorker,TagBrowser.filterWorker,FolderBrowser.filterWorker))
                executor.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            TaskUi.drainAlbumReads();
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        }catch(Exception e){throw new AssertionError(e);}
    }
    @Test public void trashRecordsWithoutOpeningAnyScreenAndReportsOnlyRealCompletion()throws Exception{
        Context c=RuntimeEnvironment.getApplication();java.io.File image=new java.io.File(c.getFilesDir(),"trash-screen.png");byte[] bytes={1,2,3};java.nio.file.Files.write(image.toPath(),bytes);AppDatabase db=AppDatabase.get(c);Models.MediaItem media=new Models.MediaItem();media.name=image.getName();media.path=image.getAbsolutePath();media.uri=android.net.Uri.fromFile(image).toString();media.mime="image/png";media.relativePath="Test/";long id=db.upsertMedia(media);
        try(ActivityController<Activity> host=Robolectric.buildActivity(Activity.class).setup()){
            Activity a=host.get();TrashUi.confirm(a,java.util.Collections.singletonList(id));org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog().getButton(-1).performClick();drain();drain();assertTrue("Recording a task is not completion",image.exists());assertFalse(a.isFinishing());assertNull(Shadows.shadowOf(a).getNextStartedActivity());
            String task=FileJobs.get(c).list().get(0).id;
            Intent request=Shadows.shadowOf(RuntimeEnvironment.getApplication()).getNextStartedService();
            assertNotNull(request);assertEquals(task,request.getStringExtra("task"));
            FileJobs.get(c).run(task,text->{});FileJobService.resultNotice(c,task,request.getStringExtra("feedback"),null);
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();assertEquals("删除成功",org.robolectric.shadows.ShadowToast.getTextOfLatestToast());assertFalse(image.exists());assertTrue(new java.io.File(db.getMedia(id).path).isFile());
        }
        new FileOperations(c).restore(db.getMedia(id),null);assertArrayEquals(bytes,java.nio.file.Files.readAllBytes(image.toPath()));
    }
    static View text(View root,String value){
        if(root instanceof TextView&&value.contentEquals(((TextView)root).getText()))return root;
        if(root instanceof ViewGroup)for(int i=0;i<((ViewGroup)root).getChildCount();i++){View found=text(((ViewGroup)root).getChildAt(i),value);if(found!=null)return found;}return null;
    }
    static TagAdapter tagAdapter(View root){
        if(root instanceof androidx.recyclerview.widget.RecyclerView&&((androidx.recyclerview.widget.RecyclerView)root).getAdapter() instanceof TagAdapter)return (TagAdapter)((androidx.recyclerview.widget.RecyclerView)root).getAdapter();
        if(root instanceof ViewGroup)for(int i=0;i<((ViewGroup)root).getChildCount();i++){TagAdapter found=tagAdapter(((ViewGroup)root).getChildAt(i));if(found!=null)return found;}return null;
    }
    private void seedVisibleTags(AppDatabase db,long a,long b){
        Models.MediaItem item=new Models.MediaItem();item.name="tags.jpg";item.uri="content://test/tags";
        long id=db.upsertMedia(item);
        db.addTagToMedia(id,a,"MANUAL",1);db.addTagToMedia(id,b,"MANUAL",1);
        Models.MediaItem untagged=new Models.MediaItem();untagged.name="untagged.jpg";untagged.uri="content://test/untagged";
        db.upsertMedia(untagged);
    }
    @Test public void tagGroupNavigationFiltersAndSurvivesRecreation()throws Exception{
        Context c=RuntimeEnvironment.getApplication();AppDatabase db=AppDatabase.get(c);TagGroups groups=new TagGroups(db);long group=groups.create("角色");long a=db.createTag("组内"),b=db.createTag("组外");groups.add(group,a);seedVisibleTags(db,a,b);
        android.os.Bundle saved=new android.os.Bundle();
        try(ActivityController<MainActivity> main=Robolectric.buildActivity(MainActivity.class).setup()){
            choose(main.get(),R.id.navigationTags);View root=main.get().getWindow().getDecorView();
            assertEquals("标签组",((TextView)main.get().findViewById(R.id.title)).getText().toString());drain();assertEquals(3,tagAdapter(root).getCount());
            java.lang.reflect.Field field=MainActivity.class.getDeclaredField("tagBrowser");field.setAccessible(true);
            TagBrowser browser=(TagBrowser)field.get(main.get());
            android.widget.PopupWindow groupsMenu=browser.chooseGroup();
            text(groupsMenu.getContentView(),"角色").performClick();drain();
            assertEquals(1,tagAdapter(root).getCount());assertEquals(a,tagAdapter(root).getItem(0).id);main.saveInstanceState(saved);
        }
        try(ActivityController<MainActivity> main=Robolectric.buildActivity(MainActivity.class).create(saved).start().resume().visible()){
            drain();View root=main.get().getWindow().getDecorView();assertNotNull(text(root,"角色"));assertEquals(1,tagAdapter(root).getCount());assertEquals(a,tagAdapter(root).getItem(0).id);
        }
    }
    @Test public void tagSelectionSurvivesFilteringAndRotationAndBackOnlyCancelsSelection()throws Exception{
        Context c=RuntimeEnvironment.getApplication();AppDatabase db=AppDatabase.get(c);long a=db.createTag("角色甲"),b=db.createTag("作品乙");seedVisibleTags(db,a,b);android.os.Bundle saved=new android.os.Bundle();java.lang.reflect.Field field=MainActivity.class.getDeclaredField("tagBrowser");field.setAccessible(true);
        try(ActivityController<MainActivity> main=Robolectric.buildActivity(MainActivity.class).setup()){
            choose(main.get(),R.id.navigationTags);drain();TagBrowser browser=(TagBrowser)field.get(main.get());int position=0;for(int i=0;i<browser.adapter.getCount();i++)if(browser.adapter.getItem(i).id==a)position=i;
            assertTrue(browser.adapter.onLongClick.test(browser.adapter.getItem(position)));assertTrue(browser.isSelecting());assertTrue(browser.adapter.selected.contains(a));browser.toggle(0);assertFalse(browser.adapter.selected.contains(0L));
            browser.toggleSearch();
            assertEquals(View.GONE,browser.search.getVisibility());
            browser.search.setText("作品乙");
            browser.reload();
            // Publishing the catalog on the main looper queues a second filter pass.
            drain();
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(
                    java.time.Duration.ofMillis(TagBrowser.SEARCH_DEBOUNCE_MS));
            TagBrowser.filterWorker.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            assertFalse(browser.filtering());
            assertEquals(1,browser.adapter.getCount());
            assertEquals(b,browser.adapter.getItem(0).id);
            browser.selectVisible();
            assertEquals(new java.util.LinkedHashSet<>(java.util.Arrays.asList(a,b)),browser.adapter.selected);
            assertEquals("2 / 2 ▾",((TextView)main.get().findViewById(R.id.title)).getText().toString());
            main.saveInstanceState(saved);
        }
        try(ActivityController<MainActivity> main=Robolectric.buildActivity(MainActivity.class).create(saved).start().resume().visible()){
            drain();TagBrowser browser=(TagBrowser)field.get(main.get());assertTrue(browser.isSelecting());assertEquals(2,browser.adapter.selected.size());assertEquals("作品乙",browser.search.getText().toString());main.get().onBackPressed();assertFalse(main.get().isFinishing());assertFalse(browser.isSelecting());assertTrue(browser.adapter.selected.isEmpty());
        }
    }
    @Test public void tagSelectionOverlayNeverClearsTheDisplayedCoverAndRecyclesAllLayouts(){
        try(ActivityController<Activity> host=Robolectric.buildActivity(Activity.class).setup()){
            TagAdapter adapter=new TagAdapter(host.get());Models.Tag tag=new Models.Tag();tag.id=1;tag.name="角色";Models.Tag untagged=new Models.Tag();untagged.name="无标签";adapter.setItems(java.util.Arrays.asList(tag,untagged));androidx.recyclerview.widget.RecyclerView grid=new androidx.recyclerview.widget.RecyclerView(host.get());grid.setLayoutManager(new androidx.recyclerview.widget.GridLayoutManager(host.get(),2));
            for(int mode=0;mode<3;mode++){adapter.presentation(mode,mode==CategoryView.GRID?2:1);TagAdapter.Holder vh=adapter.onCreateViewHolder(grid,mode);adapter.onBindViewHolder(vh,0);View card=vh.card;CoverCards.Holder holder=(CoverCards.Holder)card.getTag();android.graphics.drawable.ColorDrawable image=new android.graphics.drawable.ColorDrawable(0xff123456);holder.image.setImageDrawable(image);adapter.selecting=true;adapter.selected.add(1L);adapter.onBindViewHolder(vh,0,java.util.Collections.singletonList(TagAdapter.PAYLOAD_SELECTION));assertSame(image,holder.image.getDrawable());assertTrue(card.getForeground() instanceof AlbumSelection.Mark);adapter.selected.clear();adapter.onBindViewHolder(vh,0,java.util.Collections.singletonList(TagAdapter.PAYLOAD_SELECTION));assertSame(image,holder.image.getDrawable());assertNull(card.getForeground());adapter.onBindViewHolder(vh,1);assertSame(card,vh.card);assertNull(card.getForeground());assertFalse(card.isActivated());}
        }
    }
}
