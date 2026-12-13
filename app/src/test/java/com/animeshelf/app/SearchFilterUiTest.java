package com.animeshelf.app;

import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;
import java.time.LocalDate;
import java.util.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk=34)
public class SearchFilterUiTest {
    private static SearchSpec sample(){
        SearchDraft d=new SearchDraft(new SearchSpec());
        d.spec.term="海边";
        d.range("Rating","4","5");d.range("Size","2","12");d.range("Dimensions","1920","1080");
        return d.spec;
    }
    @Test public void groupingResetAndOldCombinations(){
        SearchSpec saved=sample();
        saved.filters.put("rating","5");saved.filters.put("untagged","1");saved.filters.put("maxTags","3");
        SearchDraft d=new SearchDraft(saved);
        assertTrue(d.same(saved));assertEquals(6,SearchDraft.items(d.spec).size());
        d.edit("minRating","0");assertFalse(d.spec.filters.containsKey("rating"));
        d.edit("rating","0");assertFalse(d.spec.filters.containsKey("maxRating"));
        d.edit("minTags","0");assertFalse(d.spec.filters.containsKey("untagged"));
        d.edit("untagged","1");assertFalse(d.spec.filters.containsKey("maxTags"));
        d.spec.filters.put("tag:1","A");d.spec.filters.put("any","1");
        d.spec.filters.put("folder:p|f","F");d.spec.filters.put("children","1");
        d.clear("tag:1");d.clear("folder:p|f");
        assertFalse(d.spec.filters.containsKey("any"));assertFalse(d.spec.filters.containsKey("children"));
        d.spec.fields.clear();assertFalse(d.valid());d.spec.ascending=true;d.spec.fold=false;
        d.reset();assertTrue(d.valid());assertTrue(d.spec.ascending);assertFalse(d.spec.fold);
        assertEquals("海边",d.spec.term);assertEquals(0,SearchDraft.items(d.spec).size());
        assertEquals(9,saved.filters.size());
    }
    @Test public void exactBytesDatesAndInvalidInputs(){
        SearchDraft d=new SearchDraft(sample());
        d.spec.filters.put("minSize","1234567");
        String exact=d.input("minSize");
        assertEquals("1234567",d.spec.filters.get("minSize"));
        d.edit("minSize",exact);assertEquals("1234567",d.spec.filters.get("minSize"));
        d.range("Size","0.1","0.2");
        assertEquals("104858",d.spec.filters.get("minSize"));assertEquals("209715",d.spec.filters.get("maxSize"));
        for(String v:List.of("-1","1e9","9999999999999999999999",".")){
            d.edit("minSize",v);assertFalse(d.valid());assertEquals(v,d.input("minSize"));
        }
        d.range("Size","","123.5");assertTrue(d.valid());
        d.range("Dimensions","1080","1920");assertTrue(d.valid());
        d.range("Date","2023-12-31","2024-02-29");assertTrue(d.valid());
        assertEquals("2023.12.31–2024.02.29",d.summary("Date","","",""));
        d.edit("minDate","2025-02-29");assertFalse(d.valid());d.clear("Date");
        d.range("Tags","100","50");assertFalse(d.valid());
        d.range("Tags","0","0");assertEquals("0",d.summary("Tags","","",""));
        d.edit("extension",".PnG");assertEquals("png",d.spec.filters.get("extension"));
        d.edit("extension","png,jpg");assertFalse(d.valid());
        for(String row:SearchDraft.ADVANCED)d.clear(row);
        assertTrue(d.valid());assertEquals(0,d.advanced());
    }
    private static View find(SearchFilters panel,String tag){
        View result=panel.sheet.findViewById(android.R.id.content).findViewWithTag(tag);
        assertNotNull(tag,result);return result;
    }
    private static SearchFilters show(GlobalSearchActivity a,String row){
        a.showFilters(row);
        return a.panel;
    }
    @Test @Config(qualifiers="w412dp-h840dp-notnight")
    public void everyEditorReopensAndClearsIndependently(){
        try(var host=Robolectric.buildActivity(GlobalSearchActivity.class).setup()){
            var a=host.get();a.apply(sample());
            int initial=ReflectionHelpers.getField(a,"generation");
            SearchFilters p=show(a,"Tags");
            ((EditText)find(p,"maxTags")).setText("75");
            assertEquals(75,((SeekBar)find(p,"slider:maxTags")).getMax());
            find(p,"row:Extension").performClick();
            ((EditText)find(p,"extension")).setText(".JPG");
            find(p,"row:Date").performClick();find(p,"year").performClick();
            assertEquals(6,p.draft.advanced());
            for(String key:SearchDraft.ADVANCED){
                if(!key.equals(ReflectionHelpers.getField(p,"expanded")))find(p,"row:"+key).performClick();
                assertTrue(p.draft.valid());
                if(key.equals("Dimensions"))assertEquals("1080",((EditText)find(p,"minHeight")).getText().toString());
                if(key.equals("Extension"))assertEquals(".JPG",((EditText)find(p,"extension")).getText().toString());
                int before=p.draft.advanced();
                find(p,"clear:"+key).performClick();
                assertEquals(before-1,p.draft.advanced());
            }
            find(p,"row:fields").performClick();
            SearchWrap fields=(SearchWrap)find(p,"fieldChoices");
            for(int i=0;i<fields.getChildCount();i++)if(fields.getChildAt(i) instanceof CheckBox c)c.performClick();
            assertFalse(find(p,"apply").isEnabled());
            find(p,"allFields").performClick();
            assertTrue(find(p,"apply").isEnabled());
            assertEquals(new SearchSpec().fields,p.draft.spec.fields);
            for(int i=0;i<fields.getChildCount();i++)if(fields.getChildAt(i) instanceof CheckBox c){
                assertTrue(c.isChecked());
                assertTrue(c.createAccessibilityNodeInfo().isChecked());
            }
            find(p,"reset").performClick();find(p,"cancel").performClick();
            assertEquals(initial,(int)ReflectionHelpers.getField(a,"generation"));
        }
    }
    @Test @Config(qualifiers="w640dp-h360dp-land")
    public void largeFontAndShortWindowKeepActionsInside(){
        try(var host=Robolectric.buildActivity(GlobalSearchActivity.class).setup()){
            var a=host.get();
            var resources=a.getResources();
            float old=resources.getDisplayMetrics().scaledDensity;
            try{
                for(float scale:new float[]{1.3f,1.5f}){
                    resources.getDisplayMetrics().scaledDensity=resources.getDisplayMetrics().density*scale;
                    var p=show(a,"Size");
                    View root=((ViewGroup)p.sheet.findViewById(android.R.id.content)).getChildAt(0);
                    int height=Ui.dp(a,300);
                    for(int width:new int[]{320,360,412,640}){
                        root.measure(View.MeasureSpec.makeMeasureSpec(Ui.dp(a,width),View.MeasureSpec.EXACTLY),
                                View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.AT_MOST));
                        root.layout(0,0,root.getMeasuredWidth(),root.getMeasuredHeight());
                        View card=find(p,"filterCard");
                        assertTrue(card.getLeft()>0&&card.getRight()<root.getWidth());
                        assertTrue(card.getTop()>0&&card.getBottom()<height);
                        View action=find(p,"apply");
                        assertTrue(action.getHeight()>=Ui.dp(a,48));
                        assertTrue(((View)action.getParent()).getBottom()<=card.getHeight());
                        assertTrue(action.getRight()<=card.getWidth());
                    }
                    p.dismiss();
                }
            }finally{resources.getDisplayMetrics().scaledDensity=old;}
        }
    }
    private static void layout(View view,int w,int h){
        view.measure(View.MeasureSpec.makeMeasureSpec(w,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h,View.MeasureSpec.EXACTLY));
        view.layout(0,0,w,h);
    }
    private static void assertFlow(SearchWrap flow){
        int lastRight=0,lastTop=-1;
        for(int i=0;i<flow.getChildCount();i++){
            View item=flow.getChildAt(i);
            if(item.getVisibility()==View.GONE)continue;
            assertTrue(item.getRight()<=flow.getWidth());
            assertTrue(item.getHeight()>=Ui.dp(item.getContext(),48));
            if(item.getTop()==lastTop)assertTrue(item.getLeft()>lastRight);
            lastTop=item.getTop();lastRight=item.getRight();
        }
    }
    @Test @Config(qualifiers="w390dp-h785dp")
    public void cardAnchorsAndChoicesWrap(){
        try(var host=Robolectric.buildActivity(GlobalSearchActivity.class).setup()){
            var a=host.get();
            SearchHistory history=new SearchHistory(a);ReflectionHelpers.setField(a,"history",history);
            history.quick.clear();history.quick.addAll(List.of("横图","收藏","已堆叠","未评分","五星"));
            ReflectionHelpers.callInstanceMethod(a,"home");
            SearchWrap shortcuts=a.findViewById(android.R.id.content).findViewWithTag("shortcuts");
            shortcuts.measure(View.MeasureSpec.makeMeasureSpec(Ui.dp(a,220),View.MeasureSpec.EXACTLY),0);
            shortcuts.layout(0,0,shortcuts.getMeasuredWidth(),shortcuts.getMeasuredHeight());
            assertFlow(shortcuts);assertEquals(5,shortcuts.getChildCount());
            assertEquals(a.getString(R.string.sf_landscape),shortcuts.getChildAt(0).getContentDescription());
            assertTrue(shortcuts.getChildAt(4).getTop()>0);
            var p=show(a,null);
            View card=find(p,"filterCard"),frame=(View)card.getParent();
            int w=Ui.dp(a,390),h=Ui.dp(a,785);
            layout(frame,w,h);
            int top=card.getTop(),base=card.getHeight();
            assertEquals((h-base)/2,top);
            find(p,"row:scope").performClick();layout(frame,w,h);
            assertEquals(top,card.getTop());assertTrue(card.getHeight()>base);
            assertFlow((SearchWrap)find(p,"lookup:2").getParent());
            assertFlow((SearchWrap)find(p,"scopeFlags"));
            find(p,"row:fields").performClick();layout(frame,w,h);
            assertEquals(top,card.getTop());assertFlow((SearchWrap)find(p,"fieldChoices"));
            layout(frame,w,Ui.dp(a,320));assertTrue(card.getBottom()<frame.getHeight());
            layout(frame,w,h);assertEquals(top,card.getTop());
            layout(frame,Ui.dp(a,840),h);assertEquals(Ui.dp(a,640),card.getWidth());
        }
    }
    @Test public void recreationRestoresDraftButNotAppliedCount(){
        try(var host=Robolectric.buildActivity(GlobalSearchActivity.class).setup()){
            var a=host.get();a.apply(sample());
            var p=show(a,"Extension");((EditText)find(p,"extension")).setText(".PnG");
            host.recreate();
            a=host.get();assertNotNull(a.panel);
            assertEquals("3",a.badge.getText().toString());
            assertEquals(".PnG",((EditText)find(a.panel,"extension")).getText().toString());
            assertEquals(4,a.panel.draft.advanced());
        }
    }
    @Test public void activeLookupIsCancelledOnChangeAndDismiss(){
        try(var host=Robolectric.buildActivity(GlobalSearchActivity.class).setup()){
            var a=host.get();
            var p=show(a,"scope");
            SearchEditors editors=ReflectionHelpers.getField(p,"editors");
            var main=Shadows.shadowOf(android.os.Looper.getMainLooper());
            find(p,"lookup:2").performClick();main.idleFor(java.time.Duration.ofMillis(185));
            android.os.CancellationSignal first=ReflectionHelpers.getField(editors,"request");
            assertNotNull(first);
            find(p,"lookup:4").performClick();assertTrue(first.isCanceled());
            main.idleFor(java.time.Duration.ofMillis(185));
            android.os.CancellationSignal second=ReflectionHelpers.getField(editors,"request");
            assertNotNull(second);
            p.sheet.dismiss();main.idle();assertTrue(second.isCanceled());
            assertFalse((boolean)ReflectionHelpers.getField(a,"dispatched"));
        }
    }
    @Test @Config(qualifiers="w360dp-h780dp")
    public void sharedRangeHasTwoIndependentThumbsAndCalendarFitsWithoutScrolling(){
        try(var host=Robolectric.buildActivity(GlobalSearchActivity.class).setup()){
            var a=host.get();a.apply(sample());
            var p=show(a,"Size");
            SeekBar low=(SeekBar)find(p,"slider:minSize"),high=(SeekBar)find(p,"slider:maxSize");
            assertSame(low.getParent(),high.getParent());
            SearchRange track=(SearchRange)low.getParent();
            int w=Ui.dp(a,300),h=Ui.dp(a,44);
            track.measure(View.MeasureSpec.makeMeasureSpec(w,View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(h,View.MeasureSpec.EXACTLY));
            track.layout(0,0,w,h);
            for(int action:new int[]{0,2,1}){
                float x=Ui.dp(a,15)+(w-2*Ui.dp(a,15))*(action==0?.1f:.25f);
                android.view.MotionEvent event=android.view.MotionEvent.obtain(0,0,action,x,h/2f,0);
                track.dispatchTouchEvent(event);event.recycle();
            }
            assertEquals("5",p.draft.input("minSize"));assertEquals("12",p.draft.input("maxSize"));
            assertEquals(1,low.getKeyProgressIncrement());
            find(p,"row:Date").performClick();
            LinearLayout week=(LinearLayout)find(p,"weekdays");
            assertEquals(7,week.getChildCount());
            for(android.view.ViewParent v=week.getParent();v!=null;v=v.getParent())assertFalse(v instanceof HorizontalScrollView);
            find(p,"row:Tags").performClick();
            assertSame(find(p,"slider:minTags").getParent(),find(p,"slider:maxTags").getParent());
            find(p,"cancel").performClick();
            assertEquals("3",a.badge.getText().toString());
            a.findViewById(android.R.id.content).findViewWithTag("filters").performLongClick();
            assertEquals("0",a.badge.getText().toString());
            SearchSpec original=ReflectionHelpers.getField(a,"spec");
            assertEquals("海边",original.term);
        }
    }
    @Test public void draftNeverDispatchesUntilApply()throws Exception{
        try(var host=Robolectric.buildActivity(GlobalSearchActivity.class).setup()){
            var a=host.get();a.apply(sample());
            int initial=ReflectionHelpers.getField(a,"generation");
            PagedGrid pager=ReflectionHelpers.getField(a,"pager");
            // Ensure applying the draft cannot discard the still-queued initial search.
            pager.worker.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);
            long jobs=pager.worker.getTaskCount();
            SearchFilters p=show(a,"Size");
            assertEquals(3,p.draft.advanced());assertEquals("3",a.badge.getText().toString());
            assertEquals("2",((EditText)find(p,"minSize")).getText().toString());
            ((SeekBar)find(p,"slider:minSize")).setProgress(10);
            find(p,"row:Date").performClick();
            assertEquals("5–12 MB",p.draft.summary("Size","",""," MB"));
            find(p,"week").performClick();
            assertEquals(LocalDate.now().minusDays(6).toString(),p.draft.spec.filters.get("minDate"));
            assertEquals(4,p.draft.advanced());assertEquals("3",a.badge.getText().toString());
            find(p,"cancel").performClick();
            p=show(a,"Size");assertEquals("2",p.draft.input("minSize"));
            ((EditText)find(p,"minSize")).setText("13");assertFalse(find(p,"apply").isEnabled());
            ((EditText)find(p,"minSize")).setText("5");find(p,"row:Date").performClick();find(p,"week").performClick();
            assertEquals(initial,(int)ReflectionHelpers.getField(a,"generation"));
            assertEquals(jobs,pager.worker.getTaskCount());
            find(p,"apply").performClick();
            // getTaskCount can miss a job between dequeue and worker acquisition.
            // A FIFO barrier ensures the applied query has finished before counting.
            pager.worker.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(jobs+2,pager.worker.getTaskCount());
            assertEquals(initial+1,(int)ReflectionHelpers.getField(a,"generation"));
            assertEquals("4",a.badge.getText().toString());
            p=show(a,"Size");assertEquals("5",p.draft.input("minSize"));find(p,"apply").performClick();
            assertEquals(initial+1,(int)ReflectionHelpers.getField(a,"generation"));
            a.findViewById(android.R.id.content).findViewWithTag("remove:Size").performClick();
            SearchSpec committed=ReflectionHelpers.getField(a,"spec");
            assertFalse(committed.filters.containsKey("minSize"));assertFalse(committed.filters.containsKey("maxSize"));
        }
    }
    @Test @Config(qualifiers="w320dp-h640dp-night")
    public void restoreInvalidDraftAndCancelLookup(){
        try(var host=Robolectric.buildActivity(GlobalSearchActivity.class).setup()){
            var a=host.get();a.apply(sample());
            SearchFilters p=show(a,"scope");
            find(p,"lookup:2").performClick();find(p,"lookup:4").performClick();
            find(p,"row:Size").performClick();
            ((EditText)find(p,"minSize")).setText("99");
            Bundle state=new Bundle();p.save(state);p.sheet.dismiss();
            p=new SearchFilters(a,sample(),null,state);
            assertEquals("99",((EditText)find(p,"minSize")).getText().toString());
            assertFalse(find(p,"apply").isEnabled());
            find(p,"reset").performClick();assertTrue(find(p,"apply").isEnabled());
            find(p,"cancel").performClick();assertEquals("3",a.badge.getText().toString());
        }
    }
}
