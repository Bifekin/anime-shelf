package com.animeshelf.app;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.*;
import android.view.*;
import android.widget.*;
import java.util.*;

final class SearchStyle {
    final Activity a;
    final int accent,ink,muted,tint,tone,rule,bg,head,field,side,fill,onFill,outline;
    final boolean narrow,large;
    SearchStyle(Activity a){
        this.a=a;
        boolean dark=Color.red(a.getColor(R.color.text))>150;
        ink=dark?0xffeff4ff:0xff172338;
        muted=dark?0xffa6b3c7:0xff616d80;
        GalleryPalette colors=GalleryPalette.of(a);
        accent=colors.classic?(dark?0xff95bdf0:0xff2769c7):colors.accent;
        fill=colors.fill;onFill=colors.onFill;
        outline=dark?0xff536174:0xffabb8ca;
        var surface=colors.tone;
        tint=colors.classic&&surface.original?(dark?0xff202938:0xffe7effa):colors.soft;
        tone=surface.original?(dark?0xff202731:0xfff2f5f9):surface.raised;
        rule=surface.original?(dark?0xff303946:0xffe6ebf2):surface.edge;
        head=colors.bar;
        bg=surface.original?(dark?0xff11151c:Color.WHITE):surface.page;
        field=surface.original?(dark?0xff10151d:Color.WHITE):surface.card;
        var cfg=a.getResources().getConfiguration();
        narrow=cfg.screenWidthDp<356;
        large=cfg.fontScale>1.18f;
        side=dp(narrow?12:16);
    }
    int dp(int v){return Ui.dp(a,v);}
    String str(int res){return a.getString(res);}
    GradientDrawable shape(int color,int radius,int border){
        GradientDrawable d=Ui.roundRect(color,dp(radius));
        if(border!=0)d.setStroke(dp(1),border);
        return d;
    }
    void surface(View v,int color,int radius,int border){
        v.setBackground(ActionStyle.feedback(shape(color,radius,border),color,accent,dp(radius)));
    }
    void searchField(EditText input){
        input.setBackgroundTintList(null);
        input.setSingleLine(true);input.setTextSize(15);
        input.setTextColor(ink);input.setHintTextColor(muted);
        GradientDrawable background=shape(tone,4,0);
        background.setStroke(dp(1),new android.content.res.ColorStateList(
                new int[][]{{android.R.attr.state_focused},{android.R.attr.state_hovered},{}},new int[]{accent,outline,rule}));
        input.setBackground(background);
        input.setPadding(dp(12),0,dp(12),0);input.setMinimumHeight(dp(48));
    }
    void radio(android.widget.RadioButton b,boolean active){
        b.setButtonDrawable(null);b.setStateListAnimator(null);
        b.setChecked(active);b.setSelected(active);
        b.setTextSize(13);b.setTypeface(TagChipStyle.TYPEFACE);
        b.setTextColor(active?accent:ink);
        b.setBackgroundTintList(null);
        GradientDrawable face=shape(0,4,0);
        face.setStroke(Math.max(1,dp(1)),new android.content.res.ColorStateList(
                new int[][]{{android.R.attr.state_focused},{}},new int[]{accent,0}));
        b.setFocusable(true);
        b.setBackground(ActionStyle.feedback(face,0,accent,dp(4)));
        b.setPadding(dp(3),0,dp(3),0);
        ActionStyle.compactSize(b,0,30);
        var ring=shape(0,7,0);
        ring.setShape(GradientDrawable.OVAL);
        ring.setStroke(dp(2),active?accent:muted);
        var dot=shape(active?accent:0,4,0);
        dot.setShape(GradientDrawable.OVAL);
        var mark=new android.graphics.drawable.LayerDrawable(new Drawable[]{ring,dot});
        mark.setLayerInset(1,dp(4),dp(4),dp(4),dp(4));
        mark.setBounds(0,0,dp(14),dp(14));
        b.setCompoundDrawablesRelative(mark,null,null,null);b.setCompoundDrawablePadding(dp(5));
    }
    static void radioGroup(ViewGroup group,String groupLabel){
        androidx.core.view.ViewCompat.setAccessibilityDelegate(group,new androidx.core.view.AccessibilityDelegateCompat(){
            @Override public void onInitializeAccessibilityNodeInfo(View host,androidx.core.view.accessibility.AccessibilityNodeInfoCompat info){
                super.onInitializeAccessibilityNodeInfo(host,info);
                int count=0;
                for(int i=0;i<group.getChildCount();i++){
                    View child=group.getChildAt(i);
                    if(child instanceof android.widget.RadioButton&&child.getVisibility()==View.VISIBLE)count++;
                }
                info.setCollectionInfo(androidx.core.view.accessibility.AccessibilityNodeInfoCompat.CollectionInfoCompat.obtain(
                        1,count,false,androidx.core.view.accessibility.AccessibilityNodeInfoCompat.CollectionInfoCompat.SELECTION_MODE_SINGLE));
                if(groupLabel!=null&&!groupLabel.isEmpty())info.setContentDescription(groupLabel);
            }
        });
        for(int i=0;i<group.getChildCount();i++){
            View child=group.getChildAt(i);
            if(!(child instanceof android.widget.RadioButton))continue;
            androidx.core.view.ViewCompat.setAccessibilityDelegate(child,new androidx.core.view.AccessibilityDelegateCompat(){
                @Override public void onInitializeAccessibilityNodeInfo(View host,androidx.core.view.accessibility.AccessibilityNodeInfoCompat info){
                    super.onInitializeAccessibilityNodeInfo(host,info);
                    int pos=0;
                    for(int k=0;k<group.getChildCount();k++){
                        View item=group.getChildAt(k);
                        if(item==host)break;
                        if(item instanceof android.widget.RadioButton&&item.getVisibility()==View.VISIBLE)pos++;
                    }
                    boolean checked=host instanceof android.widget.RadioButton rb&&rb.isChecked();
                    info.setCollectionItemInfo(androidx.core.view.accessibility.AccessibilityNodeInfoCompat.CollectionItemInfoCompat.obtain(
                            0,1,pos,1,false,checked));
                }
            });
        }
    }
    // Opaque selection stays legible under pointer, press and keyboard feedback.
    RippleDrawable selectedFace(int radius){
        var color=shape(fill,radius,0);
        color.setStroke(dp(1),new ColorStateList(new int[][]{{android.R.attr.state_focused},{}},
                new int[]{onFill,fill}));
        return new RippleDrawable(ColorStateList.valueOf(Ui.alpha(onFill,32)),color,shape(Color.WHITE,radius,0));
    }

