package com.animeshelf.app;

import android.graphics.*;
import android.graphics.drawable.BitmapDrawable;
import android.os.Looper;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk={29,34}) @GraphicsMode(GraphicsMode.Mode.LEGACY)
public class ViewerRenderingTest {
    @org.junit.Before public void resetDatabase()throws Exception{
        android.content.Context context=RuntimeEnvironment.getApplication();java.lang.reflect.Field singleton=AppDatabase.class.getDeclaredField("INSTANCE");singleton.setAccessible(true);
        AppDatabase previous=(AppDatabase)singleton.get(null);if(previous!=null)previous.close();singleton.set(null,null);context.deleteDatabase("anime_shelf.db");
    }
    ZoomImageView view(){ZoomImageView view=new ZoomImageView(RuntimeEnvironment.getApplication());view.layout(0,0,400,800);return view;}
    BitmapDrawable drawable(int width,int height){return new BitmapDrawable(RuntimeEnvironment.getApplication().getResources(),Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888));}
    private static <T extends android.view.View> T findControl(android.view.View view,Class<T> type){
        if(type.isInstance(view))return type.cast(view);
        if(view instanceof android.view.ViewGroup group)for(int i=0;i<group.getChildCount();i++){
            T result=findControl(group.getChildAt(i),type);
            if(result!=null)return result;
        }
        return null;
    }
    RectF bounds(ZoomImageView view){RectF bounds=new RectF(0,0,view.getDrawable().getIntrinsicWidth(),view.getDrawable().getIntrinsicHeight());view.getImageMatrix().mapRect(bounds);return bounds;}
    void sameBounds(RectF expected,RectF actual){assertEquals(expected.left,actual.left,.01f);assertEquals(expected.top,actual.top,.01f);assertEquals(expected.right,actual.right,.01f);assertEquals(expected.bottom,actual.bottom,.01f);}
    @Test public void largeVersionStripRecyclesAndSwitchesOnlyTheTwoSelectionBadges(){
        try(var host=Robolectric.buildActivity(android.app.Activity.class).setup().visible()){
            var activity=host.get();
            var bottom=new android.widget.LinearLayout(activity);
            bottom.setOrientation(android.widget.LinearLayout.VERTICAL);
            activity.setContentView(bottom);
            var images=new java.util.ArrayList<Models.MediaItem>();
            for(int i=0;i<2048;i++){
                var item=new Models.MediaItem();
                item.stackId=7;
                item.id=i+1;
                item.name="version-"+item.id;
                images.add(item);
            }
            long[] click={-1,-1};
            var strip=new ViewerStackStrip(activity,bottom,new LibraryQuery(),(id,pos)->{
                click[0]=id;
                click[1]=pos;
            });
            strip.show(new StackRepository.VersionGroup(7,1,images),0);
            int width=Ui.dp(activity,520),height=Ui.dp(activity,100);
            GalleryInteractionTest.layout(bottom,width,height);
            var tiles=findControl(bottom,androidx.recyclerview.widget.RecyclerView.class);
            assertNotNull(tiles);
            var adapter=tiles.getAdapter();
            assertNotNull(adapter);
            assertEquals(2048,adapter.getItemCount());
            assertTrue("strip px="+tiles.getWidth()+" children="+tiles.getChildCount()
                    +" parent="+bottom.getWidth()+" density="+activity.getResources().getDisplayMetrics().density
                    +" first="+(tiles.getChildCount()==0?"-":tiles.getChildAt(0).getLeft()+".."+tiles.getChildAt(0).getRight()),
                    tiles.getChildCount()>=2&&tiles.getChildCount()<=10);
            assertEquals(0,tiles.getPaddingLeft());
            assertEquals(0,tiles.getPaddingRight());
            var focus=(CenteredStrip)field(strip,"focus");
            focus.onScrollStateChanged(tiles,androidx.recyclerview.widget.RecyclerView.SCROLL_STATE_DRAGGING);
            tiles.scrollBy(Ui.dp(activity,480),0);
            focus.onScrollStateChanged(tiles,androidx.recyclerview.widget.RecyclerView.SCROLL_STATE_IDLE);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertNull(tiles.findViewHolderForAdapterPosition(0));
            assertArrayEquals(new long[]{-1,-1},click);
            assertEquals(0,field(strip,"selected"));
            strip.recenter();
            GalleryInteractionTest.layout(bottom,width,height);
            var firstTile=tiles.findViewHolderForAdapterPosition(0);
            var secondTile=tiles.findViewHolderForAdapterPosition(1);
            assertNotNull(firstTile);
            assertNotNull(secondTile);
            var first=firstTile.itemView;
            var second=secondTile.itemView;
            assertEquals("version-1，当前版本，主图",first.getContentDescription());
            var image=(android.widget.ImageView)((android.widget.FrameLayout)second).getChildAt(0);
            var sentinel=drawable(4,4);
            image.setImageDrawable(sentinel);
            var changes=new java.util.ArrayList<Integer>();
            adapter.registerAdapterDataObserver(new androidx.recyclerview.widget.RecyclerView.AdapterDataObserver(){
                @Override public void onChanged(){fail("Unexpected full strip rebind");}
                @Override public void onItemRangeChanged(int start,int count,Object payload){
                    assertNotNull(payload);
                    assertEquals(1,count);
                    changes.add(start);
                }
            });
            assertTrue(second.performClick());
            assertArrayEquals(new long[]{2,1},click);
            strip.load(images.get(1),1);
            assertEquals(java.util.List.of(0,1),changes);
            GalleryInteractionTest.layout(bottom,width,height);
            assertEquals("version-1，主图",first.getContentDescription());
            assertEquals("version-2，当前版本",second.getContentDescription());
            assertSame(sentinel,image.getDrawable());
            strip.load(null,-1);
            assertEquals(0,adapter.getItemCount());
        }
    }

    @Test public void aNewDrawableMustHaveItsCorrectMatrixBeforeAnyPostedWorkRuns(){
        ZoomImageView view=view();view.setImageDrawable(drawable(100,200));Shadows.shadowOf(Looper.getMainLooper()).idle();RectF preview=bounds(view);
        view.setImageDrawable(drawable(1000,2000));sameBounds(preview,bounds(view));assertTrue(view.canPage());
    }
    @Test public void bitmapReplacementCannotRenderUsingThePreviousPicturesScale(){
        ZoomImageView view=view();view.setImageBitmap(Bitmap.createBitmap(200,100,Bitmap.Config.ARGB_8888));Shadows.shadowOf(Looper.getMainLooper()).idle();
        view.setImageBitmap(Bitmap.createBitmap(100,200,Bitmap.Config.ARGB_8888));RectF actual=bounds(view);assertEquals(400,actual.width(),.01f);assertEquals(800,actual.height(),.01f);assertTrue(view.canPage());
    }
    @Test public void aClearImmediatelyDisablesPagingAndTheNextImageIsReadyWithoutAQueueTurn(){
        ZoomImageView view=view();view.setImageDrawable(drawable(100,200));assertTrue(view.canPage());view.setImageDrawable(null);assertFalse(view.canPage());view.setImageDrawable(drawable(200,100));assertTrue(view.canPage());RectF actual=bounds(view);assertEquals(400,actual.width(),.01f);assertEquals(200,actual.height(),.01f);
    }
    @Test public void sharperPixelsKeepTheCurrentViewportEvenIfSavedPreferencesHaveChanged(){
        ZoomImageView view=view();String key="preview-upgrade";android.content.SharedPreferences prefs=view.getContext().getSharedPreferences("viewPositions",0);prefs.edit().putFloat(key+"z",2).putFloat(key+"x",.4f).putFloat(key+"y",.6f).commit();view.setMemoryKey(key);view.setImageDrawable(drawable(100,200));RectF before=bounds(view);assertFalse(view.canPage());
        prefs.edit().putFloat(key+"z",1).commit();view.replaceDrawablePreservingViewport(drawable(1000,2000));sameBounds(before,bounds(view));assertFalse(view.canPage());Shadows.shadowOf(Looper.getMainLooper()).idle();sameBounds(before,bounds(view));
    }
    @Test public void eitherDirectionHandsTheVisiblePreviewToTheCenterBeforeChangingNeighbors(){
        try(org.robolectric.android.controller.ActivityController<android.app.Activity> activity=Robolectric.buildActivity(android.app.Activity.class).setup()){
            PhotoPager pager=new PhotoPager(activity.get());activity.get().setContentView(pager);GalleryInteractionTest.layout(pager,400,800);BitmapDrawable a=drawable(200,100),b=drawable(100,200);pager.image.setImageDrawable(a);pager.neighbors(false,true,null,b);final android.graphics.drawable.Drawable[] expected={b};final int[] count={0};
            pager.setOnPageSelected(delta->{assertSame(expected[0],pager.arrivingPreview());pager.neighbors(true,true,null,null);assertSame(expected[0],pager.arrivingPreview());pager.image.setImageDrawable(pager.arrivingPreview());assertTrue(pager.image.canPage());count[0]+=delta;});
            pager.go(1);pager.animator.end();assertEquals(1,count[0]);assertSame(b,pager.image.getDrawable());assertNull(pager.arrivingPreview());assertEquals(0,pager.image.getTranslationX(),.01f);
            expected[0]=a;pager.neighbors(true,false,a,null);pager.go(-1);pager.animator.end();assertEquals(0,count[0]);assertSame(a,pager.image.getDrawable());assertNull(pager.arrivingPreview());assertEquals(0,pager.image.getTranslationX(),.01f);
        }
    }
    @Test public void videoSwipeSlidesBothPreviewsAndKeepsTheIncomingPosterAtRest(){
        try(var host=Robolectric.buildActivity(android.app.Activity.class).setup()){
            var activity=host.get();
            VideoStage stage=new VideoStage(activity,null);
            android.view.SurfaceView surface=new android.view.SurfaceView(activity);
            stage.addView(surface,new android.widget.FrameLayout.LayoutParams(-1,-1));
            stage.mountPreviews(surface);
            ViewerButton play=VideoStage.playButton(activity);
            stage.addView(play);
            android.view.View loading=new android.view.View(activity);
            stage.addView(loading);
            stage.moveCenterControls(play,loading);
            stage.setOnClickListener(v->{});
            activity.setContentView(stage);
            GalleryInteractionTest.layout(stage,400,800);
            BitmapDrawable initial=drawable(360,640),incoming=drawable(640,360);
            stage.bindPoster(initial);
            stage.neighbors(null,new VideoStage.Page(incoming,true));
            int[] committed={0};
            stage.pageWith(delta->{
                committed[0]=delta;
                assertSame(incoming,stage.arrivingPreview());
                stage.bindPoster(stage.arrivingPreview());
            },null);
            var visible=(android.widget.ImageView)stage.getChildAt(2);
            var following=(android.widget.ImageView)stage.getChildAt(3);
            long down=android.os.SystemClock.uptimeMillis();
            sendTouch(stage,android.view.MotionEvent.ACTION_DOWN,320,90,down,down);
            sendTouch(stage,android.view.MotionEvent.ACTION_MOVE,200,90,down,down+90);
            assertEquals(0,committed[0]);
            assertEquals(-120f,visible.getTranslationX(),.01f);
            assertEquals(stage.getWidth()-120f,following.getTranslationX(),.01f);
            assertEquals(visible.getTranslationX(),play.getTranslationX(),.01f);
            android.view.View incomingPlay=stage.getChildAt(7);
            assertEquals(android.view.View.VISIBLE,incomingPlay.getVisibility());
            assertEquals(following.getTranslationX(),incomingPlay.getTranslationX(),.01f);
            assertSame(initial,visible.getDrawable());
            assertSame(incoming,following.getDrawable());
            sendTouch(stage,android.view.MotionEvent.ACTION_CANCEL,200,90,down,down+120);
            finishVideoSlide(stage);
            assertEquals(0,committed[0]);
            assertSame(initial,visible.getDrawable());
            assertEquals(0f,visible.getTranslationX(),.01f);

            swipe(stage,320,90,80,90);
            assertEquals(0,committed[0]);
            finishVideoSlide(stage);
            assertEquals(1,committed[0]);
            assertSame(incoming,visible.getDrawable());
            assertEquals(0f,visible.getTranslationX(),.01f);
            assertEquals(0f,play.getTranslationX(),.01f);
            assertEquals(android.view.View.INVISIBLE,incomingPlay.getVisibility());
        }
    }

    @Test public void videoSurfaceSwipesBothDirectionsWhileTimelineKeepsItsTouch()throws Exception{
        android.content.Context context=RuntimeEnvironment.getApplication();
        AppDatabase db=AppDatabase.get(context);
        long[] ids={testVideo(db,"clip-a.mp4"),testVideo(db,"clip-b.mp4"),testVideo(db,"clip-c.mp4")};
        android.content.Intent intent=new android.content.Intent(context,ViewerActivity.class).putExtra("ids",ids).putExtra("index",1);
        java.util.List<FakeMedia3Player> fakes=new java.util.ArrayList<>();
        try(AutoCloseable ignored=FakeMedia3Player.install(fakes);var host=Robolectric.buildActivity(ViewerActivity.class,intent).setup()){
            ViewerActivity activity=host.get();
            VideoStage stage=activity.findViewById(R.id.videoStage);
            GalleryInteractionTest.layout(stage,400,800);
            assertEquals(android.view.View.GONE,activity.findViewById(R.id.photoPager).getVisibility());
            assertEquals("clip-b.mp4",videoTitle(activity));

            swipe(stage,320,90,80,90);
            assertEquals("clip-b.mp4",videoTitle(activity));
            finishVideoSlide(stage);
            GalleryInteractionTest.layout(stage,400,800);
            assertEquals("clip-c.mp4",videoTitle(activity));
            swipe(stage,320,90,80,90);
            finishVideoSlide(stage);
            assertEquals("clip-c.mp4",videoTitle(activity));

            VideoPlayer player=org.robolectric.util.ReflectionHelpers.getField(activity,"videoPlayer");
            FakeMedia3Player fake=FakeMedia3Player.last(fakes);
            fake.prepareReady(120000);
            player.center.performClick();
            assertTrue(player.wantsPlayback());
            swipe(stage,80,90,320,90);
            finishVideoSlide(stage);
            GalleryInteractionTest.layout(stage,400,800);
            assertEquals("clip-b.mp4",videoTitle(activity));
            assertFalse(player.wantsPlayback());
            assertFalse(player.isPlaying());
            assertEquals(0,player.position());
            assertEquals("播放视频",player.center.getContentDescription());

            boolean details=activity.informationVisible;
            assertTrue(player.video.performLongClick());
            assertEquals(!details,activity.informationVisible);
            assertTrue(player.controlsVisible());
            assertTrue(stage.performLongClick());
            assertEquals(details,activity.informationVisible);

            assertEquals(android.view.View.VISIBLE,player.controls.getVisibility());
            assertTrue(player.controls.getHeight()>0);
            float y=(player.controls.getTop()+player.controls.getBottom())/2f;
            swipe(stage,stage.getWidth()*.8f,y,stage.getWidth()*.2f,y);
            assertEquals("clip-b.mp4",videoTitle(activity));
            swipe(stage,200,100,220,430);
            assertEquals("clip-b.mp4",videoTitle(activity));

            activity.findViewById(R.id.btnPrev).performClick();
            finishVideoSlide(stage);
            assertEquals("clip-a.mp4",videoTitle(activity));

            activity.more();
            var menu=org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu().getMenu();
            assertNull(menu.findItem(3));
            assertNull(menu.findItem(7));
            assertTrue(menu.performIdentifierAction(10,0));
            android.content.Intent chooser=Shadows.shadowOf(activity).getNextStartedActivity();
            android.content.Intent shared=chooser.getParcelableExtra(android.content.Intent.EXTRA_INTENT);
            assertEquals("video/*",shared.getType());
        }
    }

    static void ratingWritten()throws Exception{
        TaskUi.quickWriteWorker.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
    }
    @Test public void ignoredOrFailedRatingDoesNotUpdateStarsOrMove()throws Exception{
        android.content.Context c=RuntimeEnvironment.getApplication();
        AppDatabase db=AppDatabase.get(c);var sql=db.getWritableDatabase();
        long[] ids=new long[2];
        for(int i=0;i<2;i++){
            Models.MediaItem x=new Models.MediaItem();x.name="rating-"+i+".jpg";
            x.uri="content://rating-errors/"+i;ids[i]=db.upsertMedia(x);
        }
        db.setRating(ids[0],2);
        c.getSharedPreferences("display",0).edit().putBoolean("advanceRating",true).commit();
        try(var host=Robolectric.buildActivity(ViewerActivity.class,
                new android.content.Intent(c,ViewerActivity.class).putExtra("ids",ids)).setup()){
            var a=host.get();
            GalleryInteractionTest.layout(a.findViewById(android.R.id.content),720,960);
            ViewerChrome chrome=org.robolectric.util.ReflectionHelpers.getField(a,"chrome");
            PhotoPager pager=a.findViewById(R.id.photoPager);
            for(String fail:java.util.List.of("IGNORE","ABORT,'busy'")){
                sql.execSQL("CREATE TRIGGER block_rating BEFORE UPDATE OF rating ON media BEGIN SELECT RAISE("+fail+");END");
                try{
                    a.quickRating(5);ratingWritten();
                    assertEquals(2,db.getMedia(ids[0]).rating);assertEquals(2,chrome.media.rating);
                    assertNull(pager.animator);assertTrue(a.viewing(ids[0]));
                }finally{sql.execSQL("DROP TRIGGER block_rating");}
            }
            sql.execSQL("UPDATE media SET uri='content://replacement' WHERE id="+ids[0]);
            a.quickRating(4);ratingWritten();assertEquals(2,db.getMedia(ids[0]).rating);
            assertNull(pager.animator);
        }
    }
    @Test public void ratingDragPreviewsStarsAndAdvancesOnlyAfterRelease()throws Exception{
        android.content.Context context=RuntimeEnvironment.getApplication();
        AppDatabase db=AppDatabase.get(context);
        long[] ids=new long[2];
        for(int i=0;i<ids.length;i++){
            Models.MediaItem item=new Models.MediaItem();
            item.name="rating-"+i+".jpg";
            item.uri="content://viewer-rating/"+i;
            ids[i]=db.upsertMedia(item);
        }
        db.setRating(ids[0],2);
        context.getSharedPreferences("display",0).edit().putBoolean("advanceRating",true).commit();
        var intent=new android.content.Intent(context,ViewerActivity.class).putExtra("ids",ids);
        try(var host=Robolectric.buildActivity(ViewerActivity.class,intent).setup()){
            ViewerActivity viewer=host.get();
            GalleryInteractionTest.layout(viewer.findViewById(android.R.id.content),720,960);
            ViewerChrome chrome=org.robolectric.util.ReflectionHelpers.getField(viewer,"chrome");
            PhotoPager pager=viewer.findViewById(R.id.photoPager);
            ViewerButton second=chrome.stars.get(1),fifth=chrome.stars.get(4);
            float y=second.getHeight()/2f,x=second.getWidth()/2f;
            float end=fifth.getLeft()-second.getLeft()+fifth.getWidth()/2f;
            long down=android.os.SystemClock.uptimeMillis();
            sendTouch(second,android.view.MotionEvent.ACTION_DOWN,x,y,down,down);
            sendTouch(second,android.view.MotionEvent.ACTION_MOVE,end,y,down,down+800);
            assertTrue(((ViewerButton.Glyph)fifth.icon).selected);
            assertEquals(2,db.getMedia(ids[0]).rating);
            assertNull(pager.animator);
            sendTouch(second,android.view.MotionEvent.ACTION_CANCEL,end,y,down,down+850);
            assertFalse(((ViewerButton.Glyph)fifth.icon).selected);
            assertEquals(2,db.getMedia(ids[0]).rating);
            sendTouch(second,android.view.MotionEvent.ACTION_DOWN,x,y,down+900,down+900);
            sendTouch(second,android.view.MotionEvent.ACTION_MOVE,end,y,down+900,down+1700);
            assertEquals("rating-0.jpg",videoTitle(viewer));
            sendTouch(second,android.view.MotionEvent.ACTION_UP,end,y,down+900,down+1750);
            TaskUi.quickWriteWorker.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);
            for(int i=0;i<100&&chrome.media.rating!=5;i++)Shadows.shadowOf(Looper.getMainLooper()).runOneTask();
            assertEquals(5,db.getMedia(ids[0]).rating);
            assertNotNull(pager.animator);
            pager.animator.setCurrentPlayTime(125);
            fifth.performClick();
            TaskUi.quickWriteWorker.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(5,db.getMedia(ids[0]).rating);
            sendTouch(second,android.view.MotionEvent.ACTION_DOWN,x,y,down+1800,down+1800);
            pager.animator.end();
            sendTouch(second,android.view.MotionEvent.ACTION_UP,x,y,down+1800,down+1900);
            ratingWritten();
            assertEquals("rating-1.jpg",videoTitle(viewer));
            assertEquals(0,db.getMedia(ids[1]).rating);
            fifth.performClick();ratingWritten();
            assertEquals(5,db.getMedia(ids[1]).rating);
            fifth.performClick();ratingWritten();
            assertEquals(0,db.getMedia(ids[1]).rating);
        }
    }

    @Test public void speedMenuWaitsForPlaybackAndCanChangeSpeedWhilePlaying()throws Exception{
        android.content.Context context=RuntimeEnvironment.getApplication();
        long id=testVideo(AppDatabase.get(context),"speed.mp4");
        var intent=new android.content.Intent(context,ViewerActivity.class).putExtra("ids",new long[]{id});
        java.util.List<FakeMedia3Player> fakes=new java.util.ArrayList<>();
        try(AutoCloseable ignored=FakeMedia3Player.install(fakes);var host=Robolectric.buildActivity(ViewerActivity.class,intent).setup()){
            VideoPlayer player=org.robolectric.util.ReflectionHelpers.getField(host.get(),"videoPlayer");
            FakeMedia3Player device=FakeMedia3Player.last(fakes);
            device.prepareReady(100000);
            player.speedControl.performClick();
            var menu=org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu().getMenu();
            assertTrue(menu.performIdentifierAction(5,0));
            assertEquals("2×",player.speedControl.getText().toString());
            assertFalse(player.isPlaying());
            assertTrue(device.appliedSpeeds.isEmpty());
            player.center.performClick();
            assertEquals(java.util.List.of(2f),device.appliedSpeeds);
            player.setSpeed(.5f);
            assertEquals(java.util.List.of(2f,.5f),device.appliedSpeeds);
            player.toggle.performClick();
            player.setSpeed(1f);
            assertFalse(player.isPlaying());
            assertEquals(2,device.appliedSpeeds.size());
            player.toggle.performClick();
            assertEquals(java.util.List.of(2f,.5f,1f),device.appliedSpeeds);
        }
    }

    @Test public void videoThumbnailUsesFrameZeroAndASeparateCacheKey()throws Exception{
        android.content.Context context=RuntimeEnvironment.getApplication();
        android.net.Uri uri=android.net.Uri.parse("content://first-frame/video.mp4");
        var source=org.robolectric.shadows.util.DataSource.toDataSource(context,uri);
        Bitmap first=Bitmap.createBitmap(160,90,Bitmap.Config.ARGB_8888);
        Bitmap representative=Bitmap.createBitmap(90,160,Bitmap.Config.ARGB_8888);
        org.robolectric.shadows.ShadowMediaMetadataRetriever.addScaledFrame(source,0,160,160,first);
        org.robolectric.shadows.ShadowMediaMetadataRetriever.addScaledFrame(source,-1,160,160,representative);
        assertSame(first,ThumbnailLoader.get(context).decode(uri.toString(),160,new android.os.CancellationSignal(),true));
        assertNotEquals(ThumbnailLoader.key(uri.toString(),160,"1:200",false),ThumbnailLoader.key(uri.toString(),160,"1:200",true));
    }

    @Test public void videoSeekPreviewFollowsTheThumbAndCommitsOnlyOnRelease()throws Exception{
        android.content.Context context=RuntimeEnvironment.getApplication();
        long id=testVideo(AppDatabase.get(context),"seek-preview.mp4");
        android.content.Intent intent=new android.content.Intent(context,ViewerActivity.class).putExtra("ids",new long[]{id});
        java.util.List<FakeMedia3Player> fakes=new java.util.ArrayList<>();
        try(AutoCloseable ignored=FakeMedia3Player.install(fakes);var host=Robolectric.buildActivity(ViewerActivity.class,intent).setup()){
            ViewerActivity activity=host.get();
            VideoPlayer player=org.robolectric.util.ReflectionHelpers.getField(activity,"videoPlayer");
            VideoSeekPreview preview=org.robolectric.util.ReflectionHelpers.getField(player,"seekPreview");
            FakeMedia3Player mediaPlayer=FakeMedia3Player.last(fakes);
            mediaPlayer.autoCompleteSeek=false;
            mediaPlayer.prepareReady(100000);
            GalleryInteractionTest.layout(player.stage,720,960);
            android.widget.SeekBar bar=(android.widget.SeekBar)player.controls.getChildAt(2);
            float y=bar.getHeight()/2f;
            long down=android.os.SystemClock.uptimeMillis();
            sendTouch(bar,android.view.MotionEvent.ACTION_DOWN,bar.getWidth()*.2f,y,down,down);
            assertEquals(android.view.View.VISIBLE,preview.bubble.getVisibility());
            preview.setFrameSize(16,9);
            int landscapeWidth=preview.bubble.getLayoutParams().width;
            int landscapeHeight=preview.image.getLayoutParams().height;
            preview.setFrameSize(9,16);
            int portraitWidth=preview.bubble.getLayoutParams().width;
            int portraitHeight=preview.image.getLayoutParams().height;
            assertTrue(portraitWidth<landscapeWidth);
            assertTrue(portraitHeight>landscapeHeight);
            assertEquals(9f/16, (float)portraitWidth/portraitHeight, .02f);
            float left=preview.bubble.getTranslationX();
            sendTouch(bar,android.view.MotionEvent.ACTION_MOVE,bar.getWidth()*.7f,y,down,down+90);
            assertTrue(preview.bubble.getTranslationX()>left);
            int target=bar.getProgress()*100;
            assertEquals(VideoPlayer.format(target),preview.time.getText().toString());
            assertEquals(0,player.position());
            sendTouch(bar,android.view.MotionEvent.ACTION_UP,bar.getWidth()*.7f,y,down,down+120);
            assertEquals(android.view.View.GONE,preview.bubble.getVisibility());
            assertEquals(target,player.position());
            assertTrue(mediaPlayer.seekTargets.isEmpty());
            assertFalse(player.wantsPlayback());

            down+=200;
            sendTouch(bar,android.view.MotionEvent.ACTION_DOWN,bar.getWidth()*.1f,y,down,down);
            sendTouch(bar,android.view.MotionEvent.ACTION_CANCEL,bar.getWidth()*.1f,y,down,down+100);
            assertEquals(android.view.View.GONE,preview.bubble.getVisibility());
            assertEquals(target,player.position());

            down+=200;
            bar.layout(bar.getLeft(),bar.getTop(),bar.getLeft()+bar.getPaddingLeft()+1000+bar.getPaddingRight(),bar.getBottom());
            float betweenKeyframes=bar.getPaddingLeft()+470;
            sendTouch(bar,android.view.MotionEvent.ACTION_DOWN,betweenKeyframes,y,down,down);
            sendTouch(bar,android.view.MotionEvent.ACTION_UP,betweenKeyframes,y,down,down+100);
            assertEquals(47000,player.position());
            assertTrue(mediaPlayer.seekTargets.isEmpty());
            mediaPlayer.positionMs=100000;
            assertEquals(47000,player.position());
            player.center.performClick();
            assertTrue(player.wantsPlayback());
            assertEquals(java.util.List.of(47000L),mediaPlayer.seekTargets);
            mediaPlayer.positionMs=47000;
            mediaPlayer.completeSeek();
            assertEquals(47000,player.position());
        }
    }

    @Test public void videoCoverMenuSavesPositionThenRestoresFirstFrame()throws Exception{
        var context=RuntimeEnvironment.getApplication();
        var db=AppDatabase.get(context);
        long id=testVideo(db,"cover.mp4");
        var intent=new android.content.Intent(context,ViewerActivity.class).putExtra("ids",new long[]{id});
        java.util.List<FakeMedia3Player> fakes=new java.util.ArrayList<>();
        try(var fake=FakeMedia3Player.install(fakes);var host=Robolectric.buildActivity(ViewerActivity.class,intent).setup()){
            var viewer=host.get();
            var player=(VideoPlayer)field(viewer,"videoPlayer");
            var playback=FakeMedia3Player.last(fakes);
            playback.prepareReady(60000);
            playback.renderFirstFrame();
            player.seekTo(12500);
            assertEquals(12500,player.position());
            long revision=LibrarySchema.readLibraryRevision(db.getReadableDatabase());
            viewer.more();
            var menu=org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu().getMenu();
            assertEquals("将当前帧设为视频封面",menu.findItem(19).getTitle());
            assertNull(menu.findItem(20));
            assertTrue(menu.performIdentifierAction(19,0));
            TaskUi.worker.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertEquals(12500,db.getMedia(id).coverFrameMs);
            assertEquals(revision,LibrarySchema.readLibraryRevision(db.getReadableDatabase()));
            viewer.more();
            menu=org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu().getMenu();
            assertEquals("恢复默认首帧封面",menu.findItem(20).getTitle());
            assertTrue(menu.performIdentifierAction(20,0));
            TaskUi.worker.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertEquals(0,db.getMedia(id).coverFrameMs);
            assertEquals(0,((Models.MediaItem)field(viewer,"media")).coverFrameMs);
        }
    }

    private static long testVideo(AppDatabase db,String name){
        Models.MediaItem item=new Models.MediaItem();
        item.name=name;
        item.uri="content://video-viewer/"+name;
        item.relativePath="Movies/";
        item.video=true;
        return db.upsertMedia(item);
    }

    private static String videoTitle(ViewerActivity activity){
        return ((android.widget.TextView)activity.findViewById(R.id.title)).getText().toString();
    }

    private static void finishVideoSlide(VideoStage stage){
        assertNotNull(stage.animation);
        stage.animation.end();
    }

    private static void sendTouch(android.view.View stage,int action,float x,float y,long down,long eventTime){
        android.view.MotionEvent event=android.view.MotionEvent.obtain(down,eventTime,action,x,y,0);
        try{stage.dispatchTouchEvent(event);}finally{event.recycle();}
    }

    private static void swipe(android.view.View stage,float fromX,float fromY,float toX,float toY){
        long down=android.os.SystemClock.uptimeMillis();
        float[] xs={fromX,(fromX+toX)/2,toX};
        float[] ys={fromY,(fromY+toY)/2,toY};
        int[] actions={android.view.MotionEvent.ACTION_DOWN,android.view.MotionEvent.ACTION_MOVE,android.view.MotionEvent.ACTION_UP};
        for(int step=0;step<actions.length;step++)
            sendTouch(stage,actions[step],xs[step],ys[step],down,down+step*90);
    }

    @Test public void fullDecodeWaitsForTheFingerToLeaveThePager()throws Exception{
        android.content.Context context=RuntimeEnvironment.getApplication();AppDatabase db=AppDatabase.get(context);Models.MediaItem item=new Models.MediaItem();item.name="idle-decode.png";item.uri="content://viewer-idle/decode";item.relativePath="Test/";item.id=db.upsertMedia(item);
        android.content.Intent intent=new android.content.Intent(context,ViewerActivity.class).putExtra("ids",new long[]{item.id});
        try(org.robolectric.android.controller.ActivityController<ViewerActivity> controller=Robolectric.buildActivity(ViewerActivity.class,intent).setup()){
            ViewerActivity activity=controller.get();PhotoPager pager=activity.findViewById(R.id.photoPager);GalleryInteractionTest.layout(pager,1000,1600);
            java.lang.reflect.Field field=ViewerActivity.class.getDeclaredField("io");field.setAccessible(true);java.util.concurrent.ThreadPoolExecutor io=(java.util.concurrent.ThreadPoolExecutor)field.get(activity);long t=android.os.SystemClock.uptimeMillis();
            android.view.MotionEvent down=android.view.MotionEvent.obtain(t,t,android.view.MotionEvent.ACTION_DOWN,500,800,0);pager.dispatchTouchEvent(down);assertTrue(pager.interacting());Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(220));assertEquals("Do not start full decode while a finger is down",0,io.getTaskCount());
            android.view.MotionEvent up=android.view.MotionEvent.obtain(t,t+230,android.view.MotionEvent.ACTION_UP,500,800,0);pager.dispatchTouchEvent(up);Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100));assertEquals(1,io.getTaskCount());down.recycle();up.recycle();
        }
    }
    @Test public void leavingViewerBeforeIdleCancelsTheDeferredDecode()throws Exception{
        android.content.Context context=RuntimeEnvironment.getApplication();Models.MediaItem item=new Models.MediaItem();item.name="cancel-idle.png";item.uri="content://viewer-idle/cancel";item.relativePath="Test/";item.id=AppDatabase.get(context).upsertMedia(item);
        org.robolectric.android.controller.ActivityController<ViewerActivity> controller=Robolectric.buildActivity(ViewerActivity.class,new android.content.Intent(context,ViewerActivity.class).putExtra("ids",new long[]{item.id})).setup();java.lang.reflect.Field field=ViewerActivity.class.getDeclaredField("io");field.setAccessible(true);java.util.concurrent.ThreadPoolExecutor io=(java.util.concurrent.ThreadPoolExecutor)field.get(controller.get());controller.pause().stop().destroy();Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(500));assertEquals(0,io.getTaskCount());assertTrue(io.isShutdown());
    }
    @Test public void returningFromBackgroundRestartsDeferredDecode()throws Exception{
        android.content.Context context=RuntimeEnvironment.getApplication();Models.MediaItem item=new Models.MediaItem();item.name="resume.png";item.uri="content://viewer-idle/resume";item.relativePath="Test/";item.id=AppDatabase.get(context).upsertMedia(item);
        try(org.robolectric.android.controller.ActivityController<ViewerActivity> controller=Robolectric.buildActivity(ViewerActivity.class,new android.content.Intent(context,ViewerActivity.class).putExtra("ids",new long[]{item.id})).setup()){
            java.lang.reflect.Field field=ViewerActivity.class.getDeclaredField("io");field.setAccessible(true);java.util.concurrent.ThreadPoolExecutor io=(java.util.concurrent.ThreadPoolExecutor)field.get(controller.get());controller.pause().stop();Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(500));assertEquals(0,io.getTaskCount());controller.start().resume();Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(220));assertEquals(1,io.getTaskCount());
        }
    }
    @Test public void actionsStayDisabledAndSafeUntilTheAsyncSelectionHasLoaded()throws Exception{
        android.content.Context context=RuntimeEnvironment.getApplication();java.util.concurrent.CountDownLatch hold=new java.util.concurrent.CountDownLatch(1);
        org.robolectric.android.controller.ActivityController<ViewerActivity> controller=Robolectric.buildActivity(ViewerActivity.class,new android.content.Intent(context,ViewerActivity.class).putExtra("query",new LibraryQuery().json()));ViewerActivity activity=controller.get();java.lang.reflect.Field field=ViewerActivity.class.getDeclaredField("io");field.setAccessible(true);java.util.concurrent.ThreadPoolExecutor io=(java.util.concurrent.ThreadPoolExecutor)field.get(activity);io.submit(()->{try{hold.await();}catch(InterruptedException ignored){Thread.currentThread().interrupt();}});
        try{controller.setup();for(int id:new int[]{R.id.btnFav,R.id.btnRating,R.id.btnTag,R.id.btnDelete,R.id.btnInfo,R.id.btnMoreViewer}){assertFalse(activity.findViewById(id).isEnabled());activity.findViewById(id).performClick();}activity.more();}finally{hold.countDown();controller.pause().stop().destroy();}
    }
    @Test public void returningAfterAFileMoveRefreshesTheViewerLocation()throws Exception{
        android.content.Context context=RuntimeEnvironment.getApplication();Models.MediaItem item=new Models.MediaItem();item.name="before.png";item.uri="content://viewer-idle/before";item.id=AppDatabase.get(context).upsertMedia(item);
        try(org.robolectric.android.controller.ActivityController<ViewerActivity> controller=Robolectric.buildActivity(ViewerActivity.class,new android.content.Intent(context,ViewerActivity.class).putExtra("ids",new long[]{item.id})).setup()){
            controller.pause().stop();AppDatabase.get(context).getWritableDatabase().execSQL("UPDATE media SET uri='content://viewer-idle/after',name='after.png' WHERE id=?",new Object[]{item.id});controller.start().resume();settleFileUpdates(controller.get());assertEquals("after.png",((android.widget.TextView)controller.get().findViewById(R.id.title)).getText().toString());
            controller.get().sendBroadcast(new android.content.Intent(context.getPackageName()+".FILES_CHANGED").setPackage(context.getPackageName()));settleFileUpdates(controller.get());assertFalse(controller.get().isFinishing());AppDatabase.get(context).getWritableDatabase().execSQL("UPDATE media SET deleted=1 WHERE id=?",new Object[]{item.id});controller.get().sendBroadcast(new android.content.Intent(context.getPackageName()+".FILES_CHANGED").setPackage(context.getPackageName()));settleFileUpdates(controller.get());assertFalse(controller.get().isFinishing());assertEquals("0 / 0",((android.widget.TextView)controller.get().findViewById(R.id.counter)).getText().toString());
        }
    }
    private static java.util.concurrent.ExecutorService fileUpdates(ViewerActivity activity){
        return org.robolectric.util.ReflectionHelpers.getField(activity,"filesWorker");
    }
    static void settleFileUpdates(ViewerActivity activity)throws Exception{
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        fileUpdates(activity).submit(()->{}).get(15,java.util.concurrent.TimeUnit.SECONDS);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }

    private static Object field(Object host,String name){
        return org.robolectric.util.ReflectionHelpers.getField(host,name);
    }

    private static void settleStack(ViewerActivity viewer)throws Exception{
        java.util.concurrent.ExecutorService io=org.robolectric.util.ReflectionHelpers.getField(viewer,"io");
        io.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);
        settleFileUpdates(viewer);
        TaskUi.interactionWorker.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        var root=viewer.findViewById(android.R.id.content);
        GalleryInteractionTest.layout(root,420,800);
        GalleryInteractionTest.layout(root,420,800);
    }

    private static void seedSmallThumbnail(ViewerActivity viewer,Models.MediaItem target){
        var loader=ThumbnailLoader.get(viewer);
        Bitmap small=Bitmap.createBitmap(320,240,Bitmap.Config.ARGB_8888);
        loader.memory.put(ThumbnailLoader.key(target.uri,320,ThumbnailLoader.mediaVersion(target),false),small);
        assertSame(small,loader.peek(target,320));
    }

    static void checkBottomRows(ViewerActivity viewer){
        android.widget.LinearLayout bottom=viewer.findViewById(R.id.viewerBottom);
        android.view.View info=viewer.findViewById(R.id.viewerInformation);
        android.view.View stack=viewer.findViewById(R.id.viewerStackStrip);
        android.view.View film=viewer.findViewById(R.id.viewerFilmstrip);
        if(viewer.comparingGroup())film=(android.view.View)film.getParent();
        android.view.View actions=viewer.findViewById(R.id.viewerActionBar);
        assertSame(info,bottom.getChildAt(0));
        assertSame(stack,bottom.getChildAt(1));
        assertSame(film,bottom.getChildAt(2));
        assertSame(actions,bottom.getChildAt(3));
        var rows=java.util.List.of(stack,film,actions);
        for(var row:rows)assertEquals(android.view.View.VISIBLE,row.getVisibility());
        viewer.showControls(false);
        var shift=(android.animation.ValueAnimator)field(field(viewer,"chrome"),"bottomShiftAnimator");
        if(shift!=null){
            shift.setCurrentFraction(.5f);
            float distance=actions.getHeight()+film.getHeight()+stack.getHeight();
            assertEquals(distance*shift.getAnimatedFraction(),info.getTranslationY(),1f);
            for(var row:rows)assertEquals(info.getTranslationY(),row.getTranslationY(),.01f);
        }
        viewer.showControls(true);
        var main=Shadows.shadowOf(Looper.getMainLooper());
        main.idleFor(java.time.Duration.ofMillis(350));
        for(boolean visible:new boolean[]{true,false,true}){
            viewer.showControls(visible);
            main.idleFor(java.time.Duration.ofMillis(350));
            assertEquals(android.view.View.VISIBLE,info.getVisibility());
            assertEquals(0f,info.getTranslationY(),0f);
            for(var row:rows){
                assertEquals(visible?android.view.View.VISIBLE:android.view.View.GONE,row.getVisibility());
                assertEquals(0f,row.getTranslationY(),0f);
            }
        }
    }

    @Test public void inlineSnapshotIsUsedOnceAndInvalidatedOnExternalChange()throws Exception{
        StackRepositoryTest f=new StackRepositoryTest();
        f.prepare();
        long a=f.image("a.jpg","Inline/",10,8,8,10).id;
        long b=f.image("b.jpg","Inline/",20,8,8,10).id;
        long c=f.image("c.jpg","Inline/",30,8,8,10).id;
        long stack=f.stacks.group(java.util.List.of(a,b,c),null);
        f.context.getSharedPreferences("viewer",0).edit().putBoolean("filmstrip",true).apply();
        var q=new LibraryQuery();
        q.foldStacks=true;
        var intent=new android.content.Intent(f.context,ViewerActivity.class)
                .putExtra("query",q.json()).putExtra("selectedId",a)
                .putExtra("stackVersion",b).putExtra("stackOrder",new long[]{c,b,a});
        try(var host=Robolectric.buildActivity(ViewerActivity.class,intent).setup().visible()){
            ViewerActivity viewer=host.get();
            settleStack(viewer);
            checkBottomRows(viewer);
            viewer.getSharedPreferences("viewer",0).edit().putBoolean("filmstrip",false).apply();
            viewer.refreshChrome();
            assertEquals(android.view.View.GONE,viewer.findViewById(R.id.viewerFilmstrip).getVisibility());
            assertEquals(android.view.View.VISIBLE,viewer.findViewById(R.id.viewerStackStrip).getVisibility());
            Object strip=field(viewer,"stackStrip");
            assertTrue(viewer.viewing(b));
            var group=(StackRepository.VersionGroup)field(strip,"current");
            assertArrayEquals(new long[]{c,b,a},group.images().stream().mapToLong(m->m.id).toArray());
            assertEquals(1,field(strip,"selected"));
            f.stacks.covers(java.util.Map.of(stack,b),null);
            viewer.onFilesChanged();
            settleStack(viewer);
            assertTrue(viewer.viewing(b));
            assertEquals(0,field(strip,"selected"));
            assertEquals(b,((StackRepository.VersionGroup)field(strip,"current")).cover());
            var previews=(ViewerPreviews)field(viewer,"previews");
            assertEquals(java.util.List.of(b,a,c).stream().map(id->ViewerPreviews.key(f.db.getMedia(id))).toList(),
                    new java.util.ArrayList<>(previews.wanted));
            previews.close();
            var hold=new java.util.concurrent.CountDownLatch(1);
            var sharp=drawable(640,800);
            ZoomImageView image=viewer.findViewById(R.id.image);
            image.setImageDrawable(sharp);
            org.robolectric.util.ReflectionHelpers.setField(viewer,"previews",
                    new ViewerPreviews(viewer,viewer::updatePreviews,item->{
                        hold.await(10,java.util.concurrent.TimeUnit.SECONDS);
                        return sharp.getBitmap();
                    }));
            try{
                seedSmallThumbnail(viewer,f.db.getMedia(a));
                ((android.view.View)field(strip,"next")).performClick();
                assertNotNull(field(viewer,"awaiting"));
                assertEquals(android.view.View.GONE,viewer.findViewById(R.id.progress).getVisibility());
                Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(400));
                assertEquals(android.view.View.GONE,viewer.findViewById(R.id.progress).getVisibility());
                assertSame(sharp,image.getDrawable());
                assertTrue(viewer.viewing(b));
            }finally{hold.countDown();}
        }
    }

    @Test public void arrivingThumbnailUpgradesAsSoonAsPreviewIsReady() throws Exception{
        StackRepositoryTest f=new StackRepositoryTest();
        f.prepare();
        var a=f.image("a.jpg","Swipe/",10,8,8,10);
        var b=f.image("b.jpg","Swipe/",20,8,8,10);
        var intent=new android.content.Intent(f.context,ViewerActivity.class).putExtra("ids",new long[]{a.id,b.id});
        try(var host=Robolectric.buildActivity(ViewerActivity.class,intent).setup().visible()){
            var viewer=host.get();
            settleFileUpdates(viewer);
            ((ViewerPreviews)field(viewer,"previews")).close();
            var previews=new ViewerPreviews(viewer,viewer::updatePreviews,item->null);
            org.robolectric.util.ReflectionHelpers.setField(viewer,"previews",previews);
            PhotoPager pager=viewer.findViewById(R.id.photoPager);
            var small=drawable(320,240);
            pager.neighbors(false,true,null,small);
            pager.go(1);
            if(pager.animator!=null)pager.animator.end();
            assertTrue(viewer.viewing(b.id));
            assertSame(small,pager.image.getDrawable());
            assertEquals(false,field(viewer,"previewUpgraded"));
            var sharp=drawable(1280,960).getBitmap();
            previews.cache.put(ViewerPreviews.key(b),sharp);
            pager.fingerDown=true;
            viewer.updatePreviews();
            assertSame(small,pager.image.getDrawable());
            pager.fingerDown=false;
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(33));
            assertSame(sharp,((BitmapDrawable)pager.image.getDrawable()).getBitmap());
            assertEquals(true,field(viewer,"previewUpgraded"));
        }
    }

    @Test public void stackGridTapAndCoverKeepOneCursor()throws Exception{
        StackRepositoryTest f=new StackRepositoryTest();
        f.prepare();
        long a=f.image("a.jpg","View/",10,8,8,10).id;
        long b=f.image("b.jpg","View/",20,8,8,10).id;
        long c=f.image("c.jpg","View/",30,8,8,10).id;
        long d=f.image("d.jpg","View/",40,8,8,10).id;
        var q=new LibraryQuery();
        q.mode="stack";
        q.sort="stack";
        q.id=f.stacks.group(java.util.List.of(d,c,b,a),null);
        var intent=new android.content.Intent(f.context,ViewerActivity.class)
                .putExtra("query",q.json()).putExtra("selectedId",c);
        try(var host=Robolectric.buildActivity(ViewerActivity.class,intent).setup().visible()){
            ViewerActivity viewer=host.get();
            settleStack(viewer);
            Object strip=field(viewer,"stackStrip");
            assertEquals(2,field(strip,"selected"));
            var tiles=(androidx.recyclerview.widget.RecyclerView)field(strip,"tiles");
            var tile=tiles.findViewHolderForAdapterPosition(2).itemView;
            assertTrue(tile.isSelected());
            assertTrue(tile.getLeft()>=0&&tile.getRight()<=tiles.getWidth());
            ((android.view.View)field(strip,"next")).performClick();
            settleStack(viewer);
            assertTrue(viewer.viewing(d));
            assertEquals(3,field(viewer,"index"));
            assertEquals(3,field(strip,"requested"));
            viewer.jumpTo(2);
            settleStack(viewer);
            var shell=(android.widget.LinearLayout)field(strip,"shell");
            var dock=(android.widget.LinearLayout)shell.getChildAt(0);
            var star=dock.getChildAt(1);
            assertEquals("设为当前主图",star.getContentDescription());
            assertTrue(star.performClick());
            TaskUi.worker.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);
            settleStack(viewer);
            assertTrue(viewer.viewing(c));
            assertEquals(0,field(viewer,"index"));
            assertEquals(0,field(strip,"selected"));
            assertEquals(c,((StackRepository.VersionGroup)field(strip,"current")).cover());
            assertArrayEquals(new long[]{c,a,b,d},(long[])field(viewer,"ids"));
            assertEquals("当前已是主图",star.getTooltipText());
            assertTrue(star.isSelected());
            assertFalse(star.isClickable());
            assertEquals(a,((Models.MediaItem)field(viewer,"after")).id);
            ((ViewerPreviews)field(viewer,"previews")).close();
            var slow=new java.util.concurrent.CountDownLatch(1);
            var bitmap=Bitmap.createBitmap(80,100,Bitmap.Config.ARGB_8888);
            ((ZoomImageView)viewer.findViewById(R.id.image)).setImageBitmap(bitmap);
            org.robolectric.util.ReflectionHelpers.setField(viewer,"previews",
                    new ViewerPreviews(viewer,viewer::updatePreviews,item->{
                        if(item.id==a)slow.await(10,java.util.concurrent.TimeUnit.SECONDS);
                        return bitmap;
                    }));
            try{
                seedSmallThumbnail(viewer,f.db.getMedia(a));
                ((android.view.View)field(strip,"next")).performClick();
                assertSame(bitmap,((BitmapDrawable)((ZoomImageView)viewer.findViewById(R.id.image)).getDrawable()).getBitmap());
                assertNotNull(field(viewer,"awaiting"));
                assertEquals(android.view.View.GONE,viewer.findViewById(R.id.progress).getVisibility());
                Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(400));
                assertEquals(android.view.View.GONE,viewer.findViewById(R.id.progress).getVisibility());
                viewer.jumpTo(3);
                assertNull(field(viewer,"awaiting"));
                assertTrue(viewer.viewing(d));
                assertEquals(3,field(strip,"selected"));
            }finally{slow.countDown();}
        }
    }

    @Test public void stackRefreshKeepsTheUsersNewPhotoAndPrunesRemovedRows()throws Exception{
        StackRepositoryTest fixture=new StackRepositoryTest();
        fixture.prepare();
        var cover=fixture.image("cover.jpg","Viewer/",10,10,10,10);
        var alternate=fixture.image("alternate.jpg","Viewer/",20,10,10,10);
        var removed=fixture.image("removed.jpg","Viewer/",30,10,10,10);
        var target=fixture.image("target.jpg","Viewer/",40,10,10,10);
        fixture.stacks.group(java.util.List.of(cover.id,alternate.id),null);
        LibraryQuery query=new LibraryQuery();
        query.foldStacks=true;
        query.sort="modified";
        query.ascending=true;
        var intent=new android.content.Intent(fixture.context,ViewerActivity.class)
                .putExtra("ids",new long[]{cover.id,removed.id,target.id}).putExtra("query",query.json());
        try(var host=Robolectric.buildActivity(ViewerActivity.class,intent).setup()){
            var viewer=host.get();
            settleFileUpdates(viewer);
            var started=new java.util.concurrent.CountDownLatch(1);
            var release=new java.util.concurrent.CountDownLatch(1);
            fileUpdates(viewer).submit(()->{
                started.countDown();
                try{release.await();}catch(InterruptedException ignored){Thread.currentThread().interrupt();}
            });
            try{
                assertTrue(started.await(10,java.util.concurrent.TimeUnit.SECONDS));
                fixture.db.softDelete(removed.id);
                viewer.onFilesChanged();
                viewer.jumpTo(2);
            }finally{release.countDown();}
            settleFileUpdates(viewer);
            settleFileUpdates(viewer);
            assertEquals(target.name,((android.widget.TextView)viewer.findViewById(R.id.title)).getText().toString());
            assertEquals("2 / 2",((android.widget.TextView)viewer.findViewById(R.id.counter)).getText().toString());
        }
    }

    @Test public void hidingTheLastVisibleStackExitsTheViewer()throws Exception{
        StackRepositoryTest fixture=new StackRepositoryTest();
        fixture.prepare();
        var a=fixture.image("first.jpg","Viewer/",10,10,10,10);
        var b=fixture.image("second.jpg","Viewer/",20,10,10,10);
        fixture.stacks.group(java.util.List.of(a.id,b.id),null);
        LibraryQuery query=new LibraryQuery();
        query.foldStacks=true;
        var intent=new android.content.Intent(fixture.context,ViewerActivity.class)
                .putExtra("ids",new long[]{a.id}).putExtra("query",query.json());
        try(var host=Robolectric.buildActivity(ViewerActivity.class,intent).setup()){
            var viewer=host.get();
            settleFileUpdates(viewer);
            fixture.db.getWritableDatabase().execSQL("UPDATE media SET hidden=1");
            org.robolectric.util.ReflectionHelpers.setField(viewer,"finishIfHiddenEmptiesViewer",true);
            viewer.onFilesChanged();
            settleFileUpdates(viewer);
            assertTrue(viewer.isFinishing());
        }
    }

    @Test public void aLargeSelectionKeepsTheNewCurrentPhotoWhenAnEarlierItemIsRemoved()throws Exception{
        new ActivitySmokeTest().setup();
        android.content.Context context=RuntimeEnvironment.getApplication();
        AppDatabase db=AppDatabase.get(context);
        android.database.sqlite.SQLiteDatabase sql=db.getWritableDatabase();
        sql.execSQL("WITH RECURSIVE seq(n) AS (VALUES(1) UNION ALL SELECT n+1 FROM seq WHERE n<12000) "
                +"INSERT INTO media(uri,name,sort_name) SELECT 'content://viewer-batch/'||n,'frame'||n||'.png',printf('%05d',n) FROM seq");
        LibraryQuery query=new LibraryQuery();query.sort="name";query.grouping="none";
        long[] ids=query.ids(db).stream().mapToLong(Long::longValue).toArray();
        try(var host=Robolectric.buildActivity(ViewerActivity.class,new android.content.Intent(context,ViewerActivity.class)
                .putExtra("ids",ids)).setup()){
            ViewerActivity viewer=host.get();
            java.util.concurrent.CountDownLatch release=new java.util.concurrent.CountDownLatch(1);
            fileUpdates(viewer).submit(()->{
                try{release.await();}catch(InterruptedException ignored){Thread.currentThread().interrupt();}
            });
            try{
                sql.execSQL("UPDATE media SET deleted=1 WHERE id IN(?,?)",new Object[]{ids[0],ids[1]});
                viewer.onFilesChanged();
                viewer.jumpTo(2);
                assertEquals("3 / 12000",((android.widget.TextView)viewer.findViewById(R.id.counter)).getText().toString());
            }finally{release.countDown();}
            settleFileUpdates(viewer);
            assertEquals("frame3.png",((android.widget.TextView)viewer.findViewById(R.id.title)).getText().toString());
            assertEquals("1 / 11998",((android.widget.TextView)viewer.findViewById(R.id.counter)).getText().toString());
        }
    }

    @Test public void viewerEditsTheCurrentFilesModificationTimeAfterValidatingTheInput()throws Exception{
        LibraryDatabaseTest fixture=new LibraryDatabaseTest();
        fixture.setup();
        Models.MediaItem item=fixture.media("edit-time.png"),other=fixture.media("other-time.png");
        var file=new java.io.File(item.path).toPath();
        var sidecar=file.resolveSibling("edit-time.xmp");
        byte[] original=java.nio.file.Files.readAllBytes(file);
        byte[] originalSidecar="original sidecar".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        java.nio.file.Files.write(sidecar,originalSidecar);
        var xmpTime=java.nio.file.Files.getLastModifiedTime(sidecar);
        long otherTime=new java.io.File(other.path).lastModified();
        var zone=java.time.ZoneId.systemDefault();
        long before=java.time.LocalDateTime.of(2024,3,2,10,23,44).atZone(zone).toInstant().toEpochMilli();
        long expected=java.time.LocalDateTime.of(2020,2,29,14,15,16).atZone(zone).toInstant().toEpochMilli();
        java.nio.file.Files.setLastModifiedTime(file,java.nio.file.attribute.FileTime.fromMillis(before));
        var sql=fixture.db.getWritableDatabase();
        sql.execSQL("UPDATE media SET date_modified=?,date_taken=2000 WHERE id=?",new Object[]{before,item.id});
        sql.execSQL("INSERT INTO duplicate_checks(media_id,uri,indexed_size,modified,hash,verified_size,file_modified) VALUES(?,?,?,?,?,?,?)",
                new Object[]{item.id,item.uri,item.size,before,"cached-hash",item.size,before});
        {
            sql.execSQL("INSERT INTO image_search_features(media_id,version,uri,bytes,modified,width,height) VALUES(?,?,?,?,?,?,?)",
                    new Object[]{item.id,ImageSearchIndex.VERSION,item.uri,item.size,before,item.width,item.height});
        }
        var intent=new android.content.Intent(fixture.context,ViewerActivity.class).putExtra("ids",new long[]{item.id,other.id});
        try(var host=Robolectric.buildActivity(ViewerActivity.class,intent).setup()){
            ViewerActivity viewer=host.get();
            viewer.more();
            var menu=org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu();
            assertNull(menu.getMenu().findItem(19));
            assertNull(menu.getMenu().findItem(20));
            assertEquals("修改时间",menu.getMenu().findItem(15).getTitle());
            assertTrue(menu.getMenu().performIdentifierAction(15,0));
            var dialog=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            var body=dialog.getWindow().getDecorView();
            assertNotNull(ActivitySmokeTest.text(body,"日期 · 2024-03-02"));
            ActivitySmokeTest.text(body,"日期 · 2024-03-02").performClick();
            var calendar=(android.app.DatePickerDialog)org.robolectric.shadows.ShadowDialog.getLatestDialog();
            calendar.updateDate(2020,1,29);
            calendar.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
            SettingsLayoutTest.settle();

            ActivitySmokeTest.text(body,"时间 · 10:23:44").performClick();
            var clockDialog=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            var clock=findControl(clockDialog.getWindow().getDecorView(),android.widget.TimePicker.class);
            assertNotNull(clock);
            clock.setHour(14);
            clock.setMinute(15);
            var seconds=findControl(clockDialog.getWindow().getDecorView(),android.widget.NumberPicker.class);
            assertNotNull(seconds);
            seconds.setValue(16);
            clockDialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
            SettingsLayoutTest.settle();
            assertEquals(before,java.nio.file.Files.getLastModifiedTime(file).toMillis());
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
            SettingsLayoutTest.settle();
            assertFalse(dialog.isShowing());
            assertEquals("最近修改时间已更新",org.robolectric.shadows.ShadowToast.getTextOfLatestToast());
            assertEquals(expected,java.nio.file.Files.getLastModifiedTime(file).toMillis());
            Models.MediaItem updated=fixture.db.getMedia(item.id);
            assertEquals(expected,updated.dateModified);
            assertEquals(2000,updated.dateTaken);
            assertArrayEquals(original,java.nio.file.Files.readAllBytes(file));
            assertEquals(xmpTime,java.nio.file.Files.getLastModifiedTime(sidecar));
            assertArrayEquals(originalSidecar,java.nio.file.Files.readAllBytes(sidecar));
            assertEquals(otherTime,new java.io.File(other.path).lastModified());
            assertEquals(1,fixture.scalar("SELECT COUNT(*) FROM duplicate_checks WHERE modified="+expected+" AND file_modified="+expected));
            assertEquals(1,fixture.scalar("SELECT COUNT(*) FROM image_search_features WHERE modified="+expected));
        }
    }
}
