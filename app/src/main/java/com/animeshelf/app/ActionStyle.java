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
import android.widget.CompoundButton;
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
        b.setTextSize(14);
        b.setTypeface(MEDIUM);
    }

    private static void face(TextView b,int fill,int ink,int line,int radius,int x,int y,int padding){
        Context c=b.getContext();
        prepare(b);
        b.setTextColor(colors(ink,ink));
        GradientDrawable d=Ui.roundRect(fill,Ui.dp(c,radius));
        if(line!=Color.TRANSPARENT)d.setStroke(Math.max(1,Ui.dp(c,1)),colors(line,ink));
        int dx=Ui.dp(c,x),dy=Ui.dp(c,y);
        var mask=Ui.roundRect(Color.WHITE,Ui.dp(c,radius));
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(Ui.alpha(ink,43)),
                new InsetDrawable(d,dx,dy,dx,dy),new InsetDrawable(mask,dx,dy,dx,dy)));
        int horizontal=Ui.dp(c,x+padding);
        b.setPadding(horizontal,dy,horizontal,dy);
    }

    /** Leave the indicator and checked state under the control of the native widget. */
    public static void toggle(CompoundButton b){
        Context c=b.getContext();
        prepare(b);
        b.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
        b.setTypeface(Typeface.DEFAULT);
        b.setTextColor(colors(c.getColor(R.color.text),c.getColor(R.color.text)));
        int accent=GalleryPalette.action(c);
        if(b.getButtonDrawable()==null){
            CompoundButton stock=b instanceof android.widget.RadioButton
                    ?new android.widget.RadioButton(c):new android.widget.CheckBox(c);
            b.setButtonDrawable(stock.getButtonDrawable());
        }
        b.setButtonTintList(new ColorStateList(new int[][]{
                {-android.R.attr.state_enabled},{android.R.attr.state_checked},{}},
                new int[]{Ui.alpha(c.getColor(R.color.muted),105),accent,c.getColor(R.color.muted)}));
        b.setPaddingRelative(Ui.dp(c,6),Ui.dp(c,4),Ui.dp(c,6),Ui.dp(c,4));
    }

    public static void secondary(TextView b){
        face(b,Color.TRANSPARENT,GalleryPalette.action(b.getContext()),Color.TRANSPARENT,4,0,4,8);
    }

    public static void toolbar(TextView b){
        face(b,Color.TRANSPARENT,Color.WHITE,Color.TRANSPARENT,4,0,4,8);
    }

    public static void outline(TextView b,boolean positive){
        Context c=b.getContext();
        int accent=GalleryPalette.action(c);
        int ink=positive?accent:c.getColor(R.color.text);
        int line=positive?Ui.alpha(accent,185):Ui.alpha(c.getColor(R.color.muted),130);
        face(b,Color.TRANSPARENT,ink,line,4,4,6,12);
        if(!positive)b.setTypeface(Typeface.DEFAULT);
    }

    public static void primary(TextView b){
        outline(b,true);
    }

    public static void danger(TextView b,boolean confirm){
        int red=SettingsUi.dangerColor(b.getContext());
        face(b,Color.TRANSPARENT,red,confirm?Ui.alpha(red,195):Color.TRANSPARENT,4,4,6,12);
    }

    /** Only the short controls on a colored review bar use solid contrast. */
    public static void review(TextView b,boolean primary){
        GalleryPalette p=GalleryPalette.of(b.getContext());
        face(b,primary?p.fill:Ui.alpha(Color.WHITE,32),primary?p.onFill:Color.WHITE,
                primary?p.fill:Ui.alpha(Color.WHITE,140),4,3,6,8);
    }

    static void sortChoice(TextView b,boolean active){
        Context c=b.getContext();
        GalleryPalette p=GalleryPalette.of(c);
        int ink=active?GalleryPalette.readable(p.accent,p.soft,Ui.isLight(c)):c.getColor(R.color.text);
        b.setSelected(active);
        face(b,active?p.soft:Color.TRANSPARENT,ink,Color.TRANSPARENT,4,0,7,10);
        if(!active)b.setTypeface(Typeface.DEFAULT);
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
                active?p.fill:p.outline,3,inset,inset>0?6:8,9);
        b.setTextSize(13);
        b.setTypeface(TagChipStyle.TYPEFACE);
    }

    static void tinted(TextView b,int accent,boolean filled,boolean emphasize){
        Context c=b.getContext();
        face(b,filled?accent:GalleryTone.of(c).card,
                filled?GalleryPalette.foreground(accent):emphasize?accent:c.getColor(R.color.text),
                emphasize||filled?accent:GalleryPalette.of(c).outline,3,0,8,9);
        b.setTextSize(13);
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
        // The platform owns single- and multi-choice lists, including selection and recycling.
        for(int id:new int[]{AlertDialog.BUTTON_NEGATIVE,AlertDialog.BUTTON_NEUTRAL,AlertDialog.BUTTON_POSITIVE}){
            TextView b=dialog.getButton(id);
            if(b==null||b.getVisibility()==View.GONE)continue;
            if(id==AlertDialog.BUTTON_NEUTRAL)secondary(b);
            else if(id==AlertDialog.BUTTON_POSITIVE&&destructive)danger(b,true);
            else outline(b,id==AlertDialog.BUTTON_POSITIVE);
            b.setSingleLine(false);
            b.setHorizontallyScrolling(false);
            b.setMaxLines(3);
        }
    }
}
