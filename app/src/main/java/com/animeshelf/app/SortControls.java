package com.animeshelf.app;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.TextView;
import java.util.Arrays;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

/** The choices are independent of the popup, search draft and result-management dialog. */
final class SortControls {
    private final Activity host;
    private final LinearLayout body;
    private final GalleryPalette palette;
    final int ink, secondary, muted, edge, soft, softInk;
    private final Group fields, direction;
    private final String[] keys;

    SortControls(Activity host, LinearLayout body, String heading, String[] keys, String[] labels,
                 Consumer<String> choose, Consumer<Boolean> order) {
        this.host = host;
        this.body = body;
        this.keys = keys;
        palette = GalleryPalette.of(host);
        int card = palette.tone.card;
        int fg = GalleryPalette.foreground(card);
        boolean light = fg == Color.BLACK;
        ink = GalleryPalette.opaqueBlend(card, fg, .92f);
        secondary = GalleryPalette.readable(GalleryPalette.opaqueBlend(card, fg, .76f), card, light);
        muted = GalleryPalette.readable(GalleryPalette.opaqueBlend(card, fg, .58f), card, light);
        edge = GalleryPalette.opaqueBlend(palette.tone.edge, fg, .18f);
        soft = GalleryPalette.opaqueBlend(card, palette.accent, light ? .11f : .16f);
        softInk = GalleryPalette.readable(palette.accent, soft, GalleryPalette.foreground(soft)==Color.BLACK);

        TextView title = text(heading,15,ink);
        title.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
        title.setAccessibilityHeading(true);
        title.setPadding(0,dp(10),0,dp(8));
        if(Arrays.asList(keys).contains("collected")){
            body.addView(ContextHelp.beside(title,ContextHelp.tip(host,"时间排序",
                    "收录时间保留首次记录的文件修改时间，不一定是下载时间。修改时间跟随文件变化。\n拍摄时间只看原始拍摄信息，缺失排在末尾。拍摄优先在缺失时改用修改时间。")));
        }else body.addView(title);
        fields = new Group(heading,labels,true,i -> choose.accept(keys[i]));
        for(int i=0;i<keys.length;i++) fields.buttons[i].setTag("sort:"+keys[i]);
        direction = secondary(host.getString(R.string.sf_direction),
                new String[]{host.getString(R.string.sf_asc),host.getString(R.string.sf_desc)},i -> order.accept(i==0));
        for(int i=0;i<2;i++){
            var b = direction.buttons[i];
            b.setTag(i==0?"asc":"desc");
            var icon = new ToolbarIcons.Icon(i==0?"ascending":"descending",ink);
            icon.setBounds(0,0,dp(15),dp(15));
            b.setCompoundDrawablesRelative(icon,null,null,null);
            b.setCompoundDrawablePadding(dp(4));
            b.setCompoundDrawableTintList(b.getTextColors());
        }
    }

    int dp(int n){return Ui.dp(host,n);}

    TextView text(String label,int size,int color){
        var t=new TextView(host);
        t.setText(label);
        t.setTextSize(size);
        t.setTextColor(color);
        t.setIncludeFontPadding(false);
        return t;
    }

    TextView hint(String label){
        var labelView=text(label,12,muted);
        labelView.setPadding(0,dp(8),0,dp(2));
        body.addView(labelView,Ui.lp(-1,-2));
        return labelView;
    }

    RadioButton field(String key){return fields.buttons[Arrays.asList(keys).indexOf(key)];}

    void render(String key,boolean ascending,boolean fixed){
        fields.select(Arrays.asList(keys).indexOf(key));
        direction.show(!fixed);
        if(!fixed)direction.select(ascending?0:1);
    }

    Group secondary(String label,String[] names,IntConsumer choose){
        return new Group(label,names,false,choose);
    }

    /** Keep related options together when the label no longer fits on the same line. */
    final class Group {
        private final View section;
        final RadioButton[] buttons;
        private int active=-1;

        Group(String title,String[] names,boolean primary,IntConsumer choose){
            var row=new SearchWrap(host);
            if(primary){
                section=row;
            }else{
                var line=new SearchWrap(host);
                line.setPadding(0,dp(10),0,0);
                TextView caption=text(title,13,secondary);
                caption.setMinimumWidth(dp(60));
                caption.setAccessibilityHeading(true);
                line.addView(caption,Ui.lp(-2,-2));
                line.addView(row,Ui.lp(-2,-2));
                section=line;
            }
            body.addView(section,Ui.lp(-1,-2));
            buttons=new RadioButton[names.length];
            for(int i=0;i<names.length;i++){
                int index=i;
                RadioButton b=buttons[i]=new RadioButton(host,null,0);
                b.setText(names[i]);
                b.setSingleLine(false);
                b.setHorizontallyScrolling(false);
                ActionStyle.sortOption(b,SortControls.this,palette,primary);
                b.setOnClickListener(v->choose.accept(index));
                row.addView(b,Ui.lp(-2,-2));
            }
            SearchStyle.radioGroup(row,title);
        }

        void show(boolean show){section.setVisibility(show?View.VISIBLE:View.GONE);}

        void select(int index){
            if(active==index)return;
            if(active>=0)mark(buttons[active],false);
            active=index;
            if(active>=0)mark(buttons[active],true);
        }

