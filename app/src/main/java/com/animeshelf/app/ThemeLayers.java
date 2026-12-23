package com.animeshelf.app;

import android.content.Context;
import android.content.ContextWrapper;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.view.ViewParent;
import android.widget.TextView;

import java.util.LinkedHashSet;

/**
 * Explicit, reversible foreground bindings for one window. No hierarchy walk on scroll or
 * per-thumbnail decoration. Recycled section headings bind to the window they actually join.
 */
final class ThemeLayers {
    static final int PANEL=1, CONTENT=2, OVERLAY=3, SHEET=4;
    private final LinkedHashSet<Binding> attached=new LinkedHashSet<>();
    private ThemeSurface host;

    void show(ThemeSurface surface) {
        host=surface;
        for(Binding b:attached)b.apply();
    }

    static void panel(View view,int color,int type) {
        Binding b=binding(view);
        if(b.type==0)b.original=view.getBackground();
        b.type=type;
        b.color=color;
        // fit() can promote an already attached dialog body to a full-screen sheet.
        // Never join during restoration: Android still reports attached inside detach.
        if(type==SHEET&&view.isAttachedToWindow())b.join();
        b.apply();
    }

    static void text(TextView view,int surface) {
        Binding b=binding(view);
        b.label=true;
        b.surface=surface;
        b.apply();
    }

    static void icon(android.widget.ImageView view,int color) {
        Binding b=binding(view);
        b.icon=true;
        b.surface=color;
        b.apply();
    }

    private static Binding binding(View v) {
        Binding result=(Binding)v.getTag(R.id.themeLayer);
        if(result==null){
            result=new Binding(v);
            v.setTag(R.id.themeLayer,result);
            v.addOnAttachStateChangeListener(result);
            if(v.isAttachedToWindow())result.join();
        }
        return result;
    }

    private static ThemeLayers find(View v) {
        for(View current=v;current!=null;){
            if(current.getTag(R.id.themeOwner) instanceof BaseGalleryActivity a)return a.layers;
            ViewParent parent=current.getParent();
            current=parent instanceof View p?p:null;
        }
        // A full-screen review sheet has its own decor. Ordinary dialogs have opaque cards.
        Context context=v.getContext();
        while(context instanceof ContextWrapper wrapper){
            if(context instanceof BaseGalleryActivity a
                    && (v.getRootView()==a.getWindow().getDecorView() || isSheet(v)))return a.layers;
            Context next=wrapper.getBaseContext();
            if(next==context)break;
            context=next;
        }
        return null;
    }

    private static boolean isSheet(View v) {
        for(View current=v;current!=null;){
            if(current.getTag(R.id.themeLayer) instanceof Binding b&&b.type==SHEET)return true;
            current=current.getParent() instanceof View p?p:null;
        }
        return false;
    }

    private static final class Binding implements View.OnAttachStateChangeListener {
        final View view;
        ThemeLayers owner;
        SettingsScroll list;
        Drawable original;
        int type,color,surface;
        boolean label,icon;
        Binding(View v){view=v;}
        void join(){
            if(owner!=null)return;
            owner=find(view);
            if(view.getContext() instanceof ToolsActivity){
                for(View node=view;node!=null;node=node.getParent() instanceof View p?p:null){
                    if(node instanceof SettingsScroll scroll){list=scroll;break;}
                }
            }
            if(owner!=null)owner.attached.add(this);
        }
        @Override public void onViewAttachedToWindow(View v){join();apply();}
        @Override public void onViewDetachedFromWindow(View v){
            list=null;
            if(owner!=null){
                owner.attached.remove(this);
                boolean restore=owner.host!=null;
                owner=null;
                if(restore)apply();
            }
        }
        void apply(){
            ThemeSurface host=owner==null?null:owner.host;
            ThemeSpec spec=host==null?null:host.displayed();
            if(list!=null)spec=list.readable(spec);
            if(type!=0){
                if(label)ThemeInk.restore(view);
                if(type==OVERLAY&&spec==null){
                    if(view.getBackground()!=original)view.setBackground(original);
                }else if(type==SHEET&&spec!=null){
                    view.setBackground(host.sheet(color));
                }else{
                    int fill=spec==null?color:type==CONTENT?Color.TRANSPARENT:
                            ThemeSurface.panelColor(spec,color,Ui.isLight(view.getContext()));
                    if(type==PANEL&&original instanceof GradientDrawable rounded){
                        rounded.setColor(fill);
                    }else if(type==OVERLAY&&view.getBackground()==original){
                        view.setBackground(new ColorDrawable(fill));
                    }else if(view.getBackground() instanceof ColorDrawable solid){
                        if(fill!=solid.getColor())view.setBackgroundColor(fill);
                    }else view.setBackgroundColor(fill);
                }
            }
            if(label)ThemeSurface.protectLabel((TextView)view,spec,surface,
                    host!=null&&host.light());
            if(icon)ThemeSurface.protectIcon((android.widget.ImageView)view,spec,surface,
                    host!=null&&host.light());
        }
    }
}
