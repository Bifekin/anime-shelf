package com.animeshelf.app;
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
        java.lang.reflect.Field tasks=FileJobs.class.getDeclaredField("instance");tasks.setAccessible(true);FileJobs previous=(FileJobs)tasks.get(null);if(previous!=null)previous.close();tasks.set(null,null);c.deleteDatabase("file_tasks.db");
    }
    @Test public void mainToolsAndNestedEditorCanOpen(){
        try(ActivityController<MainActivity> main=Robolectric.buildActivity(MainActivity.class).setup()){
            choose(main.get(),R.id.navigationAll);assertEquals(0,main.get().getResources().getIdentifier("bottomNav","id",main.get().getPackageName()));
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
            assertEquals(0xff171c2a,editor.get().getColor(R.color.text));
        }
    }
    @Test public void backCancelsSelectionAndReloadDoesNotLeaveAnEmptyActionBar()throws Exception{
        try(ActivityController<MainActivity> main=Robolectric.buildActivity(MainActivity.class).setup()){
            choose(main.get(),R.id.navigationAll);java.lang.reflect.Field field=MainActivity.class.getDeclaredField("photosAdapter");field.setAccessible(true);MediaAdapter adapter=(MediaAdapter)field.get(main.get());
            adapter.setSelectionMode(true);adapter.toggle(123);main.get().onBackPressed();assertFalse(adapter.isSelectionMode());assertFalse(main.get().isFinishing());
            adapter.setSelectionMode(true);java.lang.reflect.Method load=MainActivity.class.getDeclaredMethod("loadPhotos");load.setAccessible(true);load.invoke(main.get());assertFalse(adapter.isSelectionMode());
        }
        try(ActivityController<GalleryActivity> gallery=Robolectric.buildActivity(GalleryActivity.class).setup()){
            MediaGridView grid=gallery.get().findViewById(R.id.grid);MediaAdapter adapter=grid.mediaAdapter();adapter.setSelectionMode(true);adapter.toggle(123);gallery.get().findViewById(R.id.btnBack).performClick();assertFalse(adapter.isSelectionMode());assertFalse(gallery.get().isFinishing());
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
        try(ActivityController<MainActivity> main=Robolectric.buildActivity(MainActivity.class).setup()){choose(main.get(),R.id.navigationPending);View root=main.get().getWindow().getDecorView();assertNull(text(root,"保存全部未保存改动"));assertNull(text(root,"查看失败原因"));main.get().findViewById(R.id.topBadge).performClick();PopupMenu menu=org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu();assertEquals("保存全部元数据",menu.getMenu().findItem(4).getTitle());menu.getMenu().performIdentifierAction(5,0);Intent intent=Shadows.shadowOf(main.get()).getNextStartedActivity();assertEquals(MetadataStatusActivity.class.getName(),intent.getComponent().getClassName());}
    }
    @Test public void styledBatchMenuKeepsFileActionsAndDeleteConfirmationDistinct(){
        try(ActivityController<Activity> controller=Robolectric.buildActivity(Activity.class).setup()){
            Activity a=controller.get();java.util.List<Long> ids=java.util.Collections.singletonList(123L);BatchMenu.show(a,ids,null);AlertDialog menu=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();assertEquals(12,menu.getListView().getAdapter().getCount());
            android.widget.ListAdapter adapter=menu.getListView().getAdapter();View fileRow=adapter.getView(6,null,menu.getListView());assertNotNull(text(fileRow,"移动／复制／批量重命名"));assertNotNull(text(fileRow,"文件整理"));menu.getListView().performItemClick(null,6,6);Intent launched=org.robolectric.Shadows.shadowOf(a).getNextStartedActivity();assertEquals(FileTaskActivity.class.getName(),launched.getComponent().getClassName());assertEquals(ids,readSelection(a,launched));
            BatchMenu.show(a,ids,null);menu=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();menu.getListView().performItemClick(null,7,7);AlertDialog confirmation=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();assertEquals("移入回收站",org.robolectric.Shadows.shadowOf(confirmation).getTitle());assertNull(confirmation.getListView());confirmation.dismiss();
        }
    }
    static java.util.List<Long> readSelection(Context c,Intent intent){try{return SelectionStore.read(c,intent.getStringExtra("selection"));}catch(Exception error){throw new AssertionError(error);}}
    @Test public void fileMoveSelectionSurvivesActivityRecreation(){
        Context c=RuntimeEnvironment.getApplication();String selection=SelectionStore.save(c,java.util.Collections.singletonList(123L));Intent intent=new Intent(c,FileTaskActivity.class).putExtra("selection",selection);android.os.Bundle saved=new android.os.Bundle();
        try(ActivityController<FileTaskActivity> activity=Robolectric.buildActivity(FileTaskActivity.class,intent).setup()){activity.get().move=true;activity.saveInstanceState(saved);}
        try(ActivityController<FileTaskActivity> activity=Robolectric.buildActivity(FileTaskActivity.class,intent).create(saved).start().resume().visible()){assertTrue(activity.get().move);assertEquals(java.util.Collections.singletonList(123L),activity.get().ids);}
    }
    @Test public void deleteButtonsOpenOnlyTheTrashConfirmation()throws Exception{
        try(ActivityController<MainActivity> main=Robolectric.buildActivity(MainActivity.class).setup()){
            choose(main.get(),R.id.navigationPending);java.lang.reflect.Field field=MainActivity.class.getDeclaredField("photosAdapter");field.setAccessible(true);MediaAdapter adapter=(MediaAdapter)field.get(main.get());adapter.setSelectionMode(true);adapter.toggle(123);main.get().findViewById(R.id.btnDelete).performClick();
            AlertDialog dialog=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();assertEquals("移入回收站",org.robolectric.Shadows.shadowOf(dialog).getTitle());assertNull("Delete must not open the general batch menu",dialog.getListView());dialog.dismiss();
        }
        try(ActivityController<GalleryActivity> gallery=Robolectric.buildActivity(GalleryActivity.class).setup()){
            MediaAdapter adapter=((MediaGridView)gallery.get().findViewById(R.id.grid)).mediaAdapter();adapter.setSelectionMode(true);adapter.toggle(123);gallery.get().findViewById(R.id.btnDelete).performClick();AlertDialog dialog=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();assertEquals("移入回收站",org.robolectric.Shadows.shadowOf(dialog).getTitle());assertNull(dialog.getListView());dialog.dismiss();
        }
    }
    static void drain(){try{TaskUi.worker.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();}catch(Exception e){throw new AssertionError(e);}}
    @Test public void trashScreenRecordsTheTaskAndReportsSuccessOnlyAfterItCompletes()throws Exception{
        Context c=RuntimeEnvironment.getApplication();java.io.File image=new java.io.File(c.getFilesDir(),"trash-screen.png");byte[] bytes={1,2,3};java.nio.file.Files.write(image.toPath(),bytes);AppDatabase db=AppDatabase.get(c);Models.MediaItem media=new Models.MediaItem();media.name=image.getName();media.path=image.getAbsolutePath();media.uri=android.net.Uri.fromFile(image).toString();media.mime="image/png";media.relativePath="Test/";long id=db.upsertMedia(media);String token=SelectionStore.save(c,java.util.Collections.singletonList(id));
        Intent intent=new Intent(c,TrashActivity.class).putExtra("selection",token);
        try(ActivityController<TrashActivity> screen=Robolectric.buildActivity(TrashActivity.class,intent).setup()){
            drain();drain();assertTrue("Recording a task is not completion",image.exists());assertFalse(screen.get().isFinishing());assertNotEquals(Activity.RESULT_OK,org.robolectric.Shadows.shadowOf(screen.get()).getResultCode());
            Intent launched=org.robolectric.Shadows.shadowOf(screen.get()).getNextStartedActivity();assertEquals(FileJobsActivity.class.getName(),launched.getComponent().getClassName());String task=launched.getStringExtra("task");assertNotNull(task);FileJobs.get(c).run(task,text->{});assertFalse("Original path must be removed",image.exists());
            assertTrue("Archived image must exist",new java.io.File(db.getMedia(id).path).isFile());assertFalse(screen.get().isFinishing());
            screen.get().onActivityResult(TrashActivity.JOB,Activity.RESULT_CANCELED,null);
            assertTrue(screen.get().isFinishing());assertEquals(Activity.RESULT_OK,org.robolectric.Shadows.shadowOf(screen.get()).getResultCode());
        }
        new FileOperations(c).restore(db.getMedia(id),null);assertArrayEquals(bytes,java.nio.file.Files.readAllBytes(image.toPath()));
    }
    static View text(View root,String value){
        if(root instanceof TextView&&value.contentEquals(((TextView)root).getText()))return root;
        if(root instanceof ViewGroup)for(int i=0;i<((ViewGroup)root).getChildCount();i++){View found=text(((ViewGroup)root).getChildAt(i),value);if(found!=null)return found;}return null;
    }
    static TagAdapter tagAdapter(View root){
        if(root instanceof AbsListView&&((AbsListView)root).getAdapter() instanceof TagAdapter)return (TagAdapter)((AbsListView)root).getAdapter();
        if(root instanceof ViewGroup)for(int i=0;i<((ViewGroup)root).getChildCount();i++){TagAdapter found=tagAdapter(((ViewGroup)root).getChildAt(i));if(found!=null)return found;}return null;
    }
    @Test public void tagGroupNavigationFiltersAndSurvivesRecreation(){
        Context c=RuntimeEnvironment.getApplication();AppDatabase db=AppDatabase.get(c);TagGroups groups=new TagGroups(db);long group=groups.create("角色");long a=db.createTag("组内"),b=db.createTag("组外");groups.add(group,a);
        android.os.Bundle saved=new android.os.Bundle();
        try(ActivityController<MainActivity> main=Robolectric.buildActivity(MainActivity.class).setup()){
            choose(main.get(),R.id.navigationTags);View root=main.get().getWindow().getDecorView();
            assertEquals("标签组",((TextView)main.get().findViewById(R.id.title)).getText().toString());drain();assertEquals(3,tagAdapter(root).getCount());
            text(root," · 全部标签").performClick();PopupMenu dialog=org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu();dialog.getMenu().performIdentifierAction(2,0);drain();
            assertEquals(1,tagAdapter(root).getCount());assertEquals(a,tagAdapter(root).getItem(0).id);main.saveInstanceState(saved);
        }
        try(ActivityController<MainActivity> main=Robolectric.buildActivity(MainActivity.class).create(saved).start().resume().visible()){
            drain();View root=main.get().getWindow().getDecorView();assertNotNull(text(root," · 角色"));assertEquals(1,tagAdapter(root).getCount());assertEquals(a,tagAdapter(root).getItem(0).id);
        }
    }
    @Test public void tagSelectionSurvivesFilteringAndRotationAndBackOnlyCancelsSelection()throws Exception{
        Context c=RuntimeEnvironment.getApplication();AppDatabase db=AppDatabase.get(c);long a=db.createTag("角色甲"),b=db.createTag("作品乙");android.os.Bundle saved=new android.os.Bundle();java.lang.reflect.Field field=MainActivity.class.getDeclaredField("tagBrowser");field.setAccessible(true);
        try(ActivityController<MainActivity> main=Robolectric.buildActivity(MainActivity.class).setup()){
            choose(main.get(),R.id.navigationTags);drain();TagBrowser browser=(TagBrowser)field.get(main.get());int position=0;for(int i=0;i<browser.adapter.getCount();i++)if(browser.adapter.getItem(i).id==a)position=i;
            assertTrue(browser.grid.getOnItemLongClickListener().onItemLongClick(browser.grid,null,position,a));assertTrue(browser.isSelecting());assertTrue(browser.adapter.selected.contains(a));browser.toggle(0);assertFalse(browser.adapter.selected.contains(0L));
            browser.toggleSearch();assertEquals(View.GONE,browser.search.getVisibility());browser.search.setText("作品乙");browser.reload();drain();browser.selectVisible();assertEquals(new java.util.LinkedHashSet<>(java.util.Arrays.asList(a,b)),browser.adapter.selected);assertEquals("已选 2 个标签",((TextView)main.get().findViewById(R.id.title)).getText().toString());main.saveInstanceState(saved);
        }
        try(ActivityController<MainActivity> main=Robolectric.buildActivity(MainActivity.class).create(saved).start().resume().visible()){
            drain();TagBrowser browser=(TagBrowser)field.get(main.get());assertTrue(browser.isSelecting());assertEquals(2,browser.adapter.selected.size());assertEquals("作品乙",browser.search.getText().toString());main.get().onBackPressed();assertFalse(main.get().isFinishing());assertFalse(browser.isSelecting());assertTrue(browser.adapter.selected.isEmpty());
        }
    }
    @Test public void tagSelectionOverlayNeverClearsTheDisplayedCoverAndRecyclesAllLayouts(){
        try(ActivityController<Activity> host=Robolectric.buildActivity(Activity.class).setup()){
            TagAdapter adapter=new TagAdapter(host.get());Models.Tag tag=new Models.Tag();tag.id=1;tag.name="角色";Models.Tag untagged=new Models.Tag();untagged.name="无标签";adapter.setItems(java.util.Arrays.asList(tag,untagged));GridView grid=new GridView(host.get());
            for(int mode=0;mode<4;mode++){adapter.presentation(mode,2);View card=adapter.getView(0,null,grid);TagAdapter.Holder holder=(TagAdapter.Holder)card.getTag();android.graphics.drawable.ColorDrawable image=new android.graphics.drawable.ColorDrawable(0xff123456);holder.cover.setImageDrawable(image);adapter.selecting=true;adapter.selected.add(1L);adapter.selection(holder);assertSame(image,holder.cover.getDrawable());assertEquals(View.VISIBLE,holder.shade.getVisibility());adapter.selected.clear();adapter.selection(holder);assertSame(image,holder.cover.getDrawable());assertEquals(View.GONE,holder.shade.getVisibility());View recycled=adapter.getView(1,card,grid);assertSame(card,recycled);assertEquals(View.GONE,holder.check.getVisibility());assertFalse(holder.root.isActivated());}
        }
    }
}
