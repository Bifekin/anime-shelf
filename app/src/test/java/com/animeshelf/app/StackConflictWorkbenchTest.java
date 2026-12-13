package com.animeshelf.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import androidx.recyclerview.widget.RecyclerView;
import java.io.File;
import java.nio.file.Files;
import java.util.List;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk={29,34},qualifiers="zh-rCN-w360dp-h720dp-mdpi")
public class StackConflictWorkbenchTest {
    private final StackRepositoryTest fixture=new StackRepositoryTest();
    private AppDatabase db;
    private FileJobs jobs;
    private int updates;

    @Before public void setup() throws Exception {
        fixture.prepare();
        db=fixture.db;
        jobs=FileJobs.get(fixture.context);
    }

    private long add(String folder,long modified,int content) throws Exception {
        return add(folder,modified,content,"same.jpg");
    }

    private long add(String folder,long modified,int content,String name) throws Exception {
        Models.MediaItem item=new Models.MediaItem();
        item.mime="image/jpeg";
        item.name=name;
        item.width=item.height=10;
        item.size=4;
        item.dateModified=modified;
        File file=new File(fixture.context.getFilesDir(),folder+name);
        File parent=java.util.Objects.requireNonNull(file.getParentFile());
        assertTrue(parent.isDirectory()||parent.mkdirs());
        Files.write(file.toPath(),new byte[]{3,1,4,(byte)content});
        assertTrue(file.setLastModified(modified));
        var registered=new FileOperations(fixture.context).location(item,new StorageAccess.Ref(null,parent),
                new StorageAccess.Ref(null,file),item.name);
        // A Windows drive letter must be in the URI path, not in the authority (API 29).
        registered.uri=file.toURI().toASCIIString();
        return db.upsertMedia(registered);
    }

    private static void drain(){
        for(int i=0;i<3;i++)ActivitySmokeTest.drain();
    }

    private static RecyclerView grid(View v){
        if(v instanceof RecyclerView recycler)return recycler;
        if(v instanceof ViewGroup parent)for(int i=0;i<parent.getChildCount();i++){
            RecyclerView found=grid(parent.getChildAt(i));
            if(found!=null)return found;
        }
        return null;
    }

    private AlertDialog local(Activity a,List<Long> ids,LibraryQuery scope)throws Exception {
        Button anchor=new Button(a);
        a.setContentView(anchor);
        var menu=SelectionActions.show(a,anchor,ids,scope,()->updates++);
        drain();
        assertNotNull("Missing explicit same-folder dedup action",menu.getMenu().findItem(49));
        assertTrue(menu.getMenu().performIdentifierAction(49,0));
        menu.dismiss();
        drain();
        StackConflictWorkbenchDialog.contentChecks.submit(()->{}).get(20,java.util.concurrent.TimeUnit.SECONDS);
        drain();
        AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(dialog.isShowing());
        GalleryInteractionTest.layout(dialog.getWindow().getDecorView(),340,690);
        return dialog;
    }

    @Test public void localCopiesInDifferentFoldersUseIndependentKeepersWithoutAnIndex()throws Exception{
        long one=add("Alpha/",1700000000000L,1,"one.jpg"),two=add("Alpha/",1700000001000L,1,"two.jpg");
        long three=add("Beta/",1700000002000L,1,"three.jpg"),four=add("Beta/",1700000003000L,1,"four.jpg");
        long other=add("Alpha/",1700000004000L,3,"different.jpg");
        db.addTagToMedia(one,"原始","MANUAL",1);
        db.addTagToMedia(two,"合并","MANUAL",1);
        db.setRating(two,4);
        db.setFavorite(two,true);
        long album=db.createAlbum("相册",null,false,null);
        db.addToAlbum(album,List.of(two));
        try(var host=Robolectric.buildActivity(Activity.class).setup().visible()){
            var dialog=local(host.get(),List.of(one,two,three,four,other),new LibraryQuery());
            View root=dialog.getWindow().getDecorView();
            assertNotNull(ActivitySmokeTest.text(root,"合并同图 · 1 / 2"));
            assertTrue(grid(root).getChildAt(0).performClick());
            assertTrue(ActivitySmokeTest.text(root,"合并 2 组同图").performClick());
            var confirm=ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(jobs.list().isEmpty());
            confirm.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            drain();
            assertEquals(1,jobs.list().size());
            String task=Shadows.shadowOf(RuntimeEnvironment.getApplication()).getNextStartedService().getStringExtra("task");
            assertEquals(2,jobs.items(task).size());
            jobs.run(task,ignored->{});
            assertEquals("COMPLETE",jobs.summary(task).status);
            assertEquals(2,db.getTagsForMedia(one).size());
            assertEquals(4,db.getMedia(one).rating);
            assertTrue(db.getMedia(one).favorite);
            assertEquals("PENDING",new SidecarManager(fixture.context,db).job(one).status);
            assertEquals(1,android.database.DatabaseUtils.longForQuery(db.getReadableDatabase(),
                    "SELECT COUNT(*) FROM album_items WHERE album_id="+album+" AND media_id="+one,null));
            for(long id:List.of(one,four,other))assertEquals(0,db.mediaState(id));
            for(long id:List.of(two,three))assertEquals(1,db.mediaState(id));
        }
    }

