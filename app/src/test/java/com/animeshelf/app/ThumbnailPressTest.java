package com.animeshelf.app;

import static com.animeshelf.app.GalleryInteractionTest.layout;
import static com.animeshelf.app.GalleryInteractionTest.touch;
import static org.junit.Assert.*;

import android.app.Activity;
import android.graphics.Bitmap;
import android.os.Looper;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.FrameLayout;
import android.widget.ImageView;
import androidx.recyclerview.widget.RecyclerView;
import com.animeshelf.app.grid.MediaRecyclerView;
import java.util.ArrayList;
import java.util.concurrent.TimeUnit;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34, qualifiers="w360dp-h720dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class ThumbnailPressTest {
    private ActivityController<Activity> host;
    private FrameLayout cell;
    private ImageView image;
    private int taps, holds;
    private long start;

    @Before public void setup() {
        host=Robolectric.buildActivity(Activity.class).setup().visible();
        cell=new FrameLayout(host.get());
        image=new ImageView(host.get());
        cell.addView(image);
        cell.setOnClickListener(v -> taps++);
        cell.setOnLongClickListener(v -> { holds++; return true; });
        ThumbnailPress.attach(cell,image);
        host.get().setContentView(cell);
        layout(cell,240,240);
    }

    @After public void close() { host.close(); }

    private void send(int action) {
        if (action==MotionEvent.ACTION_DOWN) start=SystemClock.uptimeMillis();
        touch(cell,action,28,28,start);
    }

    private static void elapse(int ms) {
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(ms,TimeUnit.MILLISECONDS);
    }

    private void scale(float value) {
        assertEquals(value,image.getScaleX(),.0001f);
        assertEquals(value,image.getScaleY(),.0001f);
        assertEquals(1f,cell.getScaleX(),0);
        assertEquals(1f,cell.getScaleY(),0);
    }

    @Test public void tapIsDispatchedBeforeTheDelayedVisual() {
        send(MotionEvent.ACTION_DOWN);
        elapse(20);
        send(MotionEvent.ACTION_UP);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        assertEquals(1,taps);
        elapse(150);
        scale(1f);
        assertEquals(0,holds);
    }

    @Test public void stationaryPressIsSubtleAndPreservesPlatformLongClick() {
        send(MotionEvent.ACTION_DOWN);
        elapse(45);
        scale(1f);
        elapse(140);
        scale(.985f);
        assertEquals(70,image.animate().getDuration());
        elapse(ViewConfiguration.getLongPressTimeout()+20);
        assertEquals(1,holds);
        send(MotionEvent.ACTION_UP);
        assertEquals(100,image.animate().getDuration());
        elapse(160);
        scale(1f);
        assertEquals(0,taps);
    }

    @Test public void fastMoveParentCancelAndSecondFingerDoNotLeaveAPress() {
        for (int wait : new int[]{16,170}) {
            for (int action : new int[]{MotionEvent.ACTION_MOVE,MotionEvent.ACTION_CANCEL,
                    MotionEvent.ACTION_POINTER_DOWN}) {
                send(MotionEvent.ACTION_DOWN);
                elapse(wait);
                if (action==MotionEvent.ACTION_MOVE) touch(cell,action,28,115,start);
                else send(action);
                scale(1f);
                elapse(150);
                scale(1f);
                send(MotionEvent.ACTION_CANCEL);
            }
        }
        assertEquals(0,taps+holds);
    }

    @Test public void detachingOrRebindingCannotShrinkTheNextImage() {
        Object oldKey=new Object(),newKey=new Object();
        image.setTag(oldKey);
        send(MotionEvent.ACTION_DOWN);
        elapse(15);
        ThumbnailPress.reset(image);
        image.setTag(newKey);
        elapse(160);
        scale(1f);
        assertSame(newKey,image.getTag());
        send(MotionEvent.ACTION_CANCEL);
        send(MotionEvent.ACTION_DOWN);
        elapse(15);
        host.get().setContentView(new View(host.get()));
        host.get().setContentView(cell);
        elapse(160);
        scale(1f);
        send(MotionEvent.ACTION_CANCEL);
        send(MotionEvent.ACTION_DOWN);
        elapse(170);
        scale(.985f);
        ThumbnailPress.reset(image);
        scale(1f);
        send(MotionEvent.ACTION_CANCEL);
    }

    @Test public void asynchronousDeliveryDoesNotFadeDuringGridOrListDrags() {
        Activity activity=host.get();
        var samples=new ArrayList<Models.MediaItem>();
        for(int n=1;n<=70;n++) {
            var m=GalleryInteractionTest.media(n,20);
            m.offline=true;
            samples.add(m);
        }
        Bitmap bitmap=Bitmap.createBitmap(4,4,Bitmap.Config.ARGB_8888);
        for (String mode:new String[]{MediaRecyclerView.LAYOUT_GRID,MediaRecyclerView.LAYOUT_INFO}) {
            MediaRecyclerView grid=new MediaRecyclerView(activity);
            grid.setLayoutMode(mode);
            MediaAdapter data=new MediaAdapter(activity);
            data.setItems(samples);
            grid.setMediaAdapter(data);
            LibraryQuery query=new LibraryQuery();
            query.grouping="none";
            grid.configure(query);
            activity.setContentView(grid);
            layout(grid,360,660);
            long down=SystemClock.uptimeMillis();
            touch(grid,MotionEvent.ACTION_DOWN,80,230,down);
            elapse(20);
            touch(grid,MotionEvent.ACTION_MOVE,80,142,down);
            assertEquals(mode,RecyclerView.SCROLL_STATE_DRAGGING,grid.getScrollState());
            MediaAdapter.FadeImageView thumb=grid.getChildAt(1).findViewById(R.id.image);
            thumb.prepareForBind(true);
            thumb.setImageBitmap(bitmap);
            assertEquals(mode,1f,thumb.getAlpha(),0f);
            touch(grid,MotionEvent.ACTION_CANCEL,80,142,down);
            assertEquals(RecyclerView.SCROLL_STATE_IDLE,grid.getScrollState());
            thumb.prepareForBind(true);
            thumb.setImageBitmap(bitmap);
            assertEquals(mode,0f,thumb.getAlpha(),0f);
            elapse(200);
            assertEquals(1f,thumb.getAlpha(),0f);
        }
    }
}
