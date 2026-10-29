package com.animeshelf.app;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.function.LongConsumer;

/** Recycled rows of wrapping tag buttons; only visible rows allocate native Views. */
final class TagChipAdapter extends BaseAdapter {
    static final class Chip {
        final long id;final String label,description;final int state,change;final boolean dashed;
        Chip(TagDraft draft,long key){id=key;label=draft.label(key);state=draft.state(key);change=draft.changes.getOrDefault(key,0);dashed=draft.original(key)==0&&draft.touched.contains(key);description=draft.tags.get(key).name+"，"+(state==TagDraft.ALL?"全部选中":state==TagDraft.SOME?"部分已有，保持原状":"全部不选")+"，"+draft.amount(key)+" / "+draft.media.size()+(change==TagDraft.ADD?"，本次添加":change==TagDraft.REMOVE?"，本次移除":"");}
    }
    static final class Row {String header;boolean groupSelector;final List<Chip> chips=new ArrayList<>();final List<Integer> widths=new ArrayList<>();}
    final Context context;final LongConsumer clicked;final java.util.function.Consumer<View> chooseGroup;List<Row> rows=new ArrayList<>();
    TagChipAdapter(Context c,LongConsumer action){this(c,action,null);}
    TagChipAdapter(Context c,LongConsumer action,java.util.function.Consumer<View> group){context=c;clicked=action;chooseGroup=group;}
    static void section(List<Row> rows,String title,List<Chip> chips,int available,Paint paint,int padding,int gap){
        Row header=new Row();header.header=title+(chips.isEmpty()?" · 暂无":"");rows.add(header);Row current=null;int used=0;
        for(Chip chip:chips){int width=Math.min(available,Math.max(padding*2,(int)Math.ceil(paint.measureText(chip.label))+padding));
            if(current==null||used+width>available){current=new Row();rows.add(current);used=0;}current.chips.add(chip);current.widths.add(width);used+=width+gap;}
    }
    void items(List<Row> value){rows=value;notifyDataSetChanged();}
    public int getCount(){return rows.size();}public Row getItem(int p){return rows.get(p);}public long getItemId(int p){return p;}
    public int getViewTypeCount(){return 2;}public int getItemViewType(int p){return rows.get(p).header==null?1:0;}public boolean isEnabled(int p){return rows.get(p).groupSelector;}
    static final class Holder {LinearLayout root;List<TextView> chips=new ArrayList<>();}
    @Override public View getView(int position,View recycled,ViewGroup parent){
        Row row=getItem(position);if(row.header!=null){TextView label=recycled instanceof TextView?(TextView)recycled:Ui.title(context,"",16);label.setText(row.header);label.setSingleLine(true);label.setEllipsize(TextUtils.TruncateAt.END);label.setPadding(Ui.dp(context,14),Ui.dp(context,16),Ui.dp(context,10),Ui.dp(context,8));label.setLayoutParams(new AbsListView.LayoutParams(-1,-2));label.setOnClickListener(row.groupSelector&&chooseGroup!=null?v->chooseGroup.accept(v):null);label.setClickable(row.groupSelector&&chooseGroup!=null);label.setContentDescription(row.groupSelector?"选择"+row.header:row.header);return label;}
        Holder holder=recycled!=null&&recycled.getTag() instanceof Holder?(Holder)recycled.getTag():new Holder();
        if(holder.root==null){holder.root=new LinearLayout(context);holder.root.setGravity(Gravity.CENTER_VERTICAL);holder.root.setPadding(Ui.dp(context,12),Ui.dp(context,2),Ui.dp(context,6),Ui.dp(context,2));holder.root.setTag(holder);holder.root.setLayoutParams(new AbsListView.LayoutParams(-1,-2));}
        while(holder.chips.size()<row.chips.size()){
            TextView chip=new TextView(context);chip.setTextSize(14);chip.setGravity(Gravity.CENTER);chip.setSingleLine();chip.setEllipsize(TextUtils.TruncateAt.END);chip.setPadding(Ui.dp(context,10),Ui.dp(context,6),Ui.dp(context,10),Ui.dp(context,6));chip.setMinHeight(Ui.dp(context,36));chip.setClickable(true);chip.setFocusable(true);chip.setOnClickListener(v->clicked.accept((Long)v.getTag()));holder.chips.add(chip);holder.root.addView(chip);
        }
        for(int i=0;i<holder.chips.size();i++){
            TextView view=holder.chips.get(i);if(i>=row.chips.size()){view.setVisibility(View.GONE);continue;}Chip chip=row.chips.get(i);view.setVisibility(View.VISIBLE);view.setTag(chip.id);view.setText(chip.label);view.setContentDescription(chip.description);view.setSelected(chip.state==TagDraft.ALL);
            int color=chip.state==TagDraft.ALL?0xff3f51b5:chip.state==TagDraft.SOME?0xff555555:Color.TRANSPARENT;
            GradientDrawable background=new GradientDrawable();background.setColor(color);background.setCornerRadius(Ui.dp(context,3));int stroke=chip.state==TagDraft.NONE||chip.dashed?context.getColor(R.color.muted):color;if(chip.dashed)background.setStroke(Ui.dp(context,1),stroke,Ui.dp(context,4),Ui.dp(context,3));else background.setStroke(Ui.dp(context,1),stroke);view.setBackground(background);view.setTextColor(chip.state==TagDraft.NONE?context.getColor(R.color.text):Color.WHITE);
            LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(row.widths.get(i),-2);params.rightMargin=Ui.dp(context,6);view.setLayoutParams(params);
        }return holder.root;
    }
}