    private SameFolderCopies.Plan scan(Activity a,List<Long> ids,LibraryQuery query)throws Exception{
        return SameFolderCopies.scan(a,ids,query,SameFolderCopies.Scope.capture(a,query),()->false,text->{});
    }

    @Test public void localCompleteCollapsedStackAndStackPageProtectUnselectedMembers()throws Exception{
        long a=add("V/",1700000000000L,7,"first.jpg"),b=add("V/",1700000001000L,7,"second.jpg");
        var query=new LibraryQuery();
        query.foldStacks=true;
        long stack=new StackRepository(db).group(List.of(a,b),query);
        try(var host=Robolectric.buildActivity(Activity.class).setup().visible()){
            var owner=host.get();
            var cards=new StackSelection.Targets(List.of(b),List.of(new StackSelection.Card(stack,2)),2);
            StackUi.setWholeGroupEnabled(owner,false);
            Button anchor=new Button(owner);owner.setContentView(anchor);
            var menu=SelectionActions.show(owner,anchor,cards,query,null);
            assertNull(menu.getMenu().findItem(49));
            menu.dismiss();
            StackUi.setWholeGroupEnabled(owner,true);
            var page=new LibraryQuery();page.mode="stack";page.id=stack;
            assertEquals(1,scan(owner,List.of(a,b),page).groups().size());
            assertTrue(scan(owner,List.of(a),page).groups().isEmpty());
            var dialog=local(owner,cards,query);
            View root=dialog.getWindow().getDecorView();
            assertEquals(2,grid(root).getAdapter().getItemCount());
            ActivitySmokeTest.text(root,"合并并回收副本").performClick();
            ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            drain();
            assertEquals(1,jobs.list().size());
            String task=Shadows.shadowOf(RuntimeEnvironment.getApplication()).getNextStartedService().getStringExtra("task");
            jobs.run(task,ignored->{});
            assertEquals("COMPLETE",jobs.summary(task).status);
            assertEquals(1,db.mediaState(a));assertEquals(0,db.mediaState(b));
            assertEquals(1700000001000L,new File(db.getMedia(b).path).lastModified());
        }
    }

    @Test public void localScopeAndByteChecksRejectUnselectedVersionsVolumesAndHiddenImages()throws Exception{
        long a=add("One/",1700000000000L,1,"one.jpg"),b=add("One/",1700000001000L,1,"two.jpg");
        long c=add("One/",1700000002000L,2,"other.jpg"),d=add("One/",1700000003000L,1,"more.jpg");
        var ids=List.of(a,b,c,d);
        try(var host=Robolectric.buildActivity(Activity.class).setup().visible()){
            var owner=host.get();var query=new LibraryQuery();
            long album=db.createAlbum("Subset",null,false,null);
            db.addToAlbum(album,List.of(a,c));
            var subset=new LibraryQuery();subset.mode="album";subset.id=album;
            assertTrue(scan(owner,ids,subset).groups().isEmpty());
            db.addToAlbum(album,List.of(b));
            assertEquals(List.of(a,b),scan(owner,ids,subset).groups().get(0).members());
            query.filename="one.jpg";
            assertTrue(scan(owner,ids,query).groups().isEmpty());
            query.filename="";
            var sql=db.getWritableDatabase();
            sql.execSQL("UPDATE media SET volume='externalOther' WHERE id="+d);
            assertEquals(List.of(a,b),scan(owner,ids,query).groups().get(0).members());
            sql.execSQL("UPDATE media SET hidden=1 WHERE id="+b);
            assertTrue(scan(owner,ids,query).groups().isEmpty());
            sql.execSQL("UPDATE media SET hidden=0 WHERE id="+b);
            for(String flag:List.of("offline","is_video","excluded")){
                sql.execSQL("UPDATE media SET "+flag+"=1 WHERE id="+b);
                assertTrue(scan(owner,ids,query).groups().isEmpty());
                sql.execSQL("UPDATE media SET "+flag+"=0 WHERE id="+b);
            }
            new StackRepository(db).group(List.of(a,b,c),query);
            assertTrue(scan(owner,ids,query).groups().isEmpty());
            assertTrue(scan(owner,List.of(a,b),query).groups().isEmpty());
            assertTrue(jobs.list().isEmpty());
        }
    }

