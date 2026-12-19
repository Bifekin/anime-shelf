package com.animeshelf.app;

import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

import static org.junit.Assert.*;

/** Host-side RecyclerView work only. No image decoding, GPU, device frame-time or thermal claims. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="zh-rCN-w390dp-h844dp-mdpi")
public class AssistBrowseScaleTest {
    @Test public void scrollRoundTripsAtThreeScales() throws Exception {
        var fixture=new AssistReviewTest();
        fixture.setup();
        try {
            fixture.image("sample","kimono=240");
            try(var host=fixture.open().visible()){
                AssistActivity owner=host.get();
                var list=AssistRecyclerTestUi.recommendationRows(owner.findViewById(android.R.id.content));
                for(int size:new int[]{100,500,2000}){
                    var result=new AssistRank.Result();
                    for(int i=0;i<size;i++){
                        var row=new AssistRank.Row(i+1,new AssistRank.Feature(i,"feature_"+i,0),"候选标签 "+i);
                        row.add(fixture.images.get(0).id,240-i%100);
                        result.known.add(row);
                    }
                    ReflectionHelpers.setField(owner,"result",result);
                    owner.render();
                    TaskUi.presentationWorker.submit(()->{}).get(15,TimeUnit.SECONDS);
                    idle();
                    assertTrue(list.count()>=size);
                    measure("tag",size,list.view);
                }
                for(int size:new int[]{100,1000,10000}){
                    List<Models.MediaItem> items=new ArrayList<>(size);
                    for(int i=0;i<size;i++){
                        var image=new Models.MediaItem();
                        image.id=i+1;
                        image.name="image"+i+".png";
                        image.uri=""; // deterministic placeholder, never issue storage requests
                        items.add(image);
                    }
                    for(boolean review:new boolean[]{false,true}){
                        var sheet=new AssistImageSheet(owner,review?"核对标签":"推荐图片",items,
                                review?new LinkedHashSet<>():null,id->{});
                        try{
                            var enable=AssistImageSheet.class.getDeclaredMethod("browseProgress");
                            enable.setAccessible(true);
                            enable.invoke(sheet);
                        }catch(NoSuchMethodException baseline){
                            // The same workload runs on the 3.2.0 baseline before the progress overlay exists.
                        }
                        sheet.show();
                        try{
                            idle();
                            assertEquals(size,sheet.grid.getAdapter().getItemCount());
                            measure(review?"review":"preview",size,sheet.grid);
                        }finally{sheet.dialog.dismiss();idle();}
                    }
                }
            }
        }finally{fixture.stop();}
    }

    private static void idle(){Shadows.shadowOf(Looper.getMainLooper()).idle();}

    /** Keep the original bind path, instrument just the call count. Data is frozen during measurement. */
    private static final class Counter<VH extends RecyclerView.ViewHolder> extends RecyclerView.Adapter<VH>{
        final RecyclerView.Adapter<VH> source;
        int binds;
        Counter(RecyclerView.Adapter<VH> source){
            this.source=source;
            setHasStableIds(source.hasStableIds());
        }
        @Override public int getItemCount(){return source.getItemCount();}
        @Override public int getItemViewType(int position){return source.getItemViewType(position);}
        @Override public long getItemId(int position){return source.getItemId(position);}
        @Override public VH onCreateViewHolder(ViewGroup parent,int type){return source.onCreateViewHolder(parent,type);}
        @Override public void onBindViewHolder(VH holder,int position){binds++;source.onBindViewHolder(holder,position);}
        @Override public void onViewRecycled(VH holder){source.onViewRecycled(holder);}
    }

    private static java.util.function.LongSupplier allocationCounter(){
        // The Android compile classpath omits desktop management APIs. Probe the host only.
        try{
            var bean=Class.forName("java.lang.management.ManagementFactory").getMethod("getThreadMXBean").invoke(null);
            var read=Class.forName("com.sun.management.ThreadMXBean").getMethod("getThreadAllocatedBytes",long.class);
            long thread=Thread.currentThread().getId();
            return ()->{
                try{return (long)read.invoke(bean,thread);}
                catch(ReflectiveOperationException unavailable){return -1;}
            };
        }catch(ReflectiveOperationException unavailable){return ()->-1;}
    }

    private static void measure(String kind,int count,RecyclerView view){
        var original=view.getAdapter();
        var counter=new Counter<>(original);
        var manager=(LinearLayoutManager)view.getLayoutManager();
        var allocation=allocationCounter();
        long[] micros=new long[3],bytes=new long[3];
        int[] binds=new int[3];
        view.setAdapter(counter);
        try{
            int middle=count/2;
            for(int round=-1;round<3;round++){
                manager.scrollToPositionWithOffset(middle,0);
                view.measure(View.MeasureSpec.makeMeasureSpec(360,View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(480,View.MeasureSpec.EXACTLY));
                view.layout(0,0,360,480);
                idle();
                int start=manager.findFirstVisibleItemPosition();
                assertTrue(start>=0);
                counter.binds=0;
                long before=allocation.getAsLong();
                long clock=System.nanoTime();
                for(int i=0;i<12;i++)view.scrollBy(0,96);
                int end=manager.findFirstVisibleItemPosition();
                for(int i=0;i<12;i++)view.scrollBy(0,-96);
                long elapsed=System.nanoTime()-clock;
                long allocated=before<0?-1:allocation.getAsLong()-before;
                assertTrue(end>start);
                assertTrue(manager.findFirstVisibleItemPosition()<end);
                assertTrue(counter.binds>0);
                if(round>=0){
                    micros[round]=elapsed/1000;
                    bytes[round]=allocated;
                    binds[round]=counter.binds;
                }
                idle();
            }
        }finally{view.setAdapter(original);idle();}
        Arrays.sort(micros);
        Arrays.sort(bytes);
        Arrays.sort(binds);
        System.out.println("ASSIST_SCROLL kind="+kind+" n="+count+" calls=24 us="+Arrays.toString(micros)
                +" thread_bytes="+Arrays.toString(bytes)+" binds="+Arrays.toString(binds));
    }
}
