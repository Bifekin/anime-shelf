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

public class AlbumAdapter extends BaseAdapter {

    private final Context context;
    private final AppDatabase db;
    private final ThumbnailLoader loader;
    private final List<Models.Album> items = new ArrayList<>();

    public AlbumAdapter(Context context, AppDatabase db) {
        this.context = context;
        this.db = db;
        this.loader = ThumbnailLoader.get(context);
    }

    public void setItems(List<Models.Album> list) {
        items.clear();
        if (list != null) items.addAll(list);
        notifyDataSetChanged();
    }

    @Override
    public int getCount() {
        return items.size();
    }

    @Override
    public Models.Album getItem(int position) {
        return items.get(position);
    }

    @Override
    public long getItemId(int position) {
        return items.get(position).id;
    }

    int mode;AlbumSelection selection;
    public void presentation(int value){mode=value;}
    java.util.function.Consumer<Models.Album> requestCover;
    @Override public View getView(int position,View recycled,ViewGroup parent){
        Models.Album album=getItem(position);
        if(requestCover!=null)requestCover.accept(album);
        View card=CoverCards.album(context,recycled,parent,mode,album);
        AlbumSelection.mark(card,selection!=null&&selection.selected.contains(album.id));
        return card;
    }
}
