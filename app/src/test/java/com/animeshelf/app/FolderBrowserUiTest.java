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
                MainActivity a=host.get();settle(a);FolderBrowser b=browser(a);b.header.input.setCursorVisible(false);a.findViewById(R.id.btnSearch).performClick();assertSame(a.findViewById(R.id.title).getParent(),b.header.input.getParent());ViewGroup row=(ViewGroup)b.header.input.getParent();row.measure(View.MeasureSpec.makeMeasureSpec(320,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(56,View.MeasureSpec.EXACTLY));row.layout(0,0,320,56);assertTrue(b.header.input.getWidth()>=48);assertTrue(b.header.input.getRight()<=a.findViewById(R.id.btnSearch).getLeft());b.header.input.setText("missing");b.header.input.clearFocus();settle(a);assertEquals(0,b.adapter.getCount());assertFalse(a.isFinishing());host.saveInstanceState(saved);
            }
            try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class).create(saved).start().resume().visible()){
                MainActivity a=host.get();settle(a);FolderBrowser b=browser(a);assertTrue(b.header.expanded);assertEquals("missing",b.header.input.getText().toString());a.onBackPressed();settle(a);assertFalse(a.isFinishing());assertFalse(b.header.expanded);assertTrue(b.adapter.getCount()>0);EditText old=b.header.input;a.showSection(2);assertNull(old.getParent());a.showSection(3);settle(a);assertEquals(1,((ViewGroup)a.findViewById(R.id.title).getParent()).getChildCount()-6);
            }
        }
    }
    @Test public void modifiedSortingUsesVisibleMediaAndSeparatesDirectFromDescendants(){
        image("child","A/Child/",500);long hidden=image("hidden","B/",999);db.getWritableDatabase().execSQL("UPDATE media SET deleted=1 WHERE id=?",new Object[]{hidden});List<Models.FolderNode> roots=db.getFolderTree(),flat=FolderBrowser.flat(roots);c.getSharedPreferences("display",0).edit().putString("folderSort","modified").putBoolean("folderAscending",true).commit();CategoryOrder.flatFolders(c,flat);assertEquals("A",flat.get(0).name);assertEquals(100,flat.get(0).directModified);assertEquals(500,flat.get(0).modified);List<Models.FolderNode> children=roots.get(0).children;CategoryOrder.folders(c,children);assertEquals("B",children.get(0).name);assertEquals(200,children.get(0).modified);c.getSharedPreferences("display",0).edit().putBoolean("folderAscending",false).commit();CategoryOrder.folders(c,children);assertEquals("A",children.get(0).name);
    }
    @Test public void compactMenusApplyViewsSortAndOpenSettingsWithoutGrant()throws Exception{
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class,new Intent(c,MainActivity.class).putExtra("section",3)).setup()){
            MainActivity a=host.get();drain();FolderBrowser b=browser(a);PopupMenu menu=b.presentation();assertEquals(3,menu.getMenu().size());assertEquals("列表视图",menu.getMenu().getItem(1).getTitle());menu.getMenu().performIdentifierAction(1,0);drain();assertEquals(1,b.grid.getNumColumns());assertEquals(1,b.adapter.mode);
            PopupWindow sort=FolderSort.show(a,a.findViewById(R.id.btnSort),b::reload);LinearLayout body=(LinearLayout)sort.getContentView();RadioGroup fields=(RadioGroup)body.getChildAt(0);assertTrue((((TextView)fields.getChildAt(0)).getPaintFlags()&Paint.UNDERLINE_TEXT_FLAG)!=0);fields.getChildAt(1).performClick();assertEquals("modified",c.getSharedPreferences("display",0).getString("folderSort",""));assertTrue((((TextView)fields.getChildAt(1)).getPaintFlags()&Paint.UNDERLINE_TEXT_FLAG)!=0);((LinearLayout)body.getChildAt(1)).getChildAt(1).performClick();assertFalse(sort.isShowing());assertFalse(c.getSharedPreferences("display",0).getBoolean("folderAscending",true));
            menu=b.more(()->fail("Scan must be explicitly chosen"));assertEquals(2,menu.getMenu().size());assertEquals("扫描图库",menu.getMenu().getItem(0).getTitle());assertEquals("设置",menu.getMenu().getItem(1).getTitle());menu.getMenu().performIdentifierAction(1,0);Intent intent=Shadows.shadowOf(a).getNextStartedActivity();assertEquals(ToolsActivity.class.getName(),intent.getComponent().getClassName());assertFalse(intent.getBooleanExtra("grant",false));
        }
    }
}
