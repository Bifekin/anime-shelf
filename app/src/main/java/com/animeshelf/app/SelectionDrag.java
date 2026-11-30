package com.animeshelf.app;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.util.*;

public final class SelectionDrag {
    final GridView grid;final MediaAdapter adapter;final Runnable changed;final Handler handler=new Handler(Looper.getMainLooper());
    RangeSelection<Long> range;long anchor=-1;boolean active;float x,y;int last=-1;
    public SelectionDrag(MediaGridView view,MediaAdapter data,Runnable onChange){
        this((GridView)view,data,onChange);
        view.drag=this;
    }
    SelectionDrag(GridView view,MediaAdapter data,Runnable onChange){
        grid=view;adapter=data;changed=onChange;
        grid.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener(){public void onViewAttachedToWindow(View v){}public void onViewDetachedFromWindow(View v){active=false;handler.removeCallbacks(scroll);}});
    }
    boolean touch(MotionEvent event){
            x=event.getX();y=event.getY();
            if(event.getActionMasked()==MotionEvent.ACTION_DOWN){active=false;range=null;handler.removeCallbacks(scroll);return false;}
            if(!active)return false;
            if(event.getActionMasked()==MotionEvent.ACTION_MOVE){move(position());return true;}
            if(event.getActionMasked()==MotionEvent.ACTION_UP||event.getActionMasked()==MotionEvent.ACTION_CANCEL){
                if(last>=0&&last<adapter.getCount())anchor=adapter.getItem(last).id;active=false;handler.removeCallbacks(scroll);grid.getParent().requestDisallowInterceptTouchEvent(false);grid.setPressed(false);
                if(adapter.getSelected().isEmpty()){adapter.setSelectionMode(false);changed.run();}
                return true;
            }return true;
    }
    List<Long> ids(){List<Long> ids=new ArrayList<>();for(Models.MediaItem m:adapter.getItems())ids.add(m.id);return ids;}
    void begin(int position){
        if(position<0||position>=adapter.getCount())return;List<Long> ids=ids();int start=adapter.isSelectionMode()&&!adapter.getSelected().isEmpty()?ids.indexOf(anchor):-1;if(start<0)start=position;
        range=new RangeSelection<>(ids,adapter.getSelected(),start,!adapter.isSelected(ids.get(position)));adapter.setSelectionMode(true);active=true;last=position;
        if(grid.getParent()!=null)grid.getParent().requestDisallowInterceptTouchEvent(true);grid.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);move(position);handler.post(scroll);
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
        if(range==null||position<0||position>=adapter.getCount())return;range.extend(ids());last=position;Set<Long> selected=range.at(position);
        if(!selected.equals(adapter.getSelected())){adapter.getSelected().clear();adapter.getSelected().addAll(selected);adapter.notifyDataSetChanged();}changed.run();
    }
    final Runnable scroll=new Runnable(){public void run(){
        if(!active)return;int edge=Math.min(Ui.dp(grid.getContext(),56),Math.max(1,grid.getHeight()/3)),dy=y<edge?-Ui.dp(grid.getContext(),22):y>grid.getHeight()-edge?Ui.dp(grid.getContext(),22):0;
        if(dy!=0){grid.smoothScrollBy(dy,32);move(position());}handler.postDelayed(this,40);
    }};
}