    @Test public void localCancelAndChangedFileCannotSubmit()throws Exception{
        long a=add("V/",1700000000000L,7,"first.jpg"),b=add("V/",1700000001000L,7,"second.jpg");
        db.addTagToMedia(a,"不可写入","MANUAL",1);
        try(var host=Robolectric.buildActivity(Activity.class).setup().visible()){
            var owner=host.get();var query=new LibraryQuery();var ids=List.of(a,b);
            java.util.concurrent.atomic.AtomicBoolean stop=new java.util.concurrent.atomic.AtomicBoolean();
            assertThrows(java.io.IOException.class,()->SameFolderCopies.scan(owner,ids,query,
                    SameFolderCopies.Scope.capture(owner,query),stop::get,text->stop.set(true)));
            var dialog=local(owner,ids,query);
            View root=dialog.getWindow().getDecorView();
            ActivitySmokeTest.text(root,"合并并回收副本").performClick();
            ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
            drain();
            assertTrue(jobs.list().isEmpty());
            File file=new File(db.getMedia(a).path);
            long stamp=file.lastModified();
            Files.write(file.toPath(),new byte[]{3,1,4,9});
            assertTrue(file.setLastModified(stamp));
            ActivitySmokeTest.text(root,"合并并回收副本").performClick();
            ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            drain();
            assertTrue(jobs.list().isEmpty());
            assertTrue(db.getTagsForMedia(b).isEmpty());
            assertEquals(0,db.mediaState(a));assertEquals(0,db.mediaState(b));
        }
    }

    @Test public void localSingleShowsSkipsAndStopsIfSelectionModeChanges()throws Exception{
        long a=add("Art/",1700000000000L,1,"first.jpg"),b=add("Art/",1700000001000L,1,"second.jpg");
        long other=add("Art/",1700000002000L,9,"other.jpg");
        try(var host=Robolectric.buildActivity(Activity.class).setup().visible()){
            var owner=host.get();
            var dialog=local(owner,List.of(a,b,other),new LibraryQuery());
            ActivitySmokeTest.text(dialog.getWindow().getDecorView(),"合并并回收副本").performClick();
            AlertDialog confirm=ShadowAlertDialog.getLatestAlertDialog();
            android.widget.TextView message=confirm.findViewById(android.R.id.message);
            assertTrue(message.getText().toString(),message.getText().toString().contains("同目录无可合并副本 1 张"));
            StackUi.setWholeGroupEnabled(owner,!StackUi.wholeGroupEnabled(owner));
            confirm.getButton(AlertDialog.BUTTON_POSITIVE).performClick();drain();
            assertTrue(jobs.list().isEmpty());
        }
    }

    @Test public void localRevalidatesAlbumBeforeWriteAndDoesNotTrustRecordedHash()throws Exception{
        long a=add("Art/",1700000000000L,1,"first.jpg"),b=add("Art/",1700000001000L,1,"second.jpg");
        long other=add("Art/",1700000002000L,9,"other.jpg");
        var sql=db.getWritableDatabase();
        sql.execSQL("UPDATE media SET hash=printf('%064d',4) WHERE id IN("+a+","+other+")");
        try(var host=Robolectric.buildActivity(Activity.class).setup().visible()){
            var owner=host.get();
            var selection=List.of(a,b,other);
            long album=db.createAlbum("待核对",null,false,null);
            db.addToAlbum(album,selection);
            var query=new LibraryQuery();query.mode="album";query.id=album;
            var plan=scan(owner,selection,query);
            assertEquals(List.of(a,b),plan.groups().get(0).members());
            sql.execSQL("DELETE FROM album_items WHERE album_id="+album+" AND media_id="+b);
            assertThrows(java.io.IOException.class,()->plan.requireScope(owner,db,java.util.Set.of(a,b)));
            assertTrue(jobs.list().isEmpty());
        }
    }

