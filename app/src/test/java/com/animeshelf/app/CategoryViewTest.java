package com.animeshelf.app;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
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
import java.io.File;
import java.io.FileOutputStream;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="w320dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class CategoryViewTest {
    @Test public void allCategoryToolbarsApplyColumnsAndViewsInOneStep() throws Exception{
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
                openViews(activity,section);
                PopupWindow modes=latest();
                assertNotNull(ActivitySmokeTest.text(modes.getContentView(),"更改视图"));
                TextView tiles=(TextView)ActivitySmokeTest.text(modes.getContentView(),"4 列");
                assertNotNull(ActivitySmokeTest.text(modes.getContentView(),"2 列"));
                assertNotNull(ActivitySmokeTest.text(modes.getContentView(),"3 列"));
                assertTrue(tiles.getBackground() instanceof android.graphics.drawable.RippleDrawable);
                assertEquals(0,tiles.getPaintFlags()&android.graphics.Paint.UNDERLINE_TEXT_FLAG);
                assertTrue(modes.getWidth()>=192);
                TextView list=(TextView)ActivitySmokeTest.text(modes.getContentView(),section==2?"增强列表视图":"列表视图");
                assertNotNull(list);
                assertNotNull(ActivitySmokeTest.text(modes.getContentView(),"大缩略图"));
                tiles.performClick();
                assertFalse(modes.isShowing());
                GalleryInteractionTest.layout(grid,320,700);
                assertEquals(4,columnCount(grid));
                openViews(activity,section);
                assertTrue(ActivitySmokeTest.text(latest().getContentView(),"4 列").isSelected());
                ActivitySmokeTest.text(latest().getContentView(),"大缩略图").performClick();
                GalleryInteractionTest.layout(grid,320,700);
                assertEquals(1,columnCount(grid));
                openViews(activity,section);
                assertTrue(ActivitySmokeTest.text(latest().getContentView(),"大缩略图").isSelected());
                assertFalse(ActivitySmokeTest.text(latest().getContentView(),"4 列").isSelected());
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

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers="zh-rCN-w360dp-h800dp-night-mdpi")
    public void collectionTitleUsesSpaceOnLargeTilesAndShrinksAgainOnReuse() throws Exception {
        Context c=RuntimeEnvironment.getApplication();
        GridView parent=new GridView(c);
        GalleryInteractionTest.layout(parent,360,620);
        String title="设定集与角色立绘插画差分特别合集";
        View card=CoverCards.collection(c,null,parent,CategoryView.GRID,title,123,"",null,3);
        CoverCards.Holder h=(CoverCards.Holder)card.getTag();
        int side=h.targetHeight;
        GalleryInteractionTest.layout(card,side,side);
        assertEquals(2,h.name.getLineCount());
        assertTrue(h.name.getText().toString(),h.name.getText().toString().endsWith("… 123"));
        assertEquals(0,h.name.getLayout().getEllipsisCount(1));
        assertTrue(((View)h.name.getParent()).getHeight()<=side/2);
        assertEquals(title+"，123",card.getContentDescription().toString());
        h.image.setBackgroundColor(0xffc0c7d7);
        render(card,"collection-three",0xff12161d);
        assertSame(card,CoverCards.collection(c,card,parent,CategoryView.GRID,title,1,"",null,4));
        GalleryInteractionTest.layout(card,h.targetHeight,h.targetHeight);
        assertEquals(1,h.name.getLineCount());
        assertTrue(h.name.getText().toString().endsWith("… 1"));
        assertSame(card,CoverCards.collection(c,card,parent,CategoryView.GRID,"角色",8,"",null,2));
        GalleryInteractionTest.layout(card,h.targetHeight,h.targetHeight);
        assertEquals(1,h.name.getLineCount());
        assertEquals("角色 8",h.name.getText().toString());
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers="zh-rCN-w320dp-h640dp-notnight-mdpi",fontScale=1.5f)
    public void largeTextChoicesStayVisibleAndRememberCategoryIndependently() throws Exception {
        try(var host=Robolectric.buildActivity(android.app.Activity.class).setup().visible()){
            var a=host.get();
            Ui.prepare(a);
            var anchor=Ui.button(a,"视图");
            a.setContentView(anchor);
            var prefs=a.getSharedPreferences("display",0);
            prefs.edit().putInt("tagView",1).putInt("albumView",0).putInt("albumColumns",3).commit();
            int[] refreshes={0};
            PopupWindow popup=CategoryView.TAGS.show(a,anchor,()->refreshes[0]++);
            View panel=popup.getContentView();
            panel.measure(View.MeasureSpec.makeMeasureSpec(popup.getWidth(),View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(400,View.MeasureSpec.AT_MOST));
            panel.layout(0,0,popup.getWidth(),panel.getMeasuredHeight());
            for(String label:new String[]{"2 列","3 列","4 列","增强列表视图","大缩略图"}){
                TextView choice=(TextView)ActivitySmokeTest.text(panel,label);
                assertEquals(label,label.equals("增强列表视图"),choice.isSelected());
                assertEquals(label,0,choice.getLayout().getEllipsisCount(0));
                assertTrue(label,choice.getRight()<=((View)choice.getParent()).getWidth());
            }
            render(panel,"collection-panel-large",GalleryTone.of(a).card);
            ActivitySmokeTest.text(panel,"4 列").performClick();
            assertEquals(1,refreshes[0]);
            assertEquals(4,CategoryView.TAGS.columnCount(a));
            assertEquals(3,CategoryView.ALBUMS.columnCount(a));
            popup=CategoryView.TAGS.show(a,anchor,()->refreshes[0]++);
            ActivitySmokeTest.text(popup.getContentView(),"4 列").performClick();
            assertFalse(popup.isShowing());
            assertEquals(1,refreshes[0]);
        }
    }

    private static void render(View view,String name,int background) throws Exception {
        File folder=new File("build/reports/gallery356");
        assertTrue(folder.isDirectory()||folder.mkdirs());
        Bitmap bitmap=Bitmap.createBitmap(view.getWidth(),view.getHeight(),Bitmap.Config.ARGB_8888);
        try(var out=new FileOutputStream(new File(folder,name+".png"))){
            Canvas canvas=new Canvas(bitmap);
            canvas.drawColor(background);
            view.draw(canvas);
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,out));
        }finally{
            bitmap.recycle();
        }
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
