package com.animeshelf.app;
import android.app.*;
import android.graphics.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;
@RunWith(RobolectricTestRunner.class) @Config(sdk=34) @GraphicsMode(GraphicsMode.Mode.NATIVE)
public class RestoreIconRenderTest {
 @Test public void renderActualTrashToolbar()throws Exception{try(var h=Robolectric.buildActivity(Activity.class).setup()){LibraryQuery q=new LibraryQuery();q.filter="trash";LinearLayout bar=SelectionUi.top(h.get(),()->Collections.singletonList(1L),()->q,true);bar.setVisibility(View.VISIBLE);bar.setBackgroundColor(0xff3f51b5);bar.measure(View.MeasureSpec.makeMeasureSpec(96,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(48,View.MeasureSpec.EXACTLY));bar.layout(0,0,96,48);assertEquals("恢复所选图片",bar.getChildAt(0).getContentDescription());assertEquals(2,bar.getChildCount());Bitmap b=Bitmap.createBitmap(384,192,Bitmap.Config.ARGB_8888);Canvas c=new Canvas(b);c.scale(4,4);bar.draw(c);File dir=new File("build/reports/feedback39-previews");dir.mkdirs();try(FileOutputStream out=new FileOutputStream(new File(dir,"trash-actions.png"))){b.compress(Bitmap.CompressFormat.PNG,100,out);}b.recycle();}}
}
