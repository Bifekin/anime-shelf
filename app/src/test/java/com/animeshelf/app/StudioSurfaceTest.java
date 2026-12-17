package com.animeshelf.app;
import android.app.*;
import android.view.*;
import android.widget.*;
import android.graphics.*;
import java.io.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import org.robolectric.util.ReflectionHelpers;
import static org.junit.Assert.*;
@RunWith(RobolectricTestRunner.class) @Config(sdk=34,qualifiers="w360dp-h800dp-mdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
public class StudioSurfaceTest {
    private static void capture(View root,String name,int w,int h)throws Exception{
        GalleryInteractionTest.layout(root,w,h);
        SettingsLayoutTest.settle();
        GalleryInteractionTest.layout(root,w,h);
        String output=System.getProperty("controlsScreens");
        if(output==null)return;
        File f=new File(output,name+".png");
        assertTrue(f.getParentFile().isDirectory()||f.getParentFile().mkdirs());
        Bitmap b=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
        try(FileOutputStream stream=new FileOutputStream(f)){
            root.draw(new Canvas(b));
            assertTrue(b.compress(Bitmap.CompressFormat.PNG,100,stream));
        }finally{b.recycle();}
    }

    @Test public void phone()throws Exception{review(390,844,"phone");}
    @Test @Config(qualifiers="zh-rCN-w320dp-h660dp-night-mdpi",fontScale=1.4f)
    public void small()throws Exception{review(320,660,"small");}
    @Test @Config(qualifiers="zh-rCN-w960dp-h640dp-land-notnight-mdpi")
    public void desktop()throws Exception{review(960,640,"desktop");}

    private void review(int w,int h,String key)throws Exception{
        MediaBrowseTest f=new MediaBrowseTest();f.setup();
        RuntimeEnvironment.getApplication().getSharedPreferences("display",0).edit()
                .putString("theme",w>=600?"light":"dark").apply();
        try(var controller=Robolectric.buildActivity(GalleryActivity.class).setup()){
            GalleryActivity a=controller.get();
            SettingsLayoutTest.settle();
            View root=((ViewGroup)a.findViewById(android.R.id.content)).getChildAt(0);
            capture(root,key+"-browse",w,h);
            MediaAdapter adapter=ReflectionHelpers.getField(a,"adapter");
            adapter.setSelectionMode(true);adapter.toggle(f.first);
            ReflectionHelpers.callInstanceMethod(a,"updateSelection");
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(500,java.util.concurrent.TimeUnit.MILLISECONDS);
            capture(root,key+"-selection",w,h);
            assertTrue(adapter.getSelected().contains(f.first));
            LinearLayout sheet=TagUi.column(a);
            sheet.setBackgroundColor(GalleryTone.of(a).page);sheet.setPadding(16,16,16,16);
            SearchWrap options=new SearchWrap(a),actions=new SearchWrap(a,Gravity.END);
            sheet.addView(options,new LinearLayout.LayoutParams(-1,-2));
            for(String label:new String[]{"全部","已堆叠","未堆叠","已忽略"}){
                Button choice=Ui.button(a,label);ActionStyle.choice(choice,label.equals("已堆叠"));
                choice.setEnabled(!label.equals("已忽略"));options.addView(choice,new LinearLayout.LayoutParams(-2,-2));
            }
            options.getChildAt(2).setHovered(true);
            actions.setPadding(0,16,0,4);sheet.addView(actions,new LinearLayout.LayoutParams(-1,-2));
            Button danger=Ui.button(a,"移入回收站");ActionStyle.danger(danger,true);
            Button cancel=Ui.button(a,"取消");ActionStyle.outline(cancel,false);
            Button apply=Ui.button(a,"保存");ActionStyle.primary(apply);
            for(Button b:java.util.List.of(danger,cancel,apply))actions.addView(b,new LinearLayout.LayoutParams(-2,-2));
            capture(sheet,key+"-roles",Math.min(w,480),230);
        }
    }
}
