package com.animeshelf.app.grid;

import android.app.Activity;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;

import androidx.recyclerview.widget.RecyclerView;
import com.animeshelf.app.LibraryQuery;
import com.animeshelf.app.MediaAdapter;
import com.animeshelf.app.Models;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import java.util.ArrayList;

import static com.animeshelf.app.grid.MediaRecyclerView.releaseSpeed;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="w360dp-h720dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class MediaMotionTest {
    @Test public void gainIsMonotoneSymmetricAndLimitedToTheMiddleOfTheRange() {
        for (int density : new int[]{1,2,3,4}) {
            int last = 0;
            int max = density * 8000;
            for (int v=0; v<=max; v++) {
                int sped = releaseSpeed(v,density,50*density,max);
                assertTrue(sped >= last && sped >= v && sped <= max);
                assertEquals(-sped,releaseSpeed(-v,density,50*density,max));
                if (v<=300*density || v>=3000*density) assertEquals(v,sped);
                last = sped;
            }
            assertEquals(1236*density,releaseSpeed(1200*density,density,50*density,max));
        }
        assertEquals(1100,releaseSpeed(1099,1,50,1100));
        assertEquals(1200,releaseSpeed(1200,1,1200,6000));
    }

    private static MediaRecyclerView create(Activity a, String mode, boolean picker) {
        MediaRecyclerView grid=new MediaRecyclerView(a);
        grid.setPresentationEnabled(!picker);
        grid.setLayoutMode(mode);
        grid.setMediaColumns(3);
        grid.setItemAnimator(null);
        var query = new LibraryQuery();
        query.grouping = "none";
        grid.configure(query);
        var data=new MediaAdapter(a);
        var rows=new ArrayList<Models.MediaItem>();
        for(int i=1;i<=180;i++){
            var m=new Models.MediaItem();
            m.id=i;
            m.name="test"+i+".jpg";
            m.width=300;
            m.height=200;
            m.offline=true;
            rows.add(m);
        }
        data.setItems(rows);
        grid.setMediaAdapter(data);
        a.setContentView(grid,new ViewGroup.LayoutParams(360,720));
        grid.measure(View.MeasureSpec.makeMeasureSpec(360,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(720,View.MeasureSpec.EXACTLY));
        grid.layout(0,0,360,720);
        grid.scrollBy(0,500);
        return grid;
    }

    private static void send(View target,long t,int dt,int action,float y) {
        MotionEvent e=MotionEvent.obtain(t,t+dt,action,150,y,0);
        e.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        try {target.dispatchTouchEvent(e);}
        finally {e.recycle();}
    }

    private static int swipe(MediaRecyclerView grid,int velocity) {
        int[] release={0};
        grid.setOnFlingListener(new RecyclerView.OnFlingListener(){
            @Override public boolean onFling(int x,int y){release[0]=y;return true;}
        });
        long t=SystemClock.uptimeMillis();
        send(grid,t,0,MotionEvent.ACTION_DOWN,400);
        for(int k=1;k<=8;k++)send(grid,t,k*10,MotionEvent.ACTION_MOVE,400-velocity*k*.01f);
        send(grid,t,80,MotionEvent.ACTION_UP,400-velocity*.08f);
        grid.setOnFlingListener(null);
        return release[0];
    }

    @Test public void fingerReleaseWorksBothWaysAcrossLayoutsAndLeavesPickersAndExplicitFlingsAlone() {
        try(var host=Robolectric.buildActivity(Activity.class).setup().visible()) {
            var picker=create(host.get(),"grid",true);
            int raw=swipe(picker,1200);
            assertEquals(1200,raw,2);
            for(String mode:new String[]{"grid","waterfall","justified","info"}){
                var grid=create(host.get(),mode,false);
                int expected=releaseSpeed(raw,1,grid.getMinFlingVelocity(),grid.getMaxFlingVelocity());
                assertEquals(mode,expected,swipe(grid,1200),2);
                assertEquals(mode,-expected,swipe(grid,-1200),2);
                assertEquals(mode,300,swipe(grid,300),2);
                int[] direct={0};
                grid.setOnFlingListener(new RecyclerView.OnFlingListener(){
                    @Override public boolean onFling(int x,int y){direct[0]=y;return true;}
                });
                grid.fling(0,1200);
                assertEquals(1200,direct[0]);
            }
        }
    }

    @Test public void touchStopsMomentumAndCanImmediatelyReverseWithoutOpeningAMediaItem() {
        try(var host=Robolectric.buildActivity(Activity.class).setup().visible()) {
            var grid=create(host.get(),"grid",false);
            grid.setOnMediaClickListener(i->fail("A brake gesture opened a tile"));
            assertTrue(grid.fling(0,1450));
            assertEquals(RecyclerView.SCROLL_STATE_SETTLING,grid.getScrollState());
            long down=SystemClock.uptimeMillis();
            send(grid,down,0,MotionEvent.ACTION_DOWN,330);
            assertNotEquals(RecyclerView.SCROLL_STATE_SETTLING,grid.getScrollState());
            long[] anchor=grid.scrollAnchor();
            send(grid,down,10,MotionEvent.ACTION_MOVE,360);
            send(grid,down,20,MotionEvent.ACTION_MOVE,390);
            assertTrue(grid.scrollAnchor()[0]<anchor[0] || grid.scrollAnchor()[1]>anchor[1]);
            send(grid,down,30,MotionEvent.ACTION_CANCEL,390);
            assertEquals(RecyclerView.SCROLL_STATE_IDLE,grid.getScrollState());
        }
    }
}
