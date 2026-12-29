package com.animeshelf.app;

import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.recyclerview.widget.StaggeredGridLayoutManager;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import java.util.Arrays;
import static org.junit.Assert.*;

/** Layout-only experiment. No image decode, database, model inference or application setting. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="w320dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class ReviewLayoutTrialTest {
    static final class Holder extends RecyclerView.ViewHolder {
        final TextView badge;
        Holder(ViewGroup parent){
            super(new FrameLayout(parent.getContext()));
            badge=new TextView(parent.getContext());
            badge.setText("已标 · 98%");
            badge.setTextSize(12);
            ((FrameLayout)itemView).addView(badge,new FrameLayout.LayoutParams(-2,28));
        }
    }
    static final class Rows extends RecyclerView.Adapter<Holder>{
        final boolean staggered;
        int label;
        Rows(boolean staggered){this.staggered=staggered;setHasStableIds(true);}
        public long getItemId(int i){return (long)label*2000+i+1;}
        public int getItemCount(){return 2000;}
        public Holder onCreateViewHolder(ViewGroup p,int type){return new Holder(p);}
        public void onBindViewHolder(Holder h,int i){
            int height=staggered?switch(i%6){case 0->396;case 1->132;case 2->46;default->100;}:100;
            h.itemView.setLayoutParams(staggered?new StaggeredGridLayoutManager.LayoutParams(-1,height)
                    :new RecyclerView.LayoutParams(-1,height));
        }
    }
    @Test public void sortedCandidatesMustKeepAnUnambiguousRowAndAnchor(){
        for(boolean staggered:new boolean[]{false,true}){
            var grid=new RecyclerView(RuntimeEnvironment.getApplication());
            grid.setItemAnimator(null);
            grid.setLayoutManager(staggered?new StaggeredGridLayoutManager(3,RecyclerView.VERTICAL)
                    :new GridLayoutManager(grid.getContext(),3));
            var data=new Rows(staggered);
            grid.setAdapter(data);
            long[] us=new long[100];
            int incompatible=0;
            long peak=0;
            for(int n=0;n<100;n++){
                long start=System.nanoTime();
                data.label=n;
                data.notifyDataSetChanged();
                grid.scrollToPosition(0);
                grid.measure(View.MeasureSpec.makeMeasureSpec(300,View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(396,View.MeasureSpec.EXACTLY));
                grid.layout(0,0,300,396);
                us[n]=(System.nanoTime()-start)/1000;
                long heap=Runtime.getRuntime().totalMemory()-Runtime.getRuntime().freeMemory();
                peak=Math.max(heap,peak);
                var lm=grid.getLayoutManager();
                var first=lm.findViewByPosition(0);
                var second=lm.findViewByPosition(1);
                var next=lm.findViewByPosition(3);
                assertNotNull(first);assertNotNull(second);assertNotNull(next);
                assertEquals(data.getItemId(0),grid.getChildViewHolder(first).getItemId());
                // The existing progress algorithm uses the last visible item's height
                // for the whole row. Does that assumption survive a tall drawing?
                if(first.getHeight()!=second.getHeight() || next.getTop()!=first.getBottom())incompatible++;
                grid.scrollBy(0,161);
                for(int i=0;i<grid.getChildCount();i++){
                    var holder=grid.getChildViewHolder(grid.getChildAt(i));
                    assertEquals(data.getItemId(holder.getBindingAdapterPosition()),holder.getItemId());
                }
            }
            long cold=us[0];
            Arrays.sort(us);
            System.out.println("layoutOnly staggered="+staggered+" p95us="+us[94]+" firstUs="+cold
                    +" heapKiB="+peak/1024+" incompatible="+incompatible);
            if(!staggered)assertEquals(0,incompatible);
        }
    }
}
