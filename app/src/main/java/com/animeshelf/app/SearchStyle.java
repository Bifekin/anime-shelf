package com.animeshelf.app;

import android.app.Activity;
import android.graphics.Color;
import android.view.*;
import android.widget.*;
import java.util.*;

final class SearchStyle {
    final Activity a;
    final int accent,ink,muted,tint;
    static final int BLUE=0xff2769c7;
    SearchStyle(Activity a){
        this.a=a;
        ink=a.getColor(R.color.text);muted=a.getColor(R.color.muted);
        accent=Color.red(ink)>150?0xff93bdff:0xff1859ae;
        tint=Ui.alpha(accent,32);
    }
    int dp(int v){return Ui.dp(a,v);}
    String str(int res){return a.getString(res);}
    LinearLayout row(){
        LinearLayout row=new LinearLayout(a);row.setGravity(Gravity.CENTER_VERTICAL);
        return row;
    }
    LinearLayout strip(LinearLayout parent){
        HorizontalScrollView scroll=new HorizontalScrollView(a);
        scroll.setHorizontalScrollBarEnabled(false);
        LinearLayout row=row();scroll.addView(row);parent.addView(scroll);
        return row;
    }
    LinearLayout pill(LinearLayout parent){
        LinearLayout row=row();row.setBackground(Ui.roundRect(tint,dp(24)));
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-2,-2);
        lp.setMargins(dp(4),dp(3),dp(4),dp(3));parent.addView(row,lp);
        return row;
    }
    ImageButton icon(LinearLayout row,String key,String label,int color,Runnable action){
        ImageButton icon=ToolbarIcons.button(a,key,label,action);
        icon.setImageDrawable(new ToolbarIcons.Icon(key,color));row.addView(icon);
        return icon;
    }
    ImageView glyph(String key,int color){
        ImageView g=new ImageView(a);g.setImageDrawable(new ToolbarIcons.Icon(key,color));
        g.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        int p=dp(7);g.setPadding(p,p,p,p);
        g.setLayoutParams(new LinearLayout.LayoutParams(dp(36),dp(36)));return g;
    }
    Button action(LinearLayout parent,String title,Runnable click){
        Button b=Ui.button(a,title);b.setMinHeight(dp(48));b.setMinWidth(dp(48));
        b.setMinimumWidth(dp(48));b.setMinimumHeight(dp(48));b.setOnClickListener(v->click.run());
        parent.addView(b);return b;
    }
    void mark(Button b,boolean selected){
        b.setSelected(selected);b.setBackground(Ui.roundRect(selected?tint:Color.TRANSPARENT,dp(18)));
        b.setTextColor(selected?accent:ink);
    }
    String title(String key){
        return str(switch(key){
            case "common"->R.string.sf_common;case "scope"->R.string.sf_scope;
            case "fields"->R.string.live_search_fields;case "advanced"->R.string.live_search_advanced;
            case "display"->R.string.sf_display;case "Rating"->R.string.sf_rating;case "Date"->R.string.sf_date;
            case "Size"->R.string.sf_size;case "Dimensions"->R.string.sf_dimensions;
            case "Extension"->R.string.sf_extension;case "Tags"->R.string.sf_tags;
            case "favorite"->R.string.sf_favorite;case "untagged"->R.string.sf_untagged;
            case "pending"->R.string.sf_pending;case "type"->R.string.sf_type;case "orientation"->R.string.sf_orientation;
            case "rating"->R.string.sf_score;case "stack"->R.string.sf_stack;case "children"->R.string.sf_children;
            case "any"->R.string.sf_either;case "image"->R.string.sf_image;case "video"->R.string.sf_video;
            case "gif"->R.string.sf_gif;case "portrait"->R.string.sf_portrait;case "landscape"->R.string.sf_landscape;
            case "square"->R.string.sf_square;case "cover"->R.string.sf_cover;case "stacked"->R.string.sf_stacked;
            case "none"->R.string.sf_none;case "album"->R.string.sf_album;case "folder"->R.string.sf_folder;
            case "exclude"->R.string.sf_exclude;case "origin"->R.string.sf_origin;case "tag"->R.string.sf_tag;
            default->R.string.sf_any;
        });
    }
    String label(SearchDraft d,String item){
        if(SearchDraft.ADVANCED.contains(item)){
            String unit=switch(item){
                case "Rating"->" "+str(R.string.sf_stars);case "Size"->" MB";
                case "Tags"->" "+str(R.string.sf_pieces);default->"";
            };
            return d.summary(item,str(R.string.sf_width),str(R.string.sf_height),unit);
        }
        String value=d.spec.filters.get(item);
        if(item.contains(":"))return (item.startsWith("exclude:")?title("exclude")+" · ":"")+value;
        return switch(item){
            case "fields"->str(R.string.sf_custom);
            case "type","stack","orientation"->title(value);
            case "rating"->rating(value);
            default->title(item);
        };
    }
    String rating(String v){return v.equals("0")?str(R.string.sf_unrated):v+" "+str(R.string.sf_stars);}
    String summary(SearchSpec spec){
        SearchDraft d=new SearchDraft(spec);
        StringJoiner text=new StringJoiner(" · ");
        if(!spec.term.trim().isEmpty())text.add(spec.term.trim());
        for(String item:SearchDraft.items(spec))text.add(label(d,item));
        return text.toString();
    }
    String count(int raw,int cards){
        return a.getString(R.string.live_search_count,number(raw),number(cards));
    }
    String number(int value){
        return java.text.NumberFormat.getIntegerInstance(a.getResources().getConfiguration().getLocales().get(0)).format(value);
    }
}