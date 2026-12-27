package com.animeshelf.app;

import android.app.AlertDialog;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ScrollView;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.util.ReflectionHelpers;
import static com.animeshelf.app.ShufflePanelTest.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="zh-rCN-w360dp-h800dp-night-mdpi")
@SQLiteMode(SQLiteMode.Mode.NATIVE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ShuffleDisclosureTest {
    private final ShuffleGridTest fixture=new ShuffleGridTest();

    @Before public void setup()throws Exception{fixture.init();}
    @After public void cleanup(){fixture.cleanup();}

    private static View window(){
        return ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView();
    }
    private static void layout(View root){
        root.measure(View.MeasureSpec.makeMeasureSpec(360,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(720,View.MeasureSpec.AT_MOST));
        root.layout(0,0,360,root.getMeasuredHeight());
        root.getViewTreeObserver().dispatchOnPreDraw();
    }
    private static long micros(long start){return (System.nanoTime()-start)/1000;}
    private static long memory(){
        Runtime rt=Runtime.getRuntime();
        return rt.totalMemory()-rt.freeMemory();
    }
    private static int count(View v){
        int n=1;
        if(v instanceof ViewGroup group)
            for(int i=0;i<group.getChildCount();i++)n+=count(group.getChildAt(i));
        return n;
    }

    // Inject only the IDs and display names a real round has already resolved.
    // No corresponding catalog entries exist in the isolated library.
    private static ShuffleSession sample(BaseGalleryActivity host,int size){
        var session=new ShuffleSession(host,new LibraryQuery(),"全部媒体");
        var folders=new LinkedHashSet<String>();
        var kinds=new LinkedHashMap<Long,Boolean>();
        var albums=new LinkedHashMap<Long,String>();
        var tags=new LinkedHashMap<Long,String>();
        var groups=new LinkedHashMap<Long,String>();
        for(long i=1;i<=size;i++){
            folders.add("primary|插画/作品"+i);
            kinds.put(i,i%2==0);
            albums.put(i,"相册 / 作品"+i);
            tags.put(i,"角色"+i);
            groups.put(i,"分类"+i);
        }
        var scope=new ShuffleScope(folders,true,kinds,tags.keySet(),groups.keySet());
        var source=session.round.source().scoped(scope);
        ReflectionHelpers.setField(source,"names",new ShuffleScope.Names(albums,tags,groups));
        var order=new ShuffleOrder(new long[]{1,2,3},new long[3],false,new Random(73),
                new long[0],new long[0],()->{});
        session.round=new ShuffleSession.Round(source,order,session.round.options());
        return session;
    }

    @Test public void measuredPreviewStopsAtThreeLinesThenReleasesAllViews()throws Exception{
        try(var host=Robolectric.buildActivity(Host.class).setup()){
            int collapsed=-1;
            for(int size:new int[]{0,1,12,50,200}){
                var session=sample(host.get(),size);
                var original=session.round;
                var accepted=new ArrayList<ShuffleSettings>();
                long start=System.nanoTime();
                var panel=new ShuffleScopePanel(host.get(),session,"",()->true,accepted::add,()->{});
                panel.show();
                var root=window();
                layout(root);
                long open=micros(start);
                int views=count(root);
                if(collapsed<0)collapsed=views;
                assertEquals(collapsed,views);
                for(String name:List.of("文件夹","相册","标签组","标签")){
                    start=System.nanoTime();
                    toggleRow(root,name);
                    layout(root);
                    long first=micros(start);
                    ShuffleChips chips=ReflectionHelpers.getField(panel,"chips");
                    if(size==0){assertNull(chips);continue;}
                    var flow=(SearchWrap)chips.getChildAt(0);
                    int n=flow.getChildCount();
                    assertTrue(n>0&&n<=size);
                    Set<Integer> tops=new HashSet<>();
                    for(int i=0;i<n;i++)tops.add(flow.getChildAt(i).getTop());
                    assertTrue(tops.size()<=3);
                    assertEquals(n<size,chips.getChildAt(1).isShown());
                    System.out.println("SCOPE field="+name+" size="+size+" openUs="+open+" firstUs="+first
                            +" preview="+n+" closedViews="+views+" openViews="+count(root));
                }
                if(size==200){
                    draw(root,"chips-200-preview",360,720);
                    ShuffleChips chips=ReflectionHelpers.getField(panel,"chips");
                    var flow=(SearchWrap)chips.getChildAt(0);
                    long begin=System.nanoTime();
                    assertTrue(option(root,"展开全部（200 项）").performClick());
                    assertTrue(flow.getChildCount()<200);
                    int frames=0;
                    while(flow.getChildCount()<200&&frames++<50){
                        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(17));
                        layout(root);
                    }
                    long filled=micros(begin);
                    assertEquals(200,flow.getChildCount());
                    var last=(ViewGroup)flow.getChildAt(199);
                    assertEquals("200",last.getTag());
                    ScrollView scroll=ReflectionHelpers.getField(panel,"scroll");
                    scroll.scrollTo(0,SearchSection.top(scroll,last)-scroll.getHeight()/2);
                    draw(root,"chips-200-end",360,720);
                    int before=scroll.getScrollY();
                    assertTrue(before>0);
                    start=System.nanoTime();
                    assertTrue(last.getChildAt(last.getChildCount()-1).performClick());
                    layout(root);
                    long removal=micros(start);
                    assertEquals(199,flow.getChildCount());
                    assertTrue(scroll.getScrollY()>0);
                    assertNull(flow.findViewWithTag("200"));
                    assertOpen(root,"标签");
                    draw(root,"chips-199-end",360,720);
                    option(root,"收起").performClick();
                    layout(root);
                    assertTrue(flow.getChildCount()<200);
                    option(root,"展开全部（199 项）").performClick();
                    toggleRow(root,"评级");
                    Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(70));
                    assertEquals(0,flow.getChildCount());
                    toggleRow(root,"评级");
                    long heap=memory();
                    var times=new long[50];
                    String[] fields={"文件夹","标签","评级"};
                    for(int i=0;i<times.length;i++){
                        start=System.nanoTime();
                        toggleRow(root,fields[i%3]);
                        layout(root);
                        times[i]=micros(start);
                        assertTrue(count(root)<views+110);
                    }
                    Arrays.sort(times);
                    System.out.println("SCOPE transitions=50 medianUs="+times[25]+" maxUs="+times[49]
                            +" heapDelta="+(memory()-heap)+" expandUs="+filled+" batchFrames="+frames+" removeUs="+removal);
                    option(root,"应用并重排").performClick();
                    assertEquals(1,accepted.size());
                    var scope=accepted.get(0).scope();
                    assertEquals(199,scope.tags().size());
                    assertFalse(scope.tags().contains(200L));
                    assertEquals(200,scope.folders().size());
                    assertEquals(200,scope.albums().size());
                    assertEquals(200,scope.groups().size());
                }else option(root,"取消").performClick();
                assertSame(original,session.round);
                assertFalse(root.isAttachedToWindow());
            }
        }
    }

    @Test public void sharedSearchHeadersKeepOriginalStateAndDensity()throws Exception{
        try(var host=Robolectric.buildActivity(GlobalSearchActivity.class).setup()){
            var activity=host.get();
            activity.showFilters(null);
            var search=activity.panel;
            var root=search.sheet.getWindow().getDecorView();
            View common=root.findViewWithTag("row:common"),scope=root.findViewWithTag("row:scope");
            assertTrue(common.getContentDescription().toString().contains("已展开"));
            assertTrue(scope.getContentDescription().toString().contains("已收起"));
            draw(root,"global-common",360,760);
            assertTrue(common.isFocusable()&&common.getHeight()>=Ui.dp(activity,46));
            scope.performClick();
            draw(root,"global-scope",360,760);
            assertTrue(scope.getContentDescription().toString().contains("已展开"));
            assertTrue(common.getContentDescription().toString().contains("已收起"));
            search.dismiss();
        }
    }

    @Test public void recreateRestoresOnlyTheOuterDraftAndBackFirstCollapses()throws Exception{
        fixture.make(1,false);
        fixture.make(2,true);
        try(var host=fixture.grid(false)){
            var session=host.get().controller.session;
            var order=session.round.order();
            long generation=session.number;
            var root=ShuffleGridTest.rangePanel(host.get().controller);
            selectOption(root,"评级","未评级");
            option(root,"5 星").performClick();
            host.recreate();
            ShuffleGridTest.steady(host.get());
            var fresh=window();
            assertNotSame(root,fresh);
            assertTrue(fresh.isAttachedToWindow());
            assertOpen(fresh,"评级");
            assertTrue(option(fresh,"5 星").isSelected());
            assertTrue(option(fresh,"未评级").isSelected());
            assertEquals(0,session.round.options().rating());
            var dialog=ShadowAlertDialog.getLatestAlertDialog();
            dialog.onBackPressed();
            assertTrue(dialog.isShowing());
            assertOpen(fresh,null);
            summary(fresh,"评级","未评级、5 星");
            dialog.onBackPressed();
            assertFalse(dialog.isShowing());
            assertSame(order,session.round.order());
            assertEquals(generation,session.number);
            assertEquals(0,session.round.options().rating());
        }
    }

    @Test public void pickerRequestCannotFollowRowChangesOrResetAndTenCancelsPreserveDraft()throws Exception{
        fixture.make(1,false);
        try(var host=fixture.grid(false)){
            var c=host.get().controller;
            var round=c.session.round;
            var root=ShuffleGridTest.rangePanel(c);
            var parent=ShadowAlertDialog.getLatestAlertDialog();
            var gate=new CountDownLatch(1);
            TaskUi.interactionWorker.execute(()->{
                try{gate.await(5,TimeUnit.SECONDS);}catch(InterruptedException e){Thread.currentThread().interrupt();}
            });
            try{
                toggleRow(root,"文件夹");
                option(root,"＋ 选择文件夹").performClick();
                option(root,"＋ 选择文件夹").performClick();
                toggleRow(root,"相册");
                option(root,"＋ 选择相册").performClick();
                option(root,"重置").performClick();
            }finally{gate.countDown();}
            TaskUi.interactionWorker.submit(()->{}).get(5,TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertSame(parent,org.robolectric.shadows.ShadowDialog.getLatestDialog());
            assertOpen(root,null);
            long elapsed=0;
            for(int i=0;i<10;i++){
                long start=System.nanoTime();
                var child=ShuffleGridTest.picker(root,"文件夹");
                elapsed+=micros(start);
                if(i==0)ShuffleGridTest.toggleChoice(child,"primary|Test");
                child.cancel();
                Shadows.shadowOf(Looper.getMainLooper()).idle();
                assertFalse(child.isShowing());
                assertOpen(root,"文件夹");
                assertFalse(option(root,"应用并重排").isEnabled());
            }
            System.out.println("SCOPE pickerOpens=10 averageUs="+elapsed/10);
            draw(root,"picker-cancel-return",360,720);
            option(root,"取消").performClick();
            assertSame(round.order(),c.session.round.order());
        }
    }
}
