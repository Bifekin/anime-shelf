package com.animeshelf.app;

import android.app.*;
import android.content.*;
import android.view.*;
import android.widget.*;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import org.robolectric.shadows.ShadowPopupMenu;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk={29,34},qualifiers="w800dp-h1000dp-mdpi")
public class ActionBarsTest {
    MediaBrowseTest f;
    final int[] order={R.id.btnFileTools,R.id.btnViewerSave,R.id.btnTag,R.id.btnFav,R.id.btnOnlineSearch,R.id.btnMoreViewer};
    @Before public void setup()throws Exception{f=new MediaBrowseTest();f.setup();}
    static void settle(){for(int n=0;n<4;n++)ActivitySmokeTest.drain();}
    void check(LinearLayout row,int width,int[] expected){
        GalleryInteractionTest.layout(row,width,52);assertEquals(expected.length,row.getChildCount());assertEquals(width-52*expected.length,row.getChildAt(0).getLeft());
        for(int n=0;n<expected.length;n++){assertEquals(expected[n],row.getChildAt(n).getId());assertEquals(52,row.getChildAt(n).getWidth());assertTrue(row.getChildAt(n).getHeight()>=48);}
        assertEquals(width,row.getChildAt(expected.length-1).getRight());
    }
    private void checkSelection(LinearLayout row,int width,boolean hasLabels){
        // Match the floating bar's wrap-content constraints without a host relayout replacing them.
        row.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(48,View.MeasureSpec.EXACTLY));
        row.layout(0,0,row.getMeasuredWidth(),row.getMeasuredHeight());
        assertTrue(row.getWidth()<=width);
        int visible=row.findViewById(R.id.btnOnlineSearch).getVisibility()==View.VISIBLE?6:5;
        int iconWidth=Math.min(48,(width-8)/visible);
        assertEquals(order.length,row.getChildCount());
        int right=0;
        for(int i=0;i<row.getChildCount();i++){
            ViewerButton b=(ViewerButton)row.getChildAt(i);
            assertEquals(order[i],b.getId());
            if(i==4&&visible==5)continue;
            assertEquals(View.VISIBLE,b.getVisibility());
            assertTrue(b.getLeft()>=right);
            assertTrue(b.getRight()<=row.getWidth()-row.getPaddingRight());
            assertEquals(48,b.getHeight());
            assertEquals("available="+width+" "+b.getContentDescription(),hasLabels?b.labelledWidth():iconWidth,b.getWidth());
            if(width>=296)assertTrue(b.getWidth()>=48);
            assertNotNull(b.getTooltipText());
            right=b.getRight();
        }
        assertNull(row.findViewById(R.id.btnRating));
        assertEquals("rename",((ViewerButton)row.getChildAt(0)).kind);
        assertEquals(row.getPaddingLeft(),row.getChildAt(0).getLeft());
        assertEquals(row.getPaddingRight(),row.getWidth()-right);
    }
    @Test public void selectionAndViewerKeepTheirOwnFrequentActionsWithoutDuplicateMenuEntries()throws Exception{
        try(var host=Robolectric.buildActivity(Activity.class).setup()){
            LinearLayout row=SelectionUi.bar(host.get(),()->List.of(f.first,f.second),LibraryQuery::new,()->{});
            checkSelection(row,800,true);
            for(int width:new int[]{296,280,336,344,366})checkSelection(row,width,false);
            checkSelection(row,800,true);
            host.get().setContentView(row);
            row.findViewById(R.id.btnMoreViewer).performClick();PopupMenu menu=ShadowPopupMenu.getLatestPopupMenu();assertNull(menu.getMenu().findItem(4));
            assertNull(menu.getMenu().findItem(3));
            assertEquals("加入普通相册",menu.getMenu().findItem(R.id.btnAddAlbum).getTitle());
            assertNull(menu.getMenu().findItem(15));
            assertTrue(menu.getMenu().findItem(R.id.btnRating).hasSubMenu());
            for(int n=0;n<menu.getMenu().size();n++)assertFalse(List.of("重命名","保存元数据","编辑标签","添加到普通相册","收藏所选图片").contains(menu.getMenu().getItem(n).getTitle().toString()));
        }
        try(var host=Robolectric.buildActivity(ViewerActivity.class,new Intent(f.c,ViewerActivity.class).putExtra("ids",new long[]{f.first})).setup()){
            settle();ViewerActivity viewer=host.get();GalleryInteractionTest.layout(viewer.findViewById(android.R.id.content),800,1000);check(viewer.findViewById(R.id.viewerActionBar),800,new int[]{R.id.btnDelete,R.id.btnInfo,R.id.btnTag,R.id.btnRating,R.id.btnFav});
            assertNull(viewer.findViewById(R.id.btnFileTools));assertNull(viewer.findViewById(R.id.btnViewerSave));assertSame(viewer.findViewById(R.id.viewerToolbar),viewer.findViewById(R.id.btnMoreViewer).getParent());
            viewer.findViewById(R.id.btnMoreViewer).performClick();PopupMenu menu=ShadowPopupMenu.getLatestPopupMenu();assertNull(menu.getMenu().findItem(8));assertNull(menu.getMenu().findItem(11));assertNotNull(menu.getMenu().findItem(2));assertNotNull(menu.getMenu().findItem(5));
        }
    }
    @Test @Config(sdk=34) @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void singleImageUsesOnlineShortcutAndOtherSelectionsCloseTheGap()throws Exception{
        try(var owner=Robolectric.buildActivity(Activity.class).setup().visible()){
            var a=owner.get();
            var ids=new ArrayList<>(List.of(f.first));
            var row=SelectionUi.bar(a,()->ids,LibraryQuery::new,()->{});
            a.setContentView(row);
            var online=(ViewerButton)row.findViewById(R.id.btnOnlineSearch);
            for(String scenario:List.of("one","two","video","hidden","offline","one-again")){
                if(scenario.equals("two"))ids.add(f.second);
                else if(!scenario.equals("one")){
                    ids.clear();ids.add(f.second);
                    f.db.getWritableDatabase().execSQL("UPDATE media SET is_video=?,hidden=?,offline=? WHERE id=?",
                            new Object[]{scenario.equals("video")?1:0,scenario.equals("hidden")?1:0,scenario.equals("offline")?1:0,f.second});
                }
                SelectionUi.enabled(row,true,true);settle();
                boolean single=scenario.startsWith("one");
                assertEquals(scenario,single?View.VISIBLE:View.GONE,online.getVisibility());
                assertEquals("onlineSearch",online.kind);
                checkSelection(row,320,false);
                assertEquals(single?296:248,row.getWidth());
                var path=System.getProperty("reviewScreens");
                if(path!=null){
                    var bitmap=android.graphics.Bitmap.createBitmap(row.getWidth(),row.getHeight(),android.graphics.Bitmap.Config.ARGB_8888);
                    row.draw(new android.graphics.Canvas(bitmap));
                    new java.io.File(path).mkdirs();
                    try(var out=new java.io.FileOutputStream(new java.io.File(path,"selection-"+scenario+".png"))){
                        assertTrue(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,out));
                    }finally{bitmap.recycle();}
                }
                checkSelection(row,800,true);
                if(single){
                    row.findViewById(R.id.btnMoreViewer).performClick();
                    var menu=ShadowPopupMenu.getLatestPopupMenu();
                    assertNull(menu.getMenu().findItem(15));
                    assertNotNull(menu.getMenu().findItem(R.id.btnAddAlbum));
                    menu.dismiss();
                }
            }
        }
    }
    @Test public void favoriteCompletesWithoutReadingDetachedSection(){
        try(var host=Robolectric.buildActivity(Activity.class).setup()){
            Activity a=host.get();
            boolean before=f.db.getMedia(f.first).favorite;
            LinearLayout row=SelectionUi.bar(a,()->{
                assertNotNull(a.findViewById(R.id.btnFav));
                return List.of(f.first);
            },LibraryQuery::new,()->fail("Old section received a refresh"));
            a.setContentView(row);
            SelectionUi.enabled(row,true);
            settle();
            assertTrue(row.findViewById(R.id.btnFav).performClick());
            a.setContentView(new FrameLayout(a));
            assertFalse(row.isAttachedToWindow());
            settle();
            assertEquals(!before,f.db.getMedia(f.first).favorite);
        }
    }
    @Test public void mixedFavoritesBecomeAllFavoriteAndThenClearOnlyTheSelectedImages()throws Exception{
        Models.MediaItem other=new Models.MediaItem();other.name="other";other.uri="content://outside";long untouched=f.db.upsertMedia(other);f.db.setFavorite(untouched,true);
        try(var host=Robolectric.buildActivity(Activity.class).setup()){
            LinearLayout row=SelectionUi.bar(host.get(),()->List.of(f.first,f.second),LibraryQuery::new,()->{});host.get().setContentView(row);SelectionUi.enabled(row,true);settle();ViewerButton heart=row.findViewById(R.id.btnFav);assertFalse(((ViewerButton.Glyph)heart.icon).selected);
            heart.performClick();settle();assertTrue(f.db.getMedia(f.first).favorite);assertTrue(f.db.getMedia(f.second).favorite);assertTrue(f.db.getMedia(untouched).favorite);assertTrue(((ViewerButton.Glyph)heart.icon).selected);
            heart.performClick();settle();assertFalse(f.db.getMedia(f.first).favorite);assertFalse(f.db.getMedia(f.second).favorite);assertTrue(f.db.getMedia(untouched).favorite);
            assertTrue(MetadataSave.rows(f.c,0,100).stream().anyMatch(item->item.id==f.second));
        }
    }
    @Test public void restoredInfoAndDeleteOpenTheirOwnDialogsAndSavingLivesInMore()throws Exception{
        try(var host=Robolectric.buildActivity(ViewerActivity.class,new Intent(f.c,ViewerActivity.class).putExtra("ids",new long[]{f.first})).setup()){
            settle();ViewerActivity viewer=host.get();viewer.findViewById(R.id.btnInfo).performClick();settle();AlertDialog info=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            assertNotNull(ActivitySmokeTest.text(info.getWindow().getDecorView(),viewer.getString(R.string.details_tab_basic)));info.getButton(-1).performClick();
            viewer.findViewById(R.id.btnDelete).performClick();settle();AlertDialog deletion=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();assertEquals("移入回收站",Shadows.shadowOf(deletion).getTitle());deletion.getButton(-2).performClick();assertEquals(0,f.db.mediaState(f.first));
            viewer.findViewById(R.id.btnMoreViewer).performClick();PopupMenu menu=ShadowPopupMenu.getLatestPopupMenu();assertTrue(menu.getMenu().performIdentifierAction(5,0));settle();AlertDialog save=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();assertEquals("保存元数据",Shadows.shadowOf(save).getTitle());save.getButton(-2).performClick();
        }
    }
    @Test public void changingSelectionCannotApplyAnOldFavoriteIconToTheNewSelection()throws Exception{
        List<Long> selection=new ArrayList<>(List.of(f.first,f.second));f.db.setFavorite(f.second,true);
        try(var host=Robolectric.buildActivity(Activity.class).setup()){
            LinearLayout row=SelectionUi.bar(host.get(),()->selection,LibraryQuery::new,()->{});host.get().setContentView(row);SelectionUi.enabled(row,true);
            f.db.setFavorite(f.second,false);selection.clear();selection.add(f.second);SelectionUi.enabled(row,true);settle();
            ViewerButton heart=row.findViewById(R.id.btnFav);assertFalse(((ViewerButton.Glyph)heart.icon).selected);assertEquals("收藏所选图片",heart.getContentDescription());
            selection.clear();SelectionUi.enabled(row,false);for(int n=0;n<row.getChildCount();n++)assertFalse(row.getChildAt(n).isEnabled());
        }
    }
    @Test public void readOnlyModelPreviewKeepsEditingAndFavoriteActionsHiddenAndInert()throws Exception{
        boolean favorite=f.db.getMedia(f.first).favorite;
        try(var host=Robolectric.buildActivity(ViewerActivity.class,new Intent(f.c,ViewerActivity.class).putExtra("ids",new long[]{f.first}).putExtra("readOnlyReview",true)).setup()){
            settle();ViewerActivity viewer=host.get();assertEquals(View.GONE,viewer.findViewById(R.id.viewerActionBar).getVisibility());assertEquals(View.GONE,viewer.findViewById(R.id.btnMoreViewer).getVisibility());
            viewer.findViewById(R.id.btnFav).performClick();viewer.findViewById(R.id.btnDelete).performClick();assertEquals(favorite,f.db.getMedia(f.first).favorite);
        }
    }
    @Test @Config(sdk=34) @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void viewerFilledStarUsesTheThumbnailRatingColor() {
        ThumbnailRating rating=new ThumbnailRating(f.c,null);
        ViewerButton.Glyph viewerStar=new ViewerButton.Glyph("quickStar",true);
        android.graphics.Bitmap thumbnail=android.graphics.Bitmap.createBitmap(24,24,android.graphics.Bitmap.Config.ARGB_8888);
        android.graphics.Bitmap viewer=android.graphics.Bitmap.createBitmap(24,24,android.graphics.Bitmap.Config.ARGB_8888);
        try {
            rating.star.setBounds(0,0,24,24);
            rating.star.draw(new android.graphics.Canvas(thumbnail));
            viewerStar.setBounds(0,0,24,24);
            viewerStar.draw(new android.graphics.Canvas(viewer));
            assertEquals(0xffe9a530,thumbnail.getPixel(12,12));
            assertEquals(thumbnail.getPixel(12,12),viewer.getPixel(12,12));
        } finally {
            thumbnail.recycle();
            viewer.recycle();
        }
    }
}
