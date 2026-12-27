package com.animeshelf.app;

import android.app.AlertDialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.Rect;
import android.view.MotionEvent;
import android.view.TouchDelegate;
import android.widget.Button;
import android.widget.LinearLayout;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import androidx.core.graphics.ColorUtils;
import android.widget.CompoundButton;
import android.widget.TextView;

/** Shared faces for actions. The border, press state and ripple all use the view bounds. */
public final class ActionStyle {
    private static final int[][] STATES={
            {-android.R.attr.state_enabled},{android.R.attr.state_focused},{}
    };
    private static final int[][] FEEDBACK={
            {-android.R.attr.state_enabled},
            {android.R.attr.state_enabled,android.R.attr.state_pressed},
            {android.R.attr.state_enabled,android.R.attr.state_focused},
            {android.R.attr.state_enabled,android.R.attr.state_hovered},{}
    };
    private static final Typeface MEDIUM=Typeface.create("sans-serif-medium",Typeface.NORMAL);
    private ActionStyle(){}

    private static ColorStateList colors(int normal,int focus){
        return new ColorStateList(STATES,new int[]{Ui.alpha(normal,Math.round(Color.alpha(normal)*.48f)),focus,normal});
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

    static RippleDrawable feedback(GradientDrawable base,int fill,int ink,int radiusPx){
        // Keep the entire face highlighted even while a long press holds the ripple.
        base.setColor(new ColorStateList(FEEDBACK,new int[]{
                Ui.alpha(fill,Math.round(Color.alpha(fill)*.32f)),
                ColorUtils.compositeColors(Ui.alpha(ink,40),fill),
                ColorUtils.compositeColors(Ui.alpha(ink,30),fill),
                ColorUtils.compositeColors(Ui.alpha(ink,18),fill),fill}));
        return new RippleDrawable(ColorStateList.valueOf(Ui.alpha(ink,43)),base,Ui.roundRect(Color.WHITE,radiusPx));
    }

    private static void face(TextView b,int fill,int ink,int line,int radius,int padding){
        Context c=b.getContext();
        prepare(b);
        b.setTextColor(colors(ink,ink));
        GradientDrawable d=Ui.roundRect(fill,Ui.dp(c,radius));
        d.setStroke(Math.max(1,Ui.dp(c,1)),colors(line,ink));
        b.setFocusable(true);
        b.setBackground(feedback(d,fill,ink,Ui.dp(c,radius)));
        int horizontal=Ui.dp(c,padding);
        b.setPadding(horizontal,0,horizontal,0);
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
        b.setBackground(feedback(Ui.roundRect(Color.TRANSPARENT,Ui.dp(c,4)),Color.TRANSPARENT,accent,Ui.dp(c,4)));
        b.setButtonTintList(new ColorStateList(new int[][]{
                {-android.R.attr.state_enabled},{android.R.attr.state_checked},{}},
                new int[]{Ui.alpha(c.getColor(R.color.muted),105),accent,c.getColor(R.color.muted)}));
        b.setPaddingRelative(Ui.dp(c,6),Ui.dp(c,4),Ui.dp(c,6),Ui.dp(c,4));
    }

    public static void secondary(TextView b){
        face(b,Color.TRANSPARENT,GalleryPalette.action(b.getContext()),Color.TRANSPARENT,4,8);
    }

    public static void toolbar(TextView b){
        face(b,Color.TRANSPARENT,Color.WHITE,Color.TRANSPARENT,4,8);
    }

    public static void outline(TextView b,boolean positive){
        Context c=b.getContext();
        if(positive){primary(b);return;}
        int ink=c.getColor(R.color.text);
        int line=Ui.alpha(c.getColor(R.color.muted),128);
        face(b,Color.TRANSPARENT,ink,line,4,10);
        compactSize(b,48,34);
        b.setTypeface(Typeface.DEFAULT);
    }

    public static void primary(TextView b){
        GalleryPalette p=GalleryPalette.of(b.getContext());
        face(b,p.fill,p.onFill,Color.TRANSPARENT,4,10);
        compactSize(b,48,34);
    }

    public static void danger(TextView b,boolean confirm){
        int red=SettingsUi.dangerColor(b.getContext());
        int fill=confirm?Ui.alpha(red,26):Color.TRANSPARENT;
        face(b,fill,red,confirm?Ui.alpha(red,160):Color.TRANSPARENT,4,10);
        if(confirm)compactSize(b,48,34);
    }

    /** Only the short controls on a colored review bar use solid contrast. */
    public static void review(TextView b,boolean primary){
        GalleryPalette p=GalleryPalette.of(b.getContext());
        face(b,primary?p.fill:Ui.alpha(Color.WHITE,32),primary?p.onFill:Color.WHITE,
                primary?p.fill:Ui.alpha(Color.WHITE,140),4,8);
    }

    static void compactSize(TextView b,int minWidth,int minHeight){
        Context c=b.getContext();
        int height=Math.max(Ui.dp(c,minHeight),b.getLineHeight()+Ui.dp(c,6));
        b.setMinHeight(height);
        b.setMinimumHeight(height);
        b.setMinWidth(Ui.dp(c,minWidth));
        b.setMinimumWidth(Ui.dp(c,minWidth));
    }

    /** Shared by the similar group header and the multi-selection bar. */
    public static void similarAction(TextView b,boolean primary){
        GalleryPalette p=GalleryPalette.of(b.getContext());
        face(b,primary?p.fill:Ui.alpha(Color.WHITE,40),primary?p.onFill:Color.WHITE,
                Color.TRANSPARENT,4,8);
        b.setMaxLines(1);
        compactSize(b,68,34);
    }

    /** The filter trigger and its options follow the label width, including after wrapping. */
    public static void similarFilter(TextView b,boolean active){
        choice(b,active,true);
    }

    /** Native checked state drives the text, outline and fill without rebuilding faces on each tap. */
    static void sortOption(android.widget.RadioButton b,SortControls ui,GalleryPalette palette,boolean primary){
        prepare(b);
        b.setButtonDrawable(null);
        b.setFocusable(true);
        b.setTextSize(primary?14:13);
        b.setTypeface(primary?MEDIUM:Typeface.DEFAULT);
        int ink=primary?ui.ink:ui.secondary;
        int active=primary?palette.onFill:ui.softInk;
        int fill=primary?palette.fill:ui.soft;
        int[][] states={{-android.R.attr.state_enabled},{android.R.attr.state_checked},{}};
        b.setTextColor(new ColorStateList(states,new int[]{ui.muted,active,ink}));
        int radius=ui.dp(4);
        var off=Ui.roundRect(Color.TRANSPARENT,radius);
        off.setStroke(ui.dp(1),colors(ui.edge,ui.ink));
        var on=Ui.roundRect(fill,radius);
        on.setStroke(ui.dp(1),colors(primary?fill:GalleryPalette.opaqueBlend(fill,active,.45f),active));
        var faces=new android.graphics.drawable.StateListDrawable();
        faces.addState(states[0],Ui.roundRect(GalleryPalette.opaqueBlend(palette.tone.card,ui.muted,.11f),radius));
        faces.addState(states[1],feedback(on,fill,active,radius));
        faces.addState(states[2],feedback(off,Color.TRANSPARENT,ink,radius));
        b.setBackground(faces);
        int pad=ui.dp(primary?10:8);
        b.setPadding(pad,0,pad,0);
        compactSize(b,0,primary?32:30);
    }

    static void sortToggle(android.widget.CheckBox b,SortControls ui){
        prepare(b);
        b.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
        b.setTypeface(Typeface.DEFAULT);
        b.setTextSize(13);
        b.setTextColor(colors(ui.secondary,ui.ink));
        b.setButtonTintList(colors(ui.muted,ui.ink));
        b.setBackground(feedback(Ui.roundRect(Color.TRANSPARENT,ui.dp(4)),Color.TRANSPARENT,ui.secondary,ui.dp(4)));
        b.setPaddingRelative(ui.dp(3),0,ui.dp(3),0);
        compactSize(b,0,36);
    }

    static void sortMenuButton(TextView b,SortControls ui){
        face(b,Color.TRANSPARENT,ui.secondary,ui.edge,4,8);
        b.setTypeface(Typeface.DEFAULT);
        b.setTextSize(13);
        compactSize(b,0,30);
    }

    static void sortChoice(TextView b,boolean active){
        Context c=b.getContext();
        GalleryPalette p=GalleryPalette.of(c);
        int ink=active?p.onSoft:c.getColor(R.color.text);
        b.setSelected(active);
        face(b,active?p.soft:Color.TRANSPARENT,ink,active?p.outline:Color.TRANSPARENT,4,9);
        compactSize(b,0,34);
        if(!active)b.setTypeface(Typeface.DEFAULT);
    }

    public static void choice(TextView b,boolean active){
        choice(b,active,false);
    }

    private static void choice(TextView b,boolean active,boolean compact){
        GalleryPalette p=GalleryPalette.of(b.getContext());
        if(b instanceof CompoundButton box){
            box.setButtonDrawable(null);
            box.setChecked(active);
        }
        b.setSelected(active);
        int fill=active?(compact?p.fill:p.soft):Color.TRANSPARENT;
        int ink=active?(compact?p.onFill:p.onSoft):b.getContext().getColor(R.color.text);
        face(b,fill,ink,active?(compact?p.fill:Ui.alpha(p.accent,174)):Ui.alpha(b.getContext().getColor(R.color.muted),130),compact?2:4,9);
        b.setTextSize(13);
        b.setTypeface(TagChipStyle.TYPEFACE);
        compactSize(b,0,30);
    }

    static void tinted(TextView b,int accent,boolean filled,boolean emphasize){
        Context c=b.getContext();
        face(b,filled?accent:GalleryTone.of(c).card,
                filled?GalleryPalette.foreground(accent):emphasize?accent:c.getColor(R.color.text),
                emphasize||filled?accent:GalleryPalette.of(c).outline,3,9);
        b.setTextSize(13);
        compactSize(b,0,30);
    }

    /** Icon-only controls keep their original glyphs, sizing and accessible names. */
    public static void icon(View v){
        icon(v,v.getContext().getColor(R.color.muted));
    }

    static void icon(View v,int stroke){
        int left=v.getPaddingLeft(),top=v.getPaddingTop(),right=v.getPaddingRight(),bottom=v.getPaddingBottom();
        v.setBackgroundTintList(null);
        v.setStateListAnimator(null);
        v.setElevation(0);
        int radius=Ui.dp(v.getContext(),4);
        GradientDrawable face=Ui.roundRect(Color.TRANSPARENT,radius);
        face.setStroke(Math.max(1,Ui.dp(v.getContext(),1)),colors(Color.TRANSPARENT,stroke));
        v.setBackground(feedback(face,Color.TRANSPARENT,stroke,radius));
        v.setFocusable(true);
        if(v.getContentDescription()!=null)v.setTooltipText(v.getContentDescription());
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
            Context context=b.getContext();
            int height=Math.max(Ui.dp(context,36),b.getLineHeight()+Ui.dp(context,12));
            b.setMinHeight(height);
            b.setMinimumHeight(height);
            int horizontal=Ui.dp(context,10);
            b.setPadding(horizontal,0,horizontal,0);
            if(b.getLayoutParams() instanceof ViewGroup.MarginLayoutParams lp){
                lp.height=ViewGroup.LayoutParams.WRAP_CONTENT;
                if(lp instanceof LinearLayout.LayoutParams row)row.gravity=Gravity.CENTER_VERTICAL;
                lp.topMargin=lp.bottomMargin=Ui.dp(context,6);
                int gap=Ui.dp(b.getContext(),4);
                lp.setMarginStart(gap);
                lp.setMarginEnd(gap);
                b.setLayoutParams(lp);
            }
            if(b.getParent() instanceof ViewGroup bar&&bar.getTouchDelegate()==null){
                bar.setMinimumHeight(Math.max(bar.getMinimumHeight(),Ui.dp(context,48)));
                if(bar instanceof LinearLayout line)line.setBaselineAligned(false);
                bar.setTouchDelegate(new DialogTouches(bar));
            }
        }
    }

    /** Only the empty space above and below a dialog action needs forwarding. */
    private static final class DialogTouches extends TouchDelegate {
        private final ViewGroup bar;
        private TouchDelegate target;

        DialogTouches(ViewGroup bar){
            super(new Rect(),bar);
            this.bar=bar;
        }

        @Override public boolean onTouchEvent(MotionEvent event){
            int action=event.getActionMasked();
            if(action==MotionEvent.ACTION_DOWN){
                target=null;
                Rect bounds=new Rect();
                for(int i=0;i<bar.getChildCount();i++){
                    View child=bar.getChildAt(i);
                    if(!(child instanceof Button)||!child.isEnabled()||child.getVisibility()!=View.VISIBLE)continue;
                    child.getHitRect(bounds);
                    bounds.inset(0,-Ui.dp(child.getContext(),6));
                    if(bounds.contains((int)event.getX(),(int)event.getY())){
                        target=new TouchDelegate(bounds,child);
                        break;
                    }
                }
            }
            boolean handled=target!=null&&target.onTouchEvent(event);
            if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL)target=null;
            return handled;
        }
    }
}