    void compactOption(CompoundButton button,int padding){
        ActionStyle.similarFilter(button,false);
        int[] checked={android.R.attr.state_checked};
        var face=new StateListDrawable();
        face.addState(checked,selectedFace(2));
        face.addState(new int[0],button.getBackground());
        button.setBackground(face);
        button.setTextColor(new ColorStateList(new int[][]{checked,{}},new int[]{onFill,ink}));
        button.setPaddingRelative(dp(padding),0,dp(padding),0);
    }

    void choice(TextView b,boolean active){
        ActionStyle.choice(b,active);
    }
    void dialog(android.app.AlertDialog dialog){
        dialog.getWindow().setBackgroundDrawable(new InsetDrawable(shape(bg,12,0),dp(16)));
    }
    void centeredPanel(android.app.AlertDialog panel){
        dialog(panel);
        Window window=panel.getWindow();
        window.setGravity(Gravity.CENTER);
        window.setLayout(Math.min(dp(560),a.getResources().getDisplayMetrics().widthPixels),
                ViewGroup.LayoutParams.WRAP_CONTENT);
    }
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
    TextView text(String label,float size,int color,boolean bold){
        TextView t=new TextView(a);t.setText(label);t.setTextSize(size);t.setTextColor(color);
        t.setIncludeFontPadding(false);
        if(bold)t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }
    void line(LinearLayout parent,int horizontal){
        View line=new View(a);line.setBackgroundColor(rule);
        var lp=new LinearLayout.LayoutParams(-1,Math.max(1,dp(1)/2));
        lp.setMargins(horizontal,0,horizontal,0);parent.addView(line,lp);
    }
    LinearLayout pill(LinearLayout parent){return pill(parent,false,false);}
    LinearLayout pill(LinearLayout parent,boolean applied,boolean recent){
        LinearLayout row=row();row.setMinimumHeight(dp(32));
        row.setBackground(shape(applied?tint:bg,2,applied?accent:outline));
        row.setPadding(0,0,0,0);
        var lp=new LinearLayout.LayoutParams(-2,-2);
        if(!recent)lp.setMarginEnd(dp(6));
        parent.addView(row,lp);
        return row;
    }
    Button split(LinearLayout row,String title,String symbol,boolean applied,boolean recent,Runnable click){
        if(symbol!=null)row.addView(glyph(symbol,ink,15,30));
        Button b=action(row,title,click);b.setTextSize(13);
        b.setMinWidth(0);b.setMinimumWidth(0);b.setSingleLine();b.setEllipsize(android.text.TextUtils.TruncateAt.END);
        b.setMaxWidth(dp(190));b.setTextColor(applied?accent:ink);
        b.setPadding(dp(symbol!=null?0:10),0,dp(8),0);
        if(symbol!=null)row.getChildAt(0).setOnClickListener(v->click.run());
        if(recent){
            b.setTextSize(14);
            surface(b,Color.TRANSPARENT,2,0);b.setPadding(dp(10),0,dp(4),0);
        }else{
            View separator=new View(a);separator.setBackgroundColor(Ui.alpha(accent,60));
            row.addView(separator,new LinearLayout.LayoutParams(dp(1),dp(15)));
        }
        ActionStyle.compactSize(b,0,32);
        return b;
    }
    ImageButton pillIcon(LinearLayout row,String key,String label,int color,Runnable action){
        ImageButton icon=icon(row,key,label,color,16,32,action);
        icon.getLayoutParams().height=dp(32);
        return icon;
    }
    ImageButton icon(LinearLayout row,String key,String label,int color,Runnable action){
        return icon(row,key,label,color,21,44,action);
    }
    ImageButton icon(LinearLayout row,String key,String label,int color,int size,int width,Runnable action){
        ImageButton icon=ToolbarIcons.button(a,key,label,action);
        icon.setImageDrawable(drawable(key,color));icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int p=dp(width-size)/2;
        icon.setPadding(p,0,p,0);
        ActionStyle.icon(icon);
        row.addView(icon,new LinearLayout.LayoutParams(dp(width),dp(44)));return icon;
    }
    ImageView glyph(String key,int color){return glyph(key,color,18,36);}
    ImageView glyph(String key,int color,int size,int width){
        ImageView g=new ImageView(a);g.setImageDrawable(drawable(key,color));
        g.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        int p=dp(width-size)/2;g.setPadding(p,p,p,p);
        g.setLayoutParams(new LinearLayout.LayoutParams(dp(width),dp(width)));return g;
    }
    Drawable drawable(String key,int color){
        String path=switch(key){
            case "heart" -> "M12 21L4 13C-3 6 6 -1 12 6C18 -1 27 6 20 13Z";
            case "bookmark" -> "M5 21V5Q5 3 7 3H17Q19 3 19 5V21L12 16Z";
            case "folder" -> "M2 7Q2 4 4 4H9L12 7H20Q22 7 22 9V18Q22 20 20 20H4Q2 20 2 18Z";
            case "tag" -> "M3 3H12L22 13L13 22L3 12ZM8 8H8.2";
            case "starOutline" -> "M12 2L15 8L22 9L17 14L18 21L12 18L6 21L7 14L2 9L9 8Z";
            case "fields" -> "M3 5H21M6 12H18M9 19H15";
            case "filter" -> "M2 5H7M11 5H22M2 12H14M18 12H22M2 19H5M9 19H22M7 3H11V7H7ZM14 10H18V14H14ZM5 17H9V21H5Z";
            case "calendar" -> "M3 5H21V21H3ZM3 10H21M8 3V7M16 3V7M8 14H8.1M12 14H12.1M16 14H16.1M8 18H8.1M12 18H12.1";
            case "disk" -> "M2 14L6 5H18L22 14V20H2ZM2 14H22M6 17H6.1M10 17H10.1";
            case "dimensions" -> "M11 3H3V21H11V13H3M14 21H21V13M11 13L21 3M15 3H21V9";
            case "file" -> "M5 2H14L20 8V22H5ZM14 2V8H20M5 17L10 12L16 18M14 16L17 13L20 16M9 8H9.1";
            case "stack" -> "M2 7L12 2L22 7L12 12ZM2 12L12 17L22 12M2 17L12 22L22 17";
            case "wide" -> "M4 5H20Q22 5 22 7V17Q22 19 20 19H4Q2 19 2 17V7Q2 5 4 5Z";
            case "pin" -> "M15 3L21 9L17 10L14 15L15 19L5 9L9 10L14 7ZM10 14L3 21";
            case "chevron" -> "M6 9L12 15L18 9";
            case "left" -> "M15 5L8 12L15 19";
            case "check" -> "M4 12L10 18L21 6";
            case "select" -> "M2 6L4 8L8 4M12 6H22M2 16L4 18L8 14M12 16H22";
            case "unrated" -> "M12 2A10 10 0 1 1 11.99 2Z";
            case "clear" -> "M12 2A10 10 0 1 1 11.99 2ZM9 9L15 15M9 15L15 9";
            case "collection" -> "M4 3H20V21H4ZM9 3V12L12 10L15 12V3";
            default -> null;
        };
        if(path==null)return new ToolbarIcons.Icon(key,color);
        Path outline=androidx.core.graphics.PathParser.createPathFromPathData(path);
        Paint pen=new Paint(Paint.ANTI_ALIAS_FLAG);
        pen.setColor(color);pen.setStrokeWidth(1.7f);pen.setStrokeCap(Paint.Cap.ROUND);pen.setStrokeJoin(Paint.Join.ROUND);pen.setStyle(Paint.Style.STROKE);
        if(key.equals("unrated"))pen.setPathEffect(new DashPathEffect(new float[]{2,3},0));
        return new Drawable(){
            public void draw(Canvas c){
                int save=c.save();float side=Math.min(getBounds().width(),getBounds().height());
                c.translate(getBounds().exactCenterX()-side/2,getBounds().exactCenterY()-side/2);
                c.scale(side/24f,side/24f);c.drawPath(outline,pen);c.restoreToCount(save);
            }
            public void setAlpha(int alpha){pen.setAlpha(alpha);}
            public void setColorFilter(ColorFilter filter){pen.setColorFilter(filter);}
            public int getOpacity(){return PixelFormat.TRANSLUCENT;}
        };
    }
    Button action(LinearLayout parent,String title,Runnable click){
        Button b=Ui.button(a,title);b.setStateListAnimator(null);b.setLetterSpacing(0);
        b.setIncludeFontPadding(false);b.setTextSize(14);
        ActionStyle.compactSize(b,0,34);
        b.setPadding(dp(8),0,dp(8),0);
        b.setOnClickListener(v->click.run());parent.addView(b);return b;
    }
    void tool(Button b,String icon,boolean selected){
        choice(b,selected);
        b.setSingleLine(false);
        b.setPadding(dp(9),dp(3),dp(9),dp(3));
        if(icon!=null){
            Drawable mark=drawable(icon,selected?b.getCurrentTextColor():accent);mark.setBounds(0,0,dp(14),dp(14));
            b.setCompoundDrawables(mark,null,null,null);b.setCompoundDrawablePadding(dp(5));
        }
        var lp=new LinearLayout.LayoutParams(-2,-2);
        if(!(b.getParent() instanceof SearchWrap))lp.setMarginEnd(dp(6));
        b.setLayoutParams(lp);
    }
    SearchWrap footer(){
        SearchWrap bar=new SearchWrap(a,Gravity.END);
        bar.setPaddingRelative(side,dp(6),side,0);
        return bar;
    }
    Button footerAction(SearchWrap bar,String title,boolean positive,Runnable click){
        Button b=action(bar,title,click);
        ActionStyle.outline(b,positive);
        ActionStyle.compactSize(b,48,36);
        b.setSingleLine(false);
        b.setLayoutParams(new LinearLayout.LayoutParams(-2,-2));
        return b;
    }
    void mark(Button b,boolean selected){choice(b,selected);}
    void mark(Button b,boolean selected,int normal,int radius){
        b.setSelected(selected);surface(b,selected?fill:normal,Math.min(radius,4),selected?fill:outline);
        b.setTextColor(selected?onFill:ink);b.setTypeface(TagChipStyle.TYPEFACE);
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
            String summary=d.summary(item,str(R.string.sf_width),str(R.string.sf_height),unit);
            return "Date".equals(item)&&!summary.isEmpty()?SmartRule.fieldLabel(d.dateField())+" · "+summary:summary;
        }
        if(SearchSets.KEYS.contains(item)){
            Set<String> selected=SearchSets.selected(d.spec,item);
            if(selected.isEmpty())return "至少选择一项";
            if(item.equals("orientation")&&d.spec.filters.containsKey("knownOrientation"))return "已知方向（不含尺寸未知）";
            if("image".equals(d.spec.filters.get(item)))return "图片（含 GIF）";
            if("gif".equals(d.spec.filters.get(item)))return "GIF（旧扩展名条件）";
            StringJoiner summary=new StringJoiner("、");
            for(String v:selected)summary.add(item.equals("rating")?rating(v):v.equals("image")?"普通图片":v.equals("gif")?"GIF":title(v));
            return summary.toString();
        }
        String value=d.spec.filters.get(item);
        if(item.contains(":"))return (item.startsWith("exclude:")?title("exclude")+" · ":"")+value;
        return switch(item){
            case "fields"->d.spec.fieldLabel();
            case "type","stack","orientation"->title(value);
            case "rating"->rating(value);
            default->title(item);
        };
    }
    String rating(String v){
        if(v.equals("0"))return str(R.string.sf_unrated);
        if(v.length()!=1||v.charAt(0)<'1'||v.charAt(0)>'5')return v;
        return a.getString(R.string.sf_star_count,v);
    }
    String summary(SearchSpec spec){
        SearchDraft d=new SearchDraft(spec);
        StringJoiner text=new StringJoiner(" · ");
        if(!spec.advanced.isEmpty())text.add("组合条件");
        if(!spec.term.trim().isEmpty())text.add(spec.term.trim());
        for(String item:SearchDraft.items(spec))text.add(label(d,item));
        return text.toString();
    }
    String count(int raw,int cards){
        return a.getString(R.string.live_search_count,number(raw),number(cards));
    }
    String number(int value){
        return Ui.integer(value);
    }
}
