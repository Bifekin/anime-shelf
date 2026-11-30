package com.animeshelf.app;

import android.app.Activity;
import android.graphics.Color;
import android.view.*;
import android.widget.*;
import java.util.*;

final class CollectionBookmarkSelection {
    private final Activity activity;
    private final View original;
    private final Runnable repaint;
    private final Map<String,Bookmarks.Target> selected=new LinkedHashMap<>();
    private LinearLayout bar;
    private TextView count;

    CollectionBookmarkSelection(Activity activity,Runnable repaint){
        this.activity=activity;
        original=(View)activity.findViewById(R.id.title).getParent();
        this.repaint=repaint;
    }

    boolean active(){return !selected.isEmpty();}
    boolean contains(LibraryQuery q){return selected.containsKey(Bookmarks.key(q));}

    void toggle(Bookmarks.Target target){
        String key=Bookmarks.key(target.query());
        if(selected.remove(key)==null)selected.put(key,target);
        if(!active()){cancel();return;}
        if(bar==null)show();
        count.setText("已选择 "+selected.size()+" 项");
        repaint.run();
    }

    void cancel(){
        selected.clear();
        if(bar!=null){
            ((ViewGroup)bar.getParent()).removeView(bar);
            bar=null;
            original.setVisibility(View.VISIBLE);
        }
        repaint.run();
    }

    private void show(){
        bar=new LinearLayout(activity);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(activity.getColor(R.color.toolbar));
        bar.addView(button("back","取消选择",this::cancel));
        count=Ui.title(activity,"",18);
        count.setTextColor(Color.WHITE);
        bar.addView(count,new LinearLayout.LayoutParams(0,-2,1));
        ImageButton more=button("more","所选集合更多操作",()->{});
        more.setOnClickListener(v->{
            PopupMenu menu=new PopupMenu(activity,more);
            menu.getMenu().add("添加到书签").setOnMenuItemClickListener(item->{
                Bookmarks.add(activity,new ArrayList<>(selected.values()));
                return true;
            });
            menu.show();
        });
        bar.addView(more);
        ViewGroup parent=(ViewGroup)original.getParent();
        parent.addView(bar,parent.indexOfChild(original),new ViewGroup.LayoutParams(-1,Ui.dp(activity,56)));
        original.setVisibility(View.GONE);
    }

    private ImageButton button(String name,String label,Runnable action){
        ImageButton control=ToolbarIcons.button(activity,name,label,action);
        control.setImageDrawable(new ToolbarIcons.Icon(name,Color.WHITE));
        return control;
    }
}
