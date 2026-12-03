package com.animeshelf.app;

import android.app.*;
import android.graphics.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import org.robolectric.shadows.ShadowPopupMenu;
import static org.junit.Assert.*;
import static com.animeshelf.app.AssistReviewTest.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk={29,34},qualifiers="w393dp-h852dp-night")
public class AssistNavigationTest {
    AssistReviewTest f;
    @Before public void setup()throws Exception{f=new AssistReviewTest();f.setup();}
    @After public void stop(){f.stop();}
    static MenuItem item(Menu menu,String title){for(int n=0;n<menu.size();n++){MenuItem row=menu.getItem(n);if(title.contentEquals(row.getTitle()))return row;}throw new AssertionError("Missing menu item "+title);}
    static void popup(String title){PopupMenu popup=ShadowPopupMenu.getLatestPopupMenu();MenuItem item=item(popup.getMenu(),title);assertTrue(popup.getMenu().performIdentifierAction(item.getItemId(),0));settle();}
    static ListView list(AlertDialog dialog){return child(dialog.getWindow().getDecorView(),ListView.class);}
    static void visible(AlertDialog dialog){assertEquals(View.VISIBLE,dialog.getWindow().getDecorView().getVisibility());}
    private void ignoreLocal(ListView rows){row(rows,"发现新特征");row(rows,"和服 · ");action("忽略标签");popup("本次忽略");}
    @Test public void expandingAnInlineGroupKeepsItsPositionAndNeutralHeading()throws Exception{
        f.db.createTag("蓝天");f.image("a","blue_sky=240","kimono=240");
        try(var host=f.open()){
            AssistActivity activity=host.get();
            View root=activity.findViewById(android.R.id.content);
            GalleryInteractionTest.layout(root,393,480);
            ListView rows=child(root,ListView.class);
            int position=indexOf(rows,"▸ 发现新特征");
            int top=visibleRow(rows,position).getTop();
            assertTrue(top>rows.getPaddingTop());
            row(rows,"发现新特征");
            rows.forceLayout();
            GalleryInteractionTest.layout(rows,rows.getWidth(),rows.getHeight());
            dispatchScroll(rows);
            assertEquals(position,indexOf(rows,"▾ 发现新特征"));
            TextView heading=(TextView)visibleRow(rows,position);
            assertEquals(top,heading.getTop());
            assertEquals(activity.getColor(R.color.surface2),((android.graphics.drawable.ColorDrawable)heading.getBackground()).getColor());
            assertEquals(activity.getColor(R.color.text),heading.getCurrentTextColor());
            assertEquals(View.INVISIBLE,((FrameLayout)rows.getParent()).getChildAt(1).getVisibility());
            assertTrue(indexOf(rows,"和服 · ")>position);
        }
    }
    @Test public void recommendationHeaderPinsAfterIntroductionAndCollapsesAtGroupStart()throws Exception{
        f.db.createTag("蓝天");f.image("a","blue_sky=240");
        try(var host=f.open()){
            View root=host.get().findViewById(android.R.id.content);
            GalleryInteractionTest.layout(root,393,335);
            ListView rows=child(root,ListView.class);
            assertEquals(1,rows.getHeaderViewsCount());
            assertNotNull(containing(rows.getChildAt(0),"本批"));
            int group=indexOf(rows,"▾ 推荐标签"),candidate=indexOf(rows,"蓝天 · ");
            assertTrue(candidate>group);
            assertTrue(indexOf(rows,"▸ 角色候选")>candidate);
            TextView pinned=(TextView)((FrameLayout)rows.getParent()).getChildAt(1);
            int approach=visibleRow(rows,group).getTop()-rows.getPaddingTop()-4;
            rows.scrollListBy(approach);dispatchScroll(rows);
            assertEquals(View.INVISIBLE,pinned.getVisibility());
            rows.scrollListBy(8);dispatchScroll(rows);
            assertEquals(View.VISIBLE,pinned.getVisibility());
            rows.scrollListBy(-8);dispatchScroll(rows);
            assertEquals(View.INVISIBLE,pinned.getVisibility());
            int scroll=visibleRow(rows,candidate).getTop()+4;
            rows.scrollListBy(scroll);
            assertEquals("Scrolled "+scroll+" in list height "+rows.getHeight()+" with "+rows.getChildCount()+" attached rows",
                    candidate,rows.getFirstVisiblePosition());
            dispatchScroll(rows);
            assertEquals(View.VISIBLE,pinned.getVisibility());
            assertTrue(pinned.getText().toString().startsWith("▾ 推荐标签"));
            int next=indexOf(rows,"▸ 发现新特征");
            int move=visibleRow(rows,next).getTop()-rows.getPaddingTop()-12;
            rows.scrollListBy(move);dispatchScroll(rows);
            assertTrue(pinned.getTranslationY()<rows.getPaddingTop());
            rows.scrollListBy(-move);dispatchScroll(rows);
            assertTrue(pinned.getText().toString().startsWith("▾ 推荐标签"));
            assertTrue(pinned.performClick());
            assertEquals(group,indexOf(rows,"▸ 推荐标签"));
            rows.forceLayout();
            GalleryInteractionTest.layout(rows,rows.getWidth(),rows.getHeight());
            int visibleGroup=group-rows.getFirstVisiblePosition();
            assertTrue(visibleGroup>=0&&visibleGroup<rows.getChildCount());
            TextView heading=(TextView)rows.getChildAt(visibleGroup);
            assertTrue(heading.getText().toString().startsWith("▸ 推荐标签"));
            assertNotNull(ActivitySmokeTest.text(root,"已确认标签 · 0 项"));
        }
    }
    private static View visibleRow(ListView rows,int position){
        View view=rows.getChildAt(position-rows.getFirstVisiblePosition());
        assertNotNull(view);
        return view;
    }
    private static void dispatchScroll(ListView rows){
        Shadows.shadowOf(rows).getOnScrollListener().onScroll(rows,rows.getFirstVisiblePosition(),rows.getChildCount(),rows.getCount());
    }
    @Test @Config(sdk=34,qualifiers="w320dp-h640dp-night") @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void longCharacterRowFitsAfterCollapsingPinnedArtists()throws Exception{
        f.context.getSharedPreferences("assist",0).edit().putBoolean("translateModelTags",true).apply();
        f.image("firefly","firefly_(spring_missive)_(honkai:_star_rail)=249","kantoku=254");
        for(String artist:List.of("dairi","wlop","swd3e2","abmayo","lack","tiv","toi8"))
            f.image(artist,artist+"=250");
        try(var host=f.open()){
            View root=host.get().findViewById(android.R.id.content);
            GalleryInteractionTest.layout(root,320,350);
            ListView rows=child(root,ListView.class);
            assertTrue(indexOf(rows,"▸ 角色候选")<indexOf(rows,"▸ 画师候选"));
            row(rows,"画师候选");
            layoutRows(rows);
            int artist=indexOf(rows,"▾ 画师候选");
            rows.setSelectionFromTop(artist,-8);
            layoutRows(rows);
            TextView pinned=(TextView)((FrameLayout)rows.getParent()).getChildAt(1);
            assertEquals(View.VISIBLE,pinned.getVisibility());
            assertTrue("Pinned "+pinned.getText()+" at "+rows.getFirstVisiblePosition()
                    +" when artist header is at "+artist,pinned.getText().toString().startsWith("▾ 画师候选"));
            assertTrue(pinned.performClick());
            layoutRows(rows);
            int role=indexOf(rows,"▸ 角色候选");
            assertTrue(role<indexOf(rows,"▸ 画师候选"));
            if(role<rows.getFirstVisiblePosition()){
                rows.setSelectionFromTop(role,0);
                layoutRows(rows);
            }
            visibleRow(rows,role);
            row(rows,"角色候选");
            layoutRows(rows);
            ViewGroup character=(ViewGroup)visibleRow(rows,indexOf(rows,"firefly"));
            TextView title=(TextView)character.getChildAt(0);
            assertTrue(title.getLayout().getLineCount()>1);
            assertTextFits(title,character);
            assertTextFits((TextView)character.getChildAt(1),character);
            int originalHeight=character.getHeight();
            row(rows,"画师候选");
            layoutRows(rows);
            assertEquals(originalHeight,visibleRow(rows,indexOf(rows,"firefly")).getHeight());
        }
    }
    private static void layoutRows(ListView rows){
        rows.forceLayout();
        GalleryInteractionTest.layout(rows,rows.getWidth(),rows.getHeight());
        dispatchScroll(rows);
    }
    private static void assertTextFits(TextView text,ViewGroup row){
        android.text.Layout layout=text.getLayout();
        int last=layout.getLineCount()-1;
        assertEquals(text.length(),layout.getLineEnd(last));
        assertEquals(0,layout.getEllipsisCount(last));
        int needed=layout.getHeight()+text.getCompoundPaddingTop()+text.getCompoundPaddingBottom();
        assertTrue("Text exceeds its allotted height",needed<=text.getHeight());
        assertTrue("Text extends beyond the row",text.getTop()+needed<=row.getHeight());
    }
    @Test public void compactRowsShowBatchRatiosAndAverage()throws Exception{
        f.db.createTag("蓝天");
        f.db.createTag("初音未来");
        f.image("a","hatsune_miku=240","kantoku=224","blue_sky=240");
        f.image("b","hatsune_miku=180","kantoku=160");
        try(var host=f.open()){
            View root=host.get().findViewById(android.R.id.content);
            GalleryInteractionTest.layout(root,393,480);
            assertNotNull(ActivitySmokeTest.text(root,"推荐标签"));
            assertNull(ActivitySmokeTest.text(root,"推荐标签 · 2"));
            assertNull(containing(root,"格式：标签名"));
            ListView rows=child(root,ListView.class);
            assertEquals("蓝天 · 1/2",rows.getItemAtPosition(indexOf(rows,"蓝天")));
            row(rows,"角色候选");int role=indexOf(rows,"初音未来");
            assertEquals("初音未来 · 2/2",rows.getItemAtPosition(role));
            assertNotNull(ActivitySmokeTest.text(rows.getAdapter().getView(role,null,rows),"82%"));
            row(rows,"初音未来 · ");settle();
            GridView images=child(dialog().getWindow().getDecorView(),GridView.class);
            assertNotNull(ActivitySmokeTest.text(images.getAdapter().getView(0,null,images),"94%"));
            assertNotNull(ActivitySmokeTest.text(images.getAdapter().getView(1,null,images),"71%"));
            action("加入本批");
            assertEquals("初音未来 · 2/2 · 已核对 2 张",rows.getItemAtPosition(role));
            View reviewed=rows.getAdapter().getView(role,null,rows);
            assertNotNull(ActivitySmokeTest.text(reviewed,"初音未来 · 2/2 · 已核对 2 张"));
            assertNotNull(ActivitySmokeTest.text(reviewed,"82%"));
            assertEquals("蓝天 · 1/2",rows.getItemAtPosition(indexOf(rows,"蓝天")));
            row(rows,"初音未来 · ");settle();
            images=child(dialog().getWindow().getDecorView(),GridView.class);
            assertTrue(images.getOnItemLongClickListener().onItemLongClick(images,null,1,images.getItemIdAtPosition(1)));
            action("加入本批");
            assertEquals("初音未来 · 2/2 · 已核对 1 张",rows.getItemAtPosition(role));
            row(rows,"初音未来 · ");settle();
            images=child(dialog().getWindow().getDecorView(),GridView.class);
            assertTrue(images.getOnItemLongClickListener().onItemLongClick(images,null,0,images.getItemIdAtPosition(0)));
            action("加入本批");
            assertEquals("初音未来 · 2/2",rows.getItemAtPosition(role));
            row(rows,"画师候选");int artist=indexOf(rows,"kantoku");
            assertEquals("kantoku · 2/2",rows.getItemAtPosition(artist));
            assertNotNull(ActivitySmokeTest.text(rows.getAdapter().getView(artist,null,rows),"75%"));
            row(rows,"kantoku · ");
            images=child(dialog().getWindow().getDecorView(),GridView.class);
            assertNotNull(ActivitySmokeTest.text(images.getAdapter().getView(0,null,images),"88%"));
            assertNotNull(ActivitySmokeTest.text(images.getAdapter().getView(1,null,images),"63%"));
        }
    }
    @Test public void showConfidenceControlsCandidateRowsAndThumbnailBadges()throws Exception{
        f.db.createTag("蓝天");
        f.db.createTag("初音未来");
        f.image("a","hatsune_miku=240","kantoku=224","blue_sky=240");
        try(var host=f.open()){
            View root=host.get().findViewById(android.R.id.content);
            ListView rows=child(root,ListView.class);
            row(rows,"蓝天 · ");
            settle();
            assertConfidenceBadge("94%",false);
            row(rows,"角色候选");
            row(rows,"画师候选");
            for(boolean show:new boolean[]{true,false}){
                assertConfidence(rows,"初音未来","94%",show);
                assertConfidence(rows,"kantoku","88%",show);
                description(root,"辅助标注选项").performClick();
                assertEquals(show,item(ShadowPopupMenu.getLatestPopupMenu().getMenu(),"显示置信度").isChecked());
                popup("显示置信度");
            }
            assertConfidence(rows,"初音未来","94%",true);
            assertConfidence(rows,"kantoku","88%",true);
        }
    }

