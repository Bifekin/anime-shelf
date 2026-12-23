package com.animeshelf.app;

import android.app.*;
import android.content.Context;
import android.graphics.Color;
import android.text.*;
import android.view.*;
import android.widget.*;
import androidx.core.graphics.ColorUtils;
import java.util.*;

/** One immutable palette per gallery screen. The stored choice survives day/night switches. */
public final class GalleryPalette {
    static final String PREF="galleryAccent";
    static final String DEFAULT="indigo";
    record Preset(String key,String title,int seed,int toolbar){}
    static final List<Preset> OPTIONS=List.of(
            new Preset(DEFAULT,"经典靛蓝",0xff536cde,0xff283566),
            new Preset("graphite","石墨橙 · F-Stop 风格",0xffffab40,0xff283238),
            new Preset("jade","松石绿",0xff18afa1,0xff124943),
            new Preset("sky","湖蓝",0xff359bdf,0xff184663),
            new Preset("iris","鸢尾紫",0xff9b7ce9,0xff49366f),
            new Preset("rose","山茶红",0xffef7288,0xff673344));
    public final int bar,accent,fill,onFill,soft,outline;
    final int onSoft;
    final String key,label;
    final GalleryTone tone;
    final boolean classic;
    static String stored(Context c){return c.getSharedPreferences("display",0).getString(PREF,DEFAULT);}
    public static GalleryPalette of(Context c){
        if(c instanceof BaseGalleryActivity a&&a.palette!=null)return a.palette;
        return new GalleryPalette(c,stored(c));
    }
    public static int accent(Context c){return of(c).accent;}
    static int action(Context c){
        GalleryPalette colors=of(c);
        return colors.classic?c.getColor(R.color.dialog_action):colors.accent;
    }
    public static int toolbar(Context c){return of(c).bar;}
    // Floating point interpolation of two opaque colors can otherwise round alpha to 254.
    static int opaqueBlend(int start, int end, float amount) {
        return ColorUtils.setAlphaComponent(ColorUtils.blendARGB(start, end, amount), 255);
    }
    static int readable(int seed,int bg,boolean light){
        int end=light?Color.BLACK:Color.WHITE;
        for(int i=0;i<=20;i++){
            int candidate=opaqueBlend(seed,end,i/20f);
            if(ColorUtils.calculateContrast(candidate,bg)>=4.5)return candidate;
        }
        return end;
    }
    static int foreground(int color){return Color.luminance(color)>.179f?Color.BLACK:Color.WHITE;}
    GalleryPalette(Context c,String selection){
        this(c,selection,GalleryTone.stored(c));
    }
    GalleryPalette(Context c,String selection,String pageKey){
        tone=new GalleryTone(c,pageKey);
        Preset preset=OPTIONS.get(0);
        for(var p:OPTIONS)if(p.key.equals(selection))preset=p;
        if(selection!=null&&selection.matches("#[a-fA-F0-9]{6}")){
            int seed=Color.parseColor(selection);
            preset=new Preset(selection,"自定义 "+selection,seed,opaqueBlend(seed,0xff131921,.69f));
        }
        key=preset.key;label=preset.title;classic=key.equals(DEFAULT);
        boolean light=Ui.isLight(c);
        int surface=c.getColor(R.color.surface2);
        // Keep the frame quieter than the media. Presets still supply their own toolbar hue.
        bar=classic?opaqueBlend(0xff1c222c,preset.toolbar,light?.48f:.17f):preset.toolbar;
        accent=classic?c.getColor(R.color.accent):readable(preset.seed,surface,light);
        // Keep the selected swatch close to the chosen hue, but distinguish it from the page.
        int selected=preset.seed;
        for(int i=1;i<=10&&ColorUtils.calculateContrast(selected,c.getColor(R.color.ink))<1.85;i++)
            selected=opaqueBlend(preset.seed,accent,i/10f);
        fill=classic?c.getColor(R.color.tag_selected_fill):selected;
        onFill=foreground(fill);
        soft=opaqueBlend(tone.page,accent,light?.11f:.17f);
        outline=opaqueBlend(tone.raised,accent,light?.52f:.48f);
        onSoft=readable(accent,soft,light);
    }

