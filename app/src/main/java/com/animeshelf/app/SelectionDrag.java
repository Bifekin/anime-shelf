package com.animeshelf.app;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.util.*;

public final class SelectionDrag {
    final GridView grid;final MediaAdapter adapter;final Runnable changed;final Handler handler=new Handler(Looper.getMainLooper());
    RangeSelection<Long> range;
    private PagedGrid.IndexedRange indexedRange;
    long anchor=-1;
    private long lastId=-1;
    boolean active;
    float x,y;
    public SelectionDrag(MediaGridView view,MediaAdapter data,Runnable onChange){
        this((GridView)view,data,onChange);
        view.drag=this;
    }
    SelectionDrag(GridView view,MediaAdapter data,Runnable onChange){
        grid=view;adapter=data;changed=onChange;
        grid.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener(){public void onViewAttachedToWindow(View v){}public void onViewDetachedFromWindow(View v){finishDrag();}});
    }
    boolean touch(MotionEvent event){
        x=event.getX();y=event.getY();
        if(event.getActionMasked()==MotionEvent.ACTION_DOWN){
            finishDrag();
            return false;
        }
        if(!active)return false;
        if(event.getActionMasked()==MotionEvent.ACTION_MOVE){move(position());return true;}
        if(event.getActionMasked()==MotionEvent.ACTION_UP||event.getActionMasked()==MotionEvent.ACTION_CANCEL){
            if(lastId>0)anchor=lastId;
            finishDrag();
            if(adapter.getSelected().isEmpty()){adapter.setSelectionMode(false);changed.run();}
        }
        return true;
    }

    private void finishDrag(){
        if(active&&grid.getParent()!=null)grid.getParent().requestDisallowInterceptTouchEvent(false);
        if(active)grid.setPressed(false);
        active=false;
        range=null;
        indexedRange=null;
        handler.removeCallbacks(scroll);
    }

    private PagedGrid pagedGrid(){return grid instanceof MediaGridView rows?rows.pagedGrid:null;}
    List<Long> ids(){List<Long> ids=new ArrayList<>();for(Models.MediaItem m:adapter.getItems())ids.add(m.id);return ids;}
    void begin(int position){
        if(position<0||position>=adapter.getCount())return;
        long id=adapter.getItem(position).id;
        long previous=adapter.isSelectionMode()&&!adapter.getSelected().isEmpty()?anchor:-1;
        boolean select=!adapter.isSelected(id);
        PagedGrid pager=pagedGrid();
        indexedRange=pager==null?null:pager.startRange(id,previous,adapter.getSelected(),select);
        if(indexedRange==null){
            List<Long> visible=ids();
            int start=visible.indexOf(previous);
            range=new RangeSelection<>(visible,adapter.getSelected(),start<0?position:start,select);
        }
        adapter.setSelectionMode(true);
        active=true;
        lastId=id;
        if(grid.getParent()!=null)grid.getParent().requestDisallowInterceptTouchEvent(true);
        grid.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        move(position);
        handler.post(scroll);
    }
    public void tapped(int position){if(position>=0&&position<adapter.getCount())anchor=adapter.getItem(position).id;}
    int position(){
        int touchX=(int)Math.max(0,Math.min(grid.getWidth()-1,x)),touchY=(int)Math.max(0,Math.min(grid.getHeight()-1,y));
        MediaGridView rows=grid instanceof MediaGridView?(MediaGridView)grid:null;
        int target=rows==null?grid.pointToPosition(touchX,touchY):rows.mediaPositionAt(touchX,touchY);
        if(target<0&&y<Ui.dp(grid.getContext(),48))target=rows==null?grid.getFirstVisiblePosition():rows.firstMediaPosition();
        else if(target<0&&y>grid.getHeight()-Ui.dp(grid.getContext(),48))target=rows==null?grid.getLastVisiblePosition():rows.lastMediaPosition();
        return target;
    }
    void move(int position){
        if(position<0||position>=adapter.getCount())return;
        long id=adapter.getItem(position).id;
        if(indexedRange!=null){
            PagedGrid pager=pagedGrid();
            if(pager==null||!pager.currentRange(indexedRange)){finishDrag();return;}
            if(!indexedRange.move(adapter.getSelected(),id))return;
            lastId=id;
            adapter.notifyDataSetChanged();
            changed.run();
            return;
        }
        if(range==null)return;
        range.extend(ids());
        lastId=id;
        Set<Long> selected=range.at(position);
        if(!selected.equals(adapter.getSelected())){
            adapter.getSelected().clear();adapter.getSelected().addAll(selected);adapter.notifyDataSetChanged();
        }
        changed.run();
    }
    final Runnable scroll=new Runnable(){public void run(){
        if(!active)return;int edge=Math.min(Ui.dp(grid.getContext(),56),Math.max(1,grid.getHeight()/3)),dy=y<edge?-Ui.dp(grid.getContext(),22):y>grid.getHeight()-edge?Ui.dp(grid.getContext(),22):0;
        if(dy!=0){grid.smoothScrollBy(dy,32);move(position());}if(active)handler.postDelayed(this,40);
    }};
}
