package com.animeshelf.app;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import java.io.File;
import java.io.FileOutputStream;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class TagChipStyleTest {
    @Test @Config(qualifiers="w360dp-h800dp-night-mdpi")
    public void darkThemeDistinguishesAllThreeStates()throws Exception{
        verifyTheme(true);
    }

    @Test @Config(qualifiers="w360dp-h800dp-notnight-mdpi")
    public void lightThemeDistinguishesAllThreeStates()throws Exception{
        verifyTheme(false);
    }

    private void verifyTheme(boolean dark)throws Exception{
        try(ActivityController<Activity> host=Robolectric.buildActivity(Activity.class).setup()){
            Activity activity=host.get();
            int backdrop=activity.getColor(R.color.ink);
            assertEquals(dark,Color.luminance(backdrop)<.1f);
            int outline=activity.getColor(R.color.tag_outline);
            int partial=activity.getColor(R.color.tag_partial_fill);
            assertEquals(Color.red(partial),Color.blue(partial),8);
            int selected=activity.getColor(R.color.tag_selected_fill);
            assertTrue(Color.blue(selected)>Color.red(selected)+80);
            assertTrue(contrast(outline,backdrop)>=3);
            verifyChip(activity,backdrop,TagDraft.NONE,false,backdrop,outline);
            verifyChip(activity,backdrop,TagDraft.SOME,false,partial,partial);
            verifyChip(activity,backdrop,TagDraft.ALL,false,selected,selected);
            verifyChip(activity,backdrop,TagDraft.NONE,true,backdrop,outline);
            verifyChip(activity,backdrop,TagDraft.ALL,true,selected,activity.getColor(R.color.tag_selected_dash));
            writePreview(activity,backdrop,dark?"dark-chips.png":"light-chips.png");
        }
    }

    private void verifyChip(Activity activity,int backdrop,int state,boolean pending,int fill,int edge){
        TextView chip=new TextView(activity);
        TagChipStyle.apply(chip,state,pending);
        Bitmap bitmap=Bitmap.createBitmap(140,38,Bitmap.Config.ARGB_8888);
        bitmap.eraseColor(backdrop);
        chip.getBackground().setBounds(0,0,140,38);
        chip.getBackground().draw(new Canvas(bitmap));
        for(int x=8;x<132;x++)assertEquals(fill,bitmap.getPixel(x,18));
        int strokes=0,gaps=0;
        for(int x=8;x<132;x++){
            int pixel=bitmap.getPixel(x,0);
            if(pixel==edge)strokes++;
            // The filled drawable antialiases its edge underneath gaps in the dash.
            if(contrast(pixel,edge)>1.25)gaps++;
        }
        assertTrue(strokes>0);
        if(pending)assertTrue("Dashed state "+state+" must have visible gaps",gaps>20);
        else if(state==TagDraft.NONE)assertEquals(0,gaps);
        if(state==TagDraft.ALL)assertEquals(Color.WHITE,chip.getCurrentTextColor());
        assertTrue("Text contrast must be at least 4.5:1",contrast(chip.getCurrentTextColor(),fill)>=4.5);
        bitmap.recycle();
    }

    private double contrast(int first,int second){
        double a=Color.luminance(first),b=Color.luminance(second);
        return (Math.max(a,b)+.05)/(Math.min(a,b)+.05);
    }

    private void writePreview(Activity activity,int backdrop,String file)throws Exception{
        LinearLayout panel=new LinearLayout(activity);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(16,10,16,12);
        panel.setBackgroundColor(backdrop);
        addRow(activity,panel,"当前标签",new String[]{"人物","作品","待整理","已归档"},
                new int[]{TagDraft.ALL,TagDraft.SOME,TagDraft.NONE,TagDraft.ALL},2);
        addRow(activity,panel,"全部标签",new String[]{"人物","作品","待整理","已归档","风景"},
                new int[]{TagDraft.ALL,TagDraft.SOME,TagDraft.NONE,TagDraft.ALL,TagDraft.NONE},5);
        GalleryInteractionTest.layout(panel,360,164);
        Bitmap image=Bitmap.createBitmap(360,164,Bitmap.Config.ARGB_8888);
        panel.draw(new Canvas(image));
        File directory=new File("build/reports/tag-states103");
        directory.mkdirs();
        try(FileOutputStream out=new FileOutputStream(new File(directory,file))){
            image.compress(Bitmap.CompressFormat.PNG,100,out);
        }
        image.recycle();
    }

    private void addRow(Activity activity,LinearLayout panel,String title,String[] names,int[] states,int firstPending){
        TextView heading=Ui.title(activity,title,16);
        heading.setPadding(0,5,0,7);
        panel.addView(heading);
        LinearLayout row=new LinearLayout(activity);
        panel.addView(row,new LinearLayout.LayoutParams(-1,32));
        for(int i=0;i<names.length;i++){
            TextView chip=new TextView(activity);
            chip.setText(names[i]);
            chip.setTextSize(13);
            chip.setTypeface(TagChipStyle.TYPEFACE);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(8,0,8,0);
            TagChipStyle.apply(chip,states[i],i>=firstPending);
            LinearLayout.LayoutParams cell=new LinearLayout.LayoutParams(-2,-1);
            if(i>0)cell.leftMargin=6;
            row.addView(chip,cell);
        }
    }
}
