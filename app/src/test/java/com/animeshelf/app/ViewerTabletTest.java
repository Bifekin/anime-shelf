package com.animeshelf.app;
import android.app.AlertDialog;
import android.content.*;
import android.os.Bundle;
import android.view.*;
import android.widget.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk=34,qualifiers="sw600dp-w736dp-h1120dp-mdpi") @GraphicsMode(GraphicsMode.Mode.LEGACY)
public class ViewerTabletTest {
    Context context;AppDatabase db;long[] ids;
    @Before public void setup()throws Exception{new ActivitySmokeTest().setup();context=RuntimeEnvironment.getApplication();db=AppDatabase.get(context);ids=new long[32];for(int n=0;n<ids.length;n++){Models.MediaItem m=new Models.MediaItem();m.name="tablet-"+n+".jpg";m.uri="content://tablet/"+n;m.path="/test/tablet-"+n+".jpg";m.width=1200;m.height=1800;m.size=600000;ids[n]=db.upsertMedia(m);}db.addTagToMedia(ids[12],"测试标签","MANUAL",1);}
    ActivityController<ViewerActivity> open(){return Robolectric.buildActivity(ViewerActivity.class,new Intent(context,ViewerActivity.class).putExtra("ids",ids).putExtra("index",12)).setup();}
    @Test public void versionStripIsCreatedOnlyAfterOpeningTheFirstStack() throws Exception {
        LibraryQuery query = new LibraryQuery();
        new StackRepository(db).group(java.util.List.of(ids[14], ids[15]), query);
        Intent intent = new Intent(context, ViewerActivity.class)
                .putExtra("ids", ids).putExtra("index", 12).putExtra("query", query.json());
        try (var host = Robolectric.buildActivity(ViewerActivity.class, intent).setup()) {
            var viewer = host.get();
            LinearLayout bottom = viewer.findViewById(R.id.viewerBottom);
            int normalChildren = bottom.getChildCount();
            assertNull(org.robolectric.util.ReflectionHelpers.getField(viewer, "stackStrip"));
            viewer.showControls(false);
            viewer.jumpTo(15);
            assertEquals(normalChildren + 1, bottom.getChildCount());
            assertEquals(View.GONE, bottom.getChildAt(normalChildren - 1).getVisibility());
            viewer.jumpTo(12);
            viewer.jumpTo(14);
            assertEquals(normalChildren + 1, bottom.getChildCount());
        }
    }

