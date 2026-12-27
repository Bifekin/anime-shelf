package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.graphics.Paint;
import android.os.Bundle;
import android.view.*;
import android.widget.*;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk=34,qualifiers="w320dp-h800dp-mdpi") @GraphicsMode(GraphicsMode.Mode.LEGACY)
public class FolderBrowserUiTest {
    Context c;AppDatabase db;
    @Before public void setup()throws Exception{new ActivitySmokeTest().setup();c=RuntimeEnvironment.getApplication();db=AppDatabase.get(c);image("a","A/",100);image("b","B/",200);}
    long image(String name,String folder,long modified){Models.MediaItem m=new Models.MediaItem();m.name=name+".png";m.uri="content://folder-ui/"+name;m.relativePath=folder;m.dateModified=modified;return db.upsertMedia(m);}
    void drain(){TagDraftTest.drain();}
    FolderBrowser browser(MainActivity a)throws Exception{java.lang.reflect.Field f=MainActivity.class.getDeclaredField("folderBrowser");f.setAccessible(true);return (FolderBrowser)f.get(a);}
    void settle(MainActivity a)throws Exception{browser(a).header.input.setCursorVisible(false);browser(a).header.input.clearFocus();drain();}
    @Test public void inlineFilterKeepsEmptyResultsAndRestoresAcrossRecreation()throws Exception{
        Bundle saved=new Bundle();for(int section:new int[]{3,4}){
            try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class,new Intent(c,MainActivity.class).putExtra("section",section)).setup()){
                MainActivity a=host.get();settle(a);FolderBrowser b=browser(a);b.header.input.setCursorVisible(false);int sortWidth=a.findViewById(R.id.btnSort).getLayoutParams().width;a.findViewById(R.id.btnSearch).performClick();assertEquals(sortWidth,a.findViewById(R.id.btnSort).getLayoutParams().width);assertEquals(View.GONE,a.findViewById(R.id.title).getVisibility());assertSame(a.findViewById(R.id.title).getParent(),b.header.input.getParent());ViewGroup row=(ViewGroup)b.header.input.getParent();row.measure(View.MeasureSpec.makeMeasureSpec(320,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(56,View.MeasureSpec.EXACTLY));row.layout(0,0,320,56);assertTrue(b.header.input.getWidth()>=48);assertTrue(b.header.input.getRight()<=a.findViewById(R.id.btnSearch).getLeft());b.header.input.setText("missing");Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(FolderBrowser.SEARCH_DEBOUNCE_MS,java.util.concurrent.TimeUnit.MILLISECONDS);drain();assertEquals(0,b.adapter.getCount());b.header.input.clearFocus();settle(a);assertFalse(a.isFinishing());host.saveInstanceState(saved);
            }
            try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class).create(saved).start().resume().visible()){
                MainActivity a=host.get();settle(a);FolderBrowser b=browser(a);assertTrue(b.header.expanded());assertEquals("missing",b.header.input.getText().toString());a.onBackPressed();settle(a);assertFalse(a.isFinishing());assertFalse(b.header.expanded());assertTrue(b.adapter.getCount()>0);EditText old=b.header.input;a.showSection(2);assertNull(old.getParent());a.showSection(3);settle(a);assertSame(a.findViewById(R.id.title).getParent(),browser(a).header.input.getParent());
            }
        }
    }
    @Test public void modifiedSortingUsesVisibleMediaAndSeparatesDirectFromDescendants(){
        image("child","A/Child/",500);long hidden=image("hidden","B/",999);db.getWritableDatabase().execSQL("UPDATE media SET deleted=1 WHERE id=?",new Object[]{hidden});List<Models.FolderNode> roots=db.getFolderTree(),flat=FolderBrowser.flat(roots);c.getSharedPreferences("display",0).edit().putString("folderSort","modified").putBoolean("folderAscending",true).commit();CategoryOrder.flatFolders(c,flat);assertEquals("A",flat.get(0).name);assertEquals(100,flat.get(0).directModified);assertEquals(500,flat.get(0).modified);List<Models.FolderNode> children=roots.get(0).children;CategoryOrder.folders(c,children);assertEquals("A",children.get(0).name);assertEquals(100,children.get(0).directModified);c.getSharedPreferences("display",0).edit().putBoolean("folderAscending",false).commit();CategoryOrder.folders(c,children);assertEquals("B",children.get(0).name);
    }
    @Test public void nestedHomeUsesMediaSortAndIgnoresDescendantsForRootOrder(){
        image("primary-root","",100);
        image("primary-child","A/Child/",1000);
        long cardRoot=image("card-root","",200),cardChild=image("card-child","Child/",900);
        db.getWritableDatabase().execSQL("UPDATE media SET volume='A123' WHERE id IN(?,?)",new Object[]{cardRoot,cardChild});
        android.content.SharedPreferences prefs=c.getSharedPreferences("display",0);
        prefs.edit().putString("sort","modified").putBoolean("sortAscending",true).apply();
        List<Models.FolderNode> roots=db.getFolderTree();
        CategoryOrder.storageRoots(c,db,roots);
        assertEquals("primary|",roots.get(0).path);
        assertEquals(1000,roots.get(0).modified);
        assertEquals(900,roots.get(1).modified);
        prefs.edit().putBoolean("sortAscending",false).apply();
        CategoryOrder.storageRoots(c,db,roots);
        assertEquals("A123|",roots.get(0).path);
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class,
                new Intent(c,MainActivity.class).putExtra("section",4)).setup()){
            host.get().findViewById(R.id.btnSort).performClick();
            PopupWindow options=Shadows.shadowOf(RuntimeEnvironment.getApplication()).getLatestPopupWindow();
            assertNotNull(ActivitySmokeTest.text(options.getContentView(),"排序方式"));
            assertTrue(((RadioButton)ActivitySmokeTest.text(options.getContentView(),"修改时间")).isChecked());
            options.dismiss();
        }
    }
    @Test public void compactMenusApplyViewsAndSortWithoutRedundantActions()throws Exception{
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class,new Intent(c,MainActivity.class).putExtra("section",3)).setup()){
            MainActivity a=host.get();drain();FolderBrowser b=browser(a);PopupWindow menu=b.presentation();ActivitySmokeTest.text(menu.getContentView(),"列表视图").performClick();drain();assertEquals(1,b.columnCount());assertEquals(1,b.adapter.mode);
            PopupWindow sort=ToolbarChoices.sort(a,a.findViewById(R.id.btnSort),"folder",new String[]{"name","modified","count"},new String[]{"名称","修改时间","媒体文件数量"},true,b::reload);
            View body=sort.getContentView();
            TextView name=(TextView)ActivitySmokeTest.text(body,"名称");
            TextView modified=(TextView)ActivitySmokeTest.text(body,"修改时间");
            assertTrue(name instanceof RadioButton);
            assertTrue(((RadioButton)name).isChecked());
            assertNull(((RadioButton)name).getButtonDrawable());
            assertTrue(sort.getWidth()>=192);
            assertTrue(name.isSelected());
            assertEquals(0,name.getPaintFlags()&Paint.UNDERLINE_TEXT_FLAG);
            modified.performClick();
            assertEquals("modified",c.getSharedPreferences("display",0).getString("folderSort",""));
            assertTrue(modified.isSelected());
            assertTrue(((RadioButton)modified).isChecked());
            assertFalse(name.isSelected());
            assertFalse(((RadioButton)name).isChecked());
            assertTrue(sort.isShowing());
            assertEquals(0,modified.getPaintFlags()&Paint.UNDERLINE_TEXT_FLAG);
            ActivitySmokeTest.text(body,"降序").performClick();
            assertFalse(sort.isShowing());assertFalse(c.getSharedPreferences("display",0).getBoolean("folderAscending",true));
            assertEquals(View.VISIBLE,a.findViewById(R.id.topBadge).getVisibility());
            assertEquals(View.GONE,a.findViewById(R.id.btnView).getVisibility());
            PopupWindow actions=b.more();
            ActivitySmokeTest.text(actions.getContentView(),"设置自定义排序").performClick();
            assertEquals("folder",Shadows.shadowOf(a).getNextStartedActivity().getStringExtra("category"));
        }
    }
}
