package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.graphics.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk=34,qualifiers="w360dp-h800dp-mdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
public class SettingsRenderTest {
    LibraryDatabaseTest f;
    @Before public void setup()throws Exception{f=new LibraryDatabaseTest();f.setup();MetadataWriteService.running=false;}
    void theme(String name){f.context.getSharedPreferences("display",0).edit().putString("theme",name).commit();}
    static void draw(Activity a,String name)throws Exception{
        SettingsLayoutTest.settle();View root=((ViewGroup)a.findViewById(android.R.id.content)).getChildAt(0);root.measure(View.MeasureSpec.makeMeasureSpec(360,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(800,View.MeasureSpec.EXACTLY));root.layout(0,0,360,800);SettingsLayoutTest.settle();
        Bitmap bitmap=Bitmap.createBitmap(360,800,Bitmap.Config.ARGB_8888);root.draw(new Canvas(bitmap));File dir=new File("build/reports/settings42-previews");dir.mkdirs();try(FileOutputStream out=new FileOutputStream(new File(dir,name+".png"))){bitmap.compress(Bitmap.CompressFormat.PNG,100,out);}bitmap.recycle();
    }
    @Test public void settingsInDarkAndLightThemesHaveElevenRowsAndSevenBrowseSwitches()throws Exception{
        for(String theme:new String[]{"dark","light"}){
            theme(theme);
            try(ActivityController<ToolsActivity> host=Robolectric.buildActivity(ToolsActivity.class).setup()){
                ToolsActivity a=host.get();
                draw(a,"settings-"+theme);
                assertEquals(22,SettingsLayoutTest.images(a.body));
                assertEquals(11,SettingsLayoutTest.actions(a.body).size());
                ScrollView scroll=(ScrollView)a.body.getParent();
                scroll.fullScroll(View.FOCUS_DOWN);
                draw(a,"settings-"+theme+"-bottom");
                SettingsLayoutTest.enter(a,"浏览与操作",ToolsActivity.Page.BROWSE);
                draw(a,"settings-"+theme+"-browse");
                int count=0;
                for(View row:SettingsLayoutTest.actions(a.body))if(row instanceof Switch)count++;
                assertEquals(7,count);
            }
        }
    }
    @Test public void statusInBothThemesShowsReasonsAndCompactEmptyOrPausedState()throws Exception{
        for(int n=0;n<4;n++){Models.MediaItem m=f.media(n==0?"Screenshot_20261020_233333.jpg":new String[]{"","插画与角色设定.png","旅行照片 003.jpg","壁纸收藏.webp"}[n]);f.db.setRating(m.id,4);if(n<3)f.db.getWritableDatabase().execSQL("UPDATE sidecar_jobs SET status=?,error=? WHERE media_id=?",new Object[]{new String[]{"CONFLICT","FAILED","WAITING_FILE"}[n],new String[]{"外部 XMP 已改变，图库也有未保存修改","文件暂不可访问，请检查统一文件授权","文件整理尚未完成，请稍后重试"}[n],m.id});}
        for(String theme:new String[]{"dark","light"}){theme(theme);try(ActivityController<MetadataStatusActivity> host=Robolectric.buildActivity(MetadataStatusActivity.class).setup()){MetadataStatusActivity a=host.get();draw(a,"metadata-"+theme);assertNull(SettingsLayoutTest.text(a.getWindow().getDecorView(),"查看失败原因"));assertNull(SettingsLayoutTest.text(a.getWindow().getDecorView(),"授权文件写入"));}}
        theme("dark");MetadataWriteBatch batch=new MetadataWriteBatch(f.context);long id=batch.create(null,false).id;batch.finish(id,"PAUSED",null);try(ActivityController<MetadataStatusActivity> host=Robolectric.buildActivity(MetadataStatusActivity.class).setup()){draw(host.get(),"metadata-paused");assertNotNull(host.get().menu().getMenu().findItem(1));}
        batch.finish(id,"COMPLETED",null);f.db.getWritableDatabase().execSQL("UPDATE sidecar_jobs SET status='SAVED'");try(ActivityController<MetadataStatusActivity> host=Robolectric.buildActivity(MetadataStatusActivity.class).setup()){draw(host.get(),"metadata-empty");assertEquals(0,SettingsLayoutTest.actions(host.get().body).size());}
    }
}
