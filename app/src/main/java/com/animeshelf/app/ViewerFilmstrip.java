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
    private final CenteredStrip focus;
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
        setLayoutManager(new LinearLayoutManager(context,HORIZONTAL,false){
            @Override protected void calculateExtraLayoutSpace(RecyclerView.State state,int[] extra){
                super.calculateExtraLayoutSpace(state,extra);
                if(getPaddingLeft()>0)extra[0]=extra[1]=getPaddingLeft();
            }
        });
        focus=new CenteredStrip(this,tileWidth+sideMargin*2,position->{if(owner!=null)owner.jumpTo(position);});
        setHasFixedSize(true);
        setItemAnimator(null);
        setAdapter(thumbnails);
    }

    void showImage(ViewerActivity activity,Models.MediaItem media,long[] ordered,int position){
        owner=activity;
        focus.comparison=activity.comparingGroup();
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
        recenter();
    }

    void clearRound(){
        int previousCount=ids.length;
        ids=new long[0];
        current=null;
        selected=NO_POSITION;
        focus.center(NO_POSITION);
        if(previousCount!=0)thumbnails.notifyItemRangeRemoved(0,previousCount);
    }

    @Override protected void onSizeChanged(int width,int height,int oldWidth,int oldHeight){
        super.onSizeChanged(width,height,oldWidth,oldHeight);
        if(focus!=null&&width!=oldWidth)recenter();
    }

    void recenter(){focus.center(selected);}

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
                if(position!=NO_POSITION){focus.center(selected);owner.jumpTo(position);}
            });
            return tile;
        }

        @Override public void onBindViewHolder(Tile tile,int position){
            boolean active=position==selected;
            ImageView image=tile.image;
            tile.border.setStroke(active?sideMargin:0,0xffaabaff);
            image.setSelected(active);
            if (owner.shuffle!=null) {
                image.setEnabled(false);
                long id=ids[position];
                owner.shuffle.thumbnail(image,id,0,item->{
                    if (position>=ids.length || ids[position]!=id) return;
                    image.setEnabled(true);
                    image.setContentDescription(getContext().getString(R.string.compare_jump,position+1,ids.length,item.name));
                    ThumbnailLoader.get(getContext()).load(item,image,160);
                });
                return;
            }
            Models.MediaItem item=active?current:owner.viewerItem(ids[position]);
            image.setEnabled(item!=null);
            if(item==null){
                image.setTag(null);
                image.setImageDrawable(null);
                image.setContentDescription(null);
            }else{
                image.setContentDescription(getContext().getString(R.string.compare_jump,position+1,ids.length,item.name));
                ThumbnailLoader.get(getContext()).load(item,image,160);
            }
        }
        @Override public void onViewRecycled(Tile tile){
            if (owner!=null && owner.shuffle!=null)owner.shuffle.unbind(tile.image);
            ThumbnailLoader.get(getContext()).cancel(tile.image);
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
