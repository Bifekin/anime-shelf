package com.animeshelf.app;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.view.View;
import java.io.*;
import java.nio.file.Files;
import java.util.*;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.util.ReflectionHelpers;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class VaultTaskRegressionTest {
    @Rule public final TemporaryFolder temporary=new TemporaryFolder();
    @Before public void setup()throws Exception{new ActivitySmokeTest().setup();}

    @Test public void pausedBatchResumesWithOneVerifiedCopyPerSourceAndNoPlaintextTaskNames()throws Exception{
        Context context=RuntimeEnvironment.getApplication();
        FileJobs jobs=FileJobs.get(context);
        File sourceDir=temporary.newFolder().getCanonicalFile();
        File vaultDir=temporary.newFolder();
        List<File> originals=new ArrayList<>();
        List<VaultRepository.Source> sources=new ArrayList<>();
        for(int index=0;index<300;index++){
            File original=new File(sourceDir,"private-"+index+".jpg");
            Files.write(original.toPath(),new byte[]{1,2,(byte)index});
            originals.add(original);
            VaultRepository.Source source=new VaultRepository.Source(original.getName(),"Pictures/Test",
                    ()->new FileInputStream(original),null,null,"ABSENT");
            source.originalDirectory="primary:Pictures/Test";
            source.modified=original.lastModified();
            source.localOriginal=original;
            sources.add(source);
        }
        var files=new VaultFiles.Directory(vaultDir);
        String recovery=VaultRepository.newCode();
        VaultRepository vault=VaultRepository.create(files,"a sufficiently long password".toCharArray(),recovery);
        String task=jobs.createVault(vault,sources);
        List<FileJobs.Item> items=jobs.items(task);
        assertEquals(300,items.size());
        assertNull(items.get(0).name);
        assertNull(items.get(0).sourcePath);
        assertFalse(items.get(0).sourceProof.contains(originals.get(0).getName()));
        assertEquals(1,jobs.countLogs(true));
        jobs.run(task,text->{});
        assertEquals("PAUSED",jobs.summary(task).status);
        assertTrue(originals.get(0).isFile());

        VaultMoveJobs.launch(context,task,vault);
        try{jobs.run(task,text->{if("1 / 300".equals(text))jobs.cancel(task);});}
        finally{VaultMoveJobs.release(task);}
        assertEquals("PAUSED",jobs.summary(task).status);
        assertEquals(1,jobs.summary(task).done);
        var service=Robolectric.buildService(FileJobService.class).create();
        try{
            android.app.Notification notice=service.get().notification(task,"移入保险箱 · 1 / 300");
            assertEquals(300,notice.extras.getInt(android.app.Notification.EXTRA_PROGRESS_MAX));
            assertEquals(1,notice.extras.getInt(android.app.Notification.EXTRA_PROGRESS));
        }finally{service.destroy();}
        assertFalse(originals.get(0).exists());
        assertTrue(originals.get(1).isFile());

        VaultRepository reopened=VaultRepository.open(files,recovery.toCharArray(),true);
        VaultMoveJobs.launch(context,task,reopened);
        try{
            jobs.run(task,text->{});
            assertEquals("COMPLETE",jobs.summary(task).status);
            assertEquals(300,jobs.summary(task).done);
            assertEquals(0,jobs.countLogs(true));
            assertEquals(300,reopened.assets().size());
            assertTrue(reopened.assets().stream().allMatch(row->row.optLong("added")>0));
            assertTrue(originals.stream().noneMatch(File::exists));
            assertTrue(jobs.items(task).stream().allMatch(item->item.sourceProof==null));
            assertTrue(files.names().stream().filter(name->name.startsWith("c-")).count()<=15);
        }finally{VaultMoveJobs.release(task);}
    }

    @Test public void bulkRestoreCommitsOncePerBatchAndKeepsConflictingOriginals()throws Exception{
        Context context=RuntimeEnvironment.getApplication();
        String folderName="vault-restore-"+UUID.randomUUID();
        File originals=new File(StoragePaths.root("primary"),folderName);
        assertTrue(originals.mkdirs());
        File conflict=new File(originals,"photo-17.jpg");
        Files.write(conflict.toPath(),new byte[]{99});
        VaultFiles.Directory files=new VaultFiles.Directory(temporary.newFolder());
        String recovery=VaultRepository.newCode();
        long modified=1701234567000L;
        try(VaultRepository vault=VaultRepository.create(files,"a sufficiently long password".toCharArray(),recovery)){
            List<VaultRepository.Source> sources=new ArrayList<>();
            for(int index=0;index<300;index++){
                VaultRepository.Source source=new VaultRepository.Source("photo-"+index+".jpg","",
                        ()->new ByteArrayInputStream(new byte[]{1,2,3}),null,null,"ABSENT");
                source.originalDirectory="primary:"+folderName;
                source.modified=modified;
                sources.add(source);
            }
            vault.importSources(sources);
            String report=VaultOriginal.restoreBatch(context,vault,vault.assets(),null);
            assertTrue(report.contains("299 / 300"));
            assertArrayEquals(new byte[]{99},Files.readAllBytes(conflict.toPath()));
            assertEquals(modified,new File(originals,"photo-299.jpg").lastModified());
            assertArrayEquals(new byte[]{1,2,3},Files.readAllBytes(new File(originals,"photo-299.jpg").toPath()));
            assertEquals(11,files.names().stream().filter(name->name.startsWith("c-")).count());
        }
        try(VaultRepository reopened=VaultRepository.open(files,recovery.toCharArray(),true)){
            assertEquals(1,reopened.assets().size());
            assertEquals("photo-17.jpg",reopened.assets().get(0).getString("name"));
        }
    }

    @Test public void vaultHeadersFollowTheSortAndRangeDragSkipsHeaders()throws Exception{
        Context context=RuntimeEnvironment.getApplication();
        context.getSharedPreferences("display",0).edit().putString("vaultSort","name").putBoolean("vaultAscending",true).apply();
        String recovery=VaultRepository.newCode();
        try(VaultRepository vault=VaultRepository.create(new VaultFiles.Directory(temporary.newFolder()),
                     "a sufficiently long password".toCharArray(),recovery);
            var host=Robolectric.buildActivity(VaultActivity.class).setup()){
            List<VaultRepository.Source> sources=new ArrayList<>();
            for(String name:new String[]{"A1.jpg","A2.jpg","B1.jpg","B2.jpg","C1.jpg"}){
                VaultRepository.Source source=new VaultRepository.Source(name,"",
                        ()->new ByteArrayInputStream(new byte[name.startsWith("C")?130000:100]),null,null,"ABSENT");
                source.modified=name.startsWith("A")?1704067200000L:1704153600000L;
                sources.add(source);
            }
            vault.importSources(sources);
            VaultActivity activity=host.get();
            ReflectionHelpers.setField(activity,"vault",vault);
            ReflectionHelpers.callInstanceMethod(activity,"refresh");
            androidx.recyclerview.widget.RecyclerView grid=ReflectionHelpers.getField(activity,"grid");
            GalleryInteractionTest.layout(grid,640,1200);
            MediaGroupHeader header=(MediaGroupHeader)grid.getChildAt(0);
            android.view.ViewGroup heading=(android.view.ViewGroup)header.getChildAt(0);
            assertEquals("A",((android.widget.TextView)heading.getChildAt(0)).getText().toString());
            assertEquals("2",((android.widget.TextView)heading.getChildAt(1)).getText().toString());
            int color=((android.graphics.drawable.ColorDrawable)header.getBackground()).getColor();
            assertEquals(GalleryPalette.toolbar(activity),color);
            assertTrue(androidx.core.graphics.ColorUtils.calculateContrast(
                    ((android.widget.TextView)heading.getChildAt(0)).getCurrentTextColor(),color)>=4.5);

            assertEquals(8,java.util.Objects.requireNonNull(grid.getAdapter()).getItemCount());
            View first=vaultTile(grid,1);
            long time=android.os.SystemClock.uptimeMillis();
            touch(grid,time,android.view.MotionEvent.ACTION_DOWN,first);
            assertTrue(first.performLongClick());
            View last=vaultTile(grid,7);
            touch(grid,time,android.view.MotionEvent.ACTION_MOVE,last);
            touch(grid,time,android.view.MotionEvent.ACTION_UP,last);
            android.widget.TextView title=ReflectionHelpers.getField(activity,"title");
            assertEquals("5 / 5 ▾",title.getText().toString());
            activity.onBackPressed();
            assertEquals("加密保险箱",title.getText().toString());

            assertTrue(vaultTile(grid,1).performLongClick());
            assertTrue(vaultTile(grid,4).performLongClick());
            assertEquals("3 / 5 ▾",title.getText().toString());

            List<org.json.JSONObject> assets=vault.assets();
            TimeZone utc=TimeZone.getTimeZone("UTC");
            List<MediaSections.Row> sizes=VaultActivity.sections(VaultActivity.filterAndSort(assets,"","size",true),"size",3,utc);
            assertEquals("小于 100 KB",sizes.get(0).label);
            assertEquals("100 KB – 1 MB",sizes.get(3).label);
            List<MediaSections.Row> dates=VaultActivity.sections(VaultActivity.filterAndSort(assets,"","modified",true),"modified",3,utc);
            assertEquals("2024/01/01",dates.get(0).label);
            assertEquals("2024/01/02",dates.get(2).label);
        }
    }

    private static View vaultTile(androidx.recyclerview.widget.RecyclerView grid,int adapterPosition){
        var holder=grid.findViewHolderForAdapterPosition(adapterPosition);
        if(holder==null){
            grid.scrollToPosition(adapterPosition);
            int width=android.view.View.MeasureSpec.makeMeasureSpec(640,android.view.View.MeasureSpec.EXACTLY);
            int height=android.view.View.MeasureSpec.makeMeasureSpec(1200,android.view.View.MeasureSpec.EXACTLY);
            grid.measure(width,height);
            grid.layout(0,0,640,1200);
            holder=grid.findViewHolderForAdapterPosition(adapterPosition);
        }
        assertNotNull("Vault cell at adapter position "+adapterPosition,holder);
        return holder.itemView;
    }

    private static void touch(androidx.recyclerview.widget.RecyclerView grid,long time,int action,View tile){
        android.view.MotionEvent event=android.view.MotionEvent.obtain(time,time,action,
                tile.getLeft()+tile.getWidth()/2f,tile.getTop()+tile.getHeight()/2f,0);
        try{grid.dispatchTouchEvent(event);}finally{event.recycle();}
    }

    @Test public void bookmarksRememberTheirPanelAndReturnToTheOpenMenu()throws Exception{
        ReflectionHelpers.setStaticField(BookmarkPanel.class,"expandedInProcess",false);
        try(var host=Robolectric.buildActivity(MainActivity.class).setup()){
            MainActivity main=host.get();
            main.findViewById(R.id.btnNavigation).performClick();
            Dialog drawer=ShadowDialog.getLatestDialog();
            View toggle=drawer.findViewById(R.id.navigationBookmarks);
            assertTrue(toggle.getContentDescription().toString().contains("已折叠"));
            toggle.performClick();
            assertTrue(toggle.getContentDescription().toString().contains("已展开"));
            drawer.dismiss();

            main.findViewById(R.id.btnNavigation).performClick();
            drawer=ShadowDialog.getLatestDialog();
            assertTrue(drawer.findViewById(R.id.navigationBookmarks).getContentDescription().toString().contains("已展开"));
            drawer.dismiss();

            main.onActivityResult(Bookmarks.OPEN_REQUEST,Activity.RESULT_CANCELED,null);
            drawer=ShadowDialog.getLatestDialog();
            assertTrue(drawer.isShowing());
            assertTrue(drawer.findViewById(R.id.navigationBookmarks).getContentDescription().toString().contains("已展开"));
            drainDrawer(drawer);
        }finally{ReflectionHelpers.setStaticField(BookmarkPanel.class,"expandedInProcess",false);}
    }

    private static void drainDrawer(Dialog drawer)throws Exception{
        TaskUi.worker.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        drawer.dismiss();
    }
}
