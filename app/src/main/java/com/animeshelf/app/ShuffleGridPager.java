package com.animeshelf.app;

import android.view.View;
import androidx.recyclerview.widget.RecyclerView;
import com.animeshelf.app.Models.MediaItem;
import com.animeshelf.app.ShuffleGridWindow.Anchor;
import com.animeshelf.app.grid.MediaRecyclerView;
import java.util.*;

/** Viewport-only state. Database work and publishing a new round belong to the owner. */
final class ShuffleGridPager implements MediaFastScroll.Target {
    private final ShuffleGridController host;
    final MediaRecyclerView grid;
    final MediaAdapter adapter;
    final MediaFastScroll fast;
    ShuffleGridWindow page;
    boolean seeking;
    private final Runnable fill=this::prefetch;

    ShuffleGridPager(ShuffleGridController host,MediaRecyclerView grid) {
        this.host=host;
        this.grid=grid;
        grid.setMasonrySupported(true);
        adapter=new MediaAdapter(host.activity);
        var q=new LibraryQuery();
        q.grouping="none";
        grid.prepareWindow(q,Map.of(),true);
        grid.setMediaAdapter(adapter);
        grid.setAdaptiveThumbnails(true);
        grid.setItemAnimator(null);
        insets(false);
        grid.setSelectOnLongPress(false);
        grid.setOnMediaClickListener(i->host.tap(i,false));
        grid.setOnMediaLongClickListener(i->host.tap(i,true));
        grid.setOnMediaContextRequest((v,i)->host.tap(i,true));
        grid.recyclerAdapter().setShowInlineStackOutline(DisplayOptions.showInlineStackOutline(host.activity));
        grid.recyclerAdapter().setOnStackClick(host::toggleStack);
        fast=new MediaFastScroll(grid,this);
        grid.setTouchOverlay(fast);
        grid.addOnScrollListener(new RecyclerView.OnScrollListener(){
            @Override public void onScrolled(RecyclerView v,int dx,int dy){
                if(page==null)return;
                if(dy!=0)fast.scrolled();
                else fast.syncPosition();
                schedule();
                if(dy!=0&&v.getScrollState()==RecyclerView.SCROLL_STATE_IDLE)host.settled();
            }
            @Override public void onScrollStateChanged(RecyclerView v,int state){
                if(state==RecyclerView.SCROLL_STATE_IDLE){schedule();host.settled();}
            }
        });
        grid.addOnLayoutChangeListener((v,l,t,r,b,pl,pt,pr,pb)->schedule());
    }

    void refresh(boolean selecting){
        grid.refreshPresentation();
        insets(selecting);
        schedule();
    }

    void insets(boolean selecting){
        // A row ending exactly at the padded top can be chosen again on each
        // relayout. Keep the side gaps but no preceding row above y=0.
        int edge=grid.getPaddingLeft();
        int inset=host.activity instanceof MainActivity home?home.gridInset():edge;
        int bottom=selecting?Ui.dp(host.activity,68):inset;
        grid.setPadding(edge,0,grid.getPaddingRight(),bottom);
    }

    void schedule(){
        grid.removeCallbacks(fill);
        grid.postOnAnimation(fill);
    }

    // Variable rows and masonry lanes have no global modulus in the random order.
    int windowAlignment(){
        return grid.isJustified()||grid.isMasonry()?1:grid.mediaColumns();
    }

    int screen(){
        if(grid.isJustified()||grid.isMasonry())
            return Math.min(128,Math.max(8,grid.estimatedScreenItems()+2*grid.estimatedColumns()));
        int cols=grid.mediaColumns();
        int height=grid.getHeight()>0?grid.getHeight():host.activity.getResources().getDisplayMetrics().heightPixels;
        int side=Math.max(1,grid.mediaSide());
        return Math.min(128,Math.max(8,cols*(height/side+2)));
    }

    private void prefetch(){
        if(!host.interactive() || host.loading() || fast.dragging() || page.rows.isEmpty())return;
        if(grid.isLayoutRequested()||grid.hasPendingAdapterUpdates()||grid.hasPendingPosition()){
            schedule();
            return;
        }
        int first=grid.firstMediaPosition(),last=grid.lastMediaPosition();
        if(first<0||last<0)return;
        int edge=Math.max(3,screen()/2);
        boolean before=page.start>0&&first<edge;
        boolean after=page.end<page.layout.size&&last+edge>=page.rows.size();
        if(before||after){
            var visible=anchor();
            // A partially unreadable window can have fewer visible tiles than one
            // screen. Do not repeatedly ask for the exact same slice while idle.
            int capacity=slideCapacity();
            int cols=windowAlignment();
            int start=ShuffleGridWindow.start(visible.position(),capacity,page.layout.size,cols);
            int end=Math.min(start+capacity+cols-1,page.layout.size);
            // A new mix of aspect ratios can lower the estimate without exposing any new item.
            if(grid.isJustified()&&start>=page.start&&end<=page.end)return;
            if(grid.isMasonry()&&!(before&&start<page.start||after&&end>page.end))return;
            if(start!=page.start||end!=page.end)host.slide(visible);
        }
    }

