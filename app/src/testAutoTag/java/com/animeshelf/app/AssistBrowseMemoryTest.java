package com.animeshelf.app;

import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.TextView;

import java.time.Duration;
import java.util.Collections;
import java.util.concurrent.TimeUnit;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

import static com.animeshelf.app.AssistNavigationTest.indexOf;
import static com.animeshelf.app.AssistRecyclerTestUi.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="zh-rCN-w390dp-h844dp-mdpi")
public class AssistBrowseMemoryTest {
    private final AssistReviewTest fixture=new AssistReviewTest();
    private AssistActivity owner;
    private View root;
    private Rows rows;
    private TextView pinned;

    @Before public void setup()throws Exception{
        fixture.setup();
        fixture.image("one","kimono=240");
    }

    @After public void stop(){fixture.stop();}

    private void bind(AssistActivity screen){
        owner=screen;
        root=owner.findViewById(android.R.id.content);
        rows=recommendationRows(root);
        pinned=(TextView)((ViewGroup)rows.view.getParent()).getChildAt(1);
    }

    // The larger fixture exercises async diffs. Repeated toggles can use a smaller list.
    private void install(AssistActivity screen)throws Exception{install(screen,320,110);}

    private void install(AssistActivity screen,int novelCount,int characterCount)throws Exception{
        bind(screen);
        var result=new AssistRank.Result();
        for(int i=0;i<novelCount;i++){
            var feature=new AssistRank.Feature(i,"detail_"+i,0);
            var row=new AssistRank.Row(0,feature,"差分特征 "+i);
            row.add(fixture.images.get(0).id,226);
            result.novel.add(row);
        }
        for(int i=0;i<characterCount;i++){
            var feature=new AssistRank.Feature(i+novelCount,"person_"+i,4);
            var row=new AssistRank.Row(0,feature,"角色名 "+i);
            row.add(fixture.images.get(0).id,231);
            result.characters.add(row);
        }
        ReflectionHelpers.setField(owner,"result",result);
        owner.stateHolder().discovery=true;
        owner.render();
        settle();
        assertTrue(rows.count()>novelCount);
    }

    private void settle()throws Exception{
        var main=Shadows.shadowOf(Looper.getMainLooper());
        for(int pass=0;pass<3;pass++){
            TaskUi.presentationWorker.submit(()->{}).get(10,TimeUnit.SECONDS);
            main.idleFor(Duration.ofMillis(18));
            GalleryInteractionTest.layout(root,390,844);
            root.getViewTreeObserver().dispatchOnPreDraw();
        }
        assertTrue(rows.view.getHeight()>0);
    }

    private void jump(String title)throws Exception{
        int at=indexOf(rows,title+" · ");
        rows.jump(at,pinned.getHeight()-9);
        settle();
        assertEquals(View.VISIBLE,pinned.getVisibility());
        assertEquals(rows.adapter.lines().get(at-1).key(),anchor().key());
    }

    private record Anchor(String key,int top,int position){}

    // Compare what is visible below the overlay, never the row hidden behind it.
    private Anchor anchor(){
        assertEquals(View.VISIBLE,pinned.getVisibility());
        int edge=Math.round(pinned.getY())+pinned.getHeight()-rows.view.getTop();
        for(int i=rows.first();i<=rows.layout.findLastVisibleItemPosition();i++){
            if(i<=0)continue;
            View row=rows.visible(i);
            String key=rows.adapter.lines().get(i-1).key();
            if(row!=null&&row.getBottom()>edge&&key.startsWith("r:"))
                return new Anchor(key,row.getTop()-edge,i);
        }
        throw new AssertionError("No visible candidate below "+pinned.getText());
    }

    private void assertRestored(Anchor expected){
        Anchor actual=anchor();
        assertEquals(expected.key(),actual.key());
        assertEquals(expected.top(),actual.top(),2);
    }

    private View progress(){
        return ((ViewGroup)rows.view.getParent()).getChildAt(2);
    }

    private void assertGroupProgress(String firstLabel,int total){
        View bar=progress();
        TextView quick=(TextView)((ViewGroup)rows.view.getParent()).getChildAt(3);
        assertEquals(View.VISIBLE,quick.getVisibility());
        assertTrue(quick.getContentDescription().toString().contains(total+" 项"));
        assertTrue(quick.getY()+quick.getHeight()<=bar.getY());
        assertEquals(View.VISIBLE,bar.getVisibility());
        assertEquals(pinned.getY()+pinned.getHeight(),bar.getY()+bar.getHeight(),1f);
        assertTrue(bar.getWidth()>0);
        int first=indexOf(rows,firstLabel+" · ");
        int last=rows.layout.findLastVisibleItemPosition();
        assertTrue(first<=last&&last<first+total);
        View row=rows.visible(last);
        int bottom=rows.view.getHeight()-rows.view.getPaddingBottom();
        float part=Math.min(1f,(float)(bottom-row.getTop())/row.getHeight());
        int expected=Math.round(bar.getWidth()*(last-first+part)/total);
        int painted=ReflectionHelpers.getField(bar,"end");
        assertEquals(expected,painted,1);
    }

    private void collapse(String title)throws Exception{
        assertTrue(pinned.getText().toString().contains(title));
        assertTrue(pinned.performClick());
        settle();
        assertTrue(indexOf(rows,"▸ "+title)>0);
    }

    private void expand(String title)throws Exception{
        int position=indexOf(rows,"▸ "+title);
        View header=rows.visible(position);
        if(header==null||header.getTop()<pinned.getHeight()){
            rows.jump(position,pinned.getHeight());
            settle();
            header=rows.visible(position);
        }
        assertNotNull(header);
        assertTrue(header.performClick());
        settle();
        assertTrue(indexOf(rows,"▾ "+title)>0);
    }

    @Test public void pinnedCollapseRemembersEachGroupIndependently()throws Exception{
        try(var host=fixture.open().visible()){
            install(host.get());
            jump("差分特征 156");
            Anchor novel=anchor();
            collapse("发现新特征");
            expand("角色候选");
            jump("角色名 49");
            Anchor character=anchor();
            collapse("角色候选");
            expand("发现新特征");
            assertRestored(novel);
            collapse("发现新特征");
            expand("角色候选");
            assertRestored(character);
        }
    }

    @Test public void onlyOverflowingGroupsShowProgressAndItTravelsWithTheHeading()throws Exception{
        try(var host=fixture.open().visible()){
            install(host.get(),4,40);
            expand("角色候选");
            int group=indexOf(rows,"▾ 发现新特征");
            int next=indexOf(rows,"▾ 角色候选");
            rows.jump(group,-2);
            settle();
            assertEquals(View.VISIBLE,pinned.getVisibility());
            assertEquals(View.INVISIBLE,progress().getVisibility());
            int exact=pinned.getHeight()+rows.visible(next-1).getBottom()-rows.visible(group+1).getTop();
            int chrome=root.getHeight()-rows.view.getHeight();
            for(int h:new int[]{exact,exact-12}){
                rows.jump(group,-2);
                layoutWindow(chrome+h);
                assertEquals(h,rows.view.getHeight());
                assertEquals("viewport "+h+" vs fit "+exact+" first "+rows.first()+" last "
                        +rows.layout.findLastVisibleItemPosition()+" pinned "+pinned.getVisibility(),
                        h==exact?View.INVISIBLE:View.VISIBLE,progress().getVisibility());
            }
            rows.jump(next,pinned.getHeight()/2);
            layoutWindow(chrome+exact-12);
            assertTrue(pinned.getTranslationY()<0);
            assertEquals(View.VISIBLE,progress().getVisibility());
            View quick=((ViewGroup)rows.view.getParent()).getChildAt(3);
            assertTrue(quick.getY()<pinned.getHeight()/2f);
            assertTrue(quick.getY()+quick.getHeight()<=progress().getY());
            assertEquals(pinned.getY()+pinned.getHeight(),progress().getY()+progress().getHeight(),1f);
            assertEquals(progress().getWidth(),(int)ReflectionHelpers.getField(progress(),"end"));
            rows.jump(next,-2);
            layoutWindow(chrome+exact-12);
            assertTrue(pinned.getText().toString().contains("角色候选"));
            assertGroupProgress("角色名 0",40);
        }
    }

    private void layoutWindow(int height){
        root.forceLayout();
        root.measure(View.MeasureSpec.makeMeasureSpec(390,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.EXACTLY));
        root.layout(0,0,390,height);
    }