    @Test public void tabletToolbarAndCompactPanelsKeepFullTouchTargets() throws Exception {
        try (ActivityController<ViewerActivity> c = open()) {
            ViewerActivity a = c.get();
            GalleryInteractionTest.layout(a.findViewById(android.R.id.content), 736, 1120);
            LinearLayout actions = a.findViewById(R.id.viewerActionBar);
            assertEquals(5, actions.getChildCount());
            for (int n = 0; n < 5; n++) {
                assertTrue(actions.getChildAt(n) instanceof ViewerButton);
                assertTrue(actions.getChildAt(n).getWidth() >= 48);
                assertTrue(actions.getChildAt(n).getHeight() >= 48);
            }
            assertNotNull(a.findViewById(R.id.btnTag));
            assertEquals(5, ((LinearLayout) a.findViewById(R.id.viewerToolbar)).getChildCount());
            a.more();
            PopupMenu menu = org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu();
            Menu items = menu.getMenu();
            assertEquals(BuildConfig.IMAGE_SEARCH ? 15 : 14, items.size());
            assertEquals(BuildConfig.IMAGE_SEARCH, items.findItem(14) != null);
            assertEquals("旋转与翻转", items.findItem(18).getTitle());
            assertEquals("裁剪", items.findItem(3).getTitle());
            assertEquals("隐藏此图片", items.findItem(16).getTitle());
            assertNotNull(items.findItem(5));
            assertNull(items.findItem(8));
            assertEquals("分享", items.findItem(10).getTitle());
            assertNull(items.findItem(11));
            assertNull(items.findItem(7));
            menu.dismiss();

            LibraryQuery tagQuery = new LibraryQuery();
            tagQuery.mode = "tag";
            tagQuery.id = db.getTagsForMedia(ids[12]).get(0).id;
            a.getIntent().putExtra("query", tagQuery.json());
            a.more();
            menu = org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu();
            assertEquals("设为当前标签缩略图", menu.getMenu().findItem(7).getTitle());
            assertTrue(menu.getMenu().findItem(7).isEnabled());
            menu.getMenu().performIdentifierAction(2, 0);
            SettingsLayoutTest.settle();
            assertNull(Shadows.shadowOf(a).getNextStartedActivity());
            var dialog = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(Shadows.shadowOf(dialog).getTitle().toString().contains("重命名"));
            assertTrue(((TextView) a.findViewById(R.id.viewerFilename)).getText().toString().contains("tablet-12"));
            assertTrue(((TextView) a.findViewById(R.id.viewerSpecs)).getText().toString().contains("1200 × 1800"));
            assertEquals("测试标签", ((TextView) a.findViewById(R.id.viewerTags)).getText().toString());
        }
    }
    @Test public void quickRatingAndFavoriteRemainManualMetadataChanges(){try(ActivityController<ViewerActivity> c=open()){ViewerActivity a=c.get();LinearLayout quick=a.findViewById(R.id.viewerQuickRating);quick.getChildAt(3).performClick();assertEquals(4,db.getMedia(ids[12]).rating);quick.getChildAt(5).performClick();assertTrue(db.getMedia(ids[12]).favorite);assertTrue(MetadataSave.rows(context,0,100).stream().anyMatch(row->row.id==ids[12]));quick.getChildAt(3).performClick();assertEquals(0,db.getMedia(ids[12]).rating);}}
    @Test public void panelOptionsAndFilmstripSurviveReopening(){
        context.getSharedPreferences("viewer",0).edit().putBoolean("filmstrip",true).putBoolean("filename",false)
                .putBoolean("resolution",false).putBoolean("size",false).putBoolean("megapixels",false).commit();
        try(ActivityController<ViewerActivity> c=open()){
            ViewerActivity a=c.get();
            assertEquals(View.GONE,a.findViewById(R.id.viewerFilename).getVisibility());
            assertEquals(View.GONE,a.findViewById(R.id.viewerSpecs).getVisibility());
            ViewerFilmstrip strip=a.findViewById(R.id.viewerFilmstrip);
            assertEquals(View.VISIBLE,strip.getVisibility());
            assertEquals(ids.length,strip.getAdapter().getItemCount());
            a.showControls(false);
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(300));
            assertTrue(SlideChrome.visible(a.findViewById(R.id.viewerBottom)));
            assertFalse(SlideChrome.visible(a.findViewById(R.id.viewerActionBar)));
            assertFalse(SlideChrome.visible(a.findViewById(R.id.viewerToolbar)));
            a.showControls(true);
            a.findViewById(R.id.btnViewerPanel).performClick();
            AlertDialog dialog=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            assertEquals(10,dialog.getListView().getCount());
            dialog.getButton(-3).performClick();
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            assertEquals(View.VISIBLE,a.findViewById(R.id.viewerFilename).getVisibility());
            assertEquals(View.GONE,strip.getVisibility());
        }
        try(ActivityController<ViewerActivity> c=open()){
            assertEquals(View.VISIBLE,c.get().findViewById(R.id.viewerFilename).getVisibility());
            assertEquals(View.GONE,c.get().findViewById(R.id.viewerFilmstrip).getVisibility());
        }
    }
    private static AlertDialog panel(ViewerActivity viewer){
        viewer.findViewById(R.id.btnViewerPanel).performClick();
        AlertDialog dialog=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
        GalleryInteractionTest.layout(dialog.getWindow().getDecorView(),736,1120);
        return dialog;
    }

    private static void toggleStackOption(ViewerActivity viewer,int action){
        AlertDialog dialog=panel(viewer);
        ListView list=dialog.getListView();
        assertEquals("堆叠缩略图条",list.getItemAtPosition(8));
        assertTrue(list.isItemChecked(8));
        list.performItemClick(null,8,list.getItemIdAtPosition(8));
        dialog.getButton(action).performClick();
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
    }

    @Test public void stackPanelIsIndependentOfFilmstripAndRestoresAfterReopening() throws Exception {
        var query=new LibraryQuery();
        new StackRepository(db).group(java.util.List.of(ids[14],ids[15]),query);
        var prefs=context.getSharedPreferences("viewer",0);
        prefs.edit().putBoolean("filmstrip",true).putBoolean("arrows",true).apply();
        var intent=new Intent(context,ViewerActivity.class)
                .putExtra("ids",ids).putExtra("index",14).putExtra("query",query.json());
        try(var host=Robolectric.buildActivity(ViewerActivity.class,intent).setup().visible()){
            var viewer=host.get();
            ActionBarsTest.settle();
            var root=viewer.findViewById(android.R.id.content);
            GalleryInteractionTest.layout(root,736,1120);
            View stack=viewer.findViewById(R.id.viewerStackStrip);
            assertEquals(View.VISIBLE,stack.getVisibility());
            int bottomHeight=viewer.findViewById(R.id.viewerBottom).getHeight();
            int rowHeight=stack.getHeight();
            assertTrue(rowHeight>0);
            toggleStackOption(viewer,AlertDialog.BUTTON_NEGATIVE);
            assertEquals(View.VISIBLE,stack.getVisibility());
            toggleStackOption(viewer,AlertDialog.BUTTON_POSITIVE);
            GalleryInteractionTest.layout(root,736,1120);
            assertEquals(View.GONE,stack.getVisibility());
            assertEquals(bottomHeight-rowHeight,viewer.findViewById(R.id.viewerBottom).getHeight());
            assertEquals(View.VISIBLE,viewer.findViewById(R.id.viewerFilmstrip).getVisibility());
            assertEquals(View.VISIBLE,viewer.findViewById(R.id.btnNext).getVisibility());
            assertFalse(prefs.getBoolean("stackStrip",true));
            viewer.jumpTo(12);
            viewer.jumpTo(15);
            viewer.showControls(false);
            viewer.showControls(true);
            ActionBarsTest.settle();
            assertEquals(View.GONE,stack.getVisibility());
        }
        try(var host=Robolectric.buildActivity(ViewerActivity.class,intent).setup().visible()){
            var viewer=host.get();
            ActionBarsTest.settle();
            View stack=viewer.findViewById(R.id.viewerStackStrip);
            assertEquals(View.GONE,stack.getVisibility());
            var dialog=panel(viewer);
            assertFalse(dialog.getListView().isItemChecked(8));
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).performClick();
            ActionBarsTest.settle();
            assertFalse(prefs.contains("stackStrip"));
            assertEquals(View.VISIBLE,stack.getVisibility());
            assertEquals(View.GONE,viewer.findViewById(R.id.viewerFilmstrip).getVisibility());
        }
    }

    @Test public void viewerRecallsTheLastUserSelectedChrome(){
        try(var host=open()){
            ViewerActivity viewer=host.get();
            PhotoPager pager=viewer.findViewById(R.id.photoPager);
            pager.image.performClick();
            assertFalse(SlideChrome.visible(viewer.findViewById(R.id.viewerToolbar)));
            assertEquals(View.VISIBLE,viewer.findViewById(R.id.viewerInformation).getVisibility());
        }
        try(var host=open()){
            ViewerActivity viewer=host.get();
            assertFalse(SlideChrome.visible(viewer.findViewById(R.id.viewerToolbar)));
            assertEquals(View.VISIBLE,viewer.findViewById(R.id.viewerQuickRating).getVisibility());
            PhotoPager pager=viewer.findViewById(R.id.photoPager);
            pager.image.performLongClick();
        }
        try(var host=open()){
            ViewerActivity viewer=host.get();
            assertFalse(SlideChrome.visible(viewer.findViewById(R.id.viewerToolbar)));
            assertEquals(View.GONE,viewer.findViewById(R.id.viewerInformation).getVisibility());
            PhotoPager pager=viewer.findViewById(R.id.photoPager);
            pager.image.performClick();
        }
        try(var host=open()){
            ViewerActivity viewer=host.get();
            assertTrue(SlideChrome.visible(viewer.findViewById(R.id.viewerToolbar)));
            assertEquals(View.GONE,viewer.findViewById(R.id.viewerInformation).getVisibility());
        }
    }
    @Test public void filmstripScrollsToBothEndsAndOpensNewlyRevealedThumbnails(){
        context.getSharedPreferences("viewer",0).edit().putBoolean("filmstrip",true).commit();
        try(ActivityController<ViewerActivity> c=open().visible()){
            ViewerActivity a=c.get();
            View content=a.findViewById(android.R.id.content);
            ViewerFilmstrip strip=a.findViewById(R.id.viewerFilmstrip);
            GalleryInteractionTest.layout(content,736,1120);
            TextView counter=a.findViewById(R.id.counter);
            assertEquals("13 / 32",counter.getText());
            assertTrue(strip.findViewHolderForAdapterPosition(12).itemView.isSelected());
            assertNull(strip.findViewHolderForAdapterPosition(0));
            assertNull(strip.findViewHolderForAdapterPosition(31));
            assertTrue(strip.getChildCount()<ids.length);

            var layout=(androidx.recyclerview.widget.LinearLayoutManager)strip.getLayoutManager();
            int startingPosition=layout.findFirstVisibleItemPosition();
            long down=android.os.SystemClock.uptimeMillis();
            float y=strip.getHeight()/2f;
            GalleryInteractionTest.touch(strip,MotionEvent.ACTION_DOWN,600,y,down);
            GalleryInteractionTest.touch(strip,MotionEvent.ACTION_MOVE,460,y,down);
            GalleryInteractionTest.touch(strip,MotionEvent.ACTION_MOVE,120,y,down);
            GalleryInteractionTest.touch(strip,MotionEvent.ACTION_CANCEL,120,y,down);
            assertTrue(layout.findFirstVisibleItemPosition()>startingPosition);
            for(int n=0;n<4;n++)strip.scrollBy(strip.getWidth()/2,0);
            assertFalse(strip.canScrollHorizontally(1));
            View last=strip.findViewHolderForAdapterPosition(31).itemView;
            assertTrue(last.getContentDescription().toString().contains("tablet-31.jpg"));
            assertFalse(last.isSelected());
            assertEquals("13 / 32",counter.getText());

            for(int n=0;n<6;n++)strip.scrollBy(-strip.getWidth()/2,0);
            assertFalse(strip.canScrollHorizontally(-1));
            View first=strip.findViewHolderForAdapterPosition(0).itemView;
            assertTrue(first.getContentDescription().toString().contains("tablet-0.jpg"));
            assertEquals("13 / 32",counter.getText());
            assertTrue(first.performClick());
            GalleryInteractionTest.layout(content,736,1120);
            assertEquals("1 / 32",counter.getText());
            assertTrue(strip.findViewHolderForAdapterPosition(0).itemView.isSelected());
            assertTrue(strip.canScrollHorizontally(1));
        }
    }
    @Test @Config(qualifiers="sw600dp-w1120dp-h736dp-land-mdpi") public void landscapeKeepsControlsAndInformationInsideTheScreen(){try(ActivityController<ViewerActivity> c=open()){ViewerActivity a=c.get();GalleryInteractionTest.layout(a.findViewById(android.R.id.content),1120,736);View bottom=a.findViewById(R.id.viewerBottom),toolbar=a.findViewById(R.id.viewerToolbar);assertTrue(bottom.getTop()>=toolbar.getBottom());assertTrue(bottom.getBottom()<=736);assertEquals(1120,a.findViewById(R.id.viewerActionBar).getWidth());}}
    @Test @Config(qualifiers="w360dp-h800dp-mdpi") public void phoneKeepsEightCompactButtonsAndAReadableToolbar(){try(ActivityController<ViewerActivity> c=open()){ViewerActivity a=c.get();GalleryInteractionTest.layout(a.findViewById(android.R.id.content),360,800);LinearLayout actions=a.findViewById(R.id.viewerActionBar);assertEquals(5,actions.getChildCount());assertEquals(360,actions.getWidth());for(int n=0;n<5;n++){assertTrue(actions.getChildAt(n).getWidth()>=40);assertTrue(actions.getChildAt(n).getHeight()>=48);}assertEquals(5,((LinearLayout)a.findViewById(R.id.viewerToolbar)).getChildCount());assertTrue(a.findViewById(R.id.title).getWidth()>=90);}}
    @Test @Config(qualifiers="w320dp-h640dp-mdpi") public void narrowPhoneKeepsEveryActionWithoutHorizontalClipping(){try(ActivityController<ViewerActivity> c=open()){ViewerActivity a=c.get();GalleryInteractionTest.layout(a.findViewById(android.R.id.content),320,640);LinearLayout actions=a.findViewById(R.id.viewerActionBar);assertEquals(320,actions.getWidth());assertEquals(5,actions.getChildCount());assertEquals(320,actions.getChildAt(4).getRight());assertTrue(a.findViewById(R.id.viewerBottom).getTop()>=a.findViewById(R.id.viewerToolbar).getBottom());}}
}
