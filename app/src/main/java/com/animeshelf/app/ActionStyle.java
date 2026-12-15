package com.animeshelf.app;

import android.app.AlertDialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.AbsListView;
import android.widget.CheckedTextView;
import android.widget.CompoundButton;
import android.widget.ListView;
import android.widget.TextView;

/** Shared faces for actions. Insets belong to the drawable so the entire view remains tappable. */
public final class ActionStyle {
    private static final int[][] STATES={
            {-android.R.attr.state_enabled},{android.R.attr.state_focused},{}
    };
    private static final Typeface MEDIUM=Typeface.create("sans-serif-medium",Typeface.NORMAL);
    private ActionStyle(){}

    private static ColorStateList colors(int normal,int focus){
        return new ColorStateList(STATES,new int[]{Ui.alpha(normal,105),focus,normal});
    }

    private static void prepare(TextView b){
        Context c=b.getContext();
        b.setStateListAnimator(null);
        b.setElevation(0);
        b.setAllCaps(false);
        b.setLetterSpacing(0);
        b.setIncludeFontPadding(false);
        b.setBreakStrategy(android.graphics.text.LineBreaker.BREAK_STRATEGY_BALANCED);
        b.setGravity(Gravity.CENTER);
        b.setBackgroundTintList(null);
        b.setMinHeight(Ui.dp(c,48));
        b.setMinimumHeight(Ui.dp(c,48));
        b.setMinWidth(0);
        b.setMinimumWidth(Ui.dp(c,48));
        b.setTextSize(13);
        b.setTypeface(MEDIUM);
    }

