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
@Config(sdk={29,34},qualifiers="w360dp-h720dp-mdpi")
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