    @Test public void staleSearchCannotOverwriteNextQueryOrAnotherSelection(){
        AssistBrowseMemory memory=new AssistBrowseMemory();
        memory.bind("first");
        memory.forQuery("").current.put("original","known",2,-4,48);
        var previous=memory.forQuery("cat");
        memory.collapsed.add("artist");
        var next=memory.forQuery("dog");
        previous.current.put("late","novel",99,-4,48);
        assertNull(next.current.key);
        assertTrue(memory.collapsed.isEmpty());
        var restored=new AssistBrowseMemory();
        restored.restore(memory.save());
        restored.bind("first");
        assertEquals("original",restored.forQuery("").current.key);
        restored.bind("second");
        assertNull(restored.forQuery("").current.key);
    }

    @Test public void recreationRestoresVisibleAnchorAfterLoadingCachedScores()throws Exception{
        // Use real cached scores so the recreated activity has to reload the same candidates.
        var features=AssistRank.load(fixture.context).stream().filter(AssistRank::selectable)
                .filter(f->!f.key.contains("=")).limit(64).toList();
        for(int i=0;i<4;i++){
            String[] scores=features.subList(i*16,i*16+16).stream()
                    .map(f->f.key+"=233").toArray(String[]::new);
            fixture.image("page"+i,scores);
        }
        try(var host=fixture.open().visible()){
            bind(host.get());
            settle();
            expand("发现新特征");
            jump(owner.currentResult().novel.get(29).title);
            Anchor before=anchor();
            AssistActivity original=owner;
            host.recreate();
            AssistReviewTest.settle();
            bind(host.get());
            settle();
            assertNotSame(original,owner);
            assertTrue(owner.recommendationsLoaded());
            assertTrue(indexOf(rows,"▾ 发现新特征")>0);
            assertRestored(before);
        }
    }

    @Test public void twentyAlternatingTogglesUseOnlyTheActiveGroupsProgress()throws Exception{
        try(var host=fixture.open().visible()){
            install(host.get(),72,60);
            jump("差分特征 12");
            Anchor novel=anchor();
            collapse("发现新特征");
            expand("角色候选");
            jump("角色名 34");
            Anchor character=anchor();
            for(int i=0;i<20;i++){
                boolean toNovel=i%2==0;
                collapse(toNovel?"角色候选":"发现新特征");
                assertEquals(View.INVISIBLE,progress().getVisibility());
                expand(toNovel?"发现新特征":"角色候选");
                assertRestored(toNovel?novel:character);
                if(toNovel)assertGroupProgress("差分特征 0",72);
                else assertGroupProgress("角色名 0",60);
            }
        }
    }

    @Test public void searchCollapseAndClearRestoresOriginalPositionAndExpansion()throws Exception{
        try(var host=fixture.open().visible()){
            install(host.get());
            jump("差分特征 128");
            Anchor before=anchor();
            assertTrue(AssistReviewTest.description(root,"搜索推荐标签").performClick());
            EditText search=AssistReviewTest.child(root,EditText.class);
            search.setText("差分特征");
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(90));
            settle();
            assertEquals(322,rows.count());
            assertTrue(rows.adapter.lines().get(0).extra().description().contains("320 项"));
            jump("差分特征 221");
            collapse("发现新特征");
            search.setText("");
            settle();
            assertTrue(indexOf(rows,"▾ 发现新特征")>0);
            assertTrue(indexOf(rows,"▸ 角色候选")>0);
            assertRestored(before);
        }
    }

    @Test public void ignoredAnchorAdvancesToNextCandidateAndSortingUsesItsKey()throws Exception{
        try(var host=fixture.open().visible()){
            install(host.get());
            jump("差分特征 132");
            Anchor before=anchor();
            var removed=owner.currentResult().novel.get(132);
            String next=rows.adapter.lines().get(before.position()).key();
            owner.stateHolder().ignored.put(removed.key(),removed);
            owner.render();
            settle();
            assertEquals(next,anchor().key());
            Anchor after=anchor();
            Collections.reverse(owner.currentResult().novel);
            owner.render();
            settle();
            assertRestored(after);
        }
    }
}
