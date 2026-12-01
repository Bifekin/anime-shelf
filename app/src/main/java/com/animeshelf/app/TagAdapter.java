package com.animeshelf.app;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.GridView;
import java.util.*;

public final class TagAdapter extends BaseAdapter {
    private static final int[] EMPTY_COVERS={0xFF344B64,0xFF47446B,0xFF38595B,0xFF5F4D47};
    final Context context;
    final List<Models.Tag> items=new ArrayList<>();
    final Set<Long> selected=new LinkedHashSet<>();
    int mode;
    java.util.function.Consumer<Models.Tag> requestCover;
    boolean selecting;

    public TagAdapter(Context context){this.context=context;}
    public void presentation(int value){mode=value;}
    public void setItems(List<Models.Tag> rows){items.clear();items.addAll(rows);notifyDataSetChanged();}
    public int getCount(){return items.size();}
    public Models.Tag getItem(int position){return items.get(position);}
    public long getItemId(int position){return getItem(position).id;}

    void selection(View card){
        CoverCards.Holder holder=(CoverCards.Holder)card.getTag();
        AlbumSelection.mark(card,selected.contains(holder.itemId));
    }
    void refreshSelection(GridView grid){
        for(int i=0;i<grid.getChildCount();i++)selection(grid.getChildAt(i));
    }

    void showCover(GridView grid,Models.Tag tag){
        for(int index=0;index<grid.getChildCount();index++){
            View card=grid.getChildAt(index);
            CoverCards.Holder holder=(CoverCards.Holder)card.getTag();
            if(holder.itemId==tag.id)CoverCards.showCover(context,card,tag.coverUri);
        }
    }

    @Override public View getView(int position,View recycled,ViewGroup parent){
        Models.Tag tag=getItem(position);
        if(requestCover!=null)requestCover.accept(tag);
        View card=CoverCards.collection(context,recycled,parent,mode,tag.name,tag.count,"",tag.coverUri);
        CoverCards.Holder holder=(CoverCards.Holder)card.getTag();
        holder.itemId=tag.id;
        if(mode==CategoryView.LIST){
            String groups=tag.groupNames==null||tag.groupNames.isEmpty()?"未分组":tag.groupNames;
            holder.extra.setText(groups);
            holder.extra.setVisibility(View.VISIBLE);
            card.setContentDescription(tag.name+"，"+tag.count+"，"+groups);
        }
        int color=EMPTY_COVERS[Math.floorMod(tag.name.hashCode(),EMPTY_COVERS.length)];
        holder.image.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR,new int[]{color,0xFF20242B}));
        selection(card);
        return card;
    }
}
