package com.animeshelf.app;

import android.graphics.Bitmap;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.MotionEvent;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import static android.view.MotionEvent.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="zh-rCN-w360dp-h800dp-mdpi")
public class ViewerGestureTest {
    private ZoomImageView image;
    private int opens;
    private long time;

    @Before public void prepare(){
        image=new ZoomImageView(RuntimeEnvironment.getApplication());
        image.setImageBitmap(Bitmap.createBitmap(180,400,Bitmap.Config.ARGB_8888));
        image.layout(0,0,360,800);
        image.setOnSwipeUpListener(()->opens++);
        time=SystemClock.uptimeMillis();
        assertTrue(image.canPage());
    }

    private void send(long start,int elapsed,int action,int firstId,float... points){
        int n=points.length/2;
        var properties=new PointerProperties[n];
        var coordinates=new PointerCoords[n];
        for(int i=0;i<n;i++){
            properties[i]=new PointerProperties();
            properties[i].id=firstId+i;
            properties[i].toolType=TOOL_TYPE_FINGER;
            coordinates[i]=new PointerCoords();
            coordinates[i].x=points[i*2];
            coordinates[i].y=points[i*2+1];
            coordinates[i].pressure=1;
            coordinates[i].size=1;
        }
        MotionEvent event=MotionEvent.obtain(start,start+elapsed,action,n,properties,coordinates,
                0,0,1,1,0,0,InputDevice.SOURCE_TOUCHSCREEN,0);
        try{assertTrue(image.onTouchEvent(event));}finally{event.recycle();}
    }

    private void up(long start){
        for(int i=0;i<=6;i++)
            send(start,15*i,i==0?ACTION_DOWN:i==6?ACTION_UP:ACTION_MOVE,0,180,660-i*65);
    }

    private void squeeze(long start,int lifted,boolean cancel){
        send(start,0,ACTION_DOWN,0,40,640);
        send(start,10,ACTION_POINTER_DOWN|(1<<ACTION_POINTER_INDEX_SHIFT),0,40,640,320,640);
        for(int i=1;i<=4;i++)
            send(start,10+i*10,ACTION_MOVE,0,40+30*i,640,320-30*i,640);
        if(cancel){
            send(start,60,ACTION_CANCEL,0,160,640,200,640);
            return;
        }
        send(start,60,ACTION_POINTER_UP|(lifted<<ACTION_POINTER_INDEX_SHIFT),0,160,640,200,640);
        for(int i=1;i<=6;i++)
            send(start,60+i*10,i==6?ACTION_UP:ACTION_MOVE,1-lifted,lifted==1?160:200,640-i*60);
    }

    @Test public void upwardSwipeAtFitOpensExactlyOnce(){
        up(time);
        assertEquals(1,opens);
    }

    @Test public void repeatSqueezeAtFitAndEitherFingerTrailingCannotTag(){
        squeeze(time,1,false);
        squeeze(time+220,0,false);
        assertEquals(0,opens);
        assertTrue(image.canPage());
        up(time+340+299); // The fling ends outside the guard but began inside it.
        assertEquals(0,opens);
        up(time+900);
        assertEquals(1,opens);
    }

    @Test public void cancelGuardsOnlyTheNextThreeHundredMilliseconds(){
        squeeze(time,0,true);
        up(time+70);
        assertEquals(0,opens);
        up(time+60+300);
        assertEquals(1,opens);
    }

    @Test public void secondPointerWithoutAnyScaleChangeStillBlocksTag(){
        send(time,0,ACTION_DOWN,0,180,660);
        send(time,10,ACTION_POINTER_DOWN|(1<<ACTION_POINTER_INDEX_SHIFT),0,180,660,182,660);
        send(time,20,ACTION_POINTER_UP|(1<<ACTION_POINTER_INDEX_SHIFT),0,180,660,182,660);
        for(int i=1;i<=6;i++)send(time,20+12*i,i==6?ACTION_UP:ACTION_MOVE,0,180,660-60*i);
        assertEquals(0,opens);
    }

    @Test public void slightZoomStillAllowsPanningWithoutTagging(){
        var prefs=image.getContext().getSharedPreferences("viewPositions",0);
        prefs.edit().putFloat("gesture-test-z",1.08f).commit();
        try{
            image.setMemoryKey("gesture-test-");
            image.resetMatrix();
            assertFalse(image.canPage());
            up(time);
            assertEquals(0,opens);
        }finally{
            prefs.edit().remove("gesture-test-z").remove("gesture-test-x").remove("gesture-test-y").commit();
        }
    }
}