        private void mark(RadioButton b,boolean selected){
            b.setChecked(selected);
            b.setSelected(selected);
        }
    }

    /** Keep keys paired with labels. Only collections with their own order get extra fields. */
    private enum Field {
        BOOKMARKED(PictureBookmarks.ORDER,"加入时间"), TRASHED("trashed","删除时间"),
        COVER("stack","主图优先"),
        COLLECTED("collected","收录时间"), MODIFIED("modified","修改时间"),
        TAKEN("taken","拍摄时间"), PREFERRED("takenModified","拍摄优先"),
        NAME("name","文件名"), RATING("rating","评分"), SIZE("size","文件大小"), PATH("path","完整路径"),
        MANUAL("manual","相册手动顺序"), CUSTOM("custom","自定义排序");

        final String key, label;
        Field(String key,String label){this.key=key;this.label=label;}
    }

    record Fields(String[] keys, String[] labels) {}

    static Fields mediaFields(boolean stack,boolean album,boolean similar,boolean custom){
        return mediaFields(stack,album,similar,custom,false);
    }
    static Fields mediaFields(boolean stack,boolean album,boolean similar,boolean custom,boolean trash){
        return mediaFields(stack,album,similar,custom,trash,false);
    }
    static Fields mediaFields(boolean stack,boolean album,boolean similar,boolean custom,boolean trash,boolean bookmarks){
        var chosen=new java.util.ArrayList<Field>(11);
        if(bookmarks)chosen.add(Field.BOOKMARKED);
        if(trash)chosen.add(Field.TRASHED);
        if(stack)chosen.add(Field.COVER);
        if(!similar)chosen.add(Field.COLLECTED);
        chosen.add(Field.MODIFIED);
        if(!similar){
            chosen.add(Field.TAKEN);
            chosen.add(Field.PREFERRED);
        }
        chosen.add(Field.NAME);
        chosen.add(Field.RATING);
        chosen.add(Field.SIZE);
        chosen.add(Field.PATH);
        if(album)chosen.add(Field.MANUAL);
        if(custom)chosen.add(Field.CUSTOM);
        String[] keys=new String[chosen.size()],labels=new String[keys.length];
        for(int i=0;i<keys.length;i++){
            keys[i]=chosen.get(i).key;
            labels[i]=chosen.get(i).label;
        }
        return new Fields(keys,labels);
    }

    /** Both searches share controls, but only the host owns the draft and commits it. */
    static final class Search {
        private final SortControls controls;
        private final Group grouping, prefix;
        private static final String[] DATES={"none","day","week","month","year"};

        Search(Activity a, LinearLayout parent, Consumer<String> field, Consumer<Boolean> direction,
               Consumer<String> group, IntConsumer length, Runnable editCustom){
            Fields options=mediaFields(false,false,false,editCustom!=null);
            controls=new SortControls(a,parent,a.getString(R.string.sf_sort),options.keys(),options.labels(),key->{
                if("custom".equals(key))editCustom.run();
                else field.accept(key);
            },direction);
            String[] units=Arrays.copyOf(a.getString(R.string.sf_groups).split(","),DATES.length+1);
            units[DATES.length]="";
            grouping=controls.secondary(a.getString(R.string.sf_group),units,
                    i->group.accept(i==DATES.length?"bySort":DATES[i]));
            for(int i=0;i<units.length;i++)grouping.buttons[i].setTag("group:"+(i==DATES.length?"bySort":DATES[i]));
            String[] counts=new String[MediaSections.MAX_PREFIX];
            for(int i=0;i<counts.length;i++)counts[i]=(i+1)+"字";
            prefix=controls.secondary(a.getString(R.string.sf_prefix_length),counts,i->length.accept(i+1));
            int pad=controls.dp(5);
            for(int i=0;i<counts.length;i++){
                var b=prefix.buttons[i];
                b.setPadding(pad,0,pad,0);
                b.setTag("prefix:"+(i+1));
            }
        }

        void hint(String label){controls.hint(label);}

        Group extra(String label,String[] names,IntConsumer select){
            return controls.secondary(label,names,select);
        }

        void render(String key,boolean ascending,String unit,int chars){
            boolean fixed="custom".equals(key);
            controls.render(key,ascending,fixed);
            grouping.show(!fixed);
            boolean names="name".equals(key)&&!"none".equals(unit);
            prefix.show(names);
            if(names)prefix.select(MediaSections.prefixChars(chars)-1);
            if(fixed)return;
            int by=switch(key){
                case "name"->R.string.sf_by_name;
                case "rating"->R.string.sf_by_rating;
                case "size"->R.string.sf_by_size;
                case "path"->R.string.sf_by_folder;
                default->0;
            };
            for(int i=1;i<DATES.length;i++)grouping.buttons[i].setVisibility(by==0?View.VISIBLE:View.GONE);
            var specific=grouping.buttons[DATES.length];
            specific.setVisibility(by==0?View.GONE:View.VISIBLE);
            if(by!=0){
                String label=controls.host.getString(by);
                if(!label.contentEquals(specific.getText()))specific.setText(label);
            }
            grouping.select("none".equals(unit)?0:by==0?Arrays.asList(DATES).indexOf(unit):DATES.length);
        }
    }
}
