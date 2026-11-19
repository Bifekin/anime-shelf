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
    RectF bounds(ZoomImageView view){RectF bounds=new RectF(0,0,view.getDrawable().getIntrinsicWidth(),view.getDrawable().getIntrinsicHeight());view.getImageMatrix().mapRect(bounds);return bounds;}
    void sameBounds(RectF expected,RectF actual){assertEquals(expected.left,actual.left,.01f);assertEquals(expected.top,actual.top,.01f);assertEquals(expected.right,actual.right,.01f);assertEquals(expected.bottom,actual.bottom,.01f);}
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
            controller.pause().stop();AppDatabase.get(context).getWritableDatabase().execSQL("UPDATE media SET uri='content://viewer-idle/after',name='after.png' WHERE id=?",new Object[]{item.id});controller.start().resume();assertEquals("after.png",((android.widget.TextView)controller.get().findViewById(R.id.title)).getText().toString());
            controller.get().sendBroadcast(new android.content.Intent(context.getPackageName()+".FILES_CHANGED").setPackage(context.getPackageName()));Shadows.shadowOf(Looper.getMainLooper()).idle();assertFalse(controller.get().isFinishing());AppDatabase.get(context).getWritableDatabase().execSQL("UPDATE media SET deleted=1 WHERE id=?",new Object[]{item.id});controller.get().sendBroadcast(new android.content.Intent(context.getPackageName()+".FILES_CHANGED").setPackage(context.getPackageName()));Shadows.shadowOf(Looper.getMainLooper()).idle();assertFalse(controller.get().isFinishing());assertEquals("0 / 0",((android.widget.TextView)controller.get().findViewById(R.id.counter)).getText().toString());
        }
    }
}
