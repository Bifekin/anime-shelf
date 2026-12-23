package com.animeshelf.app;
import android.content.Context;
import android.graphics.Paint;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.function.LongConsumer;

/** Recycled rows of wrapping tag buttons; only visible rows allocate native Views. */
final class TagChipAdapter extends BaseAdapter {
    static final int COMPACT_TEXT_SIZE=13;
    static final class Chip {
        final long id;
        final String label,description;
        final int state;
        final boolean cancelledAddition,draftOutline;

        Chip(long key,String name,boolean selected){
            id=key;label=name;state=selected?TagDraft.ALL:TagDraft.NONE;
            cancelledAddition=false;draftOutline=false;
            description=name+(selected?"，已加入组":"，未加入组");
        }

        Chip(TagDraft draft,long key){
            id=key;label=draft.label(key);state=draft.state(key);
            int change=draft.changes.getOrDefault(key,TagDraft.KEEP);
            draftOutline=draft.original(key)==0&&draft.touched.contains(key);
            cancelledAddition=state==TagDraft.NONE&&draftOutline;
            description=label+"，"+(state==TagDraft.ALL?"全部选中":state==TagDraft.SOME?"部分已有，保持原状":"全部不选")
                    +"，"+draft.amount(key)+" / "+draft.media.size()
                    +(change==TagDraft.ADD?"，本次添加":change==TagDraft.REMOVE?"，本次移除":cancelledAddition?"，本次已取消添加":"");
        }
    }
    static final class Row {String header,menuKey;boolean groupSelector,markDraftChanges;int columns;final List<Chip> chips=new ArrayList<>();final List<Integer> widths=new ArrayList<>();}
    final Context context;final LongConsumer clicked;final java.util.function.Consumer<View> chooseGroup;final java.util.function.BiConsumer<String,View> menu;List<Row> rows=new ArrayList<>();
    LongConsumer onLongClick;
    boolean compactFlow;
    private final int editorSurface;
    TagChipAdapter(Context c,LongConsumer action){this(c,action,null);}
    TagChipAdapter(Context c,LongConsumer action,java.util.function.Consumer<View> group){this(c,action,group,null);}
    TagChipAdapter(Context c,LongConsumer action,java.util.function.Consumer<View> group,java.util.function.BiConsumer<String,View> menu){
        context=c;clicked=action;chooseGroup=group;this.menu=menu;compactFlow=menu!=null;
        editorSurface=c instanceof TagEditorActivity?GalleryTone.of(c).settings:0;
    }
    static void section(List<Row> rows,String title,List<Chip> chips,int available,Paint paint,int padding,int gap){
        section(rows,title,chips,available,paint,padding,gap,0);
    }
    static void section(List<Row> rows,String title,List<Chip> chips,int available,Paint paint,int padding,int gap,int columns){
        columns=Math.max(0,Math.min(4,columns));
        Row header=new Row();header.header=title+(chips.isEmpty()?" · 暂无":"");rows.add(header);Row current=null;int used=0;
        if(columns>0){int side=Math.max(1,(available-gap*(columns-1))/columns);for(int i=0;i<chips.size();i++){if(i%columns==0){current=new Row();current.columns=columns;rows.add(current);}current.chips.add(chips.get(i));current.widths.add(side);}return;}
        for(Chip chip:chips){int width=Math.min(available,Math.max(padding*2,(int)Math.ceil(paint.measureText(chip.label))+padding));
            if(current==null||used+width>available){current=new Row();rows.add(current);used=0;}current.chips.add(chip);current.widths.add(width);used+=width+gap;}
    }
    void items(List<Row> value){rows=value;notifyDataSetChanged();}
    public int getCount(){return rows.size();}public Row getItem(int p){return rows.get(p);}public long getItemId(int p){return p;}
    public int getViewTypeCount(){return 2;}public int getItemViewType(int p){return rows.get(p).header==null?1:0;}public boolean areAllItemsEnabled(){return false;}public boolean isEnabled(int p){Row row=rows.get(p);return row.groupSelector||row.menuKey!=null;}
    static final class Header {LinearLayout root;TextView label;ImageButton more;}
    static final class Holder {LinearLayout root;List<TextView> chips=new ArrayList<>();}
    @Override public View getView(int position,View recycled,ViewGroup parent){
        Row row=getItem(position);if(row.header!=null){Header holder=recycled!=null&&recycled.getTag() instanceof Header?(Header)recycled.getTag():new Header();
            if(holder.root==null){holder.root=new LinearLayout(context);holder.root.setGravity(Gravity.CENTER_VERTICAL);holder.root.setPadding(Ui.dp(context,14),Ui.dp(context,8),Ui.dp(context,6),0);holder.root.setMinimumHeight(Ui.dp(context,44));holder.root.setTag(holder);holder.label=Ui.title(context,"",16);holder.label.setSingleLine(true);holder.label.setEllipsize(TextUtils.TruncateAt.END);
                FrameLayout heading=new FrameLayout(context);holder.root.addView(heading,new LinearLayout.LayoutParams(0,-2,1));
                heading.addView(holder.label,new FrameLayout.LayoutParams(-2,-2));
                if(editorSurface!=0)Ui.themeText(holder.label,editorSurface);
                holder.label.setCompoundDrawablePadding(Ui.dp(context,4));
                holder.more=new ImageButton(context);holder.more.setImageDrawable(new ToolbarIcons.Icon("moreHorizontal",context.getColor(R.color.text)));holder.more.setPadding(Ui.dp(context,10),Ui.dp(context,10),Ui.dp(context,10),Ui.dp(context,10));ActionStyle.icon(holder.more);holder.root.addView(holder.more,new LinearLayout.LayoutParams(Ui.dp(context,40),Ui.dp(context,40)));
                if(editorSurface!=0)ThemeLayers.icon(holder.more,editorSurface);
            }
            boolean selectable=row.groupSelector&&chooseGroup!=null;
            ToolbarIcons.Icon arrow=selectable?new ToolbarIcons.Icon("down",context.getColor(R.color.muted)):null;
            if(arrow!=null)arrow.setBounds(0,0,Ui.dp(context,18),Ui.dp(context,18));
            holder.label.setCompoundDrawablesRelative(null,null,arrow,null);
            holder.label.setText(row.header);holder.root.setOnClickListener(selectable?v->chooseGroup.accept(v):null);holder.root.setClickable(selectable);holder.root.setContentDescription(selectable?"选择"+row.header:row.header);boolean hasMenu=row.menuKey!=null&&menu!=null;holder.more.setVisibility(hasMenu?View.VISIBLE:View.GONE);holder.more.setContentDescription("group".equals(row.menuKey)?"标签组操作":"current".equals(row.menuKey)?"当前标签视图":"全部标签视图");holder.more.setOnClickListener(hasMenu?v->menu.accept(row.menuKey,v):null);return holder.root;
        }
        Holder holder=recycled!=null&&recycled.getTag() instanceof Holder?(Holder)recycled.getTag():new Holder();
        if(holder.root==null){holder.root=new LinearLayout(context);holder.root.setGravity(Gravity.CENTER_VERTICAL);holder.root.setPadding(Ui.dp(context,10),Ui.dp(context,2),Ui.dp(context,6),Ui.dp(context,2));holder.root.setTag(holder);holder.root.setLayoutParams(new AbsListView.LayoutParams(-1,-2));}
        while(holder.chips.size()<row.chips.size()){
            TextView chip=new TextView(context);chip.setGravity(Gravity.CENTER);chip.setBreakStrategy(android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE);chip.setClickable(true);chip.setFocusable(true);chip.setOnClickListener(v->clicked.accept((Long)v.getTag()));holder.chips.add(chip);holder.root.addView(chip);
        }
        holder.root.setGravity(row.columns>0?Gravity.TOP:Gravity.CENTER_VERTICAL);
        boolean compact=row.columns==0&&compactFlow;
        // In a complete fixed row, LinearLayout remeasures MATCH_PARENT children to the tallest chip.
        int chipHeight=row.columns>1&&row.chips.size()==row.columns
                ?ViewGroup.LayoutParams.MATCH_PARENT:ViewGroup.LayoutParams.WRAP_CONTENT;
        int horizontal=Ui.dp(context,compact?7:10),vertical=Ui.dp(context,compact?4:6);
        int gapPx=Ui.dp(context,compact?4:6);
        LongConsumer longAction=onLongClick;
        for(int i=0;i<holder.chips.size();i++){
            TextView view=holder.chips.get(i);if(i>=row.chips.size()){view.setVisibility(View.GONE);continue;}Chip chip=row.chips.get(i);view.setVisibility(View.VISIBLE);view.setTag(chip.id);view.setTextSize(compact?COMPACT_TEXT_SIZE:14);
            view.setTypeface(TagChipStyle.TYPEFACE);
            int available=row.widths.get(i)-2*horizontal;
            if(view.getPaint().measureText(chip.label)>available)view.setTextSize(compact?12:13);
            view.setPadding(horizontal,vertical,horizontal,vertical);view.setMinHeight(Ui.dp(context,compact?32:36));view.setText(chip.label);view.setGravity(row.columns>0?Gravity.CENTER_VERTICAL|Gravity.START:Gravity.CENTER);view.setContentDescription(chip.description);view.setSelected(chip.state==TagDraft.ALL);
            TagChipStyle.apply(view,chip.state,row.markDraftChanges&&chip.draftOutline);
            if(editorSurface!=0)Ui.themeText(view,editorSurface);
            view.setOnLongClickListener(longAction!=null&&chip.id>0?v->{longAction.accept(chip.id);return true;}:null);
            view.setLongClickable(longAction!=null&&chip.id>0);
            LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(row.widths.get(i),chipHeight);params.rightMargin=i<row.chips.size()-1?gapPx:0;view.setLayoutParams(params);
        }return holder.root;
    }
}
