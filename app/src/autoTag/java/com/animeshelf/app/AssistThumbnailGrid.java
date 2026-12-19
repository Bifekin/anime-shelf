package com.animeshelf.app;

import android.content.Context;
import android.view.View;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

/** The sheet owns its grid. Only recommendation and review sheets attach a progress view. */
final class AssistThumbnailGrid extends RecyclerView {
    private final GridLayoutManager rows;
    private BrowseProgress progress;
    private int revision;

    AssistThumbnailGrid(Context context){
        super(context);
        rows=new GridLayoutManager(context,AssistThumbnailAdapter.COLUMNS);
        setLayoutManager(rows);
        setItemAnimator(null);
    }

    void hideProgress(){if(progress!=null)progress.setFraction(-1);}

    void track(BrowseProgress line){progress=line;}

    // Called after the adapter and layout agree; no callbacks are posted beyond the sheet lifetime.
    @Override protected void onLayout(boolean changed,int left,int top,int right,int bottom){
        super.onLayout(changed,left,top,right,bottom);
        if(progress!=null)progress.setFraction(fraction());
    }

    @Override public void onScrolled(int dx,int dy){
        super.onScrolled(dx,dy);
        if(progress!=null&&dy!=0){
            revision++;
            progress.setFraction(fraction());
        }
    }

    float fraction(){
        int total=getAdapter().getItemCount();
        if(total==0||getHeight()<=0||hasPendingAdapterUpdates())return -1;
        int last=rows.findLastVisibleItemPosition();
        if(last<0||last>=total)return -1;
        View tile=rows.findViewByPosition(last);
        if(tile==null||tile.getHeight()==0)return -1;
        int edge=getHeight()-getPaddingBottom();
        if(last==total-1&&rows.getDecoratedBottom(tile)<=edge){
            View first=rows.findViewByPosition(0);
            return first!=null&&rows.getDecoratedTop(first)>=getPaddingTop()?-1:1;
        }
        int columns=rows.getSpanCount();
        int start=last-last%columns;
        float visible=Math.max(0f,Math.min(1f,(edge-tile.getTop())/(float)tile.getHeight()));
        return (start+visible*Math.min(columns,total-start))/total;
    }

    // Take a snapshot only for a structural edit, never while browsing.
    record Anchor(long id,int position,int offset,int revision) {}

    Anchor anchor(){
        if(progress==null||hasPendingAdapterUpdates()||getScrollState()!=SCROLL_STATE_IDLE)return null;
        int first=rows.findFirstVisibleItemPosition();
        if(first<0||first>=getAdapter().getItemCount())return null;
        View tile=rows.findViewByPosition(first);
        return tile==null?null:new Anchor(getAdapter().getItemId(first),first,
                rows.getDecoratedTop(tile)-getPaddingTop(),revision);
    }

    Anchor forAppend(Anchor requested){
        return requested!=null&&revision==requested.revision()?requested:anchor();
    }

    void restore(Anchor anchor,int position){
        int count=getAdapter().getItemCount();
        if(anchor!=null&&count>0&&getScrollState()==SCROLL_STATE_IDLE)
            rows.scrollToPositionWithOffset(Math.min(position,count-1),anchor.offset());
        revision++;
    }
}
