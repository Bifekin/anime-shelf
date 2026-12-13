package com.animeshelf.app;

import android.app.Activity;
import android.graphics.Rect;
import android.view.View;
import android.widget.*;
import java.util.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="w360dp-h720dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class SelectionWidthTest {
    @Test public void allSixDigitsHaveRoomForTheMenuAndSeparateToggle(){
        for(float scale:new float[]{1f,1.3f,2f})verify(scale);
    }
    private void verify(float scale){
        for(int layout:new int[]{R.layout.activity_main,R.layout.activity_gallery}){
            try(var host=Robolectric.buildActivity(Activity.class).setup().visible()){
                Activity a=host.get();
                var config=new android.content.res.Configuration(a.getResources().getConfiguration());
                config.fontScale=scale;
                a.getResources().updateConfiguration(config,a.getResources().getDisplayMetrics());
                a.setContentView(layout);
                TextView title=a.findViewById(R.id.title);
                var toolbar=(LinearLayout)TitleCountLayout.toolbarOf(title);
                for(int i=2;i<toolbar.getChildCount();i++)toolbar.getChildAt(i).setVisibility(View.GONE);
                if(a.findViewById(R.id.titleCount)!=null)a.findViewById(R.id.titleCount).setVisibility(View.GONE);
                LinearLayout buttons=SelectionUi.top(a,List::of,LibraryQuery::new);
                toolbar.addView(buttons,new LinearLayout.LayoutParams(-2,-2));
                buttons.setVisibility(View.VISIBLE);
                int[] taps={0};
                title.setOnClickListener(v->taps[0]++);
                StackUi.setWholeGroupEnabled(a,true);
                StackSelection selection=new StackSelection();
                selection.use(Map.of(1L,new StackSelection.Card(100,100000)));
                selection.add(1L);
                SelectionUi.updateScope(buttons,selection);
                FrameLayout pill=(FrameLayout)buttons.getChildAt(0);
                TextView count=(TextView)pill.getChildAt(0);
                for(int width:new int[]{320,360,411}){
                    for(int[] pair:new int[][]{{9999,10000},{10000,10000},{50000,50000},{100000,100000}}){
                        SelectionUi.count(title,pair[0],pair[1]);
                        GalleryInteractionTest.layout(a.findViewById(android.R.id.content),width,650);
                        Rect rect=new Rect();
                        assertTrue(title.getGlobalVisibleRect(rect));
                        assertTrue(title.getText().toString(),title.getPaint().measureText(title.getText().toString())<=rect.width()+1);
                        assertTrue(count.getGlobalVisibleRect(rect));
                        assertEquals("100000",count.getText().toString());
                        assertTrue(count.getPaint().measureText("100000")<=rect.width()-count.getCompoundPaddingLeft()-count.getCompoundPaddingRight()+1);
                        assertEquals(48,buttons.getChildAt(1).getWidth());
                        assertEquals(48,buttons.getChildAt(2).getLeft()-buttons.getChildAt(1).getLeft());
                        assertEquals(48,buttons.getChildAt(3).getLeft()-buttons.getChildAt(2).getLeft());
                    }
                }
                assertTrue(title.performClick());
                assertTrue(pill.performClick());
                assertEquals(1,taps[0]);
                assertEquals("1",count.getText().toString());
            }
        }
    }
}
