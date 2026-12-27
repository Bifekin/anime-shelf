package com.animeshelf.app;

import android.graphics.Color;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewTreeObserver;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.function.BooleanSupplier;

/** A disclosure header and its temporary editor. The caller owns the draft and open key. */
final class SearchSection {
    final LinearLayout root,bar;
    final ImageView arrow,icon;
    final TextView title,value;
    private final SearchStyle ui;
    private final boolean band;

    SearchSection(SearchStyle ui,LinearLayout parent,String key,String glyph,String label,Runnable click){
        this(ui,parent,key,glyph,label,false,click);
    }

    SearchSection(SearchStyle ui,LinearLayout parent,String key,String glyph,String label,boolean band,Runnable click){
        this.ui=ui;
        this.band=band;
        root=TagUi.column(ui.a);
        parent.addView(root);
        bar=ui.row();
        bar.setTag("row:"+key);
        bar.setMinimumHeight(ui.dp(band?41:46));
        bar.setPadding(ui.side,0,ui.side,0);
        ui.surface(bar,band?ui.tone:Color.TRANSPARENT,0,0);
        root.addView(bar);
        icon=ui.glyph(glyph,ui.muted,17,17);
        if(!band)bar.addView(icon);
        title=ui.text(label,band?14:14.5f,ui.ink,band);
        title.setPadding(band?0:ui.dp(9),ui.dp(6),ui.dp(8),ui.dp(6));
        title.setMaxWidth(ui.a.getResources().getDisplayMetrics().widthPixels*2/5);
        bar.addView(title);
        value=new Summary(ui);
        value.setTextSize(band||ui.narrow?12:13);
        value.setPadding(0,ui.dp(7),ui.dp(8),ui.dp(7));
        value.setGravity(band?Gravity.START:Gravity.END);
        bar.addView(value,new LinearLayout.LayoutParams(0,-2,1));
        arrow=ui.glyph("chevron",ui.muted,16,16);
        bar.addView(arrow);
        if(!band)ui.line(root,0);
        bar.setFocusable(true);
        bar.setOnClickListener(v->click.run());
    }

    void bind(String summary,String compact,boolean chosen,boolean open,boolean bad,String reason){
        icon.setColorFilter(chosen?ui.accent:ui.muted);
        title.setTypeface(open||band?Typeface.DEFAULT_BOLD:Typeface.DEFAULT);
        value.setTypeface(chosen?Typeface.DEFAULT_BOLD:Typeface.DEFAULT);
        value.setTextColor(bad?0xffd9473b:chosen||band?ui.accent:ui.muted);
        ((Summary)value).update(summary,compact);
        arrow.setRotation(open?180:0);
        String state=ui.str(open?R.string.sf_expanded:R.string.sf_collapsed);
        bar.setContentDescription(title.getText()+" · "+summary+" · "+state+(TextUtils.isEmpty(reason)?"":" · "+reason));
    }

    // Decide from the space left by the icon, title and chevron, including font scaling.
    private static final class Summary extends TextView {
        private String full="",compact;
        Summary(SearchStyle ui){
            super(ui.a);
            setIncludeFontPadding(false);
        }
        void update(String label,String fallback){
            if(full.equals(label)&&TextUtils.equals(compact,fallback))return;
            full=label;
            compact=fallback;
            if(TextUtils.isEmpty(compact))setText(full);
            else {
                choose(getWidth());
                requestLayout();
            }
        }
        private void choose(int width){
            String label=width>0&&getPaint().measureText(full)>width-getCompoundPaddingLeft()-getCompoundPaddingRight()
                    ?compact:full;
            if(!label.contentEquals(getText()))setText(label);
        }
        @Override protected void onMeasure(int width,int height){
            if(!TextUtils.isEmpty(compact)&&MeasureSpec.getMode(width)!=MeasureSpec.UNSPECIFIED)
                choose(MeasureSpec.getSize(width));
            super.onMeasure(width,height);
        }
    }

    void collapse(){
        if(!band&&root.getChildCount()>2)root.removeViewAt(2);
    }

    static int top(ScrollView scroll,View view){
        int y=0;
        while(view!=scroll){y+=view.getTop();view=(View)view.getParent();}
        return y;
    }
    int offset(ScrollView scroll){return top(scroll,bar)-scroll.getScrollY();}

    /** Keep the heading and first row visible without pulling a long editor to the top. */
    void reveal(ScrollView scroll,int before,BooleanSupplier current){
        reveal(scroll,before,current,null);
    }

    /** Full-editor search sections can request a specific row boundary, or -1 for the normal anchor. */
    interface Snap { int target(int y,int height,int visible,int wanted); }

    void reveal(ScrollView scroll,int before,BooleanSupplier current,Snap snap){
        afterLayout(scroll,current,()->{
            int y=top(scroll,bar),height=scroll.getHeight();
            int visible=Math.min(height,root.getHeight());
            if(snap==null)visible=Math.min(visible,bar.getHeight()+ui.dp(58));
            int wanted=Math.max(0,Math.min(before,height-visible));
            int target=snap==null?-1:snap.target(y,height,visible,wanted);
            if(target>=0){
                View body=scroll.getChildAt(0);
                int limit=Math.max(0,body.getHeight()-height);
                if(target>limit){
                    body.setPadding(0,0,0,target-limit);
                    afterLayout(scroll,current,()->{scroll.scrollTo(0,target);return true;});
                    return false;
                }
            }
            scroll.scrollTo(0,target>=0?target:Math.max(0,y-wanted));
            return true;
        });
    }

    private static void afterLayout(View view,BooleanSupplier current,BooleanSupplier draw){
        view.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener(){
            public boolean onPreDraw(){
                view.getViewTreeObserver().removeOnPreDrawListener(this);
                return !current.getAsBoolean()||!view.isAttachedToWindow()||draw.getAsBoolean();
            }
        });
    }
}
