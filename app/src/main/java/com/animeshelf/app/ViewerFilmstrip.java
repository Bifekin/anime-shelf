package com.animeshelf.app;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.util.AttributeSet;
import android.view.ViewGroup;
import android.widget.ImageView;

import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

/** Browses the viewer's full image order while recycling thumbnail views. */
public final class ViewerFilmstrip extends RecyclerView {
    private final LinearLayoutManager layout;
    private final Thumbnails thumbnails=new Thumbnails();
    private final int tileWidth,sideMargin;
    private long[] ids=new long[0];
    private ViewerActivity owner;
    private Models.MediaItem current;
    private int selected=NO_POSITION;

    public ViewerFilmstrip(Context context,AttributeSet attrs){
        super(context,attrs);
        tileWidth=Ui.dp(context,68);
        sideMargin=Ui.dp(context,2);
        layout=new LinearLayoutManager(context,HORIZONTAL,false);
        setLayoutManager(layout);
        setHasFixedSize(true);
        setItemAnimator(null);
        setAdapter(thumbnails);
    }

    void showImage(ViewerActivity activity,Models.MediaItem media,long[] ordered,int position){
        owner=activity;
        current=media;
        int previous=selected;
        selected=position;
        if(ids!=ordered){
            ids=ordered;
            thumbnails.notifyDataSetChanged();
        }else{
            if(previous!=selected&&previous!=NO_POSITION)thumbnails.notifyItemChanged(previous);
            thumbnails.notifyItemChanged(selected);
            if(previous==selected)return;
        }
        stopScroll();
        centerSelected();
    }

    @Override protected void onSizeChanged(int width,int height,int oldWidth,int oldHeight){
        super.onSizeChanged(width,height,oldWidth,oldHeight);
        if(width!=oldWidth)centerSelected();
    }

    private void centerSelected(){
        if(selected!=NO_POSITION){
            int offset=Math.max(0,(getWidth()-tileWidth-2*sideMargin)/2);
            layout.scrollToPositionWithOffset(selected,offset);
        }
    }

    private final class Thumbnails extends Adapter<Tile> {
        @Override public int getItemCount(){return ids.length;}

        @Override public Tile onCreateViewHolder(ViewGroup parent,int viewType){
            ImageView image=new ImageView(parent.getContext());
            image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            image.setPadding(sideMargin,sideMargin,sideMargin,sideMargin);
            int gap=Ui.dp(getContext(),4);
            LayoutParams params=new LayoutParams(tileWidth,LayoutParams.MATCH_PARENT);
            params.setMargins(sideMargin,gap,sideMargin,gap);
            image.setLayoutParams(params);
            Tile tile=new Tile(image);
            image.setOnClickListener(v->{
                int position=tile.getBindingAdapterPosition();
                if(position!=NO_POSITION)owner.jumpTo(position);
            });
            return tile;
        }

        @Override public void onBindViewHolder(Tile tile,int position){
            boolean active=position==selected;
            Models.MediaItem item=active?current:owner.viewerItem(ids[position]);
            ImageView image=tile.image;
            tile.border.setStroke(active?sideMargin:0,0xffaabaff);
            image.setSelected(active);
            image.setEnabled(item!=null);
            if(item==null){
                image.setTag(null);
                image.setImageDrawable(null);
                image.setContentDescription(null);
            }else{
                image.setContentDescription("转到第 "+(position+1)+" 张："+item.name);
                ThumbnailLoader.get(getContext()).load(item,image,160);
            }
        }
    }

    private static final class Tile extends ViewHolder {
        final ImageView image;
        final GradientDrawable border=new GradientDrawable();
        Tile(ImageView image){
            super(image);
            this.image=image;
            border.setColor(Color.BLACK);
            image.setBackground(border);
        }
    }
}
