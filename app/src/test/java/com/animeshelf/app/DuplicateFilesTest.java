package com.animeshelf.app;

import android.content.Intent;
import android.net.Uri;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import com.animeshelf.app.grid.MediaRecyclerView;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.attribute.FileTime;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowWindowManagerImpl;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk=34)
public class DuplicateFilesTest {
    @Test public void settingsOpensGroupedResultsAndRecheckIgnoresStaleHashes()throws Exception{
        LibraryDatabaseTest fixture=new LibraryDatabaseTest();
        fixture.setup();
        Models.MediaItem a=media(fixture,"duplicate-a.jpg",new byte[]{1,2});
        Models.MediaItem b=media(fixture,"duplicate-b.jpg",new byte[]{1,2});
        fixture.db.getWritableDatabase().execSQL("UPDATE media SET size=800,hash='migration-proof' WHERE id=?",new Object[]{b.id});
        media(fixture,"same-size.jpg",new byte[]{3,4});
        Models.MediaItem hidden=media(fixture,"excluded.jpg",new byte[]{1,2});
        fixture.db.getWritableDatabase().execSQL("UPDATE media SET excluded=1 WHERE id=?",new Object[]{hidden.id});
        LibraryQuery query;
        Intent launched;
        try(ActivityController<ToolsActivity> host=Robolectric.buildActivity(ToolsActivity.class).setup()){
            ToolsActivity activity=host.get();
            SettingsLayoutTest.enter(activity,"文件整理",ToolsActivity.Page.ORGANIZE);
            SettingsLayoutTest.action(activity,"查找完全相同的文件").performClick();
            launched=Shadows.shadowOf(activity).getNextStartedActivity();
            assertEquals(GalleryActivity.class.getName(),launched.getComponent().getClassName());
            query=LibraryQuery.parse(launched.getStringExtra("query"));
            assertEquals("duplicates",query.mode);
        }
        try(ActivityController<GalleryActivity> host=Robolectric.buildActivity(GalleryActivity.class,launched).create()){
            GalleryActivity gallery=host.get();
            assertNotNull(ActivitySmokeTest.text(gallery.findViewById(R.id.empty),"正在载入查找结果"));
            host.start().resume().visible();
            PagedGrid pager=drain(gallery);
            assertEquals(2,pager.total);
            MediaRecyclerView grid=gallery.findViewById(R.id.grid);
            assertEquals(View.VISIBLE,grid.getVisibility());
            assertEquals(3,grid.recyclerAdapter().getItemCount());
            assertTrue(grid.recyclerAdapter().getItem(0).header);
            GalleryInteractionTest.layout(grid,360,540);
            View header=grid.getChildAt(0);
            assertTrue(header.isLongClickable());
            assertFalse(header.isClickable());
            float x=header.getLeft()+header.getWidth()/2f,y=header.getTop()+header.getHeight()/2f;
            long tap=SystemClock.uptimeMillis();
            assertTrue(GalleryInteractionTest.touch(grid,MotionEvent.ACTION_DOWN,x,y,tap));
            assertTrue(GalleryInteractionTest.touch(grid,MotionEvent.ACTION_UP,x,y,tap));
            assertFalse(mergeOptionIsVisible(gallery));
            assertFalse(pager.adapter.isSelectionMode());
            long hold=SystemClock.uptimeMillis();
            assertTrue(GalleryInteractionTest.touch(grid,MotionEvent.ACTION_DOWN,x,y,hold));
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(ViewConfiguration.getLongPressTimeout()+10L,TimeUnit.MILLISECONDS);
            GalleryInteractionTest.touch(grid,MotionEvent.ACTION_UP,x,y,hold);
            new MediaBrowseTest().drain(pager);
            assertFalse(mergeOptionIsVisible(gallery));
            assertTrue(pager.adapter.isSelectionMode());
            assertEquals(new java.util.HashSet<>(Arrays.asList(a.id,b.id)),pager.adapter.getSelected());
        }
        assertEquals(Arrays.asList(a.id,b.id),query.ids(fixture.db));
        query.grouping="duplicates";
        query.sort="duplicates";
        List<MediaSections.Row> rows=MediaSections.rows(query.page(fixture.db,0,10),3,query.grouping,
                query.sort,1,MediaSections.counts(fixture.db,query),TimeZone.getDefault());
        assertEquals(2,rows.size());
        assertTrue(rows.get(0).header);
        assertEquals(2,rows.get(0).count);
        assertEquals(2,rows.get(1).end);
        AtomicInteger reused=new AtomicInteger();
        assertEquals(0,DuplicateFiles.verify(fixture.context,fixture.db,reused::set));
        assertEquals(0,reused.get());
        var changed=new File(b.path).toPath();
        Files.write(changed,new byte[]{5,6});
        Files.setLastModifiedTime(changed,FileTime.fromMillis(b.dateModified+3000));
        try(var reopened=Robolectric.buildActivity(GalleryActivity.class,launched).setup()){
            assertEquals(2,drain(reopened.get()).total);
        }
        assertEquals(0,DuplicateFiles.verify(fixture.context,fixture.db,n->{}));
        assertEquals(Collections.emptyList(),query.ids(fixture.db));
        try(var empty=Robolectric.buildActivity(GalleryActivity.class,launched).setup()){
            assertEquals(0,drain(empty.get()).total);
            assertNotNull(ActivitySmokeTest.text(empty.get().findViewById(R.id.empty),"没有找到完全相同的文件"));
        }
        try(android.database.Cursor row=fixture.db.getReadableDatabase().rawQuery("SELECT hash FROM media WHERE id=?",
                new String[]{Long.toString(b.id)})){
            assertTrue(row.moveToFirst());assertEquals("migration-proof",row.getString(0));
        }
    }

