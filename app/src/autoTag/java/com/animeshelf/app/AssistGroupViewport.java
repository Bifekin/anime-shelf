package com.animeshelf.app;

import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import java.util.ArrayList;
import java.util.List;

import com.animeshelf.app.AssistBrowseMemory.Page;
import com.animeshelf.app.AssistBrowseMemory.Point;
import com.animeshelf.app.AssistRecommendationAdapter.Line;

/** Geometry and transient scroll state of the recommendation list. Positions include its intro row. */
final class AssistGroupViewport extends RecyclerView.OnScrollListener implements View.OnLayoutChangeListener {
    private final RecyclerView rows;
    private final LinearLayoutManager layout;
    private final TextView pinned,quick;
    private Line boundTitle;
    private final int titleInset;
    final BrowseProgress progress;
    private final int minHeader,thickness;
    private final AssistRecommendationAdapter adapter;
    private final List<Group> groups=new ArrayList<>(8);
    private int[] ordinals=new int[0];
    private Page page;
    private boolean loaded;
    private int pinnedAt=-1,adjustAt=-1;
    private int oldHeight,oldOffset;
    private boolean restorePage=true;
    private String expand;
    private int reset=-1;
    private final Point origin=new Point();

    private static final class Group {
        final int header;
        final String key;
        int first,last,count;
        int viewport;
        boolean longGroup;
        Group(int position,String key){header=position;this.key=key;}
    }

    AssistGroupViewport(RecyclerView rows,TextView pinned,AssistRecommendationAdapter adapter){
        this.rows=rows;
        this.pinned=pinned;
        this.adapter=adapter;
        layout=(LinearLayoutManager)rows.getLayoutManager();
        minHeader=Ui.dp(rows.getContext(),44);
        thickness=BrowseProgress.height(rows.getContext());
        progress=new BrowseProgress(rows.getContext());
        ((FrameLayout)pinned.getParent()).addView(progress,new FrameLayout.LayoutParams(
                -1,thickness,Gravity.TOP));
        titleInset=Ui.dp(rows.getContext(),16);
        quick=AssistRecommendationAdapter.groupAction(rows.getContext());
        FrameLayout.LayoutParams action=new FrameLayout.LayoutParams(-2,-2,Gravity.END|Gravity.TOP);
        action.setMarginEnd(Ui.dp(rows.getContext(),12));
        ((FrameLayout)pinned.getParent()).addView(quick,action);
        quick.setOnClickListener(v->adapter.activateExtra(pinnedAt,false));
        quick.setOnLongClickListener(v->adapter.activateExtra(pinnedAt,true));
        pinned.setOnClickListener(v->adapter.activate(pinnedAt,false));
        pinned.setOnLongClickListener(v->adapter.activate(pinnedAt,true));
        rows.addOnScrollListener(this);
        rows.addOnLayoutChangeListener(this);
        pinned.addOnLayoutChangeListener(this);
    }

    void close(){
        rows.removeOnScrollListener(this);
        rows.removeOnLayoutChangeListener(this);
        pinned.removeOnLayoutChangeListener(this);
        rows.removeCallbacks(sync);
        pinned.setOnClickListener(null);
        pinned.setOnLongClickListener(null);
        quick.setOnClickListener(null);
        quick.setOnLongClickListener(null);
    }

    private final Runnable sync=this::update;

    void savePage(){
        if(loaded&&!rows.hasPendingAdapterUpdates()&&adjustAt<0)capture(page.current);
    }

    void search(boolean clearing){
        savePage();
        restorePage=clearing;
        reset=clearing?-1:0;
        expand=null;
    }

    void toggle(String section,boolean opening,int collapsePosition){
        update();
        expand=opening?section:null;
        reset=collapsePosition;
        restorePage=false;
    }

    private void cancelJump(){
        reset=-1;
        expand=null;
        restorePage=false;
        adjustAt=-1;
    }

    @Override public void onScrollStateChanged(RecyclerView view,int state){
        if(state==RecyclerView.SCROLL_STATE_DRAGGING)cancelJump();
    }

    @Override public void onScrolled(RecyclerView view,int dx,int dy){
        if(dy!=0)cancelJump();
        update();
    }

    @Override public void onLayoutChange(View v,int l,int t,int r,int b,int ol,int ot,int or,int ob){
        update();
    }

