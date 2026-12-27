package com.animeshelf.app;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.drawable.BitmapDrawable;
import android.os.*;
import android.view.*;
import android.widget.*;
import androidx.recyclerview.widget.RecyclerView;
import com.animeshelf.app.grid.MediaRecyclerAdapter;
import com.animeshelf.app.grid.MediaRecyclerView;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk={29,34}) @GraphicsMode(GraphicsMode.Mode.LEGACY)
public class GalleryInteractionTest {
    static Models.MediaItem media(long id,int day){Models.MediaItem m=new Models.MediaItem();m.id=id;m.name="image"+id+".png";m.uri="content://test/"+id;m.dateAdded=Instant.parse("2026-10-"+day+"T12:00:00Z").toEpochMilli();m.dateModified=m.dateAdded;return m;}
    static void layout(View v,int w,int h){v.measure(View.MeasureSpec.makeMeasureSpec(w,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(h,View.MeasureSpec.EXACTLY));v.layout(0,0,w,h);Shadows.shadowOf(Looper.getMainLooper()).idle();}
    static boolean touch(View view,int action,float x,float y,long downTime){
        MotionEvent event=MotionEvent.obtain(downTime,SystemClock.uptimeMillis(),action,x,y,0);
        try{return view.dispatchTouchEvent(event);}finally{event.recycle();}
    }
    @Test @Config(sdk=34,qualifiers="w400dp-h850dp-mdpi") public void thumbIgnoresTrackTapsAndReachesEndOfAnUnloadedLibrary()throws Exception{
        new ActivitySmokeTest().setup();
        try(ActivityController<Activity> host=Robolectric.buildActivity(Activity.class).setup()){
            Activity activity=host.get();
            AppDatabase db=AppDatabase.get(activity);
            db.getWritableDatabase().execSQL("WITH RECURSIVE seq(n) AS (VALUES(1) UNION ALL SELECT n+1 FROM seq WHERE n<18000) "
                    +"INSERT INTO media(uri,name,sort_name,date_modified) SELECT 'content://fast/'||n,'图'||n,printf('%05d',n),n FROM seq");
            MediaRecyclerView grid=new MediaRecyclerView(activity);
            MediaAdapter adapter=new MediaAdapter(activity);
            grid.setMediaAdapter(adapter);
            activity.setContentView(grid,new ViewGroup.LayoutParams(360,720));
            host.visible();
            Object attachInfo=org.robolectric.util.ReflectionHelpers.getField(grid,"mAttachInfo");
            org.robolectric.util.ReflectionHelpers.setField(attachInfo,"mInTouchMode",true);
            assertTrue(grid.isInTouchMode());
            try(PagedGrid pager=new PagedGrid(activity,grid,adapter,count->{})){
                LibraryQuery query=new LibraryQuery();
                query.sort="name";query.grouping="none";
                pager.load(query);
                pager.worker.submit(()->{}).get(15,TimeUnit.SECONDS);
                Shadows.shadowOf(Looper.getMainLooper()).idle();
                layout(grid,360,720);
                assertEquals(18000,pager.total);
                assertTrue(adapter.getCount()<1000);
                assertEquals("图18000",pager.label(17999));

                long now=SystemClock.uptimeMillis();
                MotionEvent blank=MotionEvent.obtain(now,now,MotionEvent.ACTION_DOWN,359,650,0);
                assertFalse(pager.fastScroll.touch(blank));blank.recycle();
                assertEquals(0,pager.firstVisibleIndex());
                pager.fastScroll.scrolled();
                MotionEvent tap=MotionEvent.obtain(now,now,MotionEvent.ACTION_DOWN,322,24,0);
                assertTrue(grid.dispatchTouchEvent(tap));tap.recycle();
                MotionEvent release=MotionEvent.obtain(now,now,MotionEvent.ACTION_UP,322,24,0);
                assertTrue(grid.dispatchTouchEvent(release));release.recycle();
                assertFalse(pager.fastScroll.dragging());
                MotionEvent down=MotionEvent.obtain(now,now,MotionEvent.ACTION_DOWN,322,24,0);
                assertTrue(grid.dispatchTouchEvent(down));down.recycle();
                assertFalse(pager.fastScroll.dragging());
                int hold=ViewConfiguration.getLongPressTimeout();
                Shadows.shadowOf(Looper.getMainLooper()).idleFor(hold,TimeUnit.MILLISECONDS);
                assertTrue(pager.fastScroll.dragging());
                MotionEvent move=MotionEvent.obtain(now,now+hold+16,MotionEvent.ACTION_MOVE,322,360,0);
                assertTrue(grid.dispatchTouchEvent(move));move.recycle();
                Shadows.shadowOf(Looper.getMainLooper()).idleFor(64,TimeUnit.MILLISECONDS);
                pager.worker.submit(()->{}).get(15,TimeUnit.SECONDS);
                Shadows.shadowOf(Looper.getMainLooper()).idle();
                layout(grid,360,720);
                assertTrue(pager.firstVisibleIndex()>8500&&pager.firstVisibleIndex()<9500);
                MotionEvent up=MotionEvent.obtain(now,now+hold+100,MotionEvent.ACTION_UP,322,719,0);
                assertTrue(grid.dispatchTouchEvent(up));up.recycle();
                pager.worker.submit(()->{}).get(15,TimeUnit.SECONDS);
                Shadows.shadowOf(Looper.getMainLooper()).idle();
                layout(grid,360,720);
                assertEquals(17999,pager.absolutePosition(grid.lastMediaPosition()));
                assertTrue(pager.firstVisibleIndex()>17900);
                assertEquals(1f,pager.scrollFraction(),0.001f);
                assertTrue(adapter.getCount()<1000);
                pager.seek(9000);
                pager.worker.submit(()->{}).get(15,TimeUnit.SECONDS);
                Shadows.shadowOf(Looper.getMainLooper()).idle();
                layout(grid,360,720);
                assertEquals(9000,pager.firstVisibleIndex(),3);
                String fullPath="/storage/emulated/10/Pictures/工作/原图/图18000.jpg";
                db.getWritableDatabase().execSQL("UPDATE media SET path=? WHERE name='图18000'",new Object[]{fullPath});
                query.sort="path";query.filename="图18000";pager.load(query);
                pager.worker.submit(()->{}).get(15,TimeUnit.SECONDS);
                Shadows.shadowOf(Looper.getMainLooper()).idle();
                assertEquals(1,pager.total);
                assertEquals(fullPath,pager.label(0));
            }
        }
    }
    @Test @Config(sdk=34,qualifiers="w400dp-h850dp-mdpi")
    public void justifiedPagingAndSeekingKeepTheVisibleWindow()throws Exception{
        checkPaging(MediaRecyclerView.LAYOUT_JUSTIFIED);
    }

    @Test @Config(sdk=34,qualifiers="w400dp-h850dp-mdpi")
    public void infoListUsesTheSameBoundedWindowAndSeeksToTheLastRow()throws Exception{
        checkPaging(MediaRecyclerView.LAYOUT_INFO);
    }

    private void checkPaging(String layout)throws Exception{
        new ActivitySmokeTest().setup();
        try(var host=Robolectric.buildActivity(Activity.class).setup()){
            Activity activity=host.get();
            new MediaPresentation(layout,3,false,false,2,false).save(activity);
            AppDatabase.get(activity).getWritableDatabase().execSQL(
                    "WITH RECURSIVE seq(n) AS (VALUES(1) UNION ALL SELECT n+1 FROM seq WHERE n<100000)"
                    +" INSERT INTO media(uri,name,date_modified,width,height)"
                    +" SELECT 'content://mixed/'||n,'image'||n,n,"
                    +" CASE n%5 WHEN 0 THEN 180 WHEN 1 THEN 640 WHEN 2 THEN 320 WHEN 3 THEN 0 ELSE 256 END,320 FROM seq");
            var grid=new MediaRecyclerView(activity);
            var data=new MediaAdapter(activity);
            grid.setMediaAdapter(data);
            grid.setItemAnimator(null);
            activity.setContentView(grid,new ViewGroup.LayoutParams(360,720));
            host.visible();
            try(var pager=new PagedGrid(activity,grid,data,count->{})){
                var query=new LibraryQuery();
                query.sort="modified";
                query.grouping="none";
                var fixture=new MediaBrowseTest();
                pager.load(query);
                fixture.drain(pager);
                layout(grid,360,720);
                assertEquals(layout,grid.layoutMode());
                assertEquals(100000,pager.total);
                assertTrue(data.getCount()<=240);
                for(int target:new int[]{99999,50000,0}){
                    pager.seek(target);
                    fixture.drain(pager);
                    layout(grid,360,720);
                    assertTrue(pager.firstVisibleIndex()<=target);
                    assertTrue(pager.absolutePosition(grid.lastMediaPosition())>=target);
                    if(target==99999)assertEquals(1f,pager.scrollFraction(),.001f);
                    assertTrue(data.getCount()<=960);
                }
                for(boolean before:new boolean[]{false,false,false,false,true,true}){
                    int start=pager.absolutePosition(0),end=pager.absolutePosition(data.getCount()-1);
                    grid.setSelectionFromTop(before?8:grid.recyclerAdapter().getItemCount()-2,0);
                    layout(grid,360,720);
                    long at=pager.firstVisibleIndex();
                    pager.onMediaScroll(grid.firstVisibleAdapterPosition(),grid.getChildCount(),
                            grid.recyclerAdapter().getItemCount(),false);
                    fixture.drain(pager);
                    layout(grid,360,720);
                    if(before)assertTrue(pager.absolutePosition(0)<start);
                    else assertTrue(pager.absolutePosition(data.getCount()-1)>end);
                    assertTrue(data.getCount()<=960);
                    assertTrue(pager.firstVisibleIndex()<=at&&pager.absolutePosition(grid.lastMediaPosition())>=at);
                }
            }
        }
    }

    @Test @Config(sdk=34,qualifiers="w400dp-h850dp-mdpi")
    public void adjacentWindowsKeepFlingsAndNeverReplaceAPendingJump()throws Exception{
        new ActivitySmokeTest().setup();
        try(var host=Robolectric.buildActivity(Activity.class).setup()){
            Activity activity=host.get();
            new MediaPresentation("grid",3,false,false,2,false).save(activity);
            AppDatabase.get(activity).getWritableDatabase().execSQL(
                    "WITH RECURSIVE seq(n) AS (VALUES(1) UNION ALL SELECT n+1 FROM seq WHERE n<2400)"
                    +" INSERT INTO media(uri,name,date_modified,offline)"
                    +" SELECT 'content://fling/'||n,'image'||n,n,0 FROM seq");
            var grid=new MediaRecyclerView(activity);
            var data=new MediaAdapter(activity);
            grid.setMediaAdapter(data);
            grid.setItemAnimator(null);
            activity.setContentView(grid,new ViewGroup.LayoutParams(360,720));
            host.visible();
            try(var pager=new PagedGrid(activity,grid,data,count->{})){
                var query=new LibraryQuery();
                query.grouping="none";
                var fixture=new MediaBrowseTest();
                pager.load(query);
                fixture.drain(pager);
                layout(grid,360,720);
                for(boolean before:new boolean[]{false,false,false,false,false,true,true}){
                    int start=pager.absolutePosition(0),end=pager.absolutePosition(data.getCount()-1);
                    var gate=new CountDownLatch(1);
                    pager.worker.submit(()->gate.await(10,TimeUnit.SECONDS));
                    long[] anchor;
                    try{
                        grid.setSelectionFromTop(before?24:data.getCount()-36,0);
                        layout(grid,360,720);
                        anchor=grid.scrollAnchor();
                        pager.onMediaScroll(grid.firstVisibleAdapterPosition(),grid.getChildCount(),
                                grid.recyclerAdapter().getItemCount());
                        assertTrue(grid.fling(0,before?-1600:1600));
                        // Robolectric can dispatch animation frames while draining the main
                        // looper. Hold only the next physics tick, leaving the real fling and
                        // its state intact, so a page callback can be tested in isolation.
                        Runnable frame=org.robolectric.util.ReflectionHelpers.getField(grid,"mViewFlinger");
                        grid.removeCallbacks(frame);
                        assertEquals(RecyclerView.SCROLL_STATE_SETTLING,grid.getScrollState());
                    }finally{gate.countDown();}
                    fixture.drain(pager);
                    if(before)assertTrue(pager.absolutePosition(0)<start);
                    else assertTrue(pager.absolutePosition(data.getCount()-1)>end);
                    assertEquals("start="+start+" before="+before,RecyclerView.SCROLL_STATE_SETTLING,grid.getScrollState());
                    layout(grid,360,720);
                    assertArrayEquals(anchor,grid.scrollAnchor());
                    assertEquals(RecyclerView.SCROLL_STATE_SETTLING,grid.getScrollState());
                    // Negative control: explicitly restoring the same position still stops it.
                    grid.restoreAnchor(anchor);
                    assertEquals(RecyclerView.SCROLL_STATE_IDLE,grid.getScrollState());
                    layout(grid,360,720);
                }

                // An adjacent read finishes between an explicit in-window jump and its layout.
                var gate=new CountDownLatch(1);
                pager.worker.submit(()->gate.await(10,TimeUnit.SECONDS));
                int destination=pager.absolutePosition(201);
                int start=pager.absolutePosition(0);
                try{
                    grid.setSelectionFromTop(data.getCount()-36,0);
                    layout(grid,360,720);
                    pager.onMediaScroll(grid.firstVisibleAdapterPosition(),grid.getChildCount(),
                            grid.recyclerAdapter().getItemCount());
                    assertTrue(grid.fling(0,1600));
                    pager.seek(destination);
                    assertEquals(RecyclerView.SCROLL_STATE_IDLE,grid.getScrollState());
                    grid.suppressLayout(true);
                }finally{gate.countDown();}
                try{
                    fixture.drain(pager);
                    assertEquals(start,pager.absolutePosition(0));
                }finally{grid.suppressLayout(false);}
                layout(grid,360,720);
                assertEquals(destination,pager.firstVisibleIndex());
            }
        }
    }

    @Test @Config(sdk=34) public void repeatedScrollCallbacksSampleOncePerDrawAndHonorLastIdleDeadline(){
        try(var host=Robolectric.buildActivity(Activity.class).setup()){
            var grid=new MediaRecyclerView(host.get());
            host.get().setContentView(grid,new ViewGroup.LayoutParams(360,720));
            host.visible();
            layout(grid,360,720);
            class Target implements MediaFastScroll.Target {
                int samples;
                public int totalItems(){return 2400;}
                public int loadedItems(){return 240;}
                public int firstVisibleIndex(){return 1200;}
                public float scrollFraction(){samples++;return .5f;}
                public int seek(int index){return index;}
                public boolean waitingForSeek(){return false;}
                public void cancelPendingSeek(){}
                public String label(int position){return "";}
            }
            var target=new Target();
            var bar=new MediaFastScroll(grid,target);
            var loop=Shadows.shadowOf(Looper.getMainLooper());
            bar.scrolled();
            loop.idleFor(1000,TimeUnit.MILLISECONDS);
            target.samples=0;
            for(int i=0;i<32;i++){bar.scrolled();bar.syncPosition();}
            bar.draw(new android.graphics.Canvas());
            assertEquals(1,target.samples);
            loop.idleFor(1000,TimeUnit.MILLISECONDS);
            assertEquals(MediaFastScroll.STATE_AWOKEN,bar.state());
            loop.idleFor(650,TimeUnit.MILLISECONDS);
            assertEquals(MediaFastScroll.STATE_RESTING,bar.state());
        }
    }

    @Test public void sequentialPagingBoundsLoadedRowsAndKeepsTheRangeAnchorAcrossEvictions()throws Exception{
        new ActivitySmokeTest().setup();
        try(ActivityController<Activity> host=Robolectric.buildActivity(Activity.class).setup()){
            Activity activity=host.get();
            AppDatabase db=AppDatabase.get(activity);
            db.getWritableDatabase().execSQL("WITH RECURSIVE seq(n) AS (VALUES(1) UNION ALL SELECT n+1 FROM seq WHERE n<3600) "
                    +"INSERT INTO media(uri,name,sort_name) SELECT 'content://bounded/'||n,'frame'||n,printf('%05d',n) FROM seq");
            MediaRecyclerView grid=new MediaRecyclerView(activity);
            MediaAdapter adapter=new MediaAdapter(activity);
            grid.setMediaAdapter(adapter);
            SelectionDrag drag=new SelectionDrag(grid,adapter,()->{});
            activity.setContentView(grid,new ViewGroup.LayoutParams(360,720));
            host.visible();
            Object attachInfo=org.robolectric.util.ReflectionHelpers.getField(grid,"mAttachInfo");
            org.robolectric.util.ReflectionHelpers.setField(attachInfo,"mInTouchMode",true);

            try(PagedGrid pager=new PagedGrid(activity,grid,adapter,count->{})){
                LibraryQuery query=new LibraryQuery();query.sort="name";query.grouping="none";
                MediaBrowseTest fixture=new MediaBrowseTest();
                pager.load(query);
                fixture.drain(pager);
                layout(grid,360,720);
                List<Long> full=SelectionStore.read(activity,pager.selectionToken);
                assertEquals(3600,full.size());

                drag.begin(0);
                drag.handler.removeCallbacks(drag.scroll);
                for(int page=0;page<7;page++){
                    int start=pager.absolutePosition(0);
                    int last=pager.absolutePosition(adapter.getCount()-1);
                    grid.setSelectionFromTop(grid.recyclerAdapter().getItemCount()-2,0);
                    layout(grid,360,720);
                    layout(grid,360,720);
                    long[] anchor=grid.scrollAnchor();
                    pager.onMediaScroll(grid.firstVisibleAdapterPosition(),grid.getChildCount(),grid.recyclerAdapter().getItemCount());
                    fixture.drain(pager);
                    layout(grid,360,720);
                    assertTrue("page="+page+", prior end="+last+", first="+pager.firstVisibleIndex()
                            +", visible rows="+grid.getChildCount()+", loaded="+adapter.getCount(),
                            pager.absolutePosition(adapter.getCount()-1)>last);
                    assertTrue(adapter.getCount()<=960);
                    if(pager.absolutePosition(0)>start)assertEquals(anchor[0],grid.scrollAnchor()[0]);
                }
                int first=pager.absolutePosition(0),last=pager.absolutePosition(adapter.getCount()-1);
                assertTrue(first>0);
                assertFalse(adapter.getItems().stream().anyMatch(item->item.id==full.get(0)));
                drag.move(adapter.getCount()-1);
                assertEquals(full.subList(0,last+1),adapter.getSelectedList());
                drag.move(2);
                assertEquals(full.subList(0,first+3),adapter.getSelectedList());

                grid.setSelectionFromTop(1,0);
                layout(grid,360,720);
                layout(grid,360,720);
                pager.onMediaScroll(grid.firstVisibleAdapterPosition(),grid.getChildCount(),grid.recyclerAdapter().getItemCount());
                fixture.drain(pager);
                layout(grid,360,720);
                assertTrue(pager.absolutePosition(0)<first);
                assertTrue(adapter.getCount()<=960);
            }
        }
    }

    @Test public void seekingRebuildsTheIndexWhenMediaLeaveTheAlbum()throws Exception{
        new ActivitySmokeTest().setup();
        try(ActivityController<Activity> host=Robolectric.buildActivity(Activity.class).setup()){
            Activity activity=host.get();
            AppDatabase db=AppDatabase.get(activity);
            android.database.sqlite.SQLiteDatabase sql=db.getWritableDatabase();
            long album=db.createAlbum("分页相册",null,false,null);
            sql.execSQL("WITH RECURSIVE seq(n) AS (VALUES(1) UNION ALL SELECT n+1 FROM seq WHERE n<1200) "
                    +"INSERT INTO media(uri,name,sort_name,date_modified) SELECT 'content://album-page/'||n,'frame'||n,printf('%05d',n),n FROM seq");
            sql.execSQL("INSERT INTO album_items(album_id,media_id) SELECT ?,id FROM media WHERE uri LIKE 'content://album-page/%'",new Object[]{album});
            MediaRecyclerView grid=new MediaRecyclerView(activity);
            MediaAdapter adapter=new MediaAdapter(activity);
            grid.setMediaAdapter(adapter);
            activity.setContentView(grid,new ViewGroup.LayoutParams(360,720));
            host.visible();
            try(PagedGrid pager=new PagedGrid(activity,grid,adapter,count->{})){
                LibraryQuery query=new LibraryQuery();
                query.mode="album";query.id=album;query.sort="name";query.grouping="none";
                pager.load(query);
                MediaBrowseTest fixture=new MediaBrowseTest();
                fixture.drain(pager);
                layout(grid,360,720);
                java.util.List<Long> original=SelectionStore.read(activity,pager.selectionToken);
                assertEquals(1200,original.size());
                long removed=original.get(900),trashed=original.get(901),neighbor=original.get(899);
                pager.selectAll();
                sql.execSQL("DELETE FROM album_items WHERE album_id=? AND media_id=?",new Object[]{album,removed});
                sql.execSQL("UPDATE media SET deleted=1 WHERE id=?",new Object[]{trashed});
                pager.seek(900);
                fixture.drain(pager);
                layout(grid,360,720);

                assertEquals(1198,pager.total);
                java.util.List<Long> snapshot=SelectionStore.read(activity,pager.selectionToken);
                assertEquals(query.ids(db),snapshot);
                assertFalse(snapshot.contains(removed));
                assertFalse(snapshot.contains(trashed));
                assertFalse(adapter.isSelected(removed));
                assertFalse(adapter.isSelected(trashed));
                assertTrue(adapter.isSelected(neighbor));
                assertEquals(snapshot.get(pager.absolutePosition(grid.firstMediaPosition())),
                        Long.valueOf(adapter.getItem(grid.firstMediaPosition()).id));
                assertEquals(snapshot.indexOf(neighbor),pager.firstVisibleIndex(),3);
            }
        }
    }

    @Test public void headersAndBlankCellsNeverOpenPicturesAndClicksUseMediaIndices(){
        try(ActivityController<Activity> activity=Robolectric.buildActivity(Activity.class).setup()){
            MediaRecyclerView grid=new MediaRecyclerView(activity.get());grid.setMediaColumns(3);MediaAdapter data=new MediaAdapter(activity.get());grid.setMediaAdapter(data);activity.get().setContentView(grid);final int[] clicked={-1};grid.setOnMediaClickListener(n->clicked[0]=n);data.setItems(Arrays.asList(media(1,26),media(2,26),media(3,25)));layout(grid,900,1200);
            MediaRecyclerAdapter rows=grid.recyclerAdapter();assertEquals(5,rows.getItemCount());assertTrue(rows.getItem(0).header);assertFalse(grid.getChildAt(0).isClickable());assertFalse(grid.getChildAt(0).isLongClickable());assertEquals(-1,grid.mediaPositionAt(850,grid.getChildAt(1).getTop()+30));grid.findViewHolderForAdapterPosition(2).itemView.performClick();assertEquals(1,clicked[0]);
            grid.findViewHolderForAdapterPosition(4).itemView.performClick();assertEquals(2,clicked[0]);assertEquals("日期标题不应改变 viewer 的媒体编号",3,data.getCount());
        }
    }
    @Test public void aDragAcrossAHeaderSelectsOnlyTheActualPictures(){
        try(ActivityController<Activity> activity=Robolectric.buildActivity(Activity.class).setup()){
            MediaRecyclerView grid=new MediaRecyclerView(activity.get());grid.setMediaColumns(3);MediaAdapter data=new MediaAdapter(activity.get());grid.setMediaAdapter(data);activity.get().setContentView(grid);SelectionDrag drag=new SelectionDrag(grid,data,()->{});data.setItems(Arrays.asList(media(1,26),media(2,26),media(3,25)));layout(grid,900,1400);
            assertEquals(-1,grid.mediaPositionAt(30,grid.getChildAt(0).getTop()+5));assertEquals(-1,grid.mediaPositionAt(850,grid.getChildAt(1).getTop()+30));drag.begin(0);drag.move(2);assertEquals(new LinkedHashSet<>(Arrays.asList(1L,2L,3L)),data.getSelected());drag.active=false;drag.handler.removeCallbacksAndMessages(null);
        }
    }
    @Test public void pagerFollowsTheFingerAndACancelReturnsWithoutChangingTheIndex(){
        try(ActivityController<Activity> activity=Robolectric.buildActivity(Activity.class).setup()){
            PhotoPager pager=new PhotoPager(activity.get());activity.get().setContentView(pager);layout(pager,1000,800);pager.image.setImageBitmap(Bitmap.createBitmap(100,100,Bitmap.Config.ARGB_8888));Shadows.shadowOf(Looper.getMainLooper()).idle();pager.neighbors(true,true,new BitmapDrawable(),new BitmapDrawable());final int[] selected={0};pager.setOnPageSelected(n->selected[0]+=n);
            float width=pager.getWidth();long t=SystemClock.uptimeMillis();MotionEvent down=MotionEvent.obtain(t,t,MotionEvent.ACTION_DOWN,width*.8f,100,0),move=MotionEvent.obtain(t,t+80,MotionEvent.ACTION_MOVE,width*.4f,100,0),cancel=MotionEvent.obtain(t,t+90,MotionEvent.ACTION_CANCEL,width*.4f,100,0);assertFalse(pager.onInterceptTouchEvent(down));assertTrue(pager.onInterceptTouchEvent(move));pager.onTouchEvent(move);assertEquals(-width*.4f,pager.image.getTranslationX(),.1f);assertEquals(width*.6f,pager.next.getTranslationX(),.1f);assertEquals(0,selected[0]);pager.onTouchEvent(cancel);pager.animator.end();assertEquals(0,selected[0]);assertEquals(0,pager.image.getTranslationX(),.1f);down.recycle();move.recycle();cancel.recycle();
        }
    }
    @Test public void rapidButtonsDoNotDoubleQueueAndTouchCommitsTheReleasedFling(){
        try(ActivityController<Activity> activity=Robolectric.buildActivity(Activity.class).setup()){
            PhotoPager pager=new PhotoPager(activity.get());activity.get().setContentView(pager);layout(pager,1000,800);pager.neighbors(true,true,null,null);final int[] selected={0};pager.setOnPageSelected(n->selected[0]+=n);pager.go(1);pager.go(1);pager.animator.end();assertEquals(1,selected[0]);
            pager.go(1);pager.animator.setCurrentPlayTime(100);float visible=pager.next.getTranslationX();long t=SystemClock.uptimeMillis();MotionEvent down=MotionEvent.obtain(t,t,MotionEvent.ACTION_DOWN,400,300,0);assertTrue(pager.onInterceptTouchEvent(down));assertEquals(visible,pager.offset,.1f);assertEquals(2,selected[0]);pager.settle(0);pager.animator.end();assertEquals(2,selected[0]);assertEquals(0,pager.offset,.1f);down.recycle();
        }
    }
    @Test public void threeRapidFlingsAdvanceThreePagesWithoutWaitingForEachAnimation(){
        try(ActivityController<Activity> activity=Robolectric.buildActivity(Activity.class).setup()){
            PhotoPager pager=new PhotoPager(activity.get());activity.get().setContentView(pager);layout(pager,1000,800);pager.image.setImageBitmap(Bitmap.createBitmap(100,100,Bitmap.Config.ARGB_8888));pager.neighbors(true,true,null,null);final int[] selected={0};pager.setOnPageSelected(n->selected[0]+=n);long t=SystemClock.uptimeMillis();
            for(int i=0;i<3;i++){
                MotionEvent down=MotionEvent.obtain(t+i*190,t+i*190,MotionEvent.ACTION_DOWN,800,300,0),move=MotionEvent.obtain(t+i*190,t+i*190+80,MotionEvent.ACTION_MOVE,120,300,0),up=MotionEvent.obtain(t+i*190,t+i*190+90,MotionEvent.ACTION_UP,120,300,0);
                pager.onInterceptTouchEvent(down);assertTrue(pager.onInterceptTouchEvent(move));pager.onTouchEvent(move);pager.onTouchEvent(up);assertNotNull(pager.animator);pager.animator.setCurrentPlayTime(100);down.recycle();move.recycle();up.recycle();
            }
            pager.animator.end();assertEquals(3,selected[0]);assertEquals(0,pager.offset,.01f);
        }
    }
    @Test public void interruptingAReturnAnimationNeverCreatesAPageChange(){
        try(ActivityController<Activity> activity=Robolectric.buildActivity(Activity.class).setup()){
            PhotoPager pager=new PhotoPager(activity.get());activity.get().setContentView(pager);layout(pager,1000,800);pager.neighbors(true,true,null,null);final int[] selected={0};pager.setOnPageSelected(n->selected[0]+=n);pager.position(-100);pager.settle(0);pager.animator.setCurrentPlayTime(50);float retained=pager.offset;long t=SystemClock.uptimeMillis();MotionEvent down=MotionEvent.obtain(t,t,MotionEvent.ACTION_DOWN,500,300,0);assertTrue(pager.onInterceptTouchEvent(down));assertEquals(retained,pager.offset,.01f);assertEquals(0,selected[0]);pager.settle(0);pager.animator.end();assertEquals(0,selected[0]);down.recycle();
        }
    }
    @Test public void latePreviewResultsCannotReturnAfterLeavingTheThreePictureWindow()throws Exception{
        Models.MediaItem a=media(1,26),b=media(2,26),c=media(3,26),d=media(4,26);CountDownLatch started=new CountDownLatch(1),release=new CountDownLatch(1);final int[] changes={0};
        ViewerPreviews previews=new ViewerPreviews(RuntimeEnvironment.getApplication(),()->changes[0]++,item->{if(item.id==1){started.countDown();boolean done=false;while(!done)try{done=release.await(2,TimeUnit.SECONDS);}catch(InterruptedException ignored){}}return Bitmap.createBitmap(2,2,Bitmap.Config.ARGB_8888);});
        try{previews.retain(Arrays.asList(a,b,c));assertTrue(started.await(2,TimeUnit.SECONDS));previews.retain(Arrays.asList(b,c,d));release.countDown();previews.worker.shutdown();assertTrue(previews.worker.awaitTermination(4,TimeUnit.SECONDS));Shadows.shadowOf(Looper.getMainLooper()).idle();assertNull(previews.get(a));assertNotNull(previews.get(b));assertNotNull(previews.get(c));assertNotNull(previews.get(d));assertEquals(3,previews.cache.size());assertEquals(3,changes[0]);}finally{release.countDown();previews.close();}
    }
    @Test public void aSecondFingerCancelsPagingAndTheRemainingFingerCannotSwitchThePhoto(){
        try(ActivityController<Activity> activity=Robolectric.buildActivity(Activity.class).setup()){
            PhotoPager pager=new PhotoPager(activity.get());activity.get().setContentView(pager);layout(pager,1000,800);pager.image.setImageBitmap(Bitmap.createBitmap(100,100,Bitmap.Config.ARGB_8888));Shadows.shadowOf(Looper.getMainLooper()).idle();pager.neighbors(true,true,null,null);final int[] selected={0};pager.setOnPageSelected(n->selected[0]+=n);long t=SystemClock.uptimeMillis();float width=pager.getWidth();
            MotionEvent down=MotionEvent.obtain(t,t,MotionEvent.ACTION_DOWN,width*.8f,100,0),move=MotionEvent.obtain(t,t+20,MotionEvent.ACTION_MOVE,width*.4f,100,0),up=MotionEvent.obtain(t,t+80,MotionEvent.ACTION_UP,0,100,0);
            MotionEvent.PointerProperties[] properties=new MotionEvent.PointerProperties[2];MotionEvent.PointerCoords[] coords=new MotionEvent.PointerCoords[2];for(int i=0;i<2;i++){properties[i]=new MotionEvent.PointerProperties();properties[i].id=i;properties[i].toolType=MotionEvent.TOOL_TYPE_FINGER;coords[i]=new MotionEvent.PointerCoords();coords[i].x=width*(.4f+i*.2f);coords[i].y=100;coords[i].pressure=1;coords[i].size=1;}
            MotionEvent two=MotionEvent.obtain(t,t+30,MotionEvent.ACTION_POINTER_DOWN|(1<<MotionEvent.ACTION_POINTER_INDEX_SHIFT),2,properties,coords,0,0,1,1,0,0,0,0);
            pager.onInterceptTouchEvent(down);assertTrue(pager.onInterceptTouchEvent(move));pager.onTouchEvent(move);pager.onTouchEvent(two);pager.animator.end();pager.onTouchEvent(move);pager.onTouchEvent(up);assertEquals(0,selected[0]);assertEquals(0,pager.offset,.1f);assertFalse(pager.onInterceptTouchEvent(move));down.recycle();move.recycle();up.recycle();two.recycle();
        }
    }
    @Test public void returningToACancelledPreviewCannotReplaceTheNewerRequest()throws Exception{
        Models.MediaItem a=media(1,26),b=media(2,26);CountDownLatch started=new CountDownLatch(1),release=new CountDownLatch(1);java.util.concurrent.atomic.AtomicInteger attempts=new java.util.concurrent.atomic.AtomicInteger();final int[] changes={0};
        ViewerPreviews previews=new ViewerPreviews(RuntimeEnvironment.getApplication(),()->changes[0]++,item->{if(item.id==1&&attempts.incrementAndGet()==1){started.countDown();boolean done=false;while(!done)try{done=release.await(2,TimeUnit.SECONDS);}catch(InterruptedException ignored){}}return Bitmap.createBitmap(2,2,Bitmap.Config.ARGB_8888);});
        try{previews.retain(Collections.singletonList(a));assertTrue(started.await(2,TimeUnit.SECONDS));previews.retain(Collections.singletonList(b));previews.retain(Collections.singletonList(a));previews.worker.submit(()->{}).get(4,TimeUnit.SECONDS);Shadows.shadowOf(Looper.getMainLooper()).idle();Bitmap newer=previews.get(a);assertNotNull(newer);release.countDown();previews.worker.shutdown();assertTrue(previews.worker.awaitTermination(4,TimeUnit.SECONDS));Shadows.shadowOf(Looper.getMainLooper()).idle();assertSame(newer,previews.get(a));assertEquals(1,changes[0]);}finally{release.countDown();previews.close();}
    }
}
