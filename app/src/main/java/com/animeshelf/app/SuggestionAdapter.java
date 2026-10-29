package com.animeshelf.app;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

public class SuggestionAdapter extends BaseAdapter {

    public interface Listener {
        void onAccept(Models.Suggestion s);
        void onReject(Models.Suggestion s);
    }

    private final Context context;
    private final ThumbnailLoader loader;
    private final List<Models.Suggestion> items = new ArrayList<>();
    private final Listener listener;

    public SuggestionAdapter(Context context, Listener listener) {
        this.context = context;
        this.loader = ThumbnailLoader.get(context);
        this.listener = listener;
    }

    public void setItems(List<Models.Suggestion> list) {
        items.clear();
        if (list != null) items.addAll(list);
        notifyDataSetChanged();
    }

    public void remove(Models.Suggestion s) {
        items.remove(s);
        notifyDataSetChanged();
    }

    @Override
    public int getCount() {
        return items.size();
    }

    @Override
    public Models.Suggestion getItem(int position) {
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
            v = LayoutInflater.from(context).inflate(R.layout.item_suggestion, parent, false);
        }
        Models.Suggestion s = getItem(position);
        ImageView thumb = v.findViewById(R.id.thumb);
        TextView tag = v.findViewById(R.id.tag);
        TextView reason = v.findViewById(R.id.reason);
        TextView conf = v.findViewById(R.id.conf);
        Button accept = v.findViewById(R.id.accept);
        Button reject = v.findViewById(R.id.reject);

        if (s.media != null) loader.load(s.media, thumb, 160);
        tag.setText("# " + s.tagName);
        reason.setText(s.reason == null ? "" : s.reason);
        conf.setText(s.reason!=null&&s.reason.startsWith("来源")?"来源数据 · 等待确认":"规则或图像属性 · 等待确认");
        tag.setOnLongClickListener(view->{if(context instanceof SuggestionsActivity)((SuggestionsActivity)context).reviewTag(s.tagName);return true;});
        accept.setOnClickListener(x -> listener.onAccept(s));
        reject.setOnClickListener(x -> listener.onReject(s));
        return v;
    }
}