    private Group groupAt(int position){
        for(int i=groups.size()-1;i>=0;i--)if(groups.get(i).header<=position)return groups.get(i);
        return null;
    }

    private Group byKey(String key){
        for(int i=0;i<groups.size();i++)if(groups.get(i).key.equals(key))return groups.get(i);
        return null;
    }

    private void index(List<Line> lines,boolean ready){
        groups.clear();
        ordinals=new int[lines.size()+1];
        Group group=null;
        for(int i=1;i<=lines.size();i++){
            Line line=lines.get(i-1);
            if(line.group()){
                group=new Group(i,line.key().substring(2));
                groups.add(group);
            }else if(group!=null&&line.browsable()){
                if(group.count==0)group.first=i;
                group.last=i;
                ordinals[i]=++group.count;
            }
        }
        if(ready)for(Group g:groups){
            if(g.count==0&&lines.get(g.header-1).text().startsWith("▾"))page.groups.remove(g.key);
        }
    }

    /** Called only for the latest successful diff. Never consume restored positions on the loading skeleton. */
    void publish(List<Line> next,Page nextPage,boolean ready,Runnable apply){
        origin.key=null;
        if(loaded&&page==nextPage&&!rows.hasPendingAdapterUpdates())capture(origin);
        page=nextPage;
        index(next,ready);
        loaded=ready;
        hide();
        apply.run();
        if(ready){
            Point target=restorePage?page.current:expand!=null?page.groups.get(expand):null;
            // No reading position to recover if even the first label was fully below the heading.
            // Keep the surrounding rows in view when opening such a section.
            if(expand!=null&&target!=null&&target.ordinal==1&&target.offset>=0)target=null;
            int to=reset;
            cancelJump();
            if(to>=0)layout.scrollToPositionWithOffset(Math.min(to,next.size()),0);
            else if(target!=null&&target.key!=null)restore(target,next);
            else if(origin.key!=null)restore(origin,next);
        }
        rows.removeCallbacks(sync);
        rows.post(sync);
    }

    private void restore(Point point,List<Line> lines){
        int target=-1;
        boolean beneathHeader=point.ordinal>0;
        if(beneathHeader){
            Group group=byKey(point.section);
            if(group==null)return;
            if(group.count==0){
                layout.scrollToPositionWithOffset(group.header,0);
                return;
            }
            // After removal, the old ordinal now belongs to the successor or, at the end, its predecessor.
            int fallback=Math.min(point.ordinal,group.count);
            for(int i=group.first;i<=group.last;i++){
                if(ordinals[i]==fallback)target=i;
                if(lines.get(i-1).key().equals(point.key)){target=i;break;}
            }
        }else if("intro".equals(point.key))target=0;
        else for(int i=0;i<lines.size();i++)if(point.key.equals(lines.get(i).key())){target=i+1;break;}
        if(target<0)return;
        int offset=point.offset;
        if(beneathHeader){
            oldHeight=Math.max(1,point.rowHeight);
            oldOffset=offset;
            adjustAt=target;
            offset+=Math.max(minHeader,pinned.getHeight());
        }
        layout.scrollToPositionWithOffset(target,offset);
    }

    /** Remember the first usable row below the pinned copy. Ignore a partly disappearing heading. */
    private void capture(Point point){
        if(pinnedAt>0&&pinned.getTranslationY()==rows.getPaddingTop()){
            Group group=groupAt(pinnedAt);
            if(group!=null&&firstVisible(group,point))return;
        }
        int first=layout.findFirstVisibleItemPosition();
        View child=layout.findViewByPosition(first);
        if(child!=null&&first>=0&&first<=adapter.lines().size())
            point.put(first==0?"intro":adapter.lines().get(first-1).key(),null,0,
                    layout.getDecoratedTop(child)-rows.getPaddingTop(),child.getHeight());
    }

    private boolean firstVisible(Group group,Point out){
        int edge=rows.getPaddingTop()+Math.max(pinned.getHeight(),minHeader);
        int bottom=rows.getHeight()-rows.getPaddingBottom();
        for(int i=0;i<rows.getChildCount();i++){
            View child=rows.getChildAt(i);
            int p=layout.getPosition(child);
            if(p>group.last)return false;
            if(p<group.first||ordinals[p]==0||child.getBottom()<=edge)continue;
            if(child.getTop()>=bottom)return false;
            out.put(adapter.lines().get(p-1).key(),group.key,ordinals[p],child.getTop()-edge,child.getHeight());
            return true;
        }
        return false;
    }