    private static void assertConfidence(ListView rows,String title,String percent,boolean show){
        View row=rows.getAdapter().getView(indexOf(rows,title+" · "),null,rows);
        assertEquals(show,ActivitySmokeTest.text(row,percent)!=null);
        row(rows,title+" · ");
        settle();
        assertConfidenceBadge(percent,show);
    }

    private static void assertConfidenceBadge(String percent,boolean show){
        AlertDialog sheet=dialog();
        GridView grid=child(sheet.getWindow().getDecorView(),GridView.class);
        View tile=grid.getAdapter().getView(0,null,grid);
        View badge=ActivitySmokeTest.text(tile,percent);
        if(show){
            assertNotNull(badge);
            assertEquals(View.VISIBLE,badge.getVisibility());
            assertEquals(Gravity.TOP|Gravity.END,((FrameLayout.LayoutParams)badge.getLayoutParams()).gravity);
        }else assertNull(badge);
        sheet.dismiss();
        settle();
    }

    @Test public void reviewViewerShowsAndUpdatesTheCurrentImageCheck()throws Exception{
        f.db.createTag("蓝天");
        f.image("a","blue_sky=240");
        f.image("b","blue_sky=200");
        try(var host=f.open()){
            View root=host.get().findViewById(android.R.id.content);
            row(child(root,ListView.class),"蓝天 · ");
            settle();
            View sheet=dialog().getWindow().getDecorView();
            GridView grid=child(sheet,GridView.class);
            assertTrue(grid.performItemClick(null,0,grid.getItemIdAtPosition(0)));
            var started=Shadows.shadowOf(host.get()).getNextStartedActivityForResult();
            try(var viewerHost=Robolectric.buildActivity(ViewerActivity.class,started.intent).setup()){
                ViewerActivity viewer=viewerHost.get();
                java.util.concurrent.ExecutorService io=org.robolectric.util.ReflectionHelpers.getField(viewer,"io");
                io.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);
                settle();
                LinearLayout toolbar=viewer.findViewById(R.id.viewerToolbar);
                CheckBox choice=child(toolbar,CheckBox.class);
                TextView counter=viewer.findViewById(R.id.counter);
                assertSame(choice,toolbar.getChildAt(toolbar.getChildCount()-1));
                assertEquals(View.VISIBLE,choice.getVisibility());
                assertTrue(choice.isChecked());
                assertEquals("1 / 2",counter.getText().toString());
                assertTrue(choice.performClick());
                PhotoPager pager=viewer.findViewById(R.id.photoPager);
                pager.go(1);
                pager.animator.end();
                assertEquals("2 / 2",counter.getText().toString());
                assertTrue(choice.isChecked());
                pager.go(-1);
                pager.animator.end();
                assertFalse(choice.isChecked());

                viewer.findViewById(R.id.btnBack).performClick();
                var result=Shadows.shadowOf(viewer);
                assertEquals(Activity.RESULT_OK,result.getResultCode());
                host.get().onActivityResult(started.requestCode,result.getResultCode(),result.getResultIntent());
                settle();
                assertNotNull(containing(sheet,"已选 1 / 2 张"));
                View unchecked=grid.getAdapter().getView(0,null,grid);
                View checked=grid.getAdapter().getView(1,null,grid);
                assertNull(child(unchecked,CheckBox.class));
                assertNull(child(checked,CheckBox.class));
                assertEquals(View.GONE,ActivitySmokeTest.text(unchecked,"✓").getVisibility());
                assertEquals(View.VISIBLE,ActivitySmokeTest.text(checked,"✓").getVisibility());
                action("加入本批");
                assertNotNull(ActivitySmokeTest.text(root,"已确认标签 · 1 项"));
            }
        }
    }

    @Test public void reviewUsesThreeEqualTextActionsAndAnchoredIgnoreKeepsSelection()throws Exception{
        f.db.createTag("蓝天");f.image("a","blue_sky=240");
        try(var host=f.open()){
            row(child(host.get().findViewById(android.R.id.content),ListView.class),"蓝天 · ");settle();AlertDialog review=dialog();
            View root=review.getWindow().getDecorView();assertNotNull(ActivitySmokeTest.text(root,"加入本批"));assertNull(ActivitySmokeTest.text(root,"更多"));assertNotNull(ActivitySmokeTest.text(root,"不符合"));
            action("忽略标签");PopupMenu ignore=ShadowPopupMenu.getLatestPopupMenu();assertEquals(2,ignore.getMenu().size());ignore.dismiss();visible(review);
            assertEquals(1,child(root,GridView.class).getCount());action("加入本批");assertNotNull(ActivitySmokeTest.text(host.get().findViewById(android.R.id.content),"已确认标签 · 1 项"));
        }
    }
    @Test public void localAndGlobalFoldsKeepSeparateRulesAndRestoreTheirOwnScope()throws Exception{
        Models.MediaItem image=f.image("a","kimono=240","blue_sky=240");
        try(var host=f.open()){
            ListView rows=child(host.get().findViewById(android.R.id.content),ListView.class);ignoreLocal(rows);
            f.store.ignore(new AssistStore.Ignore(0,"blue_sky","蓝天"),true);call(host.get(),"refresh");
            row(rows,"本次忽略标签 (1)");row(rows,"和服 · 本次忽略");assertEquals(1,child(dialog().getWindow().getDecorView(),GridView.class).getCount());action("重新加入候选");
            assertEquals(1,f.store.ignores().size());row(rows,"全局忽略标签 (1)");row(rows,"蓝天 · 全局忽略");settle();assertEquals(1,child(dialog().getWindow().getDecorView(),GridView.class).getCount());action("取消全局忽略");settle();
            assertTrue(f.store.ignores().isEmpty());assertTrue(f.store.tagsFor(image.id,false).isEmpty());row(rows,"蓝天 · ");
        }
    }
    @Test public void globalRuleReplacesTheSameLocalIgnoreAndUnmatchedGlobalRulesRemainManageable()throws Exception{
        f.image("a","kimono=240");
        try(var host=f.open()){
            ListView rows=child(host.get().findViewById(android.R.id.content),ListView.class);ignoreLocal(rows);
            f.store.ignore(new AssistStore.Ignore(0,"kimono","和服"),true);f.store.ignore(new AssistStore.Ignore(0,"night","夜景"),true);call(host.get(),"refresh");
            row(rows,"本次忽略标签 (0)");row(rows,"全局忽略标签 (2)");row(rows,"夜景 · 全局忽略");settle();assertEquals(0,child(dialog().getWindow().getDecorView(),GridView.class).getCount());action("取消全局忽略");
            assertEquals(List.of(new AssistStore.Ignore(0,"kimono","和服")),f.store.ignores());
        }
    }
    @Test public void localIgnoresSurviveRotationAndStartFreshOnTheNextVisit()throws Exception{
        f.image("a","kimono=240");
        try(var host=f.open()){
            ignoreLocal(child(host.get().findViewById(android.R.id.content),ListView.class));host.recreate();settle();row(child(host.get().findViewById(android.R.id.content),ListView.class),"本次忽略标签 (1)");
        }
        try(var host=f.open()){row(child(host.get().findViewById(android.R.id.content),ListView.class),"本次忽略标签 (0)");}
    }
    @Test public void localIgnoreFollowsANewMappingAndDoesNotDuplicateItsGlobalLibraryRule()throws Exception{
        f.image("a","kimono=240");try(var host=f.open()){
            ListView rows=child(host.get().findViewById(android.R.id.content),ListView.class);ignoreLocal(rows);
            long tag=f.db.createTag("和装");f.store.link("kimono",tag);call(host.get(),"refresh");
            for(int n=0;n<rows.getCount();n++)assertFalse(rows.getAdapter().getItem(n).toString().contains("和装 · "));
            row(rows,"本次忽略标签 (1)");f.store.ignore(new AssistStore.Ignore(tag,null,"和装"),true);call(host.get(),"refresh");
            row(rows,"本次忽略标签 (0)");row(rows,"全局忽略标签 (1)");assertTrue(f.store.tagsFor(f.images.get(0).id,false).isEmpty());
        }
    }
    @Test public void mappingCancelReturnsOneLevelAndKeepsTheCheckedModels()throws Exception{
        long tag=f.db.createTag("天空");f.store.link("blue_sky",tag);f.store.link("sky",tag);f.image("a");
        try(var host=f.open()){
            AssistMappingManager.open(host.get(),f.store,()->{});
            android.content.Intent started=Shadows.shadowOf(host.get()).getNextStartedActivity();
            assertNotNull(started);
            assertEquals(AssistMappingActivity.class.getName(),started.getComponent().getClassName());
        }
        try(var page=Robolectric.buildActivity(AssistMappingActivity.class,AssistMappingActivity.intent(f.context,f.store.engine)).setup()){
            settle();
            View rootDecor=page.get().getWindow().getDecorView();
            assertNotNull(containing(rootDecor,"映射关系多对一"));
            assertNotNull(containing(rootDecor,"图库标签"));
            assertNotNull(ActivitySmokeTest.text(rootDecor,"模型特征（标签）"));
            ListView table=child(rootDecor,ListView.class);
            row(table,"天空");AlertDialog edit=dialog();
            ListView models=list(edit);models.performItemClick(null,0,0);action("更改图库标签");AlertDialog chooser=dialog();
            assertNotNull(containing(chooser.getWindow().getDecorView(),"为当前所选的模型标签更改图库标签"));chooser.cancel();settle();visible(edit);assertTrue(models.isItemChecked(0));
            ActivitySmokeTest.text(edit.getWindow().getDecorView(),"添加模型标签").performClick();settle();AlertDialog add=dialog();assertNotNull(containing(add.getWindow().getDecorView(),"为当前图库标签增加模型标签映射"));add.getButton(-2).performClick();settle();visible(edit);
            edit.cancel();settle();assertFalse(edit.isShowing());assertFalse(page.get().isFinishing());assertEquals(2,f.store.mappings().size());
        }
    }
    @Test public void newMappingCancelKeepsItsParentAndSavingReturnsToTheGroupList()throws Exception{
        long tag=f.db.createTag("天空");f.image("a");
        try(var page=Robolectric.buildActivity(AssistMappingActivity.class,AssistMappingActivity.intent(f.context,f.store.engine)).setup()){
            settle();
            page.get().openMoreMenu();popup("新增映射");AlertDialog features=dialog();
            EditText search=child(features.getWindow().getDecorView(),EditText.class);search.setText("blue_sky");settle();row(list(features),"蓝天 · blue_sky");settle();AlertDialog tags=dialog();
            tags.getButton(-2).performClick();settle();visible(features);assertEquals("blue_sky",search.getText().toString());row(list(features),"蓝天 · blue_sky");settle();row(list(dialog()),"天空");settle();
            assertEquals(Long.valueOf(tag),f.store.mappings().get("blue_sky"));
            ListView table=child(page.get().getWindow().getDecorView(),ListView.class);
            assertEquals("天空 blue_sky",table.getAdapter().getItem(0).toString());
        }
    }
    @Test public void mappingPageSupportsSortSearchEditAndBulkDelete()throws Exception{
        long sky=f.db.createTag("天空"),scene=f.db.createTag("风景"),night=f.db.createTag("夜景");
        f.store.link("blue_sky",sky);f.store.link("sky",sky);f.store.link("cloud",sky);
        f.store.link("scenery",scene);
        f.store.link("night",night);f.store.link("moon",night);
        try(var page=Robolectric.buildActivity(AssistMappingActivity.class,AssistMappingActivity.intent(f.context,f.store.engine)).setup()){
            settle();
            AssistMappingActivity activity=page.get();
            View root=activity.getWindow().getDecorView();
            ListView table=child(root,ListView.class);
            assertEquals(3,table.getCount());

            // Sort by feature count descending
            PopupWindow sortPopup=activity.openSort();
            ActivitySmokeTest.text(sortPopup.getContentView(),"模型特征数量").performClick();
            ActivitySmokeTest.text(sortPopup.getContentView(),"降序").performClick();
            settle();
            assertTrue(table.getAdapter().getItem(0).toString().startsWith("天空 "));
            assertTrue(table.getAdapter().getItem(1).toString().startsWith("夜景 "));
            assertTrue(table.getAdapter().getItem(2).toString().startsWith("风景 "));

            // Sort by feature count ascending
            sortPopup=activity.openSort();
            ActivitySmokeTest.text(sortPopup.getContentView(),"升序").performClick();
            settle();
            assertTrue(table.getAdapter().getItem(0).toString().startsWith("风景 "));

            // Search via toolbar search icon (matches by feature key & Chinese label)
            activity.toggleSearch();
            EditText searchInput=child(root,EditText.class);
            assertEquals(View.VISIBLE,searchInput.getVisibility());
            searchInput.setText("moon");
            settle();
            assertEquals(1,table.getCount());
            assertTrue(table.getAdapter().getItem(0).toString().startsWith("夜景 "));
            searchInput.setText("蓝天");
            settle();
            assertEquals(1,table.getCount());
            assertTrue(table.getAdapter().getItem(0).toString().startsWith("天空 "));
            activity.toggleSearch();
            settle();
            assertEquals(3,table.getCount());

            // More menu -> 修改映射 opens row chooser -> opens edit dialog
            activity.openMoreMenu();popup("修改映射");
            AlertDialog picker=dialog();
            row(list(picker),"夜景");
            AlertDialog edit=dialog();
            assertNotNull(ActivitySmokeTest.text(edit.getWindow().getDecorView(),"更改图库标签"));
            edit.cancel();settle();

            // More menu -> 删除映射 enters selection mode -> select row -> 删除所选 -> confirm
            activity.openMoreMenu();popup("删除映射");
            table.performItemClick(null,0,table.getAdapter().getItemId(0));
            activity.openMoreMenu();popup("删除所选");
            AlertDialog confirm=dialog();
            confirm.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            settle();
            assertEquals(2,table.getCount());
            assertFalse(f.store.mappings().containsKey("scenery"));
        }
    }
    @Test public void discoveryCreateAndConfirmClosesPreviewStackAndPreservesScrollPosition()throws Exception{
        List<String> scores=new ArrayList<>();
        int score=245;
        for(AssistRank.Feature feature:AssistRank.load(f.context)){
            if(feature.category==0&&!feature.key.equals("kimono")){
                if(scores.size()==8)scores.add("kimono="+(score--));
                scores.add(feature.key+"="+(score--));
                if(scores.size()==20)break;
            }
        }
        f.image("a",scores.toArray(new String[0]));
        try(var host=f.open()){
            View root=host.get().findViewById(android.R.id.content);
            GalleryInteractionTest.layout(root,393,335);
            ListView rows=child(root,ListView.class);
            row(rows,"发现新特征");
            settle();
            rows.forceLayout();
            GalleryInteractionTest.layout(rows,rows.getWidth(),rows.getHeight());
            int kimonoPos=indexOf(rows,"和服 · ");
            rows.setSelectionFromTop(kimonoPos,0);
            rows.forceLayout();
            GalleryInteractionTest.layout(rows,rows.getWidth(),rows.getHeight());
            int beforeFirst=rows.getFirstVisiblePosition();
            assertTrue("Expected scrolled position inside discovery section",beforeFirst>=kimonoPos&&beforeFirst>0);

            row(rows,"和服 · ");
            settle();
            AlertDialog preview=dialog();
            assertNotNull(containing(preview.getWindow().getDecorView(),"推荐图片"));

            action("新建标签");
            settle();
            AlertDialog inputDialog=dialog();
            inputDialog.getButton(-1).performClick();
            settle();

            AlertDialog reviewDialog=dialog();
            assertNotNull(containing(reviewDialog.getWindow().getDecorView(),"核对标签"));
            action("加入本批");
            settle();
            rows.forceLayout();
            GalleryInteractionTest.layout(rows,rows.getWidth(),rows.getHeight());

            assertFalse("Preview dialog must not re-appear after 加入本批",preview.isShowing());
            assertFalse("Review dialog must be dismissed after 加入本批",reviewDialog.isShowing());
            assertTrue("List must not reset to top after confirming a new tag (was "+beforeFirst+", now "+rows.getFirstVisiblePosition()+")",
                    rows.getFirstVisiblePosition()>=beforeFirst-1&&rows.getFirstVisiblePosition()>0);
            assertNotNull(ActivitySmokeTest.text(root,"已确认标签 · 1 项"));
        }
    }
    @Test public void ignoreManagerCancelReturnsThroughChooserAndConfirmationWithoutSaving()throws Exception{
        f.db.createTag("天空");f.image("a");f.store.ignore(new AssistStore.Ignore(0,"kimono","和服"),true);
        try(var host=f.open()){
            AssistIgnoreManager.open(host.get(),f.store,()->{});settle();AlertDialog root=dialog();row(list(root),"已忽略");AlertDialog saved=dialog();saved.cancel();settle();visible(root);
            row(list(root),"添加图库标签");settle();AlertDialog chooser=dialog();EditText search=child(chooser.getWindow().getDecorView(),EditText.class);search.setText("天空");row(list(chooser),"天空");AlertDialog confirmation=dialog();confirmation.getButton(-2).performClick();settle();visible(chooser);assertEquals("天空",search.getText().toString());chooser.cancel();settle();visible(root);
            assertEquals(1,f.store.ignores().size());root.cancel();settle();assertFalse(root.isShowing());
        }
    }
    @Test public void toolbarMenuUsesOrderedSectionsAndOnlyTheCurrentEntries()throws Exception{
        f.image("a");try(var host=f.open()){
            description(host.get().findViewById(android.R.id.content),"辅助标注选项").performClick();Menu menu=ShadowPopupMenu.getLatestPopupMenu().getMenu();
            List<String> actual=new ArrayList<>();for(int n=0;n<menu.size();n++)actual.add(menu.getItem(n).getTitle().toString());
            assertEquals(List.of("模型配置","模型任务管理","切换识别模型","模型加速配置","全局","模型-图库标签映射","全局忽略标签管理","翻译模型标签","显示置信度","对当前所选图片操作","撤销上一批标签标注","推荐标签排序方式"),actual);
            for(String heading:List.of("模型配置","全局","对当前所选图片操作"))assertFalse(item(menu,heading).isEnabled());
        }
    }
    @Test public void cancellingCreateAndLinkReturnsToTheSamePreviewWithoutCreatingTags()throws Exception{
        f.image("a","kimono=240");try(var host=f.open()){
            ListView rows=child(host.get().findViewById(android.R.id.content),ListView.class);row(rows,"发现新特征");row(rows,"和服 · ");AlertDialog preview=dialog();
            action("新建标签");dialog().getButton(-2).performClick();settle();visible(preview);assertTrue(TagDraft.load(f.db,List.of()).tags.isEmpty());
            ActivitySmokeTest.text(preview.getWindow().getDecorView(),"关联标签").performClick();settle();dialog().cancel();settle();visible(preview);
            assertEquals(1,child(preview.getWindow().getDecorView(),GridView.class).getCount());assertTrue(f.store.mappings().isEmpty());
        }
    }
    static int indexOf(ListView list,String prefix){for(int n=0;n<list.getCount();n++)if(list.getAdapter().getItem(n).toString().startsWith(prefix))return n;throw new AssertionError("Missing "+prefix);}
    @Test public void confidenceIsDefaultAndTheNameChoiceIsRememberedWithoutRescanning()throws Exception{
        long a=f.db.createTag("甲"),b=f.db.createTag("乙");f.store.link("blue_sky",a);f.store.link("sky",b);
        f.image("a","blue_sky=160","sky=250");f.image("b","blue_sky=160","sky=80");
        try(var host=f.open()){
            ListView rows=child(host.get().findViewById(android.R.id.content),ListView.class);assertTrue(indexOf(rows,"乙 · ")<indexOf(rows,"甲 · "));
            description(host.get().findViewById(android.R.id.content),"辅助标注选项").performClick();SubMenu sorting=item(ShadowPopupMenu.getLatestPopupMenu().getMenu(),"推荐标签排序方式").getSubMenu();
            assertTrue(sorting.findItem(300).isChecked());assertTrue(sorting.performIdentifierAction(301,0));settle();assertTrue(indexOf(rows,"甲 · ")<indexOf(rows,"乙 · "));
        }
        try(var host=f.open()){ListView rows=child(host.get().findViewById(android.R.id.content),ListView.class);assertTrue(indexOf(rows,"甲 · ")<indexOf(rows,"乙 · "));assertFalse(AssistScanService.running);}
    }
    @Test public void recommendationCountSortIsRememberedWithoutRescanning()throws Exception{
        long a=f.db.createTag("甲"),b=f.db.createTag("乙");f.store.link("blue_sky",a);f.store.link("sky",b);
        f.image("a","blue_sky=160","sky=250");f.image("b","blue_sky=160");
        try(var host=f.open()){
            ListView rows=child(host.get().findViewById(android.R.id.content),ListView.class);
            assertTrue(indexOf(rows,"乙 · ")<indexOf(rows,"甲 · "));
            description(host.get().findViewById(android.R.id.content),"辅助标注选项").performClick();
            SubMenu sorting=item(ShadowPopupMenu.getLatestPopupMenu().getMenu(),"推荐标签排序方式").getSubMenu();
            assertEquals("推荐图片数量（降序）",sorting.findItem(302).getTitle().toString());
            assertTrue(sorting.performIdentifierAction(302,0));settle();
            assertTrue(indexOf(rows,"甲 · ")<indexOf(rows,"乙 · "));
        }
        try(var host=f.open()){
            ListView rows=child(host.get().findViewById(android.R.id.content),ListView.class);
            assertTrue(indexOf(rows,"甲 · ")<indexOf(rows,"乙 · "));
            assertFalse(AssistScanService.running);
        }
    }
    @Test public void everyCandidateGroupCanSortByAverageMatchNameOrUniqueImageCount(){
        AssistRank.Result result=new AssistRank.Result();
        AssistRank.Row many=new AssistRank.Row(1,null,"甲"),higher=new AssistRank.Row(2,null,"乙"),few=new AssistRank.Row(3,null,"丙");
        many.add(1,160);many.add(2,160);higher.add(1,250);higher.add(2,80);
        for(int i=0;i<4;i++)few.add(1,190);
        var groups=List.of(result.known,result.novel,result.characters,result.artists,result.ratings);
        for(var group:groups)group.addAll(List.of(many,higher,few));
        AssistRank.order(result,AssistRank.SORT_CONFIDENCE);
        for(var group:groups)assertEquals(List.of(few,higher,many),group);
        AssistRank.order(result,AssistRank.SORT_NAME);
        for(var group:groups)assertEquals(List.of(few,many,higher),group);
        AssistRank.order(result,AssistRank.SORT_COUNT);
        for(var group:groups)assertEquals(List.of(higher,many,few),group);
    }
    @Test public void existingNamesUseTheThemeAccentInGeneralCharacterAndArtistRows()throws Exception{
        long general=f.db.createTag("蓝天"),role=f.db.createTag("初音未来");f.store.link("character:hatsune_miku",role);f.store.createLinkedTag("artist:kantoku","kantoku");
        f.image("a","blue_sky=220","cloud=210","hatsune_miku=230","kantoku=100");
        try(var host=f.open()){
            ListView rows=child(host.get().findViewById(android.R.id.content),ListView.class);assertNotNull(f.db.getTag(general));
            assertExistingName(host.get(),rows,"蓝天 · ");row(rows,"角色候选");assertExistingName(host.get(),rows,"初音未来 · ");row(rows,"画师候选");TextView recycled=assertExistingName(host.get(),rows,"kantoku · ");
            row(rows,"发现新特征");TextView unknown=(TextView)rows.getAdapter().getView(indexOf(rows,"云 · "),recycled,rows);
            assertFalse(unknown.getText() instanceof android.text.Spanned);assertEquals(host.get().getColor(R.color.text),unknown.getCurrentTextColor());
        }
    }
    private static TextView assertExistingName(Activity activity,ListView rows,String prefix){
        View cell=rows.getAdapter().getView(indexOf(rows,prefix),null,rows);
        TextView text=(TextView)(cell instanceof ViewGroup group?group.getChildAt(0):cell);
        assertTrue(text.getText() instanceof android.text.Spanned);
        var value=(android.text.Spanned)text.getText();var spans=value.getSpans(0,value.length(),android.text.style.ForegroundColorSpan.class);assertEquals(1,spans.length);assertEquals(activity.getColor(R.color.dialog_action),spans[0].getForegroundColor());assertEquals(prefix.indexOf(" ·"),value.getSpanEnd(spans[0]));return text;
    }
    @Test public void savedNewTagReviewReturnsToItsPreviewAndPreservesTheDefinition()throws Exception{
        Models.MediaItem image=f.image("a","kimono=240");try(var host=f.open()){
            ListView rows=child(host.get().findViewById(android.R.id.content),ListView.class);row(rows,"发现新特征");row(rows,"和服 · ");AlertDialog preview=dialog();
            action("新建标签");dialog().getButton(-1).performClick();settle();AlertDialog review=dialog();assertNotSame(preview,review);assertNotNull(ActivitySmokeTest.text(review.getWindow().getDecorView(),"加入本批"));
            review.cancel();settle();visible(preview);assertNotNull(TagDraft.load(f.db,List.of()).names.get("和服"));assertTrue(f.store.tagsFor(image.id,false).isEmpty());
        }
    }
    @Test public void rejectingReturnsThroughConfirmationAndRetainsTheCheckboxSelection()throws Exception{
        Models.MediaItem a=f.image("a","kimono=240"),b=f.image("b","kimono=240");try(var host=f.open()){
            ListView rows=child(host.get().findViewById(android.R.id.content),ListView.class);row(rows,"发现新特征");row(rows,"和服 · ");AlertDialog preview=dialog();action("不符合");AlertDialog marking=dialog();
            GridView grid=child(marking.getWindow().getDecorView(),GridView.class);grid.performItemClick(null,1,b.id);action("记为不符合");dialog().getButton(-2).performClick();settle();visible(marking);
            assertNotNull(containing(marking.getWindow().getDecorView(),"已选 1 / 2"));assertFalse(f.store.rejected("kimono",a.id));marking.cancel();settle();visible(preview);
        }
    }
    @Test @Config(sdk=34,qualifiers="w393dp-h852dp-night") @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void tallDarkPreviewAndReviewKeepTheirTextButtonsInOneReachableRow()throws Exception{assertTallWindows("dark");}
    @Test @Config(sdk=34,qualifiers="w393dp-h852dp-notnight") @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void tallLightPreviewAndReviewKeepTheirTextButtonsInOneReachableRow()throws Exception{assertTallWindows("light");}
    private void assertTallWindows(String theme)throws Exception{
        try(var host=Robolectric.buildActivity(Activity.class).setup()){
            Activity activity=host.get();Ui.prepare(activity);List<Models.MediaItem> images=new ArrayList<>();
            File picture=new File(activity.getCacheDir(),"preview.png");Bitmap sample=Bitmap.createBitmap(100,100,Bitmap.Config.ARGB_8888);sample.eraseColor(0xff3d6679);try(var output=new FileOutputStream(picture)){sample.compress(Bitmap.CompressFormat.PNG,100,output);}sample.recycle();
            for(int n=0;n<60;n++){Models.MediaItem image=new Models.MediaItem();image.id=n+1;image.uri=picture.toURI().toString();image.name="图片 "+n;image.width=image.height=100;images.add(image);}
            AssistImageSheet preview=new AssistImageSheet(activity,"和服 · 推荐图片",images,null,id->{});
            for(String label:List.of("新建标签","关联标签","忽略标签","不符合"))preview.action(label,()->{});preview.show();
            View decor=preview.dialog.getWindow().getDecorView();int width=preview.dialog.getWindow().getAttributes().width,height=preview.dialog.getWindow().getAttributes().height;GalleryInteractionTest.layout(decor,width,height);
            assertTrue(preview.grid.getHeight()>Ui.dp(activity,360));assertEquals(4,preview.actions.getChildCount());
            for(int n=0;n<4;n++){View button=preview.actions.getChildAt(n);assertTrue(button.getHeight()>=Ui.dp(activity,48));assertTrue(button.getWidth()>=Ui.dp(activity,48));assertEquals(preview.actions.getChildAt(0).getTop(),button.getTop());assertEquals(activity.getColor(R.color.dialog_action),((TextView)button).getCurrentTextColor());}
            File destination=new File("build/qa/assist17-preview-"+theme+".png");destination.getParentFile().mkdirs();Bitmap rendered=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888);decor.draw(new Canvas(rendered));try(var output=new FileOutputStream(destination)){rendered.compress(Bitmap.CompressFormat.PNG,100,output);}rendered.recycle();preview.dialog.dismiss();
            AssistImageSheet review=new AssistImageSheet(activity,"核对标签",images,new LinkedHashSet<>(List.of(1L)),id->{});review.action("加入本批",()->{}).open("不符合",()->{}).popup("忽略标签",v->{}).show();GalleryInteractionTest.layout(review.dialog.getWindow().getDecorView(),width,height);
            assertEquals(height,review.dialog.getWindow().getAttributes().height);assertEquals(((TextView)review.actions.getChildAt(0)).getTextSize(),((TextView)review.actions.getChildAt(1)).getTextSize(),.01f);assertEquals(((TextView)review.actions.getChildAt(1)).getTextSize(),((TextView)review.actions.getChildAt(2)).getTextSize(),.01f);assertTrue(review.grid.getHeight()>Ui.dp(activity,360));review.dialog.dismiss();
            AssistImageSheet small=new AssistImageSheet(activity,"少量推荐",images.subList(0,3),null,id->{});small.action("新建标签",()->{}).action("关联标签",()->{}).popup("忽略标签",v->{}).action("不符合",()->{}).show();
            int smallHeight=small.dialog.getWindow().getAttributes().height;GalleryInteractionTest.layout(small.dialog.getWindow().getDecorView(),width,smallHeight);
            assertTrue(smallHeight<height-Ui.dp(activity,180));assertTrue(small.grid.getHeight()<=small.grid.getColumnWidth()+Ui.dp(activity,4));
            File smallFile=new File("build/qa/assist17-small-"+theme+".png");Bitmap smallRender=Bitmap.createBitmap(width,smallHeight,Bitmap.Config.ARGB_8888);small.dialog.getWindow().getDecorView().draw(new Canvas(smallRender));try(var output=new FileOutputStream(smallFile)){smallRender.compress(Bitmap.CompressFormat.PNG,100,output);}smallRender.recycle();small.dialog.dismiss();
            for(String title:List.of("核对标签","不符合标签","标记不符合","本次忽略标签","全局忽略标签","撤销上一批标签标注"))for(int amount:new int[]{0,1,4}){
                boolean selectable=title.equals("核对标签")||title.equals("不符合标签")||title.equals("标记不符合");
                Set<Long> picked=selectable?new LinkedHashSet<>(amount==0?List.of():List.of(1L)):null;
                AssistImageSheet panel=new AssistImageSheet(activity,title,images.subList(0,amount),picked,id->{});
                if(title.equals("核对标签")){panel.existing=amount>0?Set.of(1L):Set.of();panel.action("加入本批",()->{}).open("不符合",()->{}).popup("忽略标签",v->{});}
                else panel.action("重新加入候选",()->{});
                if(title.equals("全局忽略标签")||title.equals("撤销上一批标签标注"))panel.details("本批图片与标签明细\n恢复操作保留原有标注");
                panel.show();int panelHeight=panel.dialog.getWindow().getAttributes().height;GalleryInteractionTest.layout(panel.dialog.getWindow().getDecorView(),width,panelHeight);
                assertTrue(title+" should shrink",panelHeight<height-Ui.dp(activity,150));
                assertTrue(title+" footer must fit",panel.actions.getBottom()<=panel.body.getHeight());
                if(amount==0)assertEquals(View.GONE,panel.grid.getVisibility());else{
                    int visibleRows=(amount+2)/3,expected=visibleRows*panel.grid.getColumnWidth()+(visibleRows-1)*panel.grid.getVerticalSpacing();
                    assertTrue(title+" should fit its image rows",Math.abs(panel.grid.getHeight()-expected)<=Ui.dp(activity,4));
                }
                if(selectable)assertEquals(amount==0?0:1,panel.picked().size());
                if(amount==1&&(title.equals("核对标签")||title.equals("不符合标签"))){
                    File outputFile=new File("build/qa/assist18-"+(title.equals("核对标签")?"review":"rejected")+"-"+theme+".png");Bitmap frame=Bitmap.createBitmap(width,panelHeight,Bitmap.Config.ARGB_8888);panel.dialog.getWindow().getDecorView().draw(new Canvas(frame));try(var output=new FileOutputStream(outputFile)){frame.compress(Bitmap.CompressFormat.PNG,100,output);}frame.recycle();
                }
                panel.dialog.dismiss();
            }
            long tag=f.db.createTag("天空");for(String feature:List.of("blue_sky","sky","cloud"))f.store.link(feature,tag);
            try(var mappingHost=Robolectric.buildActivity(AssistMappingActivity.class,AssistMappingActivity.intent(f.context,f.store.engine)).setup()){
                settle();
                ListView table=child(mappingHost.get().getWindow().getDecorView(),ListView.class);
                row(table,"天空");AlertDialog mapping=dialog();
                assertTrue(mapping.getWindow().getAttributes().height<Ui.dp(mappingHost.get(),mappingHost.get().getResources().getConfiguration().screenHeightDp*.82f));
                GalleryInteractionTest.layout(mapping.getWindow().getDecorView(),mapping.getWindow().getAttributes().width,mapping.getWindow().getAttributes().height);
                View change=ActivitySmokeTest.text(mapping.getWindow().getDecorView(),"更改图库标签"),add=ActivitySmokeTest.text(mapping.getWindow().getDecorView(),"添加模型标签"),remove=ActivitySmokeTest.text(mapping.getWindow().getDecorView(),"移除所选映射");
                assertTrue(change.getLeft()<add.getLeft());assertTrue(add.getLeft()<remove.getLeft());assertEquals(change.getTop(),remove.getTop());mapping.cancel();settle();
            }
        }
    }
}