    @Test @Config(sdk=34) public void localLargeSelectionHashesOnlyPossibleCopies()throws Exception{
        var ids=new java.util.ArrayList<Long>();
        db.getWritableDatabase().beginTransaction();
        try{
            for(int i=0;i<202;i++){
                ids.add(add("Bulk/",1700000000000L+i*1000L,i,"a"+i+".jpg"));
                ids.add(add("Bulk/",1700000000000L+i*1000L,i,"b"+i+".jpg"));
            }
            for(int i=0;i<25;i++)ids.add(add("Solo"+i+"/",1700000000000L,1,"other.jpg"));
            db.getWritableDatabase().setTransactionSuccessful();
        }finally{db.getWritableDatabase().endTransaction();}
        try(var host=Robolectric.buildActivity(Activity.class).setup().visible()){
            long started=System.nanoTime();
            var plan=scan(host.get(),ids,new LibraryQuery());
            System.out.println("MERGE105 selected="+ids.size()+" hashed="+plan.hashed()+" groups="+plan.groups().size()
                    +" ms="+((System.nanoTime()-started)/1_000_000));
            assertEquals(202,plan.groups().size());
            assertEquals(404,plan.hashed());
            assertEquals(1,plan.directories());
            assertTrue(jobs.list().isEmpty());
        }
    }

    private View open(Activity a,List<Long> ids,LibraryQuery query) throws Exception {
        Button anchor=new Button(a);
        a.setContentView(anchor);
        var menu=SelectionActions.show(a,anchor,ids,query,()->updates++);
        drain();
        assertNull(menu.getMenu().findItem(40));
        assertNotNull(menu.getMenu().findItem(47));
        assertTrue(menu.getMenu().performIdentifierAction(47,0));
        menu.dismiss();
        drain();
        StackConflictWorkbenchDialog.contentChecks.submit(()->{}).get(15,java.util.concurrent.TimeUnit.SECONDS);
        ActivitySmokeTest.drain();
        AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(dialog.isShowing());
        View root=dialog.getWindow().getDecorView();
        GalleryInteractionTest.layout(root,340,690);
        assertNotNull(ActivitySmokeTest.text(root,"跨目录堆叠处理"));
        for(String text:List.of("忽略此组","上一组","跳过","一键去重同图")){
            View button=ActivitySmokeTest.text(root,text);
            assertTrue(text,button==null||!button.isShown());
        }
        assertTrue(jobs.list().isEmpty());
        return root;
    }