    private void hide(){
        pinnedAt=-1;
        pinned.setVisibility(View.INVISIBLE);
        boundTitle=null;
        quick.setVisibility(View.GONE);
        progress.setFraction(-1);
    }

    private void update(){
        if(rows.hasPendingAdapterUpdates()||rows.getHeight()==0){hide();return;}
        int first=layout.findFirstVisibleItemPosition();
        Group group=groupAt(first);
        int top=rows.getPaddingTop();
        View child=layout.findViewByPosition(first);
        if(group==null||child==null||(first==group.header&&layout.getDecoratedTop(child)>=top)){
            hide();
            return;
        }
        pinnedAt=group.header;
        Line line=adapter.lines().get(pinnedAt-1);
        if(boundTitle!=line){
            boundTitle=line;
            pinned.setText(line.text());
            AssistRecommendationAdapter.bindExtra(quick,line.extra());
            int reserve=0;
            if(line.extra()!=null){
                quick.measure(View.MeasureSpec.UNSPECIFIED,View.MeasureSpec.UNSPECIFIED);
                reserve=quick.getMeasuredWidth()+Ui.dp(rows.getContext(),12);
            }
            pinned.setPaddingRelative(titleInset,pinned.getPaddingTop(),titleInset+reserve,pinned.getPaddingBottom());
        }
        pinned.setVisibility(View.VISIBLE);
        int height=Math.max(minHeader,pinned.getHeight());
        int index=groups.indexOf(group);
        View next=index+1<groups.size()?layout.findViewByPosition(groups.get(index+1).header):null;
        int push=next==null?0:Math.min(0,layout.getDecoratedTop(next)-top-height);
        pinned.setTranslationY(top+push);
        if(quick.getVisibility()==View.VISIBLE)
            quick.setTranslationY(top+push+(height-quick.getMeasuredHeight())/2);
        progress.setTranslationY(top+push+height-thickness);
        int bottom=rows.getHeight()-rows.getPaddingBottom();
        int available=bottom-top-height;
        if(!loaded||group.count==0||available<=0){
            progress.setFraction(-1);
            return;
        }
        if(adjustAt>=0&&!rows.isComputingLayout()){
            View anchor=layout.findViewByPosition(adjustAt);
            adjustAt=-1;
            if(anchor!=null&&push==0){
                int delta=anchor.getTop()-top-height-Math.round((float)oldOffset*anchor.getHeight()/oldHeight);
                if(delta!=0){rows.scrollBy(0,delta);return;}
            }
        }
        if(push==0){
            Point mark=page.groups.get(group.key);
            if(mark==null){
                mark=new Point();
                if(firstVisible(group,mark))page.groups.put(group.key,mark);
            }else firstVisible(group,mark);
        }

        View start=layout.findViewByPosition(group.first),end=layout.findViewByPosition(group.last);
        if(start!=null||group.viewport!=available){
            group.viewport=available;
            if(start!=null&&end!=null)group.longGroup=end.getBottom()-start.getTop()>available;
            else if(start!=null||end==null)group.longGroup=true;
            else {
                // Restored near the tail. Estimate off-screen rows from the actual visible labels,
                // which can wrap and are taller than the pinned header.
                int measured=0,count=0;
                for(int i=0;i<rows.getChildCount();i++){
                    View row=rows.getChildAt(i);
                    int pos=layout.getPosition(row);
                    if(pos>=group.first&&pos<=group.last&&ordinals[pos]>0){
                        measured+=row.getHeight();
                        count++;
                    }
                }
                group.longGroup=count>0&&(long)group.count*measured>(long)available*count;
            }
        }
        if(!group.longGroup){progress.setFraction(-1);return;}
        for(int i=rows.getChildCount()-1;i>=0;i--){
            View row=rows.getChildAt(i);
            int pos=layout.getPosition(row);
            if(pos>group.last||pos<group.first||ordinals[pos]==0||row.getTop()>=bottom)continue;
            float visible=Math.min(1f,(float)(bottom-row.getTop())/Math.max(1,row.getHeight()));
            progress.setFraction((ordinals[pos]-1+visible)/group.count);
            return;
        }
        progress.setFraction(push<0?1f:-1f);
    }
}
