package com.animeshelf.app;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

public class FolderAdapter extends BaseAdapter {

    private final Context context;
    private final ThumbnailLoader loader;
    private final List<Models.FolderNode> items = new ArrayList<>();

    public FolderAdapter(Context context) {
        this.context = context;
        this.loader = ThumbnailLoader.get(context);
    }

    public void setItems(List<Models.FolderNode> list) {
        items.clear();
        if (list != null) items.addAll(list);
        notifyDataSetChanged();
    }

    @Override public int getCount() { return items.size(); }
    @Override public Models.FolderNode getItem(int position) { return items.get(position); }
    @Override public long getItemId(int position) { return position; }

    FolderSelection selection;int mode;boolean nested=true;
    public void presentation(int value,boolean tree){mode=value;nested=tree;}
    @Override public View getView(int position,View recycled,ViewGroup parent){Models.FolderNode f=getItem(position);String detail=(nested?f.totalCount:f.directCount)+" 张";if(mode==1)detail+=" · "+f.path;View card=CoverCards.collection(context,recycled,parent,mode,f.name,detail,f.coverUri);AlbumSelection.mark(card,selection!=null&&selection.selected.contains(f.path));return card;}
}