    @Test @Config(sdk=34,qualifiers="zh-rCN-w360dp-h720dp-mdpi")
    public void smallPanelWrapsAndFiveHundredCardsStayRecycled() throws Exception {
        var ids=new java.util.ArrayList<Long>();
        for(int i=0;i<500;i++){
            String folder=(i%2==0?"Art/":"Backup/")+"Collection/Folder/";
            ids.add(fixture.image("version-"+i+".jpg",folder,1700000000000L+i,100,100,i+1).id);
        }
        try(var host=Robolectric.buildActivity(Activity.class).setup().visible()){
            int previousHeight=0;
            for(int count:new int[]{2,20,100,500}){
                View root=open(host.get(),ids.subList(0,count),new LibraryQuery());
                var list=grid(root);
                View panel=(View)list.getParent();
                panel.measure(View.MeasureSpec.makeMeasureSpec(340,View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(690,View.MeasureSpec.AT_MOST));
                panel.layout(0,0,340,panel.getMeasuredHeight());
                assertEquals(count,list.getAdapter().getItemCount());
                assertTrue(list.getChildCount()>0&&list.getChildCount()<=12);
                assertTrue(list.getHeight()>100);
                if(count==2)previousHeight=panel.getHeight();
                else assertTrue("two="+previousHeight+" count="+count+" height="+panel.getHeight()
                        +" list="+list.getHeight()+" first="+list.getChildAt(0).getHeight(),previousHeight<panel.getHeight());
                View action=ActivitySmokeTest.text(panel,"汇聚并堆叠");
                if(!action.isShown())action=ActivitySmokeTest.text(panel,"操作");
                assertTrue(action.isShown()&&action.isEnabled());
                android.graphics.Rect visible=new android.graphics.Rect();
                assertTrue(action.getGlobalVisibleRect(visible));
                assertTrue(visible.height()>=44);
                list.scrollToPosition(count-1);
                GalleryInteractionTest.layout(list,list.getWidth(),list.getHeight());
                assertNotNull(list.findViewHolderForAdapterPosition(count-1));
                assertTrue(action.getGlobalVisibleRect(visible));
                assertTrue(visible.height()>=44);
                dialogClose();
            }
        }
    }
    private static void dialogClose(){
        ShadowAlertDialog.getLatestAlertDialog().dismiss();
        drain();
    }

    @Test @Config(sdk=34,qualifiers="zh-rCN-w640dp-h320dp-land-mdpi")
    public void compactMenuDoesNotBypassConfirmation() throws Exception {
        long first=add("One/",1700000000000L,3),second=add("Two/",1700000001000L,3);
        try(var host=Robolectric.buildActivity(Activity.class).setup().visible()){
            View root=open(host.get(),List.of(first,second),new LibraryQuery());
            GalleryInteractionTest.layout(root,610,260);
            View more=ActivitySmokeTest.text(root,"操作");
            assertTrue(more.isShown());
            assertTrue(more.getGlobalVisibleRect(new android.graphics.Rect()));
            assertTrue(more.performClick());
            var menu=ShadowAlertDialog.getLatestAlertDialog().getListView();
            assertEquals("合并并回收副本",menu.getItemAtPosition(0));
            menu.performItemClick(null,0,0);
            drain();
            var confirm=ShadowAlertDialog.getLatestAlertDialog();
            assertNotNull(confirm.getButton(AlertDialog.BUTTON_POSITIVE));
            assertTrue(confirm.getButton(AlertDialog.BUTTON_NEGATIVE).performClick());
            drain();
            assertTrue(jobs.list().isEmpty());
        }
    }

    @Test @Config(sdk=34,qualifiers="zh-rCN-w360dp-h720dp-mdpi")
    public void rotationKeepsManualPrimaryWithoutSubmitting()throws Exception{
        long first=add("East/",1700000000000L,1),second=add("West/",1700000001000L,1);
        try(var host=Robolectric.buildActivity(Activity.class).setup().visible()){
            View root=open(host.get(),List.of(first,second),new LibraryQuery());
            assertTrue(grid(root).getChildAt(0).performClick());
            host.recreate();
            drain();
            StackConflictWorkbenchDialog.contentChecks.submit(()->{}).get(15,java.util.concurrent.TimeUnit.SECONDS);
            drain();
            AlertDialog restored=ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(restored.isShowing());
            View content=restored.getWindow().getDecorView();
            GalleryInteractionTest.layout(content,340,690);
            assertTrue(grid(content).getChildAt(0).isSelected());
            assertTrue(jobs.list().isEmpty());
            dialogClose();
        }
    }

    @Test public void mixedVideosAndImagesDoNotOfferAnIncompleteCrossDirectoryMove() throws Exception {
        long first=add("First/",1700000000000L,1);
        long second=add("Second/",1700000001000L,2);
        long video=fixture.image("clip.mp4","Activity/",1700000002000L,10,10,10).id;
        db.getWritableDatabase().execSQL("UPDATE media SET is_video=1 WHERE id=?",new Object[]{video});
        try(var host=Robolectric.buildActivity(Activity.class).setup().visible()){
            Activity a=host.get();
            Button anchor=new Button(a);
            a.setContentView(anchor);
            var menu=SelectionActions.show(a,anchor,List.of(first,second,video),new LibraryQuery(),()->updates++);
            drain();
            assertNull(menu.getMenu().findItem(47));
            menu.dismiss();
        }
    }

    @Test public void keepingOnlyTheStackCoverLeavesItsOtherVersionsUntouched() throws Exception {
        long first=add("First/",1700000000000L,1);
        long other=add("First/",1700000001000L,2,"variant.jpg");
        long stack=fixture.stacks.group(List.of(first,other),null);
        long copy=add("Second/",1700000002000L,1);
        var selection=new SimilarReview(fixture.context)
                .singleCrossDirectoryGroup(List.of(first,copy),new LibraryQuery());
        var a=db.getMedia(first);
        var b=db.getMedia(copy);
        a.hash=b.hash=StorageAccess.hash(new byte[]{3,1,4,1});
        var unsafe=new MediaMetadataMerger.Choice(selection.group(),copy,List.of(a,b));
        long epoch=FileJobs.epoch(fixture.context);
        assertThrows(java.io.IOException.class,()->MediaMetadataMerger.mergeUnion(fixture.context,List.of(unsafe),epoch));
        assertTrue(jobs.list().isEmpty());
        var safe=new MediaMetadataMerger.Choice(selection.group(),first,List.of(a,b));
        String task=MediaMetadataMerger.mergeUnion(fixture.context,List.of(safe),epoch);
        jobs.run(task,ignored->{});
        assertEquals("COMPLETE",jobs.summary(task).status);
        assertEquals(stack,db.getMedia(first).stackId);
        assertEquals(stack,db.getMedia(other).stackId);
        assertEquals(1,db.mediaState(copy));
    }

    @Test public void ordinaryGalleryComparesThenMergesOnlyAfterConfirmation() throws Exception {
        long first=add("First/",1700000000000L,1);
        long second=add("Second/",1700000001000L,1);
        db.setFavorite(first,true);
        db.setRating(first,5);
        db.addTagToMedia(second,"风景","MANUAL",1);
        db.getFolderTreeDefinitions();
        try(var host=Robolectric.buildActivity(Activity.class).setup().visible()){
            Activity a=host.get();
            View root=open(a,List.of(first,second),new LibraryQuery());
            RecyclerView grid=grid(root);
            assertNotNull("File digest check must complete before testing merge",
                    ActivitySmokeTest.text(root,"完全同图 · 同名 · 2 张"));
            assertEquals(2,grid.getChildCount());
            View left=grid.getChildAt(0),right=grid.getChildAt(1);
            assertEquals(left.getWidth(),right.getWidth(),1);
            assertTrue(right.isSelected());
            assertNotNull(ActivitySmokeTest.text(root,"+收藏"));
            assertNotNull(ActivitySmokeTest.text(root,"评分提升至 5 星"));
            assertTrue(left.performLongClick());
            Intent viewer=Shadows.shadowOf(a).getNextStartedActivity();
            assertTrue(viewer.getBooleanExtra("readOnlyReview",false));
            assertArrayEquals(new long[]{first},viewer.getLongArrayExtra("ids"));
            assertTrue(left.performClick());
            GalleryInteractionTest.layout(grid,320,400);
            assertTrue(left.isSelected());
            assertNotNull(ActivitySmokeTest.text(root,"+风景"));
            View merge=ActivitySmokeTest.text(root,"合并并回收副本");
            assertTrue(merge.isEnabled());
            assertTrue(merge.performClick());
            AlertDialog confirmation=ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(jobs.list().isEmpty());
            assertTrue(confirmation.getButton(AlertDialog.BUTTON_POSITIVE).performClick());
            drain();
            assertEquals(1,updates);
            Intent request=Shadows.shadowOf(RuntimeEnvironment.getApplication()).getNextStartedService();
            String task=request.getStringExtra("task");
            assertEquals("TRASH",jobs.summary(task).operation);
            assertEquals(1,jobs.items(task).size());
            assertEquals(second,jobs.items(task).get(0).media);
            assertEquals("风景",db.getTagsForMedia(first).get(0).name);
            jobs.run(task,ignored->{});
            assertEquals("COMPLETE",jobs.summary(task).status);
            assertEquals(0,db.mediaState(first));
            assertEquals(1,db.mediaState(second));
        }
    }

    @Test public void albumWithStaleMatchingHashesOffersOnlyMoveAndOtherDirectory() throws Exception {
        long first=add("First/",1700000000000L,1);
        long second=add("Second/",1700000001000L,2);
        List<Long> ids=List.of(first,second);
        db.getWritableDatabase().execSQL("UPDATE media SET hash=?",new Object[]{"e".repeat(64)});
        LibraryQuery scope=new LibraryQuery();
        scope.mode="album";
        scope.id=db.createAlbum("精选",null,false,null);
        db.addToAlbum(scope.id,ids);
        try(var host=Robolectric.buildActivity(Activity.class).setup().visible()){
            Activity a=host.get();
            View root=open(a,ids,scope);
            assertNotNull(ActivitySmokeTest.text(root,"跨目录 · 同名 · 2 张"));
            assertFalse(ActivitySmokeTest.text(root,"合并并回收副本").isEnabled());
            assertTrue(ActivitySmokeTest.text(root,"汇聚并堆叠").isEnabled());
            assertTrue(ActivitySmokeTest.text(root,"选其他目录…").performClick());
            Intent intent=Shadows.shadowOf(a).getNextStartedActivity();
            assertEquals(DestinationPickerActivity.class.getName(),intent.getComponent().getClassName());
            FileActionUi picker=FileActionUi.get(a);
            assertEquals("converge",picker.action);
            assertEquals(ids,picker.ids);
            assertEquals(scope.id,LibraryQuery.parse(picker.convergeScope).id);
            assertTrue(jobs.list().isEmpty());
            assertEquals(0,updates);
        }
    }
}
