package com.animeshelf.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.view.View;
import androidx.recyclerview.widget.RecyclerView;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import static com.animeshelf.app.AssistRecyclerTestUi.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="w390dp-h800dp-night-mdpi")
public class AssistGridProgressTest {
    private static List<Models.MediaItem> images(int start,int count){
        var result=new ArrayList<Models.MediaItem>();
        for(int i=start;i<start+count;i++){
            var item=new Models.MediaItem();
            item.id=i;
            item.name="图片"+i;
            item.uri="content://test/"+i;
            item.width=item.height=100;
            result.add(item);
        }
        return result;
    }

    private static void layout(AssistImageSheet sheet){
        var window=sheet.dialog.getWindow();
        var attr=window.getAttributes();
        GalleryInteractionTest.layout(window.getDecorView(),attr.width,attr.height);
    }

    private static void press(View root,String text){
        View button=ActivitySmokeTest.text(root,text);
        assertNotNull(text,button);
        assertTrue(button.performClick());
    }

    private static BrowseProgress progress(View root){
        return AssistReviewTest.child(root,BrowseProgress.class);
    }

    @Test public void previewDoesNotAddHeightAndUnrelatedDialogsHaveNoLine(){
        try(var host=Robolectric.buildActivity(Activity.class).setup().visible()){
            Activity activity=host.get();
            Ui.prepare(activity);
            for(int n:new int[]{0,1,3,61}){
                var data=images(1,n);
                var plain=new AssistImageSheet(activity,"推荐图片",data,null,id->{});
                plain.show();
                layout(plain);
                assertNull(progress(plain.body));
                int height=plain.grid.getHeight();
                plain.dialog.dismiss();

                long[] opened={-1};
                var sheet=new AssistImageSheet(activity,"推荐图片",data,null,id->opened[0]=id).browseProgress();
                sheet.show();
                layout(sheet);
                assertEquals(height,sheet.grid.getHeight());
                var line=progress(sheet.body);
                assertFalse(line.isClickable());
                assertFalse(line.isFocusable());
                if(n<=3)assertEquals(View.INVISIBLE,line.getVisibility());
                else{
                    assertEquals(View.VISIBLE,line.getVisibility());
                    assertEquals(sheet.grid.getWidth(),line.getWidth());
                    assertEquals(sheet.grid.getTop(),line.getBottom());
                    assertTrue(reviewGrid(sheet.grid).tap(3));
                    assertEquals(4L,opened[0]);
                }
                sheet.dialog.dismiss();
            }
        }
    }

