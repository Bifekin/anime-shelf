package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.graphics.*;
import android.graphics.drawable.ColorDrawable;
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
public class Feedback48Test {
 MediaBrowseTest f;
 @Before public void setup()throws Exception{f=new MediaBrowseTest();f.setup();f.db.getWritableDatabase().execSQL("UPDATE media SET path=?,name=? WHERE id=?",new Object[]{"/storage/emulated/0/Pictures/游戏记录/较长的相册目录/Screenshot_20261101_这是需要完整换行显示的图片文件名_123456.jpg","Screenshot_20261101_123456.jpg",f.first});}
 void draw(Activity a,String name,int w,int h)throws Exception{SettingsLayoutTest.settle();View root=((ViewGroup)a.findViewById(android.R.id.content)).getChildAt(0);GalleryInteractionTest.layout(root,w,h);SettingsLayoutTest.settle();GalleryInteractionTest.layout(root,w,h);Bitmap b=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);root.draw(new Canvas(b));File dir=new File("build/reports/feedback48-previews");dir.mkdirs();try(FileOutputStream out=new FileOutputStream(new File(dir,name+".png"))){b.compress(Bitmap.CompressFormat.PNG,100,out);}b.recycle();}
 ActivityController<ViewerActivity> viewer(){return Robolectric.buildActivity(ViewerActivity.class,new Intent(f.c,ViewerActivity.class).putExtra("ids",new long[]{f.first})).setup();}
 @Test public void viewerActionsPopupRatingAndFullPathAreConsistent()throws Exception{try(ActivityController<ViewerActivity> h=viewer()){ViewerActivity a=h.get();draw(a,"viewer-phone",360,800);LinearLayout actions=a.findViewById(R.id.viewerActionBar);int[] expected={R.id.btnDelete,R.id.btnInfo,R.id.btnTag,R.id.btnRating,R.id.btnFav};assertEquals(5,actions.getChildCount());for(int n=0;n<5;n++){assertEquals(expected[n],actions.getChildAt(n).getId());assertEquals(52,actions.getChildAt(n).getWidth());}TextView path=a.findViewById(R.id.viewerFilename);assertTrue(path.getLineCount()>1);for(int n=0;n<path.getLineCount();n++)assertEquals(0,path.getLayout().getEllipsisCount(n));
  a.more();PopupMenu more=org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu();assertNotNull(more.getMenu().findItem(5));assertNull(more.getMenu().findItem(8));assertEquals("分享",more.getMenu().findItem(10).getTitle());assertNull(more.getMenu().findItem(11));more.dismiss();
  a.findViewById(R.id.btnRating).performClick();PopupMenu ratings=org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu();assertEquals(6,ratings.getMenu().size());assertEquals("清除评级",ratings.getMenu().getItem(0).getTitle());ratings.getMenu().performIdentifierAction(3,0);ViewerRenderingTest.ratingWritten();assertEquals(3,f.db.getMedia(f.first).rating);draw(a,"viewer-rated",360,800);
  a.findViewById(R.id.btnRating).performClick();ratings=org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu();ratings.getMenu().performIdentifierAction(0,0);ViewerRenderingTest.ratingWritten();assertEquals(0,f.db.getMedia(f.first).rating);draw(a,"viewer-unrated",360,800);
  a.more();org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu().getMenu().performIdentifierAction(5,0);SettingsLayoutTest.settle();AlertDialog confirm=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();assertTrue(Shadows.shadowOf(confirm).getTitle().toString().contains("保存元数据"));confirm.getButton(-2).performClick();draw(a,"viewer-landscape",800,360);assertTrue(a.findViewById(R.id.viewerBottom).getTop()>=a.findViewById(R.id.viewerToolbar).getBottom());
 }}
 @Test public void starBackgroundAndRatingHomeColorAreCorrect()throws Exception{try(ActivityController<Activity> h=Robolectric.buildActivity(Activity.class).setup()){Activity a=h.get();MediaAdapter adapter=new MediaAdapter(a);adapter.setItems(java.util.Collections.singletonList(f.db.getMedia(f.first)));View tile=adapter.getView(0,null,new GridView(a));assertEquals(Color.TRANSPARENT,((ColorDrawable)tile.findViewById(R.id.badgeRating).getBackground()).getColor());assertEquals(0x99000000,((ColorDrawable)tile.findViewById(R.id.mediaFilename).getBackground()).getColor());}
  try(ActivityController<MainActivity> h=Robolectric.buildActivity(MainActivity.class,new Intent(f.c,MainActivity.class).putExtra("section",5)).setup()){SettingsLayoutTest.settle();RatingBrowser r=(RatingBrowser)f.field(h.get(),"ratingBrowser");for(int n=0;n<r.rows.size();n++){CoverCards.Holder holder=(CoverCards.Holder)r.adapter.getView(n,null,r).getTag();assertEquals(Color.WHITE,holder.name.getCurrentTextColor());}draw(h.get(),"rating-home",360,800);}
 }
}
