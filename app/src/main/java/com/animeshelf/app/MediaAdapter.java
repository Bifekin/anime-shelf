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
    private static final java.util.regex.Pattern EMULATED_ROOT=java.util.regex.Pattern.compile("^/storage/emulated/[0-9]+/");

    private final Context context;
    private final ThumbnailLoader loader;
    private final boolean animatePress;
    private boolean showShortPaths;
    private final List<Models.MediaItem> items = new ArrayList<>();
    private final Set<Long> selected = new java.util.LinkedHashSet<>();
    java.util.function.Function<Set<Long>,List<Long>> selectionOrder;
    private boolean selectionMode;
    long dataVersion;

    public MediaAdapter(Context context) {
        this(context,true);
    }

    MediaAdapter(Context context,boolean animatePress) {
        this.context = context;
        this.loader = ThumbnailLoader.get(context);
        this.animatePress = animatePress;
    }

    void showShortPaths(boolean enabled){
        showShortPaths=enabled;
    }

    static String shortPath(Models.MediaItem item){
        String path=item.path;
        if(path!=null&&!path.isEmpty())return EMULATED_ROOT.matcher(path).replaceFirst("");
        String folder=item.relativePath;
        if(folder==null||folder.isEmpty())return item.name;
        return folder.endsWith("/")?folder+item.name:folder+"/"+item.name;
    }

    public void setItems(List<Models.MediaItem> list) {
        selected.clear();
        replaceWindow(list);
    }

    void replaceWindow(List<Models.MediaItem> list){
        items.clear();
        if(list!=null)items.addAll(list);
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
    public void toggleFromTap(long id){toggle(id);if(selected.isEmpty())setSelectionMode(false);}

    public Set<Long> getSelected() {
        return selected;
    }
    boolean removeSubmittedSelection(Set<Long> ids){
        if(!selectionMode||!selected.removeAll(ids))return false;
        setSelectionMode(!selected.isEmpty());
        return true;
    }

    public List<Long> getSelectedList() {
        if(selectionOrder!=null)return selectionOrder.apply(selected);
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
            if (animatePress) ThumbnailPress.attach(v,v.findViewById(R.id.image));
            ThumbnailDecorations.initialize(v);
        }
        int side=context.getResources().getDisplayMetrics().widthPixels;
        if(parent instanceof android.widget.GridView){
            android.widget.GridView grid=(android.widget.GridView)parent;
            int columns=grid instanceof MediaGridView?((MediaGridView)grid).mediaColumns():Math.max(1,grid.getNumColumns());
            side=ThumbnailDecorations.side(grid,columns);
            v.setLayoutParams(new android.widget.AbsListView.LayoutParams(-1,Math.max(Ui.dp(context,40),side)));
        }
        Models.MediaItem item=getItem(position);
        v.setTag(item.id);
        v.setContentDescription(item.name);
        ImageView image=v.findViewById(R.id.image);
        ThumbnailPress.reset(image);
        View overlay=v.findViewById(R.id.selectionOverlay);
        image.setScaleType(context.getSharedPreferences("display",0).getBoolean("fit",false)?ImageView.ScaleType.FIT_CENTER:ImageView.ScaleType.CENTER_CROP);
        if(item.offline){image.setTag(null);image.setImageDrawable(new android.graphics.drawable.ColorDrawable(0xff252936));}
        else loader.load(item,image,320);
        boolean showFilename=context.getSharedPreferences("display",0).getBoolean("showFilenames",false);
        ThumbnailDecorations.bind(v,item,side,!showFilename&&!showShortPaths,true);
        TextView filename=v.findViewById(R.id.mediaFilename);
        String caption=item.name;
        if(showShortPaths){
            caption=shortPath(item);
            int slash=caption.lastIndexOf('/');
            if(showFilename&&slash>=0)caption=caption.substring(0,slash+1)+"\n"+item.name;
        }
        filename.setText(caption);
        filename.setVisibility(showFilename||showShortPaths?View.VISIBLE:View.GONE);
        boolean sel = selectionMode && selected.contains(item.id);
        overlay.setVisibility(sel ? View.VISIBLE : View.GONE);
        v.setSelected(sel);v.setActivated(sel);
        return v;
    }
}