    @Test public void partialLastRowUsesActualCountAndReversesOnScroll(){
        try(var host=Robolectric.buildActivity(Activity.class).setup().visible()){
            Activity activity=host.get();
            Ui.prepare(activity);
            var sheet=new AssistImageSheet(activity,"推荐图片",images(1,7),null,id->{}).browseProgress();
            var grid=sheet.grid;
            // At mdpi a 306px grid has three 100px cells and two 3px gaps.
            grid.measure(View.MeasureSpec.makeMeasureSpec(306,View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(203,View.MeasureSpec.EXACTLY));
            grid.layout(0,0,306,203);
            assertEquals(6f/7f,grid.fraction(),.001f);
            grid.scrollBy(0,53);
            assertEquals(6.5f/7f,grid.fraction(),.001f);
            grid.scrollBy(0,500);
            assertEquals(1,grid.fraction(),0f);
            grid.scrollBy(0,-500);
            assertEquals(6f/7f,grid.fraction(),.001f);
        }
    }

    @Test public void unlabeledFilterAndPreviewReturnRetainTheSameMediaAndOffset(){
        try(var host=Robolectric.buildActivity(Activity.class).setup().visible()){
            Activity activity=host.get();
            Ui.prepare(activity);
            var sheet=new AssistImageSheet(activity,"核对标签",images(1,96),new LinkedHashSet<>(),id->{}).browseProgress();
            sheet.existing.addAll(List.of(1L,2L,3L));
            long[] viewed={-1};
            sheet.editInViewer(id->viewed[0]=id);
            // Simulate a failed request by not publishing a page, then retry.
            sheet.more(()->{});
            sheet.show();
            layout(sheet);
            var grid=sheet.grid;
            grid.scrollBy(0,580);
            var first=grid.anchor();
            assertNotNull(first);
            assertTrue(first.position()>=3);
            press(sheet.body,"仅未标");
            layout(sheet);
            assertEquals(93,reviewGrid(grid).count());
            assertEquals(first.id(),grid.anchor().id());
            assertEquals(first.offset(),grid.anchor().offset());
            float before=grid.fraction();
            press(sheet.body,"查看其余图片");
            layout(sheet);
            assertEquals(before,grid.fraction(),.001f);
            assertTrue(reviewGrid(grid).hold(grid.anchor().position()));
            assertEquals(first.id(),viewed[0]);
            sheet.select(List.of(viewed[0]));
            layout(sheet);
            assertEquals(first.id(),grid.anchor().id());
            assertEquals(first.offset(),grid.anchor().offset());
            press(sheet.body,"查看其余图片");
            sheet.append(new AssistStore.ReviewImages(images(97,10),Set.of(97L,98L,100L)),true);
            layout(sheet);
            assertEquals(100,reviewGrid(grid).count());
            assertEquals(first.id(),grid.anchor().id());
            assertEquals(first.offset(),grid.anchor().offset());
            press(sheet.body,"清空");
            layout(sheet);
            assertEquals(100,reviewGrid(grid).count());
            assertTrue(sheet.picked().isEmpty());
            sheet.dialog.dismiss();
        }
    }

    @Test public void appendedImagesKeepAnchorAndUseOnlyTheDisplayedDenominator(){
        try(var host=Robolectric.buildActivity(Activity.class).setup().visible()){
            Activity activity=host.get();
            Ui.prepare(activity);
            var sheet=new AssistImageSheet(activity,"核对标签",images(1,90),new LinkedHashSet<>(),id->{}).browseProgress();
            sheet.more(()->{});
            sheet.show();
            layout(sheet);
            assertEquals(sheet.grid.getTop(),progress(sheet.body).getBottom());
            sheet.grid.scrollBy(0,610);
            float fraction=sheet.grid.fraction();
            assertTrue(fraction>0&&fraction<1);
            press(sheet.body,"全选");
            layout(sheet);
            assertEquals(fraction,sheet.grid.fraction(),.001f);
            press(sheet.body,"查看其余图片");
            sheet.grid.scrollBy(0,200);
            var anchor=sheet.grid.anchor();
            assertNotNull(anchor);
            float advanced=sheet.grid.fraction();
            int[] inserted={0};
            RecyclerView.AdapterDataObserver changes=new RecyclerView.AdapterDataObserver(){
                @Override public void onChanged(){fail("Unexpected full refresh");}
                @Override public void onItemRangeChanged(int start,int size,Object payload){fail("Existing tiles were rebound");}
                @Override public void onItemRangeInserted(int start,int size){
                    assertEquals(90,start);
                    inserted[0]+=size;
                }
            };
            sheet.grid.getAdapter().registerAdapterDataObserver(changes);
            sheet.append(new AssistStore.ReviewImages(images(91,17),Set.of()),true);
            layout(sheet);
            sheet.grid.getAdapter().unregisterAdapterDataObserver(changes);
            assertEquals(17,inserted[0]);
            assertEquals(anchor.id(),sheet.grid.anchor().id());
            assertEquals(anchor.offset(),sheet.grid.anchor().offset());
            assertEquals(advanced*90/107,sheet.grid.fraction(),.001f);

            press(sheet.body,"仅已选");
            layout(sheet);
            assertEquals(90,reviewGrid(sheet.grid).count());
            float selected=sheet.grid.fraction();
            sheet.append(new AssistStore.ReviewImages(images(108,128),Set.of()),true);
            layout(sheet);
            assertEquals(90,reviewGrid(sheet.grid).count());
            assertEquals(selected,sheet.grid.fraction(),.001f);
            var first=sheet.grid.anchor();
            assertTrue(reviewGrid(sheet.grid).tap(first.position()));
            layout(sheet);
            assertEquals(89,reviewGrid(sheet.grid).count());
            assertEquals(first.id()+1,sheet.grid.anchor().id());
            press(sheet.body,"清空");
            layout(sheet);
            assertEquals(0,reviewGrid(sheet.grid).count());
            assertEquals(View.INVISIBLE,progress(sheet.body).getVisibility());
            press(sheet.body,"仅已选");
            layout(sheet);
            var previous=sheet.grid.anchor();
            sheet.append(new AssistStore.ReviewImages(List.of(),Set.of()),false);
            layout(sheet);
            assertEquals(235,reviewGrid(sheet.grid).count());
            assertEquals(previous.id(),sheet.grid.anchor().id());
            assertEquals(View.VISIBLE,progress(sheet.body).getVisibility());
            sheet.dialog.dismiss();
        }
    }

    @Test public void onlyPreviewAndReviewOptInAndDismissedLoadDoesNotPublish()throws Exception{
        var fixture=new AssistReviewTest();
        fixture.setup();
        try{
            fixture.store.link("blue_sky",fixture.db.createTag("蓝天"));
            fixture.image("a","blue_sky=240");
            fixture.image("b","kimono=241");
            try(var host=fixture.open()){
                var rows=recommendationRows(host.get().findViewById(android.R.id.content));
                AssistReviewTest.row(rows,"蓝天 · ");
                AssistReviewTest.settle();
                AlertDialog review=AssistReviewTest.dialog();
                View root=review.getWindow().getDecorView();
                assertNotNull(progress(root));
                var grid=reviewGrid(root);
                assertEquals(1,grid.count());
                press(root,"查看其余图片");
                review.dismiss();
                AssistReviewTest.settle();
                assertEquals(1,grid.count());
                AssistReviewTest.row(rows,"发现新特征");
                AssistReviewTest.row(rows,"kimono · ");
                AlertDialog preview=AssistReviewTest.dialog();
                assertNotNull(progress(preview.getWindow().getDecorView()));
                AssistReviewTest.action("不符合");
                assertNull(progress(AssistReviewTest.dialog().getWindow().getDecorView()));
                AssistReviewTest.dialog().dismiss();
                AssistReviewTest.settle();
                assertTrue(preview.isShowing());
                preview.dismiss();
            }
        }finally{fixture.stop();}
    }
}
