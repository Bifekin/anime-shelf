package com.animeshelf.app;

import android.app.*;
import android.content.SharedPreferences;
import android.graphics.*;
import android.graphics.drawable.RippleDrawable;
import android.os.Looper;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="zh-rCN-w390dp-h844dp-notnight-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class Controls114Test {
    private final MediaBrowseTest data=new MediaBrowseTest();
    private SharedPreferences prefs;

    @Before public void setup() throws Exception {
        data.setup();
        prefs=data.c.getSharedPreferences("display",0);
        prefs.edit().clear().commit();
    }

    private TextView item(View root,String name){
        TextView result=(TextView)ActivitySmokeTest.text(root,name);
        assertNotNull(name,result);
        assertEquals(name,0,result.getPaintFlags()&Paint.UNDERLINE_TEXT_FLAG);
        return result;
    }

    private void settle() throws Exception {
        TaskUi.interactionWorker.submit(()->{}).get(10,TimeUnit.SECONDS);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }

    private void draw(View root,String name,int width,int height) throws Exception {
        if(!name.endsWith("-bottom")){
            root.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.AT_MOST));
            root.layout(0,0,width,root.getMeasuredHeight());
        }
        checkText(root);
        String output=System.getProperty("controlsScreens");
        if(output==null)return;
        Bitmap bitmap=Bitmap.createBitmap(width,root.getHeight(),Bitmap.Config.ARGB_8888);
        Canvas canvas=new Canvas(bitmap);
        canvas.drawColor(GalleryTone.of(root.getContext()).card);
        if(root instanceof ScrollView scroll){
            canvas.translate(0,-scroll.getScrollY());
            scroll.getChildAt(0).draw(canvas);
        }else root.draw(canvas);
        File dir=new File(output);
        assertTrue(dir.isDirectory()||dir.mkdirs());
        try(var stream=new FileOutputStream(new File(dir,name+".png"))){
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,stream));
        }finally{bitmap.recycle();}
    }
    private void checkText(View v){
        if(v.getVisibility()!=View.VISIBLE)return;
        if(v instanceof Button b){
            assertTrue(b.getText().toString(),b.getHeight()>=Ui.dp(b.getContext(),48));
            assertTrue(b.getText().toString(),b.getBackground() instanceof RippleDrawable);
            assertNotNull(b.getLayout());
            for(int i=0;i<b.getLineCount();i++)assertEquals(b.getText().toString(),0,b.getLayout().getEllipsisCount(i));
        }
        if(v instanceof ViewGroup g)for(int i=0;i<g.getChildCount();i++)checkText(g.getChildAt(i));
    }

    private void panel(String name,String mode,String accent,String tone) throws Exception {
        prefs.edit().putString(GalleryPalette.PREF,accent).putString(GalleryTone.PREF,tone).commit();
        try(var h=Robolectric.buildActivity(Activity.class).setup()){
            Activity a=h.get();
            Ui.prepare(a);
            Button anchor=Ui.button(a,"排序");
            a.setContentView(anchor,new ViewGroup.LayoutParams(48,48));
            LibraryQuery q=new LibraryQuery();
            q.mode=mode;
            int[] reloads={0};
            PopupWindow popup=DisplayOptions.show(a,anchor,q,()->reloads[0]++);
            settle();
            View root=popup.getContentView();
            boolean stack="stack".equals(mode);
            boolean similar="similarClusters".equals(mode);
            assertTrue(item(root,stack?"主图优先":"最后修改日期").isSelected());
            assertTrue(item(root,stack?"升序":"降序").isSelected());
            assertTrue(popup.getWidth()<=a.getResources().getDisplayMetrics().widthPixels-16);
            if(!similar){
                assertFalse(item(root,"自定义排序").isEnabled());
                assertTrue(item(root,"请先在「更多」中设置自定义排序").getVisibility()==View.VISIBLE);
                assertNull(((CheckBox)item(root,"显示分组")).getButtonDrawable());
            }else{
                for(String s:List.of("显示分组","排序只在当前界面生效","自定义排序"))
                    assertNull(ActivitySmokeTest.text(root,s));
            }
            int max=a.getResources().getConfiguration().screenHeightDp-96;
            draw(root,name,popup.getWidth(),max);
            if(root instanceof ScrollView scroll&&scroll.getChildAt(0).getHeight()>root.getHeight()){
                scroll.scrollTo(0,scroll.getChildAt(0).getHeight());
                assertTrue(scroll.getScrollY()>0);
                assertEquals(scroll.getChildAt(0).getHeight(),scroll.getScrollY()+scroll.getHeight());
                draw(root,name+"-bottom",popup.getWidth(),max);
            }
            if(!similar){
                item(root,"排序只在当前界面生效").performClick();
                assertTrue(new MediaSort(a,q).local());
            }
            item(root,"文件名").performClick();
            assertTrue(item(root,"文件名").isSelected());
            assertTrue(item(root,"升序").isSelected());
            assertTrue(popup.isShowing());
            if(!similar){
                item(root,"显示分组").performClick();
                assertFalse(item(root,"首字符").isEnabled());
                assertFalse(item(root,"显示分组").isSelected());
            }
            item(root,"保留缩略图原始比例").performClick();
            assertTrue(prefs.getBoolean("fit",false));
            item(root,"降序").performClick();
            assertFalse(popup.isShowing());
            LibraryQuery actual=new LibraryQuery();
            actual.mode=mode;
            new MediaSort(a,q).read(actual);
            assertEquals("name",actual.sort);
            assertFalse(actual.isAscending());
            assertEquals(similar?3:5,reloads[0]);
        }
    }

    @Test public void phone() throws Exception {panel("01-media","filter","indigo","original");}
    @Test @Config(qualifiers="zh-rCN-w320dp-h568dp-night-mdpi",fontScale=1.4f)
    public void narrow() throws Exception {panel("02-narrow","album","graphite","charcoal");}
    @Test @Config(qualifiers="zh-rCN-w840dp-h1024dp-night-mdpi")
    public void tablet() throws Exception {panel("03-stack","stack","#36B9BE","black");}
    @Test @Config(qualifiers="zh-rCN-w720dp-h320dp-land-notnight-mdpi")
    public void landscape() throws Exception {panel("04-similar","similarClusters","jade","warm");}

    @Test public void customOrderIsScopedAndHasNoDirection() throws Exception {
        Models.MediaItem m=new Models.MediaItem();
        m.uri="content://controls/1";m.name="one.jpg";
        data.db.upsertMedia(m);
        LibraryQuery scope=new LibraryQuery();
        CustomOrder.save(data.db,scope,List.of(android.database.DatabaseUtils.longForQuery(
                data.db.getReadableDatabase(),"SELECT id FROM media WHERE name='one.jpg'",null)));
        try(var h=Robolectric.buildActivity(Activity.class).setup()){
            Activity a=h.get();
            Button anchor=Ui.button(a,"排序");a.setContentView(anchor);
            PopupWindow p=DisplayOptions.show(a,anchor,scope,()->{});
            settle();
            TextView custom=item(p.getContentView(),"自定义排序");
            assertTrue(custom.isEnabled());
            custom.performClick();
            assertTrue(custom.isSelected());
            assertFalse(item(p.getContentView(),"升序").isShown());
            assertEquals("custom",new MediaSort(a,scope).sort());
            p.dismiss();
        }
    }

    @Test @Config(qualifiers="zh-rCN-w360dp-h740dp-night-mdpi")
    public void actionRolesAndLiveToggle() throws Exception {
        prefs.edit().putString(GalleryPalette.PREF,"graphite").putString(GalleryTone.PREF,"charcoal").commit();
        try(var h=Robolectric.buildActivity(Activity.class).setup()){
            Activity a=h.get();Ui.prepare(a);
            LinearLayout page=TagUi.column(a);
            page.setPadding(12,12,12,12);
            a.setContentView(page);
            LinearLayout buttons=new LinearLayout(a);
            page.addView(buttons);
            Button cancel=Ui.button(a,"取消"),apply=Ui.button(a,"应用");
            ActionStyle.primary(apply);
            for(Button b:List.of(cancel,apply))buttons.addView(b,new LinearLayout.LayoutParams(0,-2,1));
            CheckBox toggle=new CheckBox(a);
            toggle.setText("本批后续跨目录组使用相同规则");
            ActionStyle.toggle(toggle);
            page.addView(toggle);
            int[] callbacks={0};
            toggle.setOnCheckedChangeListener((button,on)->callbacks[0]++);
            toggle.performClick();
            assertTrue(toggle.isChecked());
            assertEquals(1,callbacks[0]);
            assertEquals(GalleryPalette.of(a).onFill,toggle.getCurrentTextColor());
            CheckBox option=new CheckBox(a);
            option.setText("同名文件自动编号");ActionStyle.toggle(option);
            page.addView(option);
            Button danger=Ui.button(a,"移入回收站");
            ActionStyle.danger(danger,false);page.addView(danger);
            Button disabled=Ui.button(a,"自定义排序");disabled.setEnabled(false);page.addView(disabled);
            draw(page,"07-actions",360,540);
            toggle.setChecked(false);
            assertEquals(2,callbacks[0]);
            assertEquals(a.getColor(R.color.text),toggle.getCurrentTextColor());
        }
    }

    @Test public void smartAlbumKeepsItsActualFieldWhenChangingDirection() throws Exception {
        try(var h=Robolectric.buildActivity(Activity.class).setup()){
            Activity a=h.get();Ui.prepare(a);
            Button anchor=Ui.button(a,"排序");a.setContentView(anchor);
            LibraryQuery scope=new LibraryQuery();scope.mode="smart";scope.id=29;
            LibraryQuery displayed=LibraryQuery.parse(scope.json());
            displayed.sort="name";displayed.ascending=true;displayed.grouping="day";
            int[] reloads={0,0};
            PopupWindow p=DisplayOptions.show(a,anchor,scope,displayed,()->reloads[0]++,()->reloads[1]++);
            settle();
            View root=p.getContentView();
            assertTrue(item(root,"文件名").isSelected());
            item(root,"保留缩略图原始比例").performClick();
            assertArrayEquals(new int[]{0,1},reloads);
            assertTrue(item(root,"文件名").isSelected());
            item(root,"降序").performClick();
            assertArrayEquals(new int[]{1,1},reloads);
            new MediaSort(a,scope).read(scope);
            assertEquals("name",scope.sort);
            assertFalse(scope.isAscending());
        }
    }

    @Test public void nativeChoiceListKeepsItsCheckedStateAndCallbacks() throws Exception {
        try(var h=Robolectric.buildActivity(Activity.class).setup()){
            Activity a=h.get();Ui.prepare(a);
            int[] chosen={0};
            int[] clicks={0};
            AlertDialog dialog=new GalleryDialogBuilder(a).setTitle("显示方式")
                    .setSingleChoiceItems(new String[]{"收起所有堆叠","原地展开所有堆叠","按原位置平铺堆叠"},0,(d,i)->{chosen[0]=i;clicks[0]++;})
                    .setNegativeButton("取消",null).setPositiveButton("应用",null).show();
            settle();
            ListView list=dialog.getListView();
            View decor=dialog.getWindow().getDecorView();
            draw(decor,"08-list",360,560);
            assertTrue(list.isItemChecked(0));
            CheckedTextView first=(CheckedTextView)list.getChildAt(0);
            assertNull(first.getCheckMarkDrawable());
            assertEquals(GalleryPalette.of(a).onFill,first.getCurrentTextColor());
            list.performItemClick(list.getChildAt(1),1,1);
            settle();
            assertEquals(1,chosen[0]);
            assertEquals(1,clicks[0]);
            assertTrue(list.isItemChecked(1));
            assertFalse(list.isItemChecked(0));
            draw(decor,"09-list-changed",360,560);
            assertEquals(GalleryPalette.of(a).onFill,((TextView)list.getChildAt(1)).getCurrentTextColor());
            assertEquals(a.getColor(R.color.text),((TextView)list.getChildAt(0)).getCurrentTextColor());
            dialog.dismiss();

            boolean[] checks={true,false};
            var multi=new GalleryDialogBuilder(a).setTitle("显示选项")
                    .setMultiChoiceItems(new String[]{"显示标题","显示文件名"},checks,(d,i,on)->checks[i]=on)
                    .setPositiveButton("应用",null).show();
            settle();
            ListView options=multi.getListView();
            draw(multi.getWindow().getDecorView(),"10-multi",360,560);
            options.performItemClick(options.getChildAt(1),1,1);
            settle();
            assertTrue(checks[0]&&checks[1]);
            assertEquals(GalleryPalette.of(a).onFill,((TextView)options.getChildAt(1)).getCurrentTextColor());
            multi.dismiss();
        }
    }

    @Test public void categoryAndDialogActions() throws Exception {
        try(var h=Robolectric.buildActivity(Activity.class).setup()){
            Activity a=h.get();Ui.prepare(a);
            Button anchor=Ui.button(a,"排序");a.setContentView(anchor);
            prefs.edit().putString("albumSort","modified").commit();
            var popup=ToolbarChoices.sort(a,anchor,"album",new String[]{"name","created","count"},
                    new String[]{"名称","创建时间","媒体数量"},true,()->{});
            assertTrue(item(popup.getContentView(),"创建时间").isSelected());
            draw(popup.getContentView(),"05-album",popup.getWidth(),580);
            popup.dismiss();
            int[] events={0};
            AlertDialog dialog=new GalleryDialogBuilder(a,true).setTitle("移入回收站")
                    .setMessage("将移动 3 张图片及其标注文件，可从回收站恢复。")
                    .setNegativeButton("取消",null).setPositiveButton("确认移入",(d,i)->events[0]++).create();
            dialog.setOnShowListener(d->events[0]++);
            dialog.show();settle();
            Button confirm=dialog.getButton(-1);
            assertTrue(confirm.getBackground() instanceof RippleDrawable);
            assertEquals(GalleryPalette.foreground(SettingsUi.dangerColor(a)),confirm.getCurrentTextColor());
            draw(dialog.getWindow().getDecorView(),"06-confirm",360,560);
            confirm.performClick();settle();
            assertEquals(2,events[0]);
        }
    }
}
