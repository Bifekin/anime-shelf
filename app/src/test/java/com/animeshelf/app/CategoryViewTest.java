package com.animeshelf.app;

import android.content.Context;
import android.content.Intent;
import android.view.View;
import android.widget.GridView;
import android.widget.PopupWindow;
import android.widget.TextView;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.util.ReflectionHelpers;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="w320dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class CategoryViewTest {
    @Test public void allCategoryToolbarsOfferThreeViewsAndApplyColumnsFromSubmenu() throws Exception{
        new ActivitySmokeTest().setup();
        Context context=RuntimeEnvironment.getApplication();
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class,
                new Intent(context,MainActivity.class).putExtra("section",1)).setup()){
            MainActivity activity=host.get();
            String[] browsers={"albumBrowser","tagBrowser","folderBrowser","folderBrowser","ratingBrowser"};
            for(int section=1;section<=5;section++){
                activity.showSection(section);
                Object browser=ReflectionHelpers.getField(activity,browsers[section-1]);
                View grid=browser instanceof View?(browser instanceof GridView || browser instanceof androidx.recyclerview.widget.RecyclerView?(View)browser:ReflectionHelpers.getField(browser,"grid")):ReflectionHelpers.getField(browser,"grid");
                View button=activity.findViewById(R.id.btnView);
                openViews(activity,section);
                PopupWindow modes=latest();
                assertNotNull(ActivitySmokeTest.text(modes.getContentView(),"更改视图"));
                TextView tiles=(TextView)ActivitySmokeTest.text(modes.getContentView(),"网格视图");
                assertNotNull(tiles.getCompoundDrawablesRelative()[2]);
                assertEquals(14,tiles.getTextSize(),0.01);
                assertTrue(tiles.getBackground() instanceof android.graphics.drawable.RippleDrawable);
                assertEquals(0,tiles.getPaintFlags()&android.graphics.Paint.UNDERLINE_TEXT_FLAG);
                assertTrue(modes.getWidth()>=192);
                TextView list=(TextView)ActivitySmokeTest.text(modes.getContentView(),section==2?"增强列表视图":"列表视图");
                assertNotNull(list);
                assertNotNull(ActivitySmokeTest.text(modes.getContentView(),"大缩略图"));
                tiles.performClick();
                PopupWindow columns=latest();
                assertNotSame(modes,columns);
                assertFalse(modes.isShowing());
                assertNotNull(ActivitySmokeTest.text(columns.getContentView(),"2 列"));
                assertNotNull(ActivitySmokeTest.text(columns.getContentView(),"3 列"));
                ActivitySmokeTest.text(columns.getContentView(),"4 列").performClick();
                assertFalse(modes.isShowing());
                GalleryInteractionTest.layout(grid,320,700);
                assertEquals(4,columnCount(grid));
                openViews(activity,section);
                ActivitySmokeTest.text(latest().getContentView(),"大缩略图").performClick();
                GalleryInteractionTest.layout(grid,320,700);
                assertEquals(1,columnCount(grid));
                openViews(activity,section);
                ActivitySmokeTest.text(latest().getContentView(),section==2?"增强列表视图":"列表视图").performClick();
                GalleryInteractionTest.layout(grid,320,700);
                assertEquals(1,columnCount(grid));
            }
        }
    }

    private static int columnCount(View grid){
        if(grid instanceof GridView)return ((GridView)grid).getNumColumns();
        if(grid instanceof androidx.recyclerview.widget.RecyclerView){
            androidx.recyclerview.widget.RecyclerView.LayoutManager lm=((androidx.recyclerview.widget.RecyclerView)grid).getLayoutManager();
            if(lm instanceof androidx.recyclerview.widget.GridLayoutManager)return ((androidx.recyclerview.widget.GridLayoutManager)lm).getSpanCount();
        }
        throw new AssertionError("Unsupported grid view: "+grid);
    }

    @Test public void submenusPreferTheRightAndUseTheLeftWhenNeeded(){
        android.graphics.Rect frame=new android.graphics.Rect(8,24,368,800);
        android.graphics.Rect right=ToolbarChoices.submenuBounds(frame,16,208,144,62);
        assertEquals(208,right.left);
        assertEquals(352,right.right);
        android.graphics.Rect left=ToolbarChoices.submenuBounds(frame,140,332,144,62);
        assertEquals(8,left.left);
        assertEquals(140,left.right);
        android.graphics.Rect narrow=ToolbarChoices.submenuBounds(new android.graphics.Rect(0,0,280,500),
                70,262,192,164);
        assertEquals(0,narrow.left);
        assertTrue(narrow.right<=280);
    }

    @Test public void sharedCardCaptionsScaleWithGridDensityAndTagListShowsGroups(){
        Context context=RuntimeEnvironment.getApplication();
        androidx.recyclerview.widget.RecyclerView grid=new androidx.recyclerview.widget.RecyclerView(context);
        androidx.recyclerview.widget.GridLayoutManager lm=new androidx.recyclerview.widget.GridLayoutManager(context,2);
        grid.setLayoutManager(lm);
        TagAdapter adapter=new TagAdapter(context);
        Models.Tag tag=new Models.Tag();
        tag.name="标签";
        tag.groupNames="角色组";
        adapter.setItems(java.util.Collections.singletonList(tag));
        grid.setAdapter(adapter);
        adapter.presentation(CategoryView.GRID,2);
        GalleryInteractionTest.layout(grid,320,700);
        TagAdapter.Holder vh=adapter.onCreateViewHolder(grid,CategoryView.GRID);
        adapter.onBindViewHolder(vh,0);
        View tile=vh.card;
        CoverCards.Holder holder=(CoverCards.Holder)tile.getTag();
        float large=holder.name.getTextSize();
        lm.setSpanCount(4);
        adapter.presentation(CategoryView.GRID,4);
        GalleryInteractionTest.layout(grid,320,700);
        adapter.onBindViewHolder(vh,0);
        assertSame(tile,vh.card);
        assertTrue(large>holder.name.getTextSize());
        adapter.presentation(CategoryView.LIST,1);
        adapter.onBindViewHolder(vh,0);
        CoverCards.Holder list=(CoverCards.Holder)vh.card.getTag();
        assertEquals("角色组",list.extra.getText().toString());
        assertEquals(View.VISIBLE,list.extra.getVisibility());
        assertEquals(16,list.name.getTextSize(),0.01);
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void longCollectionNamesKeepTheCountAfterTheEllipsis(){
        Context context=RuntimeEnvironment.getApplication();
        GridView grid=new GridView(context);
        grid.setNumColumns(4);
        GalleryInteractionTest.layout(grid,320,700);
        View tile=CoverCards.collection(context,null,grid,CategoryView.GRID,
                "一个需要在固定字号下截断以保留媒体数量的超长名称".repeat(10),12345,"",null);
        GalleryInteractionTest.layout(tile,76,76);
        CoverCards.Holder holder=(CoverCards.Holder)tile.getTag();
        assertTrue(holder.name.getText()+" at "+holder.name.getWidth()+" px",holder.name.getText().toString().endsWith("… 12345"));
        assertEquals(12,holder.name.getTextSize(),0.01);
        assertEquals(View.GONE,holder.detail.getVisibility());
    }

    @Test public void collectionSuffixUsesSmallerMutedSpanWhilePreservingTextAndPrimaryColor(){
        Context context=RuntimeEnvironment.getApplication();
        GridView grid=new GridView(context);
        grid.setNumColumns(3);
        GalleryInteractionTest.layout(grid,320,700);

        View gridTile=CoverCards.collection(context,null,grid,CategoryView.GRID,"智能作品",12,"",null,3);
        CoverCards.Holder gh=(CoverCards.Holder)gridTile.getTag();
        assertEquals("智能作品 12",gh.name.getText().toString());
        assertEquals(android.graphics.Color.WHITE,gh.name.getCurrentTextColor());
        assertTrue(gh.name.getText() instanceof android.text.Spanned);
        android.text.Spanned gSpanned=(android.text.Spanned)gh.name.getText();
        android.text.style.RelativeSizeSpan[] gSizes=gSpanned.getSpans(0,gSpanned.length(),android.text.style.RelativeSizeSpan.class);
        android.text.style.ForegroundColorSpan[] gColors=gSpanned.getSpans(0,gSpanned.length(),android.text.style.ForegroundColorSpan.class);
        assertEquals(1,gSizes.length);
        assertEquals(0.75f,gSizes[0].getSizeChange(),0.001f);
        assertEquals("智能作品".length(),gSpanned.getSpanStart(gSizes[0]));
        assertEquals(gSpanned.length(),gSpanned.getSpanEnd(gSizes[0]));
        assertEquals(1,gColors.length);
        assertEquals(0xCCFFFFFF,gColors[0].getForegroundColor());

        View listTile=CoverCards.collection(context,null,grid,CategoryView.LIST,"智能作品",12,"智能相册",null,1);
        CoverCards.Holder lh=(CoverCards.Holder)listTile.getTag();
        assertEquals("智能作品 12",lh.name.getText().toString());
        assertTrue(lh.name.getText() instanceof android.text.Spanned);
        android.text.Spanned lSpanned=(android.text.Spanned)lh.name.getText();
        android.text.style.ForegroundColorSpan[] lColors=lSpanned.getSpans(0,lSpanned.length(),android.text.style.ForegroundColorSpan.class);
        assertEquals(1,lColors.length);
        assertEquals(context.getColor(R.color.muted),lColors[0].getForegroundColor());
    }

    private static void openViews(MainActivity activity,int section){
        if(section==1||section==2){
            assertEquals(View.GONE,activity.findViewById(R.id.btnView).getVisibility());
            activity.findViewById(R.id.topBadge).performClick();
            android.widget.PopupMenu menu=org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu();
            assertEquals("更改视图",menu.getMenu().findItem(10).getTitle());
            menu.getMenu().performIdentifierAction(10,0);
        }else assertTrue(activity.findViewById(R.id.btnView).performClick());
    }
    private static PopupWindow latest(){
        return Shadows.shadowOf(RuntimeEnvironment.getApplication()).getLatestPopupWindow();
    }
}
