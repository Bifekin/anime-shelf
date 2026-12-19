package com.animeshelf.app;

import static com.animeshelf.app.AssistRecyclerTestUi.*;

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
    private static <T extends View> List<T> collect(View root, Class<T> type){
        List<T> views = new ArrayList<>();
        if(type.isInstance(root))views.add(type.cast(root));
        if(root instanceof ViewGroup group)for(int n=0;n<group.getChildCount();n++){
            views.addAll(collect(group.getChildAt(n),type));
        }
        return views;
    }
    private static List<String> labels(PopupMenu menu){
        List<String> titles=new ArrayList<>();
        for(int n=0;n<menu.getMenu().size();n++)titles.add(menu.getMenu().getItem(n).getTitle().toString());
        return titles;
    }
    static void visible(AlertDialog dialog){assertEquals(View.VISIBLE,dialog.getWindow().getDecorView().getVisibility());}
    static AlertDialog reviewCandidate(){
        AlertDialog preview=dialog();
        View root=preview.getWindow().getDecorView();
        assertNotNull(containing(root,"推荐图片"));
        assertNull(ActivitySmokeTest.text(root,"关联标签"));
        assertNull(ActivitySmokeTest.text(root,"关联已有"));
        assertNull(ActivitySmokeTest.text(root,"新建标签"));
        var grid=reviewGrid(root).view;
        View review=ActivitySmokeTest.text(root,"核对");
        assertNotNull(review);
        assertTrue(review.getParent() instanceof SearchWrap);
        var footer=(SearchWrap)review.getParent();
        assertEquals(3,footer.getChildCount());
        assertSame(ActivitySmokeTest.text(root,"忽略标签"),footer.getChildAt(0));
        assertSame(ActivitySmokeTest.text(root,"不符合"),footer.getChildAt(1));
        assertSame(review,footer.getChildAt(2));
        assertTrue(review.performClick());
        settle();
        assertSame(preview,dialog());
        assertSame(grid,reviewGrid(root).view);
        assertNull(ActivitySmokeTest.text(root,"核对"));
        assertNotNull(ActivitySmokeTest.text(root,"新建标签"));
        assertNotNull(ActivitySmokeTest.text(root,"关联已有"));
        return preview;
    }
    static View awaitLinkedReview(AlertDialog review,String expectedAction){
        View root=review.getWindow().getDecorView();
        // Creation checks for duplicate names, writes the mapping and rechecks image eligibility.
        for(int i=0;i<6;i++){
            settle();
            if(review.isShowing()&&ActivitySmokeTest.text(root,expectedAction)!=null)return root;
        }
        throw new AssertionError("Missing linked review action: "+expectedAction);
    }
    private void ignoreLocal(Rows rows){row(rows,"发现新特征");row(rows,"kimono · ");action("忽略标签");popup("本次忽略");}
    @Test public void recommendationSearchKeepsMatchingGroupsAndRestoresNormalExpansion()throws Exception{
        long sky=f.db.createTag("蓝天");f.store.link("blue_sky",sky);
        f.image("a","blue_sky=240","kimono=240","hatsune_miku=245");
        try(var host=f.open()){
            AssistActivity activity=host.get();
            View root=activity.findViewById(android.R.id.content);
            Rows rows=recommendationRows(root);
            assertTrue(indexOf(rows,"▸ 发现新特征")>=0);
            description(root,"搜索推荐标签").performClick();
            EditText query=child(root,EditText.class);
            assertEquals(View.VISIBLE,query.getVisibility());
            assertTrue(query.hasFocus());
            query.setText("不存在");
            query.setText("KIMONO");
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(90));
            settle();
            assertEquals(3,rows.count());
            assertTrue(rows.textAt(1).contains("▾ 发现新特征 (1)"));
            assertTrue(rows.textAt(2).contains("kimono"));
            query.setText("hatsune miku");
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(90));
            settle();
            assertEquals(4,rows.count());
            assertTrue(rows.textAt(1).contains("角色候选 (1)"));
            assertEquals("未添加 · 1",rows.textAt(2));
            assertTrue(rows.textAt(3).contains("hatsune miku"));
            activity.onBackPressed();
            settle();
            assertFalse(activity.isFinishing());
            assertEquals(View.GONE,query.getVisibility());
            assertTrue(indexOf(rows,"▸ 发现新特征")>=0);
            assertTrue(indexOf(rows,"蓝天 · ")>0);
        }
    }
    @Test public void existingCharacterAndArtistLabelsAppearBeforeNewTags()throws Exception{
        long role=f.db.createTag("图库角色"),artist=f.db.createTag("画师：图库画师");
        f.store.link("character:hatsune_miku",role);
        f.store.link("artist:kantoku",artist);
        f.image("linked","hatsune_miku=235","kantoku=228");
        f.image("new","remilia_scarlet=254","dairi=255");
        try(var host=f.open()){
            Rows rows=recommendationRows(host.get().findViewById(android.R.id.content));
            row(rows,"角色候选");
            row(rows,"画师候选");
            int roleHeader=indexOf(rows,"▾ 角色候选");
            int artistHeader=indexOf(rows,"▾ 画师候选");
            assertEquals("已关联 · 1",rows.textAt(roleHeader+1));
            assertTrue(rows.textAt(roleHeader+2).startsWith("图库角色 · "));
            assertEquals("▸ 未添加 · 1",rows.textAt(roleHeader+3));
            assertEquals("已关联 · 1",rows.textAt(artistHeader+1));
            assertTrue(rows.textAt(artistHeader+2).startsWith("画师：图库画师 · "));
            assertEquals("▸ 未添加 · 1",rows.textAt(artistHeader+3));
            assertEquals("已有角色，快速核对，1 项",rows.adapter.lines().get(roleHeader-1).extra().description());
            assertEquals("新角色，核对新角色，1 项",rows.adapter.lines().get(roleHeader+2).extra().description());
            assertTrue(rows.tap(roleHeader+3));
            settle();
            assertTrue(rows.textAt(roleHeader+4).contains("remilia scarlet"));
        }
    }
    @Test public void groupQueueNeverSilentlySwitchesFromLinkedToNewCharacters()throws Exception{
        long role=f.db.createTag("图库角色");
        f.store.link("character:hatsune_miku",role);
        f.image("linked","hatsune_miku=235");
        f.image("new-a","remilia_scarlet=254");
        f.image("new-b","remilia_scarlet=235");
        try(var host=f.open()){
            AssistActivity screen=host.get();
            View root=screen.findViewById(android.R.id.content);
            Rows rows=recommendationRows(root);
            row(rows,"角色候选");
            screen.stateHolder().home.minimum=2;
            screen.render();
            settle();
            int header=indexOf(rows,"▾ 角色候选");
            assertTrue(rows.textAt(header).contains("1 / 2"));
            assertEquals("核对新角色",rows.adapter.lines().get(header-1).extra().text());
            assertNull(rows.adapter.lines().get(header).extra());
            assertEquals("未添加 · 1",rows.textAt(header+1));
            assertTrue(rows.textAt(header+2).contains("remilia scarlet"));
            assertTrue(screen.filteredRows().stream().noneMatch(r->r.tag==role));
            description(root,"辅助标注选项").performClick();
            popup("仅显示已有标签");
            assertTrue(screen.filteredRows().stream().noneMatch(r->r.tag==0&&!AssistRank.ratingCandidate(r.feature)));
            assertFalse(screen.workflow().active());
        }
    }

    @Test public void committingOnlyOnePairRetainsUnresolvedDraftSourcesAndOtherTargets(){
        Models.MediaItem a=new Models.MediaItem(), b=new Models.MediaItem();
        a.id=41;b.id=58;
        var both=new AssistStore.Confirmation(3,null,"蓝天",List.of(a,b),false,Map.of(41L,"sky",58L,"blue_sky"));
        var other=new AssistStore.Confirmation(5,null,"白云",List.of(a),false);
        var accepted=new AssistStore.Confirmation(3,null,"蓝天",List.of(a),false);
        var remaining=AssistBatchPresenter.remaining(Map.of("t3",both,"t5",other),List.of(accepted));
        assertEquals(List.of(b),remaining.get("t3").images);
        assertEquals(Map.of(58L,"blue_sky"),remaining.get("t3").sources);
        assertSame(other,remaining.get("t5"));
        assertEquals(2,both.images.size());
    }

    @Test public void expandingAnInlineGroupKeepsItsPositionAndNeutralHeading()throws Exception{
        long sky=f.db.createTag("蓝天");f.store.link("blue_sky",sky);f.image("a","blue_sky=240","kimono=240");
        try(var host=f.open()){
            AssistActivity activity=host.get();
            View root=activity.findViewById(android.R.id.content);
            GalleryInteractionTest.layout(root,393,480);
            Rows rows=recommendationRows(root);
            int position=indexOf(rows,"▸ 发现新特征");
            int top=visibleRow(rows,position).getTop();
            assertTrue(top>rows.view.getPaddingTop());
            row(rows,"发现新特征");
            rows.view.forceLayout();
            GalleryInteractionTest.layout(rows.view,rows.view.getWidth(),rows.view.getHeight());
            dispatchScroll(rows);
            assertEquals(position,indexOf(rows,"▾ 发现新特征"));
            ViewGroup group=(ViewGroup)visibleRow(rows,position);
            TextView heading=(TextView)group.getChildAt(0);
            assertEquals(top,group.getTop());
            assertTrue(group.getChildAt(1).isClickable());
            assertTrue(heading.getRight()<=group.getChildAt(1).getLeft());
            assertEquals(activity.getColor(R.color.surface2),((android.graphics.drawable.ColorDrawable)heading.getBackground()).getColor());
            assertEquals(activity.getColor(R.color.text),heading.getCurrentTextColor());
            assertEquals(View.INVISIBLE,((FrameLayout)rows.view.getParent()).getChildAt(1).getVisibility());
            assertTrue(indexOf(rows,"kimono · ")>position);
        }
    }
    // The pinned action can request a new layout. Keep the host window as short as the test viewport.
    @Test @Config(qualifiers="w393dp-h335dp-night-mdpi")
    public void recommendationHeaderPinsAfterIntroductionAndCollapsesAtGroupStart()throws Exception{
        long sky=f.db.createTag("蓝天");f.store.link("blue_sky",sky);f.image("a","blue_sky=240");
        try(var host=f.open()){
            View root=host.get().findViewById(android.R.id.content);
            GalleryInteractionTest.layout(root,393,335);
            Rows rows=recommendationRows(root);
            assertTrue(ActivitySmokeTest.text(root,"待核对").isSelected());
            assertNotNull(containing(rows.view.getChildAt(0),"已读取本地识别缓存 1 张"));
            int group=indexOf(rows,"▾ 推荐标签"),candidate=indexOf(rows,"蓝天 · ");
            assertTrue(candidate>group);
            assertTrue(indexOf(rows,"▸ 角色候选")>candidate);
            TextView pinned=(TextView)((FrameLayout)rows.view.getParent()).getChildAt(1);
            int approach=visibleRow(rows,group).getTop()-rows.view.getPaddingTop()-4;
            rows.scroll(approach);dispatchScroll(rows);
            assertEquals(View.INVISIBLE,pinned.getVisibility());
            rows.scroll(8);dispatchScroll(rows);
            assertEquals("First "+rows.first()+", header top "+visibleRow(rows,group).getTop()
                    +", list height "+rows.view.getHeight(),View.VISIBLE,pinned.getVisibility());
            rows.scroll(-8);dispatchScroll(rows);
            assertEquals(View.INVISIBLE,pinned.getVisibility());
            int scroll=visibleRow(rows,candidate).getTop()+4;
            rows.scroll(scroll);
            assertEquals("Scrolled "+scroll+" in list height "+rows.view.getHeight()+" with "+rows.view.getChildCount()+" attached rows",
                    candidate,rows.first());
            dispatchScroll(rows);
            assertEquals(View.VISIBLE,pinned.getVisibility());
            assertTrue(pinned.getText().toString().startsWith("▾ 推荐标签"));
            int next=indexOf(rows,"▸ 发现新特征");
            int move=visibleRow(rows,next).getTop()-rows.view.getPaddingTop()-12;
            rows.scroll(move);dispatchScroll(rows);
            assertTrue(pinned.getTranslationY()<rows.view.getPaddingTop());
            rows.scroll(-move);dispatchScroll(rows);
            assertTrue(pinned.getText().toString().startsWith("▾ 推荐标签"));
            assertTrue(pinned.performClick());
            assertEquals(group,indexOf(rows,"▸ 推荐标签"));
            rows.view.forceLayout();
            GalleryInteractionTest.layout(rows.view,rows.view.getWidth(),rows.view.getHeight());
            int visibleGroup=group-rows.first();
            assertTrue(visibleGroup>=0&&visibleGroup<rows.view.getChildCount());
            TextView heading=(TextView)((ViewGroup)rows.view.getChildAt(visibleGroup)).getChildAt(0);
            assertTrue(heading.getText().toString().startsWith("▸ 推荐标签"));
            assertNotNull(containing(root,"待应用 0 项"));
        }
    }
    private static View visibleRow(Rows rows,int position){
        View view=rows.visible(position);
        assertNotNull(view);
        return view;
    }
    private static void dispatchScroll(Rows rows){
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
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
            Rows rows=recommendationRows(root);
            assertTrue(indexOf(rows,"▸ 角色候选")<indexOf(rows,"▸ 画师候选"));
            row(rows,"画师候选");
            layoutRows(rows);
            int artist=indexOf(rows,"▾ 画师候选");
            rows.jump(artist,-8);
            layoutRows(rows);
            TextView pinned=(TextView)((FrameLayout)rows.view.getParent()).getChildAt(1);
            assertEquals(View.VISIBLE,pinned.getVisibility());
            assertTrue("Pinned "+pinned.getText()+" at "+rows.first()
                    +" when artist header is at "+artist,pinned.getText().toString().startsWith("▾ 画师候选"));
            assertTrue(pinned.performClick());
            layoutRows(rows);
            int role=indexOf(rows,"▸ 角色候选");
            assertTrue(role<indexOf(rows,"▸ 画师候选"));
            if(role<rows.first()){
                rows.jump(role,0);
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
    private static void layoutRows(Rows rows){
        rows.view.forceLayout();
        GalleryInteractionTest.layout(rows.view,rows.view.getWidth(),rows.view.getHeight());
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
        long sky=f.db.createTag("蓝天"),miku=f.db.createTag("初音未来");
        f.store.link("blue_sky",sky);f.store.link("character:hatsune_miku",miku);
        f.image("a","hatsune_miku=240","kantoku=224","blue_sky=240");
        f.image("b","hatsune_miku=180","kantoku=160");
        try(var host=f.open()){
            View root=host.get().findViewById(android.R.id.content);
            GalleryInteractionTest.layout(root,393,480);
            assertNotNull(ActivitySmokeTest.text(root,"推荐标签"));
            assertNull(ActivitySmokeTest.text(root,"推荐标签 · 2"));
            assertNull(containing(root,"格式：标签名"));
            assertTrue(ActivitySmokeTest.text(root,"全部").performClick());
            settle();
            Rows rows=recommendationRows(root);
            assertEquals("蓝天 · 1/2",rows.textAt(indexOf(rows,"蓝天")));
            row(rows,"角色候选");int role=indexOf(rows,"初音未来");
            assertEquals("初音未来 · 2/2",rows.textAt(role));
            assertNotNull(ActivitySmokeTest.text(rows.bind(role,null),"82%"));
            row(rows,"初音未来 · ");settle();
            Grid images=reviewGrid(dialog().getWindow().getDecorView());
            assertNotNull(ActivitySmokeTest.text(images.bind(0),"94%"));
            assertNotNull(ActivitySmokeTest.text(images.bind(1),"71%"));
            action("加入本批");
            assertEquals("初音未来 · 2/2 · 已核对 2 张",rows.textAt(role));
            View reviewed=rows.bind(role,null);
            assertNotNull(ActivitySmokeTest.text(reviewed,"初音未来 · 2/2 · 已核对 2 张"));
            assertNotNull(ActivitySmokeTest.text(reviewed,"82%"));
            assertEquals("蓝天 · 1/2",rows.textAt(indexOf(rows,"蓝天")));
            row(rows,"初音未来 · ");settle();
            images=reviewGrid(dialog().getWindow().getDecorView());
            assertTrue(images.tap(1));
            action("加入本批");
            assertEquals("初音未来 · 2/2 · 已核对 1 张",rows.textAt(role));
            row(rows,"初音未来 · ");settle();
            images=reviewGrid(dialog().getWindow().getDecorView());
            assertTrue(images.tap(0));
            action("移出本批");
            assertEquals("初音未来 · 2/2",rows.textAt(role));
            row(rows,"画师候选");int artist=indexOf(rows,"kantoku");
            assertEquals("kantoku · 2/2",rows.textAt(artist));
            assertNotNull(ActivitySmokeTest.text(rows.bind(artist,null),"75%"));
            row(rows,"kantoku · ");
            settle();
            assertNotNull(containing(dialog().getWindow().getDecorView(),"kantoku"));
            images=reviewGrid(dialog().getWindow().getDecorView());
            assertEquals(2,images.count());
            assertNotNull(ActivitySmokeTest.text(images.bind(0),"88%"));
            assertNotNull(ActivitySmokeTest.text(images.bind(1),"63%"));
        }
    }
    @Test public void showConfidenceControlsCandidateRowsAndThumbnailBadges()throws Exception{
        long sky=f.db.createTag("蓝天"),miku=f.db.createTag("初音未来");
        f.store.link("blue_sky",sky);f.store.link("character:hatsune_miku",miku);
        f.image("a","hatsune_miku=240","kantoku=224","blue_sky=240");
        try(var host=f.open()){
            View root=host.get().findViewById(android.R.id.content);
            Rows rows=recommendationRows(root);
            assertConfidence(rows,"蓝天","94%",true);
            row(rows,"角色候选");
            row(rows,"画师候选");
            for(boolean show:new boolean[]{true,false}){
                assertConfidence(rows,"蓝天","94%",show);
                assertConfidence(rows,"初音未来","94%",show);
                assertConfidence(rows,"kantoku","88%",show);
                description(root,"辅助标注选项").performClick();
                assertEquals(show,item(ShadowPopupMenu.getLatestPopupMenu().getMenu(),"显示置信度").isChecked());
                popup("显示置信度");
            }
            assertConfidence(rows,"蓝天","94%",true);
            assertConfidence(rows,"初音未来","94%",true);
            assertConfidence(rows,"kantoku","88%",true);
        }
    }

    private static float dataLine(Rows rows,String title){
        return rows.adapter.lines().get(indexOf(rows,title+" · ")-1).proportion();
    }
    @Test public void dataLineFollowsSortScoreVisibilityAndItsOwnPreference()throws Exception{
        long tag=f.db.createTag("蓝天");
        f.store.link("blue_sky",tag);
        f.image("a","blue_sky=240");
        f.image("b","blue_sky=180");
        f.image("c","kimono=230");
        try(var host=f.open()){
            View root=host.get().findViewById(android.R.id.content);
            Rows rows=recommendationRows(root);
            assertEquals(.82f,dataLine(rows,"蓝天"),.0001f);
            for(var line:rows.adapter.lines())if(!line.key().startsWith("r:"))assertTrue(line.proportion()<0);
            description(root,"辅助标注选项").performClick();
            popup("显示置信度");
            assertTrue(dataLine(rows,"蓝天")<0);
            for(int sort:new int[]{AssistRank.SORT_COUNT,AssistRank.SORT_NAME,AssistRank.SORT_COUNT}){
                PopupWindow sorting=sortMenu(root);
                String name=sort==AssistRank.SORT_NAME?"名称":"推荐张数";
                assertTrue(ActivitySmokeTest.text(sorting.getContentView(),name).performClick());
                sorting.dismiss();
                settle();
                if(sort==AssistRank.SORT_NAME)assertTrue(dataLine(rows,"蓝天")<0);
                else assertEquals(2f/3,dataLine(rows,"蓝天"),.0001f);
            }
            description(root,"辅助标注选项").performClick();
            assertTrue(item(ShadowPopupMenu.getLatestPopupMenu().getMenu(),"显示标签数据线").isChecked());
            popup("显示标签数据线");
            assertTrue(dataLine(rows,"蓝天")<0);
        }
        try(var host=f.open()){
            assertTrue(dataLine(recommendationRows(host.get().findViewById(android.R.id.content)),"蓝天")<0);
        }
    }
    @Test public void ordinaryTagShowsTheMeanAndEachIndividualScore()throws Exception{
        long sky=f.db.createTag("蓝天");
        f.store.link("blue_sky",sky);
        f.image("a","blue_sky=240");
        f.image("b","blue_sky=200");
        try(var host=f.open()){
            Rows rows=recommendationRows(host.get().findViewById(android.R.id.content));
            View line=rows.bind(indexOf(rows,"蓝天 · "),null);
            assertNotNull(ActivitySmokeTest.text(line,"86%"));
            row(rows,"蓝天 · ");settle();
            Grid images=reviewGrid(dialog().getWindow().getDecorView());
            assertNotNull(ActivitySmokeTest.text(images.bind(0),"94%"));
            assertNotNull(ActivitySmokeTest.text(images.bind(1),"78%"));
            dialog().dismiss();
        }
        var empty=new AssistRank.Row(0,new AssistRank.Feature(0,"blue_sky",0),"Blue sky");
        assertFalse(AssistReviewController.scoredCandidate(empty));
        var rating=new AssistRank.Row(0,AssistRank.R16,"R16");
        rating.add(1,250);
        assertFalse(AssistReviewController.scoredCandidate(rating));
    }

    private static void assertConfidence(Rows rows,String title,String percent,boolean show){
        View row=rows.bind(indexOf(rows,title+" · "),null);
        assertEquals(show,ActivitySmokeTest.text(row,percent)!=null);
        row(rows,title+" · ");
        settle();
        assertConfidenceBadge(percent,show);
    }

    private static void assertConfidenceBadge(String percent,boolean show){
        AlertDialog sheet=dialog();
        Grid grid=reviewGrid(sheet.getWindow().getDecorView());
        View tile=grid.bind(0);
        View badge=ActivitySmokeTest.text(tile,percent);
        if(show){
            assertNotNull(badge);
            assertEquals(View.VISIBLE,badge.getVisibility());
            assertEquals(Gravity.BOTTOM|Gravity.END,((FrameLayout.LayoutParams)badge.getLayoutParams()).gravity);
        }else assertNull(badge);
        sheet.dismiss();
        settle();
    }

    @Test public void reviewViewerShowsAndUpdatesTheCurrentImageCheck()throws Exception{
        long sky=f.db.createTag("蓝天");f.store.link("blue_sky",sky);
        f.image("a","blue_sky=240");
        f.image("b","blue_sky=200");
        try(var host=f.open()){
            View root=host.get().findViewById(android.R.id.content);
            row(recommendationRows(root),"蓝天 · ");
            settle();
            View sheet=dialog().getWindow().getDecorView();
            Grid grid=reviewGrid(sheet);
            assertTrue(grid.tap(0));
            assertNull(Shadows.shadowOf(host.get()).getNextStartedActivityForResult());
            assertTrue(grid.bind(0).getContentDescription().toString().contains("未选"));
            assertTrue(grid.tap(0));
            assertTrue(grid.hold(0));
            var started=Shadows.shadowOf(host.get()).getNextStartedActivityForResult();
            assertNotNull(started);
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
                View unchecked=grid.bind(0);
                View checked=grid.bind(1);
                assertTrue(unchecked.getContentDescription().toString().contains("未选"));
                assertTrue(checked.getContentDescription().toString().contains("已选"));
                assertNull(child(unchecked,CheckBox.class));
                assertNull(child(checked,CheckBox.class));
                assertEquals(View.GONE,ActivitySmokeTest.text(unchecked,"✓").getVisibility());
                assertEquals(View.VISIBLE,ActivitySmokeTest.text(checked,"✓").getVisibility());
                action("加入本批");
                assertNotNull(containing(root,"待应用 1 项"));
            }
        }
    }

    @Test public void reviewUsesThreeEqualTextActionsAndAnchoredIgnoreKeepsSelection()throws Exception{
        long sky=f.db.createTag("蓝天");f.store.link("blue_sky",sky);f.image("a","blue_sky=240");
        try(var host=f.open()){
            row(recommendationRows(host.get().findViewById(android.R.id.content)),"蓝天 · ");settle();AlertDialog review=dialog();
            View root=review.getWindow().getDecorView();assertNotNull(ActivitySmokeTest.text(root,"加入本批"));assertNull(ActivitySmokeTest.text(root,"更多"));assertNotNull(ActivitySmokeTest.text(root,"不符合"));
            action("忽略标签");PopupMenu ignore=ShadowPopupMenu.getLatestPopupMenu();assertEquals(2,ignore.getMenu().size());ignore.dismiss();visible(review);
            assertEquals(1,reviewGrid(root).count());action("加入本批");assertNotNull(containing(host.get().findViewById(android.R.id.content),"待应用 1 项"));
        }
    }
    @Test public void localAndGlobalRecordsKeepSeparateRulesAndRestoreTheirOwnScope()throws Exception{
        Models.MediaItem image=f.image("a","kimono=240","blue_sky=240");
        try(var host=f.open()){
            Rows rows=recommendationRows(host.get().findViewById(android.R.id.content));ignoreLocal(rows);
            f.store.ignore(new AssistStore.Ignore(0,"blue_sky","blue sky"),true);call(host.get(),"refresh");
            row(list(records(host.get(),"本次忽略",1)),"kimono");assertEquals(1,reviewGrid(dialog().getWindow().getDecorView()).count());action("重新加入候选");
            assertEquals(1,f.store.ignores().size());row(list(records(host.get(),"全局忽略",1)),"blue sky");settle();assertEquals(1,reviewGrid(dialog().getWindow().getDecorView()).count());action("取消全局忽略");settle();
            assertTrue(f.store.ignores().isEmpty());assertTrue(f.store.tagsFor(image.id,false).isEmpty());row(rows,"blue sky · ");
        }
    }
    @Test public void globalRuleReplacesTheSameLocalIgnoreAndUnmatchedGlobalRulesRemainManageable()throws Exception{
        f.image("a","kimono=240");
        try(var host=f.open()){
            Rows rows=recommendationRows(host.get().findViewById(android.R.id.content));ignoreLocal(rows);
            f.store.ignore(new AssistStore.Ignore(0,"kimono","kimono"),true);f.store.ignore(new AssistStore.Ignore(0,"night","night"),true);call(host.get(),"refresh");
            AlertDialog root=records(host.get(),"本次忽略",0);
            action("全局忽略");assertEquals(2,list(root).getCount());
            row(list(root),"night");settle();assertEquals(0,reviewGrid(dialog().getWindow().getDecorView()).count());action("取消全局忽略");
            assertEquals(List.of(new AssistStore.Ignore(0,"kimono","kimono")),f.store.ignores());
        }
    }
    @Test public void recordSearchIgnoresHomeSearchAndCanAddAnotherGlobalRule()throws Exception{
        f.image("a","kimono=240");
        f.store.ignore(new AssistStore.Ignore(0,"blue_sky","蓝天"),true);
        f.store.ignore(new AssistStore.Ignore(0,"night","夜晚"),true);
        long tag=f.db.createTag("和服");
        try(var host=f.open()){
            AssistActivity screen=host.get();
            View root=screen.findViewById(android.R.id.content);
            description(root,"搜索推荐标签").performClick();
            EditText query=child(root,EditText.class);
            query.setText("不存在");
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100));
            settle();
            AlertDialog saved=records(screen,"全局忽略",2);
            EditText recordQuery=child(saved.getWindow().getDecorView(),EditText.class);
            recordQuery.setText("blue_sky");settle();
            assertEquals(1,list(saved).getCount());
            assertTrue(list(saved).getAdapter().getItem(0).toString().contains("蓝天"));
            recordQuery.setText("夜晚");settle();
            assertEquals(1,list(saved).getCount());
            assertTrue(list(saved).getAdapter().getItem(0).toString().contains("夜晚"));
            action("添加图库标签");
            row(list(dialog()),"和服");
            dialog().getButton(-1).performClick();
            settle();
            assertEquals("不存在",query.getText().toString());
            assertTrue(f.store.ignores().stream().anyMatch(it->it.tag()==tag));
            // Writing the new rule completes before the refreshed, filtered rows are published.
            for(int attempt=0;attempt<5&&!screen.recommendationsReady();attempt++){
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100));
                settle();
            }
            assertTrue(screen.recommendationsReady());
            records(screen,"全局忽略",3).dismiss();
        }
    }
    @Test public void localIgnoresSurviveRotationAndStartFreshOnTheNextVisit()throws Exception{
        f.image("a","kimono=240");
        try(var host=f.open()){
            ignoreLocal(recommendationRows(host.get().findViewById(android.R.id.content)));host.recreate();settle();
            records(host.get(),"本次忽略",1).dismiss();
        }
        try(var host=f.open()){records(host.get(),"本次忽略",0).dismiss();}
    }
    @Test public void localIgnoreFollowsANewMappingAndDoesNotDuplicateItsGlobalLibraryRule()throws Exception{
        f.image("a","kimono=240");try(var host=f.open()){
            Rows rows=recommendationRows(host.get().findViewById(android.R.id.content));ignoreLocal(rows);
            long tag=f.db.createTag("和装");f.store.link("kimono",tag);call(host.get(),"refresh");
            for(int n=0;n<rows.count();n++)assertFalse(rows.textAt(n).toString().contains("和装 · "));
            records(host.get(),"本次忽略",1).dismiss();f.store.ignore(new AssistStore.Ignore(tag,null,"和装"),true);call(host.get(),"refresh");
            AlertDialog root=records(host.get(),"本次忽略",0);action("全局忽略");
            assertEquals(1,list(root).getCount());root.dismiss();assertTrue(f.store.tagsFor(f.images.get(0).id,false).isEmpty());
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
            assertNotNull(containing(rootDecor,"2 个模型特征"));
            assertNotNull(containing(rootDecor,"图库标签"));
            assertNotNull(ActivitySmokeTest.text(rootDecor,"模型特征（标签）"));
            ListView table=child(rootDecor,ListView.class);
            row(table,"天空");AlertDialog edit=dialog();

            assertNotNull(containing(edit.getWindow().getDecorView(),"当前图库标签：天空"));
            ListView models=list(edit);
            assertEquals("天空 ← blue_sky",models.getAdapter().getItem(0).toString());
            action("更改映射对象");
            assertSame(edit,dialog());
            assertEquals("请先勾选要修改的映射",org.robolectric.shadows.ShadowToast.getTextOfLatestToast());
            models.performItemClick(null,0,0);action("更改映射对象");
            AlertDialog chooser=dialog();
            View chooserView=chooser.getWindow().getDecorView();
            assertNotNull(containing(chooserView,"为已选映射中的模型特征"));
            EditText tagSearch=child(chooserView,EditText.class);
            assertEquals(View.GONE,tagSearch.getVisibility());
            description(chooserView,"搜索图库标签").performClick();
            assertTrue(tagSearch.hasFocus());
            tagSearch.setText("天空");
            settle();
            assertNotNull(containing(chooserView,"匹配 1/1 项"));
            assertNull(containing(chooserView,"为已选映射中的模型特征"));
            chooser.cancel();settle();visible(edit);assertTrue(models.isItemChecked(0));
            description(edit.getWindow().getDecorView(),"添加映射").performClick();
            settle();
            AlertDialog add=dialog();
            View addRoot=add.getWindow().getDecorView();
            assertNotNull(containing(addRoot,"选择需要映射到当前图库标签的模型特征（标签）"));
            description(addRoot,"搜索模型特征").performClick();
            EditText featureSearch=child(addRoot,EditText.class);
            featureSearch.setText("blue_sky");
            settle();
            assertNotNull(containing(addRoot,"匹配 "));
            add.getButton(-2).performClick();settle();visible(edit);
            action("删除映射");
            AlertDialog deletion=dialog();
            assertNotNull(containing(deletion.getWindow().getDecorView(),"删除 1 项映射"));
            deletion.cancel();settle();visible(edit);
            edit.cancel();settle();assertFalse(edit.isShowing());assertFalse(page.get().isFinishing());assertEquals(2,f.store.mappings().size());
        }
    }
    @Test public void newMappingKeepsTwoIndependentSearchesAndWritesOnlyOnConfirm()throws Exception{
        long tag=f.db.createTag("天空");f.db.createTag("风景");f.image("a");
        try(var page=Robolectric.buildActivity(AssistMappingActivity.class,AssistMappingActivity.intent(f.context,f.store.engine)).setup()){
            settle();
            description(page.get().getWindow().getDecorView(),"新增映射").performClick();settle();
            AlertDialog first=dialog();
            View firstRoot=first.getWindow().getDecorView();
            assertNotNull(containing(firstRoot,"新增标签映射"));
            List<ListView> firstLists=collect(firstRoot,ListView.class);
            assertEquals(2,firstLists.size());
            GalleryInteractionTest.layout(firstRoot,first.getWindow().getAttributes().width,first.getWindow().getAttributes().height);
            assertTrue(firstLists.get(0).getHeight()>0);
            assertTrue(firstLists.get(1).getHeight()>0);
            assertTrue(Math.abs(firstLists.get(0).getWidth()-firstLists.get(1).getWidth())<=1);
            row(firstLists.get(0),"天空");
            assertFalse(first.getButton(-1).isEnabled());
            first.getButton(-2).performClick();
            settle();
            assertTrue(f.store.mappings().isEmpty());
            description(page.get().getWindow().getDecorView(),"新增映射").performClick();settle();
            AlertDialog add=dialog();
            View view=add.getWindow().getDecorView();
            List<EditText> fields=collect(view,EditText.class);
            List<ListView> lists=collect(view,ListView.class);
            fields.get(1).setText("blue_sky");
            settle();
            int matches=lists.get(1).getCount();
            fields.get(0).setText("天空");
            settle();
            assertEquals(1,lists.get(0).getCount());
            assertTrue(matches>0);
            assertEquals(matches,lists.get(1).getCount());
            row(lists.get(0),"天空");
            row(lists.get(1),"blue sky · blue_sky");
            assertNotNull(containing(view,"←"));
            assertTrue(add.getButton(-1).isEnabled());
            assertTrue(f.store.mappings().isEmpty());
            add.getButton(-1).performClick();
            settle();
            assertEquals("新增映射成功",org.robolectric.shadows.ShadowToast.getTextOfLatestToast());
            assertEquals(Long.valueOf(tag),f.store.mappings().get("blue_sky"));
            ListView table=child(page.get().getWindow().getDecorView(),ListView.class);
            assertEquals("天空 blue_sky",table.getAdapter().getItem(0).toString());
        }
    }
    @Test public void mappingsFilterByTypeAndTranslatedNameWithoutChangingRecords()throws Exception{
        long a=f.db.createTag("服饰"),b=f.db.createTag("人物"),c=f.db.createTag("作者");
        f.store.map("long_hair",a);
        f.store.map("character:remilia_scarlet",b);
        f.store.map("artist:kantoku",c);
        try(var host=Robolectric.buildActivity(AssistMappingActivity.class,AssistMappingActivity.intent(f.context,f.store.engine)).setup()){
            settle();
            View root=host.get().getWindow().getDecorView();
            ListView list=child(root,ListView.class);
            assertEquals(3,list.getCount());
            ActivitySmokeTest.text(root,"角色").performClick();
            assertEquals(1,list.getCount());
            assertEquals(b,list.getAdapter().getItemId(0));
            host.get().toggleSearch();
            child(root,EditText.class).setText("蕾米莉亚");
            settle();
            assertEquals(1,list.getCount());
            ActivitySmokeTest.text(root,"画师").performClick();
            assertEquals(0,list.getCount());
            host.get().toggleSearch();
            assertEquals(c,list.getAdapter().getItemId(0));
            assertEquals(3,f.store.mappings().size());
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
            assertEquals(List.of("修改映射","删除映射"),labels(activity.openMoreMenu()));
            ShadowPopupMenu.getLatestPopupMenu().dismiss();
            assertNotNull(ActivitySmokeTest.text(root,"图库标签 ↑"));
            ActivitySmokeTest.text(root,"图库标签 ↑").performClick();
            assertNotNull(ActivitySmokeTest.text(root,"图库标签 ↑"));
            ActivitySmokeTest.text(root,"图库标签 ↑").performClick();
            assertNotNull(ActivitySmokeTest.text(root,"图库标签 ↓"));
            ActivitySmokeTest.text(root,"模型特征（标签）").performClick();
            assertTrue(table.getAdapter().getItem(0).toString().startsWith("天空 "));
            ActivitySmokeTest.text(root,"模型特征（标签） ↑").performClick();
            assertTrue(table.getAdapter().getItem(0).toString().startsWith("风景 "));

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
            searchInput.setText("blue sky");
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
            assertNotNull(ActivitySmokeTest.text(edit.getWindow().getDecorView(),"更改映射对象"));
            edit.cancel();settle();

            // More menu -> 删除映射 enters selection mode -> select row -> 删除所选 -> confirm
            activity.openMoreMenu();popup("删除映射");
            table.performItemClick(null,0,table.getAdapter().getItemId(0));
            PopupMenu singleMenu=activity.openMoreMenu();
            assertEquals(List.of("修改所选","删除所选"),labels(singleMenu));
            assertTrue(item(singleMenu.getMenu(),"修改所选").isEnabled());
            ShadowPopupMenu.getLatestPopupMenu().dismiss();
            table.performItemClick(null,1,table.getAdapter().getItemId(1));
            PopupMenu multiMenu=activity.openMoreMenu();
            assertEquals(List.of("修改所选","删除所选"),labels(multiMenu));
            assertFalse(item(multiMenu.getMenu(),"修改所选").isEnabled());
            ShadowPopupMenu.getLatestPopupMenu().dismiss();
            table.performItemClick(null,1,table.getAdapter().getItemId(1));
            activity.openMoreMenu();popup("删除所选");
            AlertDialog confirm=dialog();
            confirm.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            settle();
            assertFalse(f.store.mappings().containsKey("scenery"));
            for(int attempt=0;attempt<3&&table.getCount()!=2;attempt++)settle();
            assertEquals(2,table.getCount());
            assertEquals("删除映射成功",org.robolectric.shadows.ShadowToast.getTextOfLatestToast());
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
            Rows rows=recommendationRows(root);
            row(rows,"发现新特征");
            settle();
            rows.view.forceLayout();
            GalleryInteractionTest.layout(rows.view,rows.view.getWidth(),rows.view.getHeight());
            int kimonoPos=indexOf(rows,"kimono · ");
            rows.jump(kimonoPos,0);
            rows.view.forceLayout();
            GalleryInteractionTest.layout(rows.view,rows.view.getWidth(),rows.view.getHeight());
            int beforeFirst=rows.first();
            assertTrue("Expected scrolled position inside discovery section",beforeFirst>=kimonoPos&&beforeFirst>0);

            row(rows,"kimono · ");
            settle();
            AlertDialog preview=reviewCandidate();
            action("新建标签");
            AlertDialog inputDialog=dialog();
            inputDialog.getButton(-1).performClick();
            View review=awaitLinkedReview(preview,"加入本批");
            assertNotNull(containing(review,"核对标签"));
            assertTrue(ActivitySmokeTest.text(review,"加入本批").performClick());
            for(int i=0;i<6;i++){
                settle();
                if(host.get().recommendationsReady())break;
            }
            assertTrue(host.get().recommendationsReady());
            rows.view.forceLayout();
            GalleryInteractionTest.layout(rows.view,rows.view.getWidth(),rows.view.getHeight());

            assertFalse("Preview dialog must not re-appear after 加入本批",preview.isShowing());
            assertTrue("List must not reset to top after confirming a new tag (was "+beforeFirst+", now "+rows.first()+")",
                    rows.first()>=beforeFirst-1&&rows.first()>0);
            assertNotNull(containing(root,"待应用 1 项"));
        }
    }
    @Test public void ignoreManagerCancelReturnsThroughChooserAndConfirmationWithoutSaving()throws Exception{
        f.db.createTag("天空");f.image("a");f.store.ignore(new AssistStore.Ignore(0,"kimono","和服"),true);
        try(var host=f.open()){
            AlertDialog root=records(host.get(),"全局忽略",1);
            action("添加图库标签");settle();AlertDialog chooser=dialog();EditText search=child(chooser.getWindow().getDecorView(),EditText.class);search.setText("天空");row(list(chooser),"天空");AlertDialog confirmation=dialog();confirmation.getButton(-2).performClick();settle();visible(chooser);assertEquals("天空",search.getText().toString());chooser.cancel();settle();visible(root);
            assertEquals(1,f.store.ignores().size());root.cancel();settle();assertFalse(root.isShowing());
        }
    }
    @Test public void toolbarMenuUsesOrderedSectionsAndOnlyTheCurrentEntries()throws Exception{
        f.image("a");try(var host=f.open()){
            description(host.get().findViewById(android.R.id.content),"辅助标注选项").performClick();Menu menu=ShadowPopupMenu.getLatestPopupMenu().getMenu();
            List<String> actual=new ArrayList<>();for(int n=0;n<menu.size();n++)actual.add(menu.getItem(n).getTitle().toString());
            List<String> expected=new ArrayList<>(List.of("模型与任务","模型任务管理"));
            expected.add("模型加速配置");
            expected.addAll(List.of("标签映射与记录","标签映射","忽略与不符合",
                    "显示设置","翻译模型标签","显示置信度","显示标签数据线","仅显示已有标签","显示快捷加入",
                    "最低推荐张数","本批操作","批量加入高置信推荐","撤销上一批标签标注"));
            assertEquals(expected,actual);
            for(String heading:List.of("模型与任务","标签映射与记录","显示设置","本批操作"))assertFalse(item(menu,heading).isEnabled());
        }
    }
    @Test public void cancellingCreateAndLinkKeepsTheSameReviewAndManualPicks()throws Exception{
        f.image("a","kimono=240");f.image("b","kimono=230");
        try(var host=f.open()){
            Rows rows=recommendationRows(host.get().findViewById(android.R.id.content));
            row(rows,"发现新特征");row(rows,"kimono · ");
            var review=reviewCandidate();
            View root=review.getWindow().getDecorView();
            Grid grid=reviewGrid(root);
            assertTrue(grid.tap(0));
            action("新建标签");
            dialog().getButton(-2).performClick();settle();visible(review);
            assertTrue(TagDraft.load(f.db,List.of()).tags.isEmpty());
            assertTrue(ActivitySmokeTest.text(root,"关联已有").performClick());
            settle();
            assertNotSame(review,dialog());
            dialog().cancel();settle();visible(review);
            assertSame(grid.view,reviewGrid(root).view);
            assertNotNull(containing(root,"已选 1 / 2"));
            assertTrue(f.store.mappings().isEmpty());
            assertTrue(host.get().stateHolder().staged.isEmpty());
        }
    }
    static AlertDialog records(AssistActivity screen,String group,int count){
        description(screen.findViewById(android.R.id.content),"辅助标注选项").performClick();
        popup("忽略与不符合");
        AlertDialog root=dialog();
        action(group);
        assertEquals(count,list(root).getCount());
        return root;
    }

    private static PopupWindow sortMenu(View root){
        assertTrue(root.findViewById(R.id.btnSort).performClick());
        return Shadows.shadowOf(RuntimeEnvironment.getApplication()).getLatestPopupWindow();
    }
    static int indexOf(Rows rows,String prefix){
        for(int n=1;n<rows.count();n++)if(rows.textAt(n).startsWith(prefix))return n;
        throw new AssertionError("Missing "+prefix);
    }
    static int indexOf(ListView list,String prefix){for(int n=0;n<list.getCount();n++)if(list.getAdapter().getItem(n).toString().startsWith(prefix))return n;throw new AssertionError("Missing "+prefix);}
    @Test public void confidenceIsDefaultAndTheNameChoiceIsRememberedWithoutRescanning()throws Exception{
        long a=f.db.createTag("甲"),b=f.db.createTag("乙");f.store.link("blue_sky",a);f.store.link("sky",b);
        f.image("a","blue_sky=160","sky=250");f.image("b","blue_sky=160","sky=80");
        try(var host=f.open()){
            Rows rows=recommendationRows(host.get().findViewById(android.R.id.content));assertTrue(indexOf(rows,"乙 · ")<indexOf(rows,"甲 · "));
            PopupWindow sorting=sortMenu(host.get().findViewById(android.R.id.content));
            assertTrue(ActivitySmokeTest.text(sorting.getContentView(),"默认").isSelected());
            assertTrue(ActivitySmokeTest.text(sorting.getContentView(),"名称").performClick());
            assertTrue(ActivitySmokeTest.text(sorting.getContentView(),"升序").isSelected());
            sorting.dismiss();settle();assertTrue(indexOf(rows,"甲 · ")<indexOf(rows,"乙 · "));
        }
        try(var host=f.open()){
            View root=host.get().findViewById(android.R.id.content);
            Rows rows=recommendationRows(root);
            assertTrue(indexOf(rows,"甲 · ")<indexOf(rows,"乙 · "));assertFalse(AssistScanService.running);
            PopupWindow sorting=sortMenu(root);
            assertTrue(ActivitySmokeTest.text(sorting.getContentView(),"名称").isSelected());
            assertTrue(ActivitySmokeTest.text(sorting.getContentView(),"默认").performClick());
            sorting.dismiss();settle();
            assertTrue(indexOf(rows,"乙 · ")<indexOf(rows,"甲 · "));
            assertFalse(host.get().getSharedPreferences("assist",0).contains("recommendationSort"));
        }
    }
    @Test public void recommendationCountSortIsRememberedWithoutRescanning()throws Exception{
        long a=f.db.createTag("甲"),b=f.db.createTag("乙");f.store.link("blue_sky",a);f.store.link("sky",b);
        f.image("a","blue_sky=160","sky=250");f.image("b","blue_sky=160");
        try(var host=f.open()){
            Rows rows=recommendationRows(host.get().findViewById(android.R.id.content));
            assertTrue(indexOf(rows,"乙 · ")<indexOf(rows,"甲 · "));
            PopupWindow sorting=sortMenu(host.get().findViewById(android.R.id.content));
            assertTrue(ActivitySmokeTest.text(sorting.getContentView(),"推荐张数").performClick());
            assertTrue(ActivitySmokeTest.text(sorting.getContentView(),"降序").isSelected());
            assertTrue(ActivitySmokeTest.text(sorting.getContentView(),"降序").performClick());settle();
            assertTrue(indexOf(rows,"甲 · ")<indexOf(rows,"乙 · "));
        }
        try(var host=f.open()){
            Rows rows=recommendationRows(host.get().findViewById(android.R.id.content));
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
    @Test public void manualConfidenceOrderFollowsVisiblePercentageAndKeepsMissingScoresLast()throws Exception{
        f.image("a");
        try(var host=f.open()){
            AssistActivity screen=host.get();
            View root=screen.findViewById(android.R.id.content);
            var blue=new AssistRank.Feature(0,"blue_sky",0);
            var personal=new AssistRank.Row(1,blue,"蓝天");
            var raw=new AssistRank.Row(2,blue,"晴天");
            var unknown=new AssistRank.Row(3,blue,"无分");
            personal.scores.add(1,250,200,blue);
            raw.scores.add(1,220,220,blue);
            unknown.scores.add(1,170,-1,blue);
            screen.currentResult().known.addAll(List.of(personal,raw,unknown));
            screen.render();settle();
            Rows rows=recommendationRows(root);
            assertTrue(indexOf(rows,"蓝天 · ")<indexOf(rows,"晴天 · "));
            PopupWindow sorting=sortMenu(root);
            assertTrue(ActivitySmokeTest.text(sorting.getContentView(),"置信度").performClick());settle();
            assertTrue(indexOf(rows,"晴天 · ")<indexOf(rows,"蓝天 · "));
            assertTrue(indexOf(rows,"蓝天 · ")<indexOf(rows,"无分 · "));
            assertTrue(ActivitySmokeTest.text(sorting.getContentView(),"升序").performClick());settle();
            assertTrue(indexOf(rows,"蓝天 · ")<indexOf(rows,"晴天 · "));
            assertTrue(indexOf(rows,"晴天 · ")<indexOf(rows,"无分 · "));
        }
    }
    @Test public void existingNamesUseTheThemeAccentInGeneralCharacterAndArtistRows()throws Exception{
        long general=f.db.createTag("蓝天"),role=f.db.createTag("初音未来");f.store.link("blue_sky",general);f.store.link("character:hatsune_miku",role);f.store.createLinkedTag("artist:kantoku","kantoku");
        f.image("a","blue_sky=220","cloud=210","hatsune_miku=230","kantoku=100");
        try(var host=f.open()){
            Rows rows=recommendationRows(host.get().findViewById(android.R.id.content));assertNotNull(f.db.getTag(general));
            assertExistingName(host.get(),rows,"蓝天 · ");
            row(rows,"角色候选");
            assertExistingName(host.get(),rows,"初音未来 · ");
            row(rows,"画师候选");
            View recycled=assertExistingName(host.get(),rows,"kantoku · ");
            row(rows,"发现新特征");
            View novel=rows.bind(indexOf(rows,"cloud · "),recycled);
            assertSame(recycled,novel);
            TextView unknown=candidateTitle(novel);
            assertFalse(unknown.getText() instanceof android.text.Spanned);assertEquals(host.get().getColor(R.color.text),unknown.getCurrentTextColor());
        }
    }
    private static TextView candidateTitle(View cell){
        return (TextView)(cell instanceof ViewGroup group?group.getChildAt(0):cell);
    }
    private static View assertExistingName(Activity activity,Rows rows,String prefix){
        View cell=rows.bind(indexOf(rows,prefix),null);
        TextView text=candidateTitle(cell);
        assertTrue(text.getText() instanceof android.text.Spanned);
        var value=(android.text.Spanned)text.getText();var spans=value.getSpans(0,value.length(),android.text.style.ForegroundColorSpan.class);assertEquals(1,spans.length);assertEquals(activity.getColor(R.color.dialog_action),spans[0].getForegroundColor());assertEquals(prefix.indexOf(" ·"),value.getSpanEnd(spans[0]));return cell;
    }
    @Test public void closingNewTagReviewPreservesTheDefinitionWithoutReopeningPreview()throws Exception{
        Models.MediaItem image=f.image("a","kimono=240");try(var host=f.open()){
            Rows rows=recommendationRows(host.get().findViewById(android.R.id.content));
            row(rows,"发现新特征");row(rows,"kimono · ");
            var review=reviewCandidate();
            var grid=reviewGrid(review.getWindow().getDecorView()).view;
            action("新建标签");dialog().getButton(-1).performClick();
            assertSame(grid,reviewGrid(awaitLinkedReview(review,"加入本批")).view);
            review.cancel();settle();
            assertFalse(review.isShowing());
            assertFalse(host.get().workflow().reviewing());
            assertNotNull(TagDraft.load(f.db,List.of()).names.get("kimono"));
            assertTrue(f.store.tagsFor(image.id,false).isEmpty());
            assertTrue(host.get().stateHolder().staged.isEmpty());
        }
    }
    @Test public void rejectingReturnsThroughConfirmationAndRetainsTheCheckboxSelection()throws Exception{
        Models.MediaItem a=f.image("a","kimono=240"),b=f.image("b","kimono=240");try(var host=f.open()){
            Rows rows=recommendationRows(host.get().findViewById(android.R.id.content));row(rows,"发现新特征");row(rows,"kimono · ");AlertDialog preview=dialog();action("不符合");AlertDialog marking=dialog();
            assertNotNull(containing(marking.getWindow().getDecorView(),"已选 0 / 2"));
            Grid grid=reviewGrid(marking.getWindow().getDecorView());grid.tap(1);action("记为不符合");dialog().getButton(-2).performClick();settle();visible(marking);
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
            preview.popup("忽略标签",v->{}).open("不符合",()->{}).review(()->{}).show();
            View decor=preview.dialog.getWindow().getDecorView();int width=preview.dialog.getWindow().getAttributes().width,height=preview.dialog.getWindow().getAttributes().height;GalleryInteractionTest.layout(decor,width,height);
            assertTrue(preview.grid.getHeight()>Ui.dp(activity,360));assertEquals(3,preview.actions.getChildCount());
            for(int n=0;n<3;n++){
                View button=preview.actions.getChildAt(n);
                assertEquals(List.of("忽略标签","不符合","核对").get(n),((TextView)button).getText().toString());
                assertTrue(button.getHeight()>=Ui.dp(activity,34));
                assertTrue(button.getWidth()>=Ui.dp(activity,48));
                assertEquals(ViewGroup.LayoutParams.WRAP_CONTENT,button.getLayoutParams().width);
                assertEquals(preview.actions.getChildAt(0).getTop(),button.getTop());
                if(n>0)assertTrue(button.getLeft()-preview.actions.getChildAt(n-1).getRight()>=Ui.dp(activity,8));
                assertEquals(n==2?GalleryPalette.of(activity).onFill:GalleryPalette.action(activity),((TextView)button).getCurrentTextColor());
            }
            assertEquals(preview.actions.getWidth(),preview.actions.getChildAt(2).getRight());
            File destination=new File("build/qa/assist17-preview-"+theme+".png");destination.getParentFile().mkdirs();Bitmap rendered=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888);decor.draw(new Canvas(rendered));try(var output=new FileOutputStream(destination)){rendered.compress(Bitmap.CompressFormat.PNG,100,output);}rendered.recycle();preview.dialog.dismiss();
            AssistImageSheet review=new AssistImageSheet(activity,"核对标签",images,new LinkedHashSet<>(List.of(1L)),id->{});review.action("加入本批",()->{}).open("不符合",()->{}).popup("忽略标签",v->{}).show();GalleryInteractionTest.layout(review.dialog.getWindow().getDecorView(),width,height);
            assertEquals(height,review.dialog.getWindow().getAttributes().height);assertEquals(((TextView)review.actions.getChildAt(0)).getTextSize(),((TextView)review.actions.getChildAt(1)).getTextSize(),.01f);assertEquals(((TextView)review.actions.getChildAt(1)).getTextSize(),((TextView)review.actions.getChildAt(2)).getTextSize(),.01f);assertTrue(review.grid.getHeight()>Ui.dp(activity,360));review.dialog.dismiss();
            AssistImageSheet small=new AssistImageSheet(activity,"少量推荐",images.subList(0,3),null,id->{});small.popup("忽略标签",v->{}).open("不符合",()->{}).review(()->{}).show();
            int smallHeight=small.dialog.getWindow().getAttributes().height;GalleryInteractionTest.layout(small.dialog.getWindow().getDecorView(),width,smallHeight);
            assertTrue(smallHeight<height-Ui.dp(activity,180));assertTrue(small.grid.getHeight()<=reviewGrid(small.grid).adapter.edge()+Ui.dp(activity,4));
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
                    int visibleRows=(amount+2)/3,expected=visibleRows*reviewGrid(panel.grid).adapter.edge()+(visibleRows-1)*reviewGrid(panel.grid).adapter.gap();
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
                View root=mapping.getWindow().getDecorView();
                View change=ActivitySmokeTest.text(root,"更改映射对象"),add=description(root,"添加映射"),remove=ActivitySmokeTest.text(root,"删除映射");
                assertNotNull(add);
                assertEquals(add.getRight(),((View)add.getParent()).getWidth());
                assertTrue(change.getLeft()<remove.getLeft());
                assertEquals(change.getTop(),remove.getTop());
                assertTrue(add.getParent()!=change.getParent());
                mapping.cancel();settle();
            }
        }
    }
}
