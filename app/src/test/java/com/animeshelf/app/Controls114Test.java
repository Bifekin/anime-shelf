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

    private RadioButton choice(View root,String name,boolean checked){
        RadioButton button=(RadioButton)item(root,name);
        assertNull(name,button.getButtonDrawable());
        assertEquals(name,checked,button.isChecked());
        assertEquals(name,checked,button.isSelected());
        return button;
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
        checkText(root,ActivitySmokeTest.text(root,"排序方式")!=null);
        // Capture the settled native check mark, not the first frame of its transition.
        root.jumpDrawablesToCurrentState();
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
    private void checkText(View v,boolean sortPanel){
        if(v.getVisibility()!=View.VISIBLE)return;
        if(v instanceof Button b){
            boolean dialogAction=b.getId()==android.R.id.button1||b.getId()==android.R.id.button2
                    ||b.getId()==android.R.id.button3;
            int min=sortPanel?(b instanceof CheckBox?36:30):dialogAction?36:b instanceof CompoundButton?48:34;
            assertTrue(b.getText().toString(),b.getHeight()>=Ui.dp(b.getContext(),min));
            if(dialogAction){
                var lp=(ViewGroup.MarginLayoutParams)b.getLayoutParams();
                assertTrue(b.getHeight()+lp.topMargin+lp.bottomMargin>=Ui.dp(b.getContext(),48));
                View bar=(View)b.getParent();
                assertNotNull(bar.getTouchDelegate());
                assertTrue(b.getTop()>=bar.getPaddingTop());
                assertTrue(b.getBottom()<=bar.getHeight()-bar.getPaddingBottom());
            }
            if(sortPanel&&b instanceof RadioButton radio){
                assertNull(radio.getButtonDrawable());
                assertEquals(radio.isChecked(),radio.isSelected());
                assertEquals(radio.isEnabled(),radio.getBackground().getCurrent() instanceof RippleDrawable);
            }else if(b instanceof CompoundButton toggle)assertNotNull(toggle.getButtonDrawable());
            else assertTrue(b.getText().toString(),b.getBackground() instanceof RippleDrawable);
            assertNotNull(b.getLayout());
            for(int i=0;i<b.getLineCount();i++)assertEquals(b.getText().toString(),0,b.getLayout().getEllipsisCount(i));
        }
        if(v instanceof ViewGroup g)for(int i=0;i<g.getChildCount();i++)checkText(g.getChildAt(i),sortPanel);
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
            assertNotNull(item(root,"排序方式"));
            assertNull(ActivitySmokeTest.text(root,"显示选项"));
            var current=choice(root,stack?"主图优先":"修改时间",true);
            var direction=choice(root,stack?"升序":"降序",true);
            choice(root,stack?"降序":"升序",false);
            current.performClick();
            assertEquals(0,reloads[0]);
            assertTrue(popup.isShowing());
            assertTrue(popup.getWidth()<=a.getResources().getDisplayMetrics().widthPixels-16);
            if(!similar){
                assertFalse(choice(root,"自定义排序",false).isEnabled());
                assertEquals(View.VISIBLE,item(root,"在更多菜单中设置自定义排序").getVisibility());
                CheckBox grouping=(CheckBox)item(root,"显示分组");
                assertNotNull(grouping.getButtonDrawable());
                assertEquals(!stack,grouping.isEnabled());
                assertEquals(!stack,grouping.isChecked());
                if(!stack)assertTrue(item(root,"按日").isEnabled());
                assertNotNull(((CheckBox)item(root,"仅在当前界面生效")).getButtonDrawable());
            }else{
                for(String s:List.of("显示分组","仅在当前界面生效","自定义排序"))
                    assertNull(ActivitySmokeTest.text(root,s));
            }
            int max=a.getResources().getConfiguration().screenHeightDp-96;
            draw(root,name,popup.getWidth(),max);
            assertTrue(current.getTextSize()>direction.getTextSize());
            if(a.getResources().getConfiguration().fontScale==1f){
                assertEquals(Ui.dp(a,32),current.getHeight());
                assertEquals(Ui.dp(a,30),direction.getHeight());
                if(!similar)assertEquals(Ui.dp(a,36),item(root,"显示分组").getHeight());
            }
            assertTrue(item(root,"评分").getWidth()<popup.getWidth()/2);
            assertTrue(item(root,"升序").getWidth()<popup.getWidth()/2);
            assertNull(ActivitySmokeTest.text(root,"保留缩略图原始比例"));
            if(root instanceof ScrollView scroll&&scroll.getChildAt(0).getHeight()>root.getHeight()){
                scroll.scrollTo(0,scroll.getChildAt(0).getHeight());
                assertTrue(scroll.getScrollY()>0);
                assertEquals(scroll.getChildAt(0).getHeight(),scroll.getScrollY()+scroll.getHeight());
                draw(root,name+"-bottom",popup.getWidth(),max);
            }
            if(!similar){
                item(root,"仅在当前界面生效").performClick();
                assertTrue(new MediaSort(a,q).local());
            }
            choice(root,"文件名",false).performClick();
            choice(root,"文件名",true).performClick();
            assertEquals(similar?1:2,reloads[0]);
            assertFalse(current.isChecked());
            choice(root,"升序",true);
            choice(root,"降序",false);
            assertTrue(popup.isShowing());
            if(!similar){
                assertTrue(item(root,"前 1 字").isEnabled());
                item(root,"显示分组").performClick();
                assertFalse(item(root,"前 1 字").isEnabled());
                assertFalse(((CheckBox)item(root,"显示分组")).isChecked());
                assertFalse(item(root,"显示分组").isSelected());
            }
            assertFalse(prefs.getBoolean("fit",false));
            item(root,"降序").performClick();
            assertFalse(popup.isShowing());
            LibraryQuery actual=new LibraryQuery();
            actual.mode=mode;
            new MediaSort(a,q).read(actual);
            assertEquals("name",actual.sort);
            assertFalse(actual.isAscending());
            assertEquals(similar?2:4,reloads[0]);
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
            int[] reloads={0};
            PopupWindow p=DisplayOptions.show(a,anchor,scope,()->reloads[0]++);
            settle();
            View root=p.getContentView();
            RadioButton custom=choice(root,"自定义排序",false);
            assertTrue(custom.isEnabled());
            custom.performClick();
            choice(root,"自定义排序",true).performClick();
            assertEquals(1,reloads[0]);
            assertTrue(p.isShowing());
            for(String label:List.of("排列方向","升序","降序","显示分组"))
                assertFalse(label,item(root,label).isShown());
            assertTrue(item(root,"仅在当前界面生效").isShown());
            assertEquals("custom",new MediaSort(a,scope).sort());
            item(root,"修改时间").performClick();
            assertTrue(item(root,"显示分组").isShown());
            assertTrue(item(root,"升序").isShown());
            assertEquals(2,reloads[0]);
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
            SearchWrap buttons=new SearchWrap(a,Gravity.END);
            page.addView(buttons,new LinearLayout.LayoutParams(-1,-2));
            Button cancel=Ui.button(a,"取消"),apply=Ui.button(a,"应用");
            ActionStyle.outline(cancel,false);
            ActionStyle.primary(apply);
            for(Button b:List.of(cancel,apply))buttons.addView(b,new LinearLayout.LayoutParams(-2,-2));
            CheckBox toggle=new CheckBox(a);
            toggle.setText("本批后续跨目录组也执行移动");
            ActionStyle.toggle(toggle);
            page.addView(toggle);
            int[] callbacks={0};
            toggle.setOnCheckedChangeListener((button,on)->callbacks[0]++);
            toggle.performClick();
            assertTrue(toggle.isChecked());
            assertEquals(1,callbacks[0]);
            assertNotNull(toggle.getButtonDrawable());
            assertEquals(a.getColor(R.color.text),toggle.getCurrentTextColor());
            CheckBox option=new CheckBox(a);
            option.setText("同名文件自动编号");ActionStyle.toggle(option);
            page.addView(option);
            Button danger=Ui.button(a,"移入回收站");
            ActionStyle.danger(danger,false);page.addView(danger,new LinearLayout.LayoutParams(-2,-2));
            Button disabled=Ui.button(a,"自定义排序");disabled.setEnabled(false);page.addView(disabled);
            draw(page,"07-actions",360,540);
            assertTrue(cancel.getWidth()<buttons.getWidth()/3);
            assertTrue(apply.getWidth()<buttons.getWidth()/3);
            assertEquals(buttons.getWidth(),apply.getRight());
            assertEquals(GalleryPalette.of(a).onFill,apply.getCurrentTextColor());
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
            PopupWindow p=DisplayOptions.show(a,anchor,scope,displayed,()->reloads[0]++);
            settle();
            View root=p.getContentView();
            String shared=prefs.getString("sort",null);
            choice(root,"文件名",true).performClick();
            assertArrayEquals(new int[]{0,0},reloads);
            assertEquals(shared,prefs.getString("sort",null));
            assertNull(ActivitySmokeTest.text(root,"保留缩略图原始比例"));
            item(root,"降序").performClick();
            assertArrayEquals(new int[]{1,0},reloads);
            AlertDialog views=DisplayOptions.views(a,anchor,()->reloads[1]++);
            settle();
            item(views.getWindow().getDecorView(),"完整显示").performClick();
            assertTrue(prefs.getBoolean("fit",false));
            assertArrayEquals(new int[]{1,1},reloads);
            views.dismiss();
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
            assertTrue(first.isChecked());
            assertFalse(((CheckedTextView)list.getChildAt(1)).isChecked());
            list.performItemClick(list.getChildAt(1),1,1);
            settle();
            assertEquals(1,chosen[0]);
            assertEquals(1,clicks[0]);
            assertTrue(list.isItemChecked(1));
            assertFalse(list.isItemChecked(0));
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(300,TimeUnit.MILLISECONDS);
            draw(decor,"09-list-changed",360,560);
            assertTrue(((CheckedTextView)list.getChildAt(1)).isChecked());
            assertFalse(((CheckedTextView)list.getChildAt(0)).isChecked());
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
            assertTrue(options.isItemChecked(0));
            assertTrue(options.isItemChecked(1));
            multi.dismiss();
        }
    }

    @Test @Config(qualifiers="zh-rCN-w320dp-h640dp-night-mdpi",fontScale=1.4f)
    public void filterAndEditorActionsWrapWithinTheirAvailableWidth() throws Exception {
        try(var h=Robolectric.buildActivity(GlobalSearchActivity.class).setup()){
            var a=h.get();
            a.showFilters("common");
            var sheet=a.panel.sheet;
            View root=sheet.findViewById(android.R.id.content);
            Button apply=root.findViewWithTag("apply");
            Button cancel=root.findViewWithTag("cancel");
            ViewGroup bar=(ViewGroup)apply.getParent();
            draw(bar,"11-search",288,200);
            assertTrue(apply.getRight()<=bar.getWidth()-bar.getPaddingRight());
            assertTrue(cancel.getLeft()>=bar.getPaddingLeft());
            assertTrue(cancel.getRight()<=apply.getLeft()||cancel.getBottom()<=apply.getTop());
            sheet.dismiss();
        }
        try(var h=Robolectric.buildActivity(SmartAlbumActivity.class).setup()){
            var a=h.get();
            TextView save=item(a.findViewById(android.R.id.content),"保存");
            ViewGroup bar=(ViewGroup)save.getParent();
            draw(bar,"12-smart",320,240);
            assertTrue(save.getWidth()<160);
            for(int i=0;i<bar.getChildCount();i++){
                View v=bar.getChildAt(i);
                assertTrue(v.getLeft()>=bar.getPaddingLeft());
                assertTrue(v.getRight()<=bar.getWidth()-bar.getPaddingRight());
            }
        }
    }

    @Test public void footerStaysCompactOnTabletAndFollowsLayoutDirection() throws Exception {
        try(var h=Robolectric.buildActivity(Activity.class).setup()){
            Activity a=h.get();Ui.prepare(a);
            SearchStyle ui=new SearchStyle(a);
            var bar=ui.footer();
            var cancel=ui.footerAction(bar,"取消",false,()->{});
            var confirm=ui.footerAction(bar,"应用",true,()->{});
            draw(bar,"13-tablet",640,150);
            assertEquals(640-bar.getPaddingRight(),confirm.getRight());
            assertTrue(cancel.getLeft()>320);
            assertTrue(cancel.getRight()<confirm.getLeft());
            bar.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
            draw(bar,"14-rtl",320,150);
            assertEquals(bar.getPaddingLeft(),confirm.getLeft());
            assertTrue(confirm.getRight()<cancel.getLeft());
        }
    }

    @Test public void categoryAndDialogActions() throws Exception {
        try(var h=Robolectric.buildActivity(Activity.class).setup()){
            Activity a=h.get();Ui.prepare(a);
            Button anchor=Ui.button(a,"排序");a.setContentView(anchor);
            prefs.edit().putString("albumSort","modified").commit();
            int[] reloads={0};
            var popup=ToolbarChoices.sort(a,anchor,"album",new String[]{"name","created","count"},
                    new String[]{"名称","创建时间","媒体数量"},true,()->reloads[0]++);
            choice(popup.getContentView(),"创建时间",true).performClick();
            assertEquals(0,reloads[0]);
            draw(popup.getContentView(),"05-album",popup.getWidth(),580);
            TextView count=item(popup.getContentView(),"媒体数量");
            assertTrue(count.getWidth()<popup.getWidth()/2);
            assertEquals(item(popup.getContentView(),"名称").getTop(),count.getTop());
            count.performClick();
            choice(popup.getContentView(),"媒体数量",true).performClick();
            assertEquals(1,reloads[0]);
            assertTrue(popup.isShowing());
            choice(popup.getContentView(),"升序",true).performClick();
            assertEquals(2,reloads[0]);
            assertFalse(popup.isShowing());
            int[] events={0};
            AlertDialog dialog=new GalleryDialogBuilder(a,true).setTitle("移入回收站")
                    .setMessage("将移动 3 张图片及其标注文件，可从回收站恢复。")
                    .setNegativeButton("取消",null).setPositiveButton("确认移入",(d,i)->events[0]++).create();
            dialog.setOnShowListener(d->events[0]++);
            dialog.show();settle();
            Button confirm=dialog.getButton(-1);
            assertTrue(confirm.getBackground() instanceof RippleDrawable);
            assertEquals(SettingsUi.dangerColor(a),confirm.getCurrentTextColor());
            draw(dialog.getWindow().getDecorView(),"06-confirm",360,560);
            assertTrue(confirm.getWidth()<160);
            assertTrue(dialog.getButton(-2).getWidth()<110);
            confirm.performClick();settle();
            assertEquals(2,events[0]);
        }
    }
}