    @Test @Config(sdk=34,qualifiers="w400dp-h850dp-mdpi")
    public void groupLongPressSurvivesRebindingWhereTheFastScrollerOverlaps()throws Exception{
        LibraryDatabaseTest fixture=new LibraryDatabaseTest();
        fixture.setup();
        for(int group=0;group<12;group++){
            media(fixture,"copy-"+group+"-a.jpg",new byte[]{(byte)group});
            media(fixture,"copy-"+group+"-b.jpg",new byte[]{(byte)group});
        }
        DuplicateFiles.verify(fixture.context,fixture.db,n->{});
        LibraryQuery query=new LibraryQuery();
        query.mode="duplicates";
        try(var host=Robolectric.buildActivity(android.app.Activity.class).setup()){
            var activity=host.get();
            MediaRecyclerView grid=new MediaRecyclerView(activity);
            MediaAdapter adapter=new MediaAdapter(activity);
            grid.setMediaAdapter(adapter);
            java.util.ArrayList<String> selected=new java.util.ArrayList<>();
            grid.setOnGroupLongClickListener((key,view)->selected.add(key));
            activity.setContentView(grid,new android.view.ViewGroup.LayoutParams(360,540));
            host.visible();
            Object attachInfo=org.robolectric.util.ReflectionHelpers.getField(grid,"mAttachInfo");
            org.robolectric.util.ReflectionHelpers.setField(attachInfo,"mInTouchMode",true);
            query.sort="duplicates";
            query.grouping="duplicates";
            try(PagedGrid pager=new PagedGrid(activity,grid,adapter,count->{})){
                pager.load(query);
                new MediaBrowseTest().drain(pager);
                GalleryInteractionTest.layout(grid,360,540);
                String first=grid.recyclerAdapter().getItem(0).key;
                View under=grid.findChildViewUnder(350,20);
                assertNotNull(under);
                assertEquals(0,grid.getChildAdapterPosition(under));
                long hold=SystemClock.uptimeMillis();
                assertTrue(GalleryInteractionTest.touch(grid,MotionEvent.ACTION_DOWN,350,20,hold));
                grid.setSectionCounts(MediaSections.counts(fixture.db,query));
                GalleryInteractionTest.layout(grid,360,540);
                var looper=Shadows.shadowOf(android.os.Looper.getMainLooper());
                looper.idleFor(ViewConfiguration.getLongPressTimeout()+10L,TimeUnit.MILLISECONDS);
                assertFalse(pager.fastScroll.dragging());
                assertEquals(List.of(first),selected);
                assertTrue(GalleryInteractionTest.touch(grid,MotionEvent.ACTION_UP,350,20,hold));
                assertEquals(List.of(first),selected);

                long drag=SystemClock.uptimeMillis();
                assertTrue(GalleryInteractionTest.touch(grid,MotionEvent.ACTION_DOWN,350,20,drag));
                assertTrue(GalleryInteractionTest.touch(grid,MotionEvent.ACTION_MOVE,350,190,drag));
                looper.idleFor(ViewConfiguration.getLongPressTimeout()+10L,TimeUnit.MILLISECONDS);
                GalleryInteractionTest.touch(grid,MotionEvent.ACTION_UP,350,190,drag);
                assertEquals(List.of(first),selected);
            }
        }
    }

    private boolean mergeOptionIsVisible(GalleryActivity gallery){
        ShadowWindowManagerImpl windows=Shadow.extract(gallery.getSystemService(WindowManager.class));
        return windows.getViews().stream().anyMatch(view->ActivitySmokeTest.text(view,"合并此组标签")!=null);
    }

    private PagedGrid drain(GalleryActivity activity)throws Exception{
        MediaBrowseTest access=new MediaBrowseTest();
        ExecutorService worker=(ExecutorService)access.field(activity,"io");
        for(int i=0;i<2;i++){
            worker.submit(()->{}).get(10,TimeUnit.SECONDS);
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        }
        PagedGrid pager=(PagedGrid)access.field(activity,"pager");
        access.drain(pager);
        return pager;
    }

    private Models.MediaItem media(LibraryDatabaseTest fixture,String name,byte[] data)throws Exception{
        File file=new File(fixture.context.getCacheDir(),name);
        Files.write(file.toPath(),data);
        Models.MediaItem media=new Models.MediaItem();
        media.path=file.getAbsolutePath();
        media.uri=Uri.fromFile(file).toString();
        media.name=name;
        media.size=file.length();
        media.dateModified=file.lastModified();
        media.id=fixture.db.upsertMedia(media);
        return media;
    }
}