    int menuFill(Context c, GalleryTone background, boolean selected) {
        if (!selected) return background.tile;
        if (background.original && classic) return c.getColor(R.color.drawer_tile_active);
        return opaqueBlend(background.page, accent, Ui.isLight(c) ? .11f : .17f);
    }
    int menuBorder(Context c, GalleryTone background, boolean selected) {
        if (!selected) return background.tileBorder;
        if (background.original && classic) return c.getColor(R.color.drawer_tile_active_border);
        return opaqueBlend(background.raised, accent, Ui.isLight(c) ? .52f : .48f);
    }
    int menuAccent(Context c, GalleryTone background) {
        if (background.original && classic) return c.getColor(R.color.drawer_text_active);
        return readable(accent, menuFill(c, background, true), Ui.isLight(c));
    }

    static void choose(Activity a){
        var ui=new SearchStyle(a);
        LinearLayout body=TagUi.column(a);body.setPadding(ui.dp(20),ui.dp(10),ui.dp(20),0);
        ScrollView scroll=new ScrollView(a);scroll.addView(body);
        LinearLayout preview=ui.row();preview.setPadding(ui.dp(12),ui.dp(8),ui.dp(12),ui.dp(8));
        TextView title=ui.text("相册",16,Color.WHITE,true);
        preview.addView(title,new LinearLayout.LayoutParams(0,-2,1));
        TextView badge=ui.text("已选",13,ui.ink,false);badge.setGravity(Gravity.CENTER);
        preview.addView(badge,new LinearLayout.LayoutParams(ui.dp(64),ui.dp(32)));
        body.addView(preview);
        var list=TagUi.column(a);body.addView(list);
        var input=new EditText(a);input.setHint("自定义色值  #RRGGBB");input.setTag("customAccent");
        ui.searchField(input);input.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        body.addView(input);
        var message=ui.text("深浅模式分别调整文字对比度，主题色随模式保留。",12,ui.muted,false);
        message.setPadding(0,ui.dp(8),0,0);body.addView(message);
        GalleryPalette[] selected={of(a)};
        Runnable render=()->{
            var current=selected[0];
            preview.setBackground(ui.shape(current.bar,4,0));
            badge.setBackground(ui.shape(current.fill,2,0));badge.setTextColor(current.onFill);
            for(int i=0;i<list.getChildCount();i++){
                TextView row=(TextView)list.getChildAt(i);boolean active=current.key.equals(row.getTag());
                row.setSelected(active);row.setTextColor(active?current.accent:ui.ink);
                ui.surface(row,active?current.soft:ui.bg,3,active?current.outline:0);
                row.setPadding(ui.dp(10),0,ui.dp(10),0);
            }
        };
        for(var p:OPTIONS){
            var choice=new GalleryPalette(a,p.key);
            TextView row=ui.text(p.title,14,ui.ink,false);row.setTag(p.key);row.setFocusable(true);
            row.setGravity(Gravity.CENTER_VERTICAL);row.setMinimumHeight(ui.dp(48));
            var swatch=ui.shape(choice.fill,2,choice.outline);swatch.setBounds(0,0,ui.dp(22),ui.dp(22));
            row.setCompoundDrawablesRelative(swatch,null,null,null);row.setCompoundDrawablePadding(ui.dp(12));
            row.setOnClickListener(v->{input.setText("");input.clearFocus();selected[0]=choice;render.run();});
            list.addView(row,new LinearLayout.LayoutParams(-1,-2));
        }
        if(selected[0].key.startsWith("#"))input.setText(selected[0].key);
        input.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int start,int count,int after){}
            public void onTextChanged(CharSequence s,int start,int before,int count){}
            public void afterTextChanged(Editable text){
                input.setError(null);
                String value=text.toString().trim();
                if(value.matches("#?[a-fA-F0-9]{6}")){
                    selected[0]=new GalleryPalette(a,"#"+value.replace("#","").toUpperCase(Locale.ROOT));render.run();
                }else if(value.isEmpty()){selected[0]=new GalleryPalette(a,DEFAULT);render.run();}
            }
        });
        render.run();
        var dialog=new GalleryDialogBuilder(a).setTitle("主题色").setView(scroll)
                .setNegativeButton("取消",null).setPositiveButton("应用",null).show();
        ui.dialog(dialog);
        dialog.getButton(-1).setOnClickListener(v->{
            String value=input.getText().toString().trim();
            if(!value.isEmpty()&&!value.matches("#?[a-fA-F0-9]{6}")){input.setError("请输入 6 位十六进制色值");return;}
            dialog.dismiss();
            if(selected[0].key.equals(stored(a)))return;
            a.getSharedPreferences("display",0).edit().putString(PREF,selected[0].key).apply();a.recreate();
        });
    }
}
