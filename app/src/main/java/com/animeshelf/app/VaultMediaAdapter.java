package com.animeshelf.app;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntConsumer;

/** One recycled cell per asset, with full-width group headers. */
final class VaultMediaAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
    private static final int HEADER=0,TILE=1;
    private final VaultActivity activity;
    private final VaultController controller;
    private final VaultStateHolder state;
    private final IntConsumer open,longPress;
    private final List<Cell> cells=new ArrayList<>();
    private boolean groupedByAdded;

    private record Cell(MediaSections.Row section,int mediaPosition){}

    VaultMediaAdapter(VaultActivity activity,VaultController controller,VaultStateHolder state,
                      IntConsumer open,IntConsumer longPress){
        this.activity=activity;this.controller=controller;this.state=state;this.open=open;this.longPress=longPress;
    }

    void replace(List<MediaSections.Row> groups,boolean groupedByAdded){
        cells.clear();
        this.groupedByAdded=groupedByAdded;
        for(MediaSections.Row row:groups){
            if(row.header)cells.add(new Cell(row,-1));
            else for(int index=row.start;index<row.end;index++)cells.add(new Cell(row,index));
        }
        notifyDataSetChanged();
    }

    int mediaAt(int position){return position<0||position>=cells.size()?-1:cells.get(position).mediaPosition();}
    String labelAt(int position){
        if(position<0||position>=cells.size())return "";
        Cell entry=cells.get(position);
        if(entry.mediaPosition()<0)return entry.section().label;
        return controller.rows.get(entry.mediaPosition()).optString("name");
    }

    @Override public int getItemCount(){return cells.size();}
    @Override public int getItemViewType(int position){return mediaAt(position)<0?HEADER:TILE;}

    @Override @NonNull public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent,int type){
        if(type==HEADER){
            MediaGroupHeader header=new MediaGroupHeader(activity);
            header.setLayoutParams(new RecyclerView.LayoutParams(-1,-2));
            return new RecyclerView.ViewHolder(header){};
        }
        FrameLayout item=new FrameLayout(activity);
        item.setLayoutParams(new RecyclerView.LayoutParams(-1,-2));
        TileHolder tile=new TileHolder(item);
        item.setOnClickListener(v->{
            int index=mediaAt(tile.getBindingAdapterPosition());
            if(index<0)return;
            if(state.selected.isEmpty())open.accept(index);else controller.toggle(index);
        });
        item.setOnLongClickListener(v->{
            int index=mediaAt(tile.getBindingAdapterPosition());
            if(index<0)return false;
            longPress.accept(index);
            return true;
        });
        return tile;
    }

    @Override public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder,int position){
        Cell cell=cells.get(position);
        if(holder.itemView instanceof MediaGroupHeader header){
            MediaSections.Row row=cell.section();
            header.bind(groupedByAdded&&row.key.isEmpty()?"加入日期未知":row.label,row.count,"");
            return;
        }
        TileHolder tile=(TileHolder)holder;
        RecyclerView container=controller.grid;
        int width=container!=null&&container.getWidth()>0?container.getWidth():activity.getResources().getDisplayMetrics().widthPixels;
        ViewGroup.LayoutParams params=tile.itemView.getLayoutParams();
        params.height=Math.max(Ui.dp(activity,48),width/controller.columns());
        tile.itemView.setLayoutParams(params);
        JSONObject asset=controller.rows.get(cell.mediaPosition());
        String id=asset.optString("id");
        tile.name.setText(asset.optString("name"));
        tile.itemView.setTag(id);
        tile.itemView.setContentDescription(asset.optString("name")+" · "+VaultController.stateLabel(asset.optString("status")));
        VaultController.updateChecked(tile.itemView,state.selected.contains(id));
        VaultRepository vault=activity.currentVault();
        tile.image.setImageDrawable(null);
        tile.image.setTag(null);
        if(vault==null)return;
        String key=vault.id+":"+id;
        tile.image.setTag(key);
        Bitmap cached=state.thumbnails.get(key);
        if(cached!=null){tile.image.setImageBitmap(cached);return;}
        controller.loadThumbnail(vault,asset,key,tile.image);
    }

    @Override public void onViewRecycled(@NonNull RecyclerView.ViewHolder holder){
        if(holder instanceof TileHolder tile){
            tile.image.setTag(null);
            tile.image.setImageDrawable(null);
        }
        super.onViewRecycled(holder);
    }

    private final class TileHolder extends RecyclerView.ViewHolder {
        final ImageView image;
        final TextView name;

        TileHolder(FrameLayout tile){
            super(tile);
            int gap=Ui.dp(activity,2);
            tile.setPadding(0,0,gap,gap);
            image=new ImageView(activity);
            image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            image.setBackgroundColor(activity.getColor(R.color.ink));
            tile.addView(image,new FrameLayout.LayoutParams(-1,-1));
            name=new TextView(activity);
            name.setTextColor(Color.WHITE);
            name.setBackgroundColor(0xa0000000);
            name.setMaxLines(2);
            tile.addView(name,new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM));
            SelectionOverlay overlay=new SelectionOverlay(activity,null);
            overlay.setId(R.id.selectionOverlay);
            tile.addView(overlay,new FrameLayout.LayoutParams(-1,-1));
        }
    }
}
