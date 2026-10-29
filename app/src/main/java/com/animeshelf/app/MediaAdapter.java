package com.animeshelf.app;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public class MediaAdapter extends BaseAdapter {

    private final Context context;
    private final ThumbnailLoader loader;
    private final List<Models.MediaItem> items = new ArrayList<>();
    private final Set<Long> selected = new java.util.LinkedHashSet<>();
    private boolean selectionMode;
    long dataVersion;

    public MediaAdapter(Context context) {
        this.context = context;
        this.loader = ThumbnailLoader.get(context);
    }

    public void setItems(List<Models.MediaItem> list) {
        items.clear();
        if (list != null) items.addAll(list);
        selected.clear();
        dataVersion++;
        notifyDataSetChanged();
    }

    public void refreshRows(java.util.Map<Long,Models.MediaItem> rows,java.util.Set<Long> remove){
        items.removeIf(item->remove.contains(item.id));selected.removeAll(remove);
        for(int i=0;i<items.size();i++){Models.MediaItem newer=rows.get(items.get(i).id);if(newer!=null)items.set(i,newer);}dataVersion++;notifyDataSetChanged();
    }
    public void append(List<Models.MediaItem> page){items.addAll(page);dataVersion++;notifyDataSetChanged();}

    public List<Models.MediaItem> getItems() {
        return items;
    }

    public boolean isSelectionMode() {
        return selectionMode;
    }

    public void setSelectionMode(boolean mode) {
        selectionMode = mode;
        if (!mode) selected.clear();
        notifyDataSetChanged();
    }

    public void toggle(long id) {
        if (selected.contains(id)) selected.remove(id);
        else selected.add(id);
        notifyDataSetChanged();
    }

    public boolean isSelected(long id) {
        return selected.contains(id);
    }

    public Set<Long> getSelected() {
        return selected;
    }

    public List<Long> getSelectedList() {
        List<Long> ordered=new ArrayList<>();Set<Long> seen=new HashSet<>();for(Models.MediaItem item:items)if(selected.contains(item.id)){ordered.add(item.id);seen.add(item.id);}for(long id:selected)if(!seen.contains(id))ordered.add(id);return ordered;
    }

    public void clearSelection() {
        selected.clear();
        notifyDataSetChanged();
    }

    @Override
    public int getCount() {
        return items.size();
    }

    @Override
    public Models.MediaItem getItem(int position) {
        return items.get(position);
    }

    @Override
    public long getItemId(int position) {
        return items.get(position).id;
    }

    @Override
    public View getView(int position, View convertView, ViewGroup parent) {
        View v = convertView;
        if (v == null) {
            v = LayoutInflater.from(context).inflate(R.layout.item_media, parent, false);
        }
        if(parent instanceof android.widget.GridView){android.widget.GridView grid=(android.widget.GridView)parent;int columns=grid instanceof MediaGridView?((MediaGridView)grid).mediaColumns():Math.max(1,grid.getNumColumns());int width=parent.getWidth()>0?parent.getWidth():context.getResources().getDisplayMetrics().widthPixels;int side=(width-grid.getPaddingLeft()-grid.getPaddingRight()-grid.getHorizontalSpacing()*(columns-1))/columns;v.setLayoutParams(new android.widget.AbsListView.LayoutParams(-1,Math.max(Ui.dp(context,40),side)));}
        Models.MediaItem item = getItem(position);
        v.setTag(item.id);
        v.setContentDescription(item.name);
        ImageView image = v.findViewById(R.id.image);
        TextView video = v.findViewById(R.id.badgeVideo);
        TextView fav = v.findViewById(R.id.badgeFav);
        TextView rating = v.findViewById(R.id.badgeRating);
        View overlay = v.findViewById(R.id.selectionOverlay);

        image.setScaleType(context.getSharedPreferences("display",0).getBoolean("fit",false)?ImageView.ScaleType.FIT_CENTER:ImageView.ScaleType.CENTER_CROP);
        if(item.offline){image.setTag(null);image.setImageDrawable(new android.graphics.drawable.ColorDrawable(0xff252936));}
        else loader.load(item, image, 320);
        video.setText(item.offline?"离线":"视频");
        video.setVisibility(item.video||item.offline ? View.VISIBLE : View.GONE);
        fav.setVisibility(item.favorite ? View.VISIBLE : View.GONE);
        if (item.rating > 0) {
            rating.setText("★" + item.rating);
            rating.setVisibility(View.VISIBLE);
        } else {
            rating.setVisibility(View.GONE);
        }
        boolean sel = selectionMode && selected.contains(item.id);
        overlay.setVisibility(sel ? View.VISIBLE : View.GONE);
        return v;
    }
}