    int slideCapacity(){
        return Math.min(ShuffleGridWindow.LIMIT,Math.max(48,screen()*5));
    }

    Anchor anchor(){
        if(page==null || page.rows.isEmpty())return Anchor.TOP;
        long[] p=grid.scrollAnchor();
        if(p==null)return new Anchor(page.rows.get(0).id,page.start,0);
        return new Anchor(p[0],page.layout.locate(p[0]),(int)p[1]);
    }

    int lastVisible(){
        return page==null?0:page.position(Math.max(0,grid.lastMediaPosition()));
    }

    // The shuffle adapter has only media, including the individual versions of an open stack.
    Anchor tileAnchor(int local){
        var item=page.rows.get(local);
        View tile=grid.getLayoutManager().findViewByPosition(local);
        int y=tile!=null&&tile.getTag() instanceof Long id&&id==item.id?tile.getTop()-grid.getPaddingTop():0;
        return new Anchor(item.id,page.position(local),y);
    }

    void clear(){
        grid.removeCallbacks(fill);
        fast.reset();
        grid.stopScroll();
        grid.setVisibility(View.INVISIBLE);
        page=null;
        seeking=false;
        grid.setInlineStacks(null,Map.of());
        adapter.replaceWindow(List.of());
    }

    void publish(ShuffleGridWindow next,Anchor anchor,boolean slide,boolean seek){
        page=next;
        seeking=false;
        var layout=next.layout;
        var order=next.round.order();
        var rows=next.rows;
        boolean inline=layout.expanded>=0&&!layout.expansion.child();
        // The regular adapter formats expanded stacks via a base row and a member slice.
        // Feed only this window. A cover outside it is a key, never a decoded thumbnail.
        List<MediaItem> base=inline?new ArrayList<>():null;
        List<MediaItem> group=inline?new ArrayList<>():null;
        for(var item:rows){
            int at=order.position(item.id);
            item.stackPrimary=false;
            item.stackVisibleCount=order.independent()||layout.expansion.child()?1:order.memberCount(at);
            if(inline && at==layout.expanded){
                if(group.isEmpty()){
                    var key=new MediaItem();
                    key.stackId=item.stackId;
                    key.id=order.gridId(at);
                    base.add(key);
                }
                if(item.id==order.gridId(at))base.set(base.size()-1,item);
                group.add(item);
            }else if(inline)base.add(item);
        }
        grid.setInlineWindow(base,inline?Map.of(layout.expansion.stack(),group):Map.of(),next.start==0);
        grid.recyclerAdapter().setShowInlineStackOutline(DisplayOptions.showInlineStackOutline(host.activity));
        adapter.replaceWindow(rows);
        grid.setVisibility(rows.isEmpty()?View.INVISIBLE:View.VISIBLE);
        if(rows.isEmpty())return;
        int pos=slide?anchor.resolve(layout):next.focus;
        if(!slide||pos>=next.start&&pos<next.end) {
            int local=next.local(pos);
            if(slide)grid.restoreWindowAnchor(new long[]{rows.get(local).id,anchor.offset()});
            else if(grid.isMasonry()&&seek)grid.scrollToMedia(local,pos==0,pos==layout.size-1);
            else if(grid.isMasonry())grid.restoreAnchor(new long[]{rows.get(local).id,anchor.offset()});
            else grid.setSelectionFromTop(local,anchor.offset());
        }
        fast.syncPosition();
        schedule();
    }

    @Override public int totalItems(){return page==null?0:page.layout.total();}
    @Override public int loadedItems(){return adapter.getCount();}
    @Override public int firstVisibleIndex(){
        return page==null||page.rows.isEmpty()?0:page.layout.progress(page.position(grid.firstMediaPosition()));
    }
    @Override public float scrollFraction(){
        if(page==null||totalItems()<2)return 0;
        if(page.end==page.layout.size&&!grid.canScrollVertically(1))return 1;
        return (float)firstVisibleIndex()/(totalItems()-1);
    }
    @Override public boolean waitingForSeek(){return seeking;}
    @Override public void cancelPendingSeek(){host.cancelSeek();}
    @Override public String label(int position){
        return totalItems()==0?"":Ui.integer(position+1)+" / "+Ui.integer(totalItems());
    }
    @Override public int seek(int target){
        if(page==null||totalItems()==0||!host.canSeek())return firstVisibleIndex();
        int at=Math.min(Math.max(0,target),totalItems()-1);
        int pos=page.layout.target(at);
        if(pos>=page.start && pos<page.end && !seeking && !host.loading()){
            grid.scrollToMedia(page.local(pos),pos==0,pos==page.layout.size-1);
        } else {
            seeking=true;
            host.seek(new Anchor(page.layout.id(pos),pos,0));
        }
        return at;
    }
}