    private static void face(TextView b,int fill,int ink,int line,int radius,int x,int y){
        Context c=b.getContext();
        prepare(b);
        b.setTextColor(colors(ink,ink));
        GradientDrawable d=Ui.roundRect(fill,Ui.dp(c,radius));
        d.setStroke(Math.max(1,Ui.dp(c,1)),colors(line,ink));
        int dx=Ui.dp(c,x),dy=Ui.dp(c,y);
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(Ui.alpha(ink,43)),
                new InsetDrawable(d,dx,dy,dx,dy),null));
        b.setPadding(Ui.dp(c,9+x),dy,Ui.dp(c,9+x),dy);
    }

    /** A form toggle may be updated by a RadioGroup or an existing checked-change listener. */
    public static void toggle(CompoundButton b){
        b.setButtonDrawable(null);
        checkedFace(b);
    }

    private static void checkedFace(TextView b){
        Context c=b.getContext();
        GalleryPalette p=GalleryPalette.of(c);
        int text=c.getColor(R.color.text);
        prepare(b);
        int[][] states={{-android.R.attr.state_enabled,android.R.attr.state_checked},
                {-android.R.attr.state_enabled},{android.R.attr.state_checked},{}};
        b.setTextColor(new ColorStateList(states,new int[]{Ui.alpha(p.onFill,160),Ui.alpha(text,105),p.onFill,text}));
        android.graphics.drawable.StateListDrawable state=new android.graphics.drawable.StateListDrawable();
        int[] fills={Ui.alpha(p.fill,155),p.tone.raised,p.fill,p.tone.card};
        for(int i=0;i<states.length;i++){
            GradientDrawable shape=Ui.roundRect(fills[i],Ui.dp(c,3));
            shape.setStroke(Ui.dp(c,1),colors(i==2?p.fill:p.outline,text));
            state.addState(states[i],shape);
        }
        int x=Ui.dp(c,3),y=Ui.dp(c,6);
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(Ui.alpha(text,38)),
                new InsetDrawable(state,x,y,x,y),null));
        b.setPadding(Ui.dp(c,12),y,Ui.dp(c,12),y);
    }

    public static void secondary(TextView b){
        Context c=b.getContext();
        GalleryPalette p=GalleryPalette.of(c);
        face(b,p.tone.raised,c.getColor(R.color.text),p.outline,4,3,6);
    }

    public static void primary(TextView b){
        GalleryPalette p=GalleryPalette.of(b.getContext());
        face(b,p.fill,p.onFill,p.fill,4,3,6);
    }

    public static void danger(TextView b,boolean confirm){
        Context c=b.getContext();
        int red=SettingsUi.dangerColor(c);
        face(b,confirm?red:GalleryTone.of(c).card,confirm?GalleryPalette.foreground(red):red,red,4,3,6);
    }

    public static void toolbar(TextView b){
        face(b,Ui.alpha(Color.WHITE,32),Color.WHITE,Ui.alpha(Color.WHITE,140),4,3,6);
    }

    public static void choice(TextView b,boolean active){
        choice(b,active,GalleryPalette.of(b.getContext()),0);
    }

    static void choice(TextView b,boolean active,GalleryPalette p,int inset){
        if(b instanceof CompoundButton box){
            box.setButtonDrawable(null);
            box.setChecked(active);
        }
        b.setSelected(active);
        face(b,active?p.fill:p.tone.card,active?p.onFill:b.getContext().getColor(R.color.text),
                active?p.fill:p.outline,3,inset,inset>0?6:8);
        b.setTypeface(TagChipStyle.TYPEFACE);
    }

    static void tinted(TextView b,int accent,boolean filled,boolean emphasize){
        Context c=b.getContext();
        face(b,filled?accent:GalleryTone.of(c).card,
                filled?GalleryPalette.foreground(accent):emphasize?accent:c.getColor(R.color.text),
                emphasize||filled?accent:GalleryPalette.of(c).outline,3,0,8);
    }

    /** Icon-only controls keep their original glyphs, sizing and accessible names. */
    public static void icon(View v){
        int left=v.getPaddingLeft(),top=v.getPaddingTop(),right=v.getPaddingRight(),bottom=v.getPaddingBottom();
        v.setBackgroundTintList(null);
        v.setStateListAnimator(null);
        v.setElevation(0);
        android.util.TypedValue value=new android.util.TypedValue();
        if(v.getContext().getTheme().resolveAttribute(android.R.attr.selectableItemBackground,value,true))
            v.setBackgroundResource(value.resourceId);
        v.setPadding(left,top,right,bottom);
    }

    static void dialog(AlertDialog dialog,boolean destructive){
        // Only native single/multi-choice lists. Keep their adapter, checked IDs and callbacks.
        ListView list=dialog.getListView();
        if(list!=null&&list.getChoiceMode()!=ListView.CHOICE_MODE_NONE){
            list.setDivider(null);
            list.setSelector(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
            GalleryPalette palette=GalleryPalette.of(list.getContext());
            // The native list updates checked positions before item clicks, even without a layout pass.
            Runnable render=()->{
                for(int i=0;i<list.getChildCount();i++){
                    if(!(list.getChildAt(i) instanceof CheckedTextView row))continue;
                    boolean active=list.isItemChecked(list.getFirstVisiblePosition()+i);
                    if(row.getTag() instanceof Boolean previous&&previous==active)continue;
                    row.setCheckMarkDrawable(null);
                    row.setCompoundDrawablesRelative(null,null,null,null);
                    row.setSingleLine(false);
                    row.setHorizontallyScrolling(false);
                    choice(row,active,palette,6);
                    row.setTag(active);
                }
            };
            var listener=list.getOnItemClickListener();
            list.setOnItemClickListener((parent,view,position,id)->{
                if(listener!=null)listener.onItemClick(parent,view,position,id);
                render.run();
            });
            list.setOnScrollListener(new AbsListView.OnScrollListener(){
                @Override public void onScroll(AbsListView view,int first,int count,int total){render.run();}
                @Override public void onScrollStateChanged(AbsListView view,int state){}
            });
            list.addOnLayoutChangeListener((v,left,top,right,bottom,ol,ot,or,ob)->render.run());
        }
        for(int id:new int[]{AlertDialog.BUTTON_NEGATIVE,AlertDialog.BUTTON_NEUTRAL,AlertDialog.BUTTON_POSITIVE}){
            TextView b=dialog.getButton(id);
            if(b==null||b.getVisibility()==View.GONE)continue;
            if(id!=AlertDialog.BUTTON_POSITIVE)secondary(b);
            else if(destructive)danger(b,true);
            else primary(b);
            b.setTextSize(14);
            b.setSingleLine(false);
            b.setHorizontallyScrolling(false);
            b.setMaxLines(3);
        }
    }
}
