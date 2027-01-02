package com.animeshelf.app;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.os.SystemClock;
import android.view.*;
import android.widget.*;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="w360dp-h800dp-mdpi")
public class SelectionMotionTest {
    private final MediaBrowseTest f=new MediaBrowseTest();
    private final List<Long> ids=new ArrayList<>();
    private LinearLayout row;
    private ViewerButton search,more,heart;
    private SelectionMotion motion;
    private ValueAnimator clock;

    @Before public void setup()throws Exception{
        f.setup();
        f.db.setFavorite(f.first,true);
        f.db.setFavorite(f.second,true);
        ids.add(f.first);
        ReflectionHelpers.setStaticField(ValueAnimator.class,"sDurationScale",1f);
    }

    private void attach(Activity a,int width){
        row=SelectionUi.bar(a,()->ids,LibraryQuery::new,()->{});
        var host=new FrameLayout(a);
        host.addView(row,new FrameLayout.LayoutParams(-2,-2,Gravity.CENTER));
        a.setContentView(host);
        search=row.findViewById(R.id.btnOnlineSearch);
        more=row.findViewById(R.id.btnMoreViewer);
        heart=row.findViewById(R.id.btnFav);
        motion=ReflectionHelpers.getField(row,"motion");
        clock=ReflectionHelpers.getField(motion,"clock");
        SelectionUi.enabled(row,true,true);
        ActionBarsTest.settle();
        motion.finish();
        GalleryInteractionTest.layout(host,width,80);
        assertTrue(search.isEnabled());
        assertTrue(((ViewerButton.Glyph)heart.icon).selected);
    }

    @Test public void collapseHasIntermediateFramesAndReversesWithoutRestarting(){
        try(var owner=Robolectric.buildActivity(Activity.class).setup().visible()){
            attach(owner.get(),320);
            ids.add(f.second);
            SelectionUi.enabled(row,true,true);
            assertFalse(search.isEnabled());
            assertFalse(search.isClickable());
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO,search.getImportantForAccessibility());
            assertTrue(((ViewerButton.Glyph)heart.icon).selected);
            assertTrue(clock.isStarted());
            clock.setCurrentPlayTime(75);
            float middle=more.getTranslationX();
            assertEquals(-12,middle,.1f);
            assertEquals(-middle,heart.getTranslationX(),.1f);
            assertTrue(search.getAlpha()>0&&search.getAlpha()<1);
            ids.add(901L);
            SelectionUi.enabled(row,true,true);
            assertEquals(middle,more.getTranslationX(),.1f);
            motion.show(true);
            assertEquals(middle,more.getTranslationX(),.1f);
            clock.setCurrentPlayTime(35);
            assertTrue(more.getTranslationX()>middle&&more.getTranslationX()<0);
            clock.end();
            assertEquals(0f,more.getTranslationX(),0f);
            assertEquals(1f,search.getAlpha(),0f);
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_YES,search.getImportantForAccessibility());
        }
    }

    @Test public void sameSelectionRefreshAndStaleReadsDoNotBlinkOrReopen(){
        try(var owner=Robolectric.buildActivity(Activity.class).setup().visible()){
            attach(owner.get(),320);
            var glyph=heart.icon;
            SelectionUi.enabled(row,true,true);
            assertEquals(View.VISIBLE,search.getVisibility());
            assertEquals(1f,search.getAlpha(),0f);
            assertSame(glyph,heart.icon);
            ActionBarsTest.settle();
            assertFalse(clock.isStarted());
            assertTrue(search.isEnabled());
            assertSame(glyph,heart.icon);
            SelectionUi.enabled(row,true,true);
            ids.add(f.second);
            SelectionUi.enabled(row,true,true);
            ActionBarsTest.settle();
            assertFalse(search.isEnabled());
            assertSame(glyph,heart.icon);
            clock.end();
            assertEquals(View.GONE,search.getVisibility());
            ids.clear();
            SelectionUi.enabled(row,false);
            assertFalse(clock.isStarted());
        }
    }

    @Test public void movingControlsReceiveOnlyTheirOwnTouchesInNarrowAndLabelledBars(){
        for(int width:new int[]{272,320,800}){
            try(var owner=Robolectric.buildActivity(Activity.class).setup().visible()){
                attach(owner.get(),width);
                List<Integer> hits=new ArrayList<>();
                for(int i=0;i<row.getChildCount();i++)row.getChildAt(i).setOnClickListener(v->hits.add(v.getId()));
                motion.show(false);
                clock.setCurrentPlayTime(80);
                assertTrue(heart.getTranslationX()>0);
                for(View v:List.of(row.findViewById(R.id.btnTag),heart,more)){
                    long t=SystemClock.uptimeMillis();
                    for(int action:new int[]{MotionEvent.ACTION_DOWN,MotionEvent.ACTION_UP}){
                        MotionEvent e=MotionEvent.obtain(t,t,action,v.getX()+v.getWidth()/2f,24,0);
                        assertTrue(row.dispatchTouchEvent(e));
                        e.recycle();
                    }
                    Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
                }
                assertEquals(List.of(R.id.btnTag,R.id.btnFav,R.id.btnMoreViewer),hits);
                ((ViewGroup)row.getParent()).removeView(row);
                assertFalse(clock.isStarted());
                assertFalse(search.isEnabled());
                assertEquals(0f,more.getTranslationX(),0f);
            }
        }
    }

    @Test public void disabledAnimationsSettleImmediately(){
        try(var owner=Robolectric.buildActivity(Activity.class).setup().visible()){
            attach(owner.get(),320);
            ReflectionHelpers.setStaticField(ValueAnimator.class,"sDurationScale",0f);
            motion.show(false);
            assertFalse(clock.isStarted());
            assertEquals(View.GONE,search.getVisibility());
            motion.show(true);
            assertTrue(search.isEnabled());
            assertEquals(View.VISIBLE,search.getVisibility());
            assertFalse(clock.isStarted());
        }finally{ReflectionHelpers.setStaticField(ValueAnimator.class,"sDurationScale",1f);}
    }
}
