package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.view.*;
import android.widget.*;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import org.robolectric.shadows.ShadowAlertDialog;
import static org.junit.Assert.*;
@RunWith(RobolectricTestRunner.class) @Config(sdk={29,34},qualifiers="w360dp-h800dp-mdpi") @GraphicsMode(GraphicsMode.Mode.LEGACY)
public class Feedback53Test {
 @Test public void customTagOrderIsScopedAndPinningWins()throws Exception{
  MediaBrowseTest f=new MediaBrowseTest();f.setup();
  long a=f.db.createTag("A标签"),b=f.db.createTag("B标签");
  f.db.addTagToMedia(f.first,a,"MANUAL",1);f.db.addTagToMedia(f.first,b,"MANUAL",1);
  long group=new TagGroups(f.db).create("排序组");
  new TagGroups(f.db).add(group,a);new TagGroups(f.db).add(group,b);
  Map<Long,String> keys=new HashMap<>();keys.put(a,Long.toString(a));keys.put(b,Long.toString(b));
  CategoryOrderEditor.save(f.db,"tag",group,Arrays.asList(b,a),keys);
  CategoryOrderEditor.save(f.db,"tag",TagGroups.ALL,Arrays.asList(a,b),keys);
  assertEquals(b,TagCatalog.load(f.db,group,"","custom",true,false).get(0).id);
  assertEquals(a,TagCatalog.load(f.db,TagGroups.ALL,"","custom",true,false).get(0).id);
  CategoryOrderEditor.pinTags(f.db,Collections.singletonList(a),true);
  assertEquals(a,TagCatalog.load(f.db,group,"","custom",true,false).get(0).id);
 }
 @Test public void firstThumbnailHandleSwapsAtNeighborMidpoint()throws Exception{
  MediaBrowseTest f=new MediaBrowseTest();f.setup();
  try(ActivityController<CustomOrderActivity> h=Robolectric.buildActivity(CustomOrderActivity.class).setup()){
   CustomOrderActivity activity=h.get();SettingsLayoutTest.settle();
   GalleryInteractionTest.layout(activity.getWindow().getDecorView(),360,800);
   GridView grid=activity.grid;
   long first=activity.draft.order.get(0),second=activity.draft.order.get(1);
   ViewGroup firstCell=(ViewGroup)grid.getChildAt(0);
   tap(grid,firstCell);
   assertEquals(Collections.singleton(first),activity.draft.selected);
   assertEquals(View.VISIBLE,activity.adapter.getView(0,null,grid).findViewById(R.id.selectionOverlay).getVisibility());
   tap(grid,firstCell);
   assertTrue(activity.draft.selected.isEmpty());
   View handle=firstCell.findViewById(R.id.orderHandle),next=grid.getChildAt(1);
   float y=firstCell.getTop()+handle.getTop()+handle.getHeight()/2f;
   touch(grid,MotionEvent.ACTION_DOWN,firstCell.getLeft()+handle.getLeft()+handle.getWidth()/2f,y);
   assertTrue(activity.dragging);
   touch(grid,MotionEvent.ACTION_MOVE,next.getLeft()+next.getWidth()*.25f,y);
   assertEquals(Long.valueOf(first),activity.draft.order.get(0));
   touch(grid,MotionEvent.ACTION_MOVE,next.getLeft()+next.getWidth()*.65f,y);
   assertEquals(Arrays.asList(second,first),activity.draft.order);
   touch(grid,MotionEvent.ACTION_UP,next.getLeft()+next.getWidth()*.65f,y);
   assertFalse(activity.dragging);assertTrue(activity.draft.dirty);
   assertTrue(activity.draft.selected.isEmpty());
   GalleryInteractionTest.layout(activity.getWindow().getDecorView(),360,800);
   tap(grid,grid.getChildAt(0));
   assertEquals(Collections.singleton(second),activity.draft.selected);
   tap(grid,grid.getChildAt(0));
   assertTrue(activity.draft.selected.isEmpty());
  }
 }
 private void tap(GridView grid,View cell){
  float x=cell.getLeft()+cell.getWidth()/2f,y=cell.getTop()+cell.getHeight()*.7f;
  touch(grid,MotionEvent.ACTION_DOWN,x,y);touch(grid,MotionEvent.ACTION_UP,x,y);
 }
 @Test public void editorAndGalleryScaleTheSameBadgesAndRating()throws Exception{
  MediaBrowseTest f=new MediaBrowseTest();f.setup();
  f.db.setRating(f.first,5);f.db.setFavorite(f.first,true);
  try(ActivityController<CustomOrderActivity> host=Robolectric.buildActivity(CustomOrderActivity.class).setup()){
   CustomOrderActivity activity=host.get();SettingsLayoutTest.settle();
   GridView grid=activity.grid;
   View root=activity.getWindow().getDecorView();
   grid.setNumColumns(2);GalleryInteractionTest.layout(root,360,800);
   int position=activity.visible.indexOf(f.first);
   View wide=activity.adapter.getView(position,null,grid);
   int badge=wide.findViewById(R.id.badgeFav).getLayoutParams().width;
   int rating=wide.findViewById(R.id.badgeRating).getLayoutParams().height;
   int handle=wide.findViewById(R.id.orderHandle).getLayoutParams().width;
   assertEquals(View.VISIBLE,wide.findViewById(R.id.badgeRating).getVisibility());
   assertEquals(View.VISIBLE,wide.findViewById(R.id.badgeFav).getVisibility());
   grid.setNumColumns(6);GalleryInteractionTest.layout(root,360,800);
   Models.MediaItem item=activity.media.get(f.first);
   item.hasTags=true;item.metadataPending=true;item.offline=true;
   View narrow=activity.adapter.getView(position,wide,grid);
   assertTrue(narrow.findViewById(R.id.badgeFav).getLayoutParams().width<badge);
   assertTrue(narrow.findViewById(R.id.badgeRating).getLayoutParams().height<rating);
   assertTrue(narrow.findViewById(R.id.orderHandle).getLayoutParams().width<handle);
   FrameLayout.LayoutParams handleBounds=(FrameLayout.LayoutParams)narrow.findViewById(R.id.orderHandle).getLayoutParams();
   FrameLayout.LayoutParams badgeBounds=(FrameLayout.LayoutParams)narrow.findViewById(R.id.badgeStateRow).getLayoutParams();
   assertTrue(handleBounds.getMarginStart()>=badgeBounds.leftMargin+4*narrow.findViewById(R.id.badgeFav).getLayoutParams().width);
   MediaAdapter gallery=new MediaAdapter(activity);
   gallery.setItems(Collections.singletonList(item));
   View ordinary=gallery.getView(0,null,grid);
   for(int id:new int[]{R.id.badgeFav,R.id.badgeTags,R.id.badgeMetadataPending,R.id.badgeOffline,R.id.badgeRating})
    assertEquals(narrow.findViewById(id).getLayoutParams().height,ordinary.findViewById(id).getLayoutParams().height);
  }
 }
 private void touch(GridView grid,int action,float x,float y){
  MotionEvent event=MotionEvent.obtain(1,2,action,x,y,0);
  try{grid.dispatchTouchEvent(event);}finally{event.recycle();}
 }
 @Test public void discontiguousSelectionMovesAsStableBlockAndCancelledDragRestoresOrder(){OrderDraft d=new OrderDraft(Arrays.asList(1L,2L,3L,4L,5L,6L));d.toggle(5);d.toggle(2);d.begin(5);assertEquals(Arrays.asList(1L,2L,5L,3L,4L,6L),d.order);d.place(6L,true);assertEquals(Arrays.asList(1L,3L,4L,6L,2L,5L),d.order);d.end(false);assertEquals(Arrays.asList(1L,2L,3L,4L,5L,6L),d.order);assertFalse(d.dirty);d.begin(2);d.place(6L,true);d.end(true);assertEquals(Arrays.asList(1L,3L,4L,6L,2L,5L),d.order);assertTrue(d.dirty);}
 @Test public void largeSelectionKeepsExactlyTheSameMembers(){List<Long> ids=new ArrayList<>();for(long n=0;n<20000;n++)ids.add(n);OrderDraft d=new OrderDraft(ids);for(long n=0;n<20000;n+=2)d.toggle(n);d.begin(0);d.place(19999L,true);d.end(true);assertEquals(20000,d.order.size());assertEquals(20000,new HashSet<>(d.order).size());assertEquals(Long.valueOf(0),d.order.get(10000));assertEquals(Long.valueOf(19998),d.order.get(19999));}
 @Test public void editorDraftRotationResetCancelAndSaveAreDistinct()throws Exception{MediaBrowseTest f=new MediaBrowseTest();f.setup();LibraryQuery q=new LibraryQuery();try(ActivityController<CustomOrderActivity> h=Robolectric.buildActivity(CustomOrderActivity.class,new Intent(f.c,CustomOrderActivity.class).putExtra("query",q.json())).setup()){CustomOrderActivity a=h.get();SettingsLayoutTest.settle();assertFalse(CustomOrder.exists(f.db,q));List<Long> initial=new ArrayList<>(a.draft.order);a.draft.begin(initial.get(0));a.draft.place(null,false);a.draft.end(true);List<Long> changed=new ArrayList<>(a.draft.order);h.recreate();a=h.get();SettingsLayoutTest.settle();assertEquals("draft survives recreation / reset cancellation",changed,a.draft.order);assertTrue(a.draft.dirty);assertFalse(CustomOrder.exists(f.db,q));a.reset();ShadowAlertDialog.getLatestAlertDialog().getButton(-2).performClick();assertEquals("draft survives recreation / reset cancellation",changed,a.draft.order);a.reset();ShadowAlertDialog.getLatestAlertDialog().getButton(-1).performClick();SettingsLayoutTest.settle();assertEquals("reset uses modified defaults",a.defaults,a.draft.order);a.save();SettingsLayoutTest.settle();assertTrue(a.isFinishing());assertTrue(CustomOrder.exists(f.db,q));assertEquals("custom",f.c.getSharedPreferences("display",0).getString("sort",""));}}
 @Test public void breadcrumbKeepsDeepTrailAndJumpsToActualAncestor()throws Exception{MediaBrowseTest f=new MediaBrowseTest();f.setup();try(ActivityController<GalleryActivity> h=Robolectric.buildActivity(GalleryActivity.class,new Intent(f.c,GalleryActivity.class).putExtra("mode","folder").putExtra("folderPath","primary|Pictures/Anime/Sub").putExtra("disableCategoryCover",true)).setup()){GalleryActivity a=h.get();assertNotNull(a.breadcrumb);a.breadcrumb.bar.getChildAt(1).performClick();assertEquals("primary|Pictures",a.getIntent().getStringExtra("folderPath"));assertEquals(4,a.breadcrumb.trail.size());assertEquals(android.graphics.Color.WHITE,((TextView)a.breadcrumb.bar.getChildAt(1)).getCurrentTextColor());h.recreate();assertEquals(4,h.get().breadcrumb.trail.size());}}
 @Test public void dateSortingAndGroupingUseLastModifiedRatherThanAdded()throws Exception{MediaBrowseTest f=new MediaBrowseTest();f.setup();f.db.getWritableDatabase().execSQL("UPDATE media SET date_modified=100000,date_added=900000 WHERE id=?",new Object[]{f.first});f.db.getWritableDatabase().execSQL("UPDATE media SET date_modified=900000,date_added=100000 WHERE id=?",new Object[]{f.second});LibraryQuery q=new LibraryQuery();assertEquals(Long.valueOf(f.second),q.ids(f.db).get(0));Models.MediaItem m=f.db.getMedia(f.first);assertEquals(m.dateModified,MediaSections.timestamp(m,"date"));}
 @Test public void normalGalleryCustomOrderEntryOpensEditorDirectly()throws Exception{MediaBrowseTest f=new MediaBrowseTest();f.setup();try(ActivityController<GalleryActivity> h=Robolectric.buildActivity(GalleryActivity.class).setup()){GalleryActivity a=h.get();f.drain((PagedGrid)f.field(a,"pager"));a.findViewById(R.id.btnSelect).performClick();android.widget.PopupMenu menu=org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu();menu.getMenu().performIdentifierAction(2,0);assertEquals(CustomOrderActivity.class.getName(),Shadows.shadowOf(a).getNextStartedActivity().getComponent().getClassName());}}

}
