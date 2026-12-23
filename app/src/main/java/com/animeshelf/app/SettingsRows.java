package com.animeshelf.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.text.Layout;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.RelativeSizeSpan;
import android.view.Gravity;
import android.view.PointerIcon;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

import java.util.function.Consumer;

/** Settings navigation and immediate preferences. Neither component owns persistence. */
final class SettingsRows {
    private SettingsRows() {}

    static TextView section(Context c,String title){
        TextView heading=SettingsUi.section(c,title);
        heading.setIncludeFontPadding(false);
        return heading;
    }

    static Nav nav(Context c,String icon,String title,String value,String tail,Runnable action){
        return new Nav(c,icon,title,value,tail,action);
    }

    static Toggle toggle(Context c,String title,String hint,boolean checked,Consumer<Boolean> changed){
        return new Toggle(c,title,hint,checked,changed);
    }

    private static void feedback(View row){
        Context c=row.getContext();
        row.setBackground(ActionStyle.feedback(Ui.roundRect(Color.TRANSPARENT,0),
                Color.TRANSPARENT,GalleryPalette.action(c),0));
        row.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        row.setFocusable(true);
        row.setPointerIcon(PointerIcon.getSystemIcon(c,PointerIcon.TYPE_HAND));
    }

    private static int secondary(Context c){
        return GalleryPalette.readable(c.getColor(R.color.settings_secondary),
                GalleryTone.of(c).settings,Ui.isLight(c));
    }

    private static ImageView glyph(Context c,String key,int color){
        ImageView image=new ImageView(c);
        image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        image.setImageDrawable(new ToolbarIcons.Icon(key,color));
        return image;
    }

    static final class Nav extends LinearLayout {
        private final Labels labels;
        private final String title;
        private boolean warning;

        Nav(Context c,String icon,String title,String value,String tail,Runnable action){
            super(c);
            this.title=title;
            setOrientation(HORIZONTAL);
            setBaselineAligned(false);
            setGravity(Gravity.CENTER_VERTICAL);
            setMinimumHeight(Ui.dp(c,52));
            int x=Ui.dp(c,16),y=Ui.dp(c,7);
            setPaddingRelative(x,y,x,y);
            if(!TextUtils.isEmpty(icon)){
                int size=Ui.dp(c,20);
                var lp=new LayoutParams(size,size);
                lp.setMarginEnd(Ui.dp(c,12));
                addView(glyph(c,icon,c.getColor(R.color.text)),lp);
            }
            labels=new Labels(c,title);
            addView(labels,new LayoutParams(0,LayoutParams.WRAP_CONTENT,1));
            if(!TextUtils.isEmpty(tail)){
                int size=Ui.dp(c,16);
                var lp=new LayoutParams(size,size);
                lp.setMarginStart(Ui.dp(c,8));
                addView(glyph(c,tail,secondary(c)),lp);
            }
            value(value);
            feedback(this);
            setOnClickListener(v->{if(isEnabled())action.run();});
        }

        public void value(String value){
            boolean empty=TextUtils.isEmpty(value);
            labels.summary.setText(empty?"":value);
            labels.summary.setVisibility(empty?GONE:VISIBLE);
            setContentDescription(empty?title:title+"，"+value);
        }

        public void notice(boolean active){
            if(active==warning)return;
            warning=active;
            Context c=getContext();
            int bg=GalleryTone.of(c).settings;
            labels.summary.setTextColor(active?GalleryPalette.readable(SettingsUi.dangerColor(c),
                    bg,Ui.isLight(c)):secondary(c));
            Ui.themeText(labels.summary,bg);
            GradientDrawable dot=null;
            if(active){
                dot=new GradientDrawable();
                dot.setShape(GradientDrawable.OVAL);
                dot.setColor(SettingsUi.dangerColor(c));
                int size=Ui.dp(c,6);
                dot.setBounds(0,0,size,size);
            }
            labels.summary.setCompoundDrawablePadding(active?Ui.dp(c,5):0);
            labels.summary.setCompoundDrawablesRelative(dot,null,null,null);
        }

        @Override public void setEnabled(boolean enabled){
            super.setEnabled(enabled);
            setAlpha(enabled?1f:.5f);
        }
    }

    /** Keep the arrow pinned. Only wrap the value when its actual text no longer fits. */
    private static final class Labels extends LinearLayout {
        final TextView name,summary;
        private final int gap,leading;

        Labels(Context c,String title){
            super(c);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            setBaselineAligned(false);
            setGravity(Gravity.CENTER_VERTICAL);
            gap=Ui.dp(c,12);
            leading=Ui.dp(c,3);
            name=label(c,title,15,c.getColor(R.color.text));
            summary=label(c,"",13,secondary(c));
            addView(name,new LayoutParams(0,LayoutParams.WRAP_CONTENT,1));
            addView(summary,new LayoutParams(LayoutParams.WRAP_CONTENT,LayoutParams.WRAP_CONTENT));
        }

        private static TextView label(Context c,String text,int sp,int color){
            TextView v=new TextView(c);
            v.setIncludeFontPadding(false);
            v.setTextSize(sp);
            v.setTextColor(color);
            v.setText(text);
            Ui.themeText(v,GalleryTone.of(c).settings);
            return v;
        }

        @Override protected void onMeasure(int w,int h){
            boolean stack=summary.getVisibility()==VISIBLE&&MeasureSpec.getMode(w)!=MeasureSpec.UNSPECIFIED
                    &&Layout.getDesiredWidth(name.getText(),name.getPaint())+gap
                    +Layout.getDesiredWidth(summary.getText(),summary.getPaint())
                    +summary.getCompoundPaddingLeft()+summary.getCompoundPaddingRight()+1>MeasureSpec.getSize(w);
            setOrientation(stack?VERTICAL:HORIZONTAL);
            var key=(LayoutParams)name.getLayoutParams();
            key.width=stack?LayoutParams.MATCH_PARENT:0;
            key.weight=stack?0:1;
            var value=(LayoutParams)summary.getLayoutParams();
            value.setMarginStart(stack?0:gap);
            value.topMargin=stack?leading:0;
            super.onMeasure(w,h);
        }
    }

    /** One native Switch is both the row and the thumb target. Dragging, keyboard input,
     * touch cancellation and accessibility therefore share a single state change. */
    static final class Toggle extends Switch {
        private final String title;
        private String offHint;

        Toggle(Context c,String title,String hint,boolean checked,Consumer<Boolean> changed){
            super(c);
            this.title=title;
            setBackgroundTintList(null);
            feedback(this);
            setShowText(false);
            setSplitTrack(false);
            setSwitchPadding(Ui.dp(c,12));
            setSwitchMinWidth(Ui.dp(c,40));
            setThumbTintList(null);
            setTrackTintList(null);
            setTrackDrawable(new Part(c,false));
            setThumbDrawable(new Part(c,true));
            setGravity(Gravity.CENTER_VERTICAL|Gravity.START);
            setAllCaps(false);
            setIncludeFontPadding(false);
            setSingleLine(false);
            setTextSize(15);
            setTextColor(c.getColor(R.color.text));
            Ui.themeText(this,GalleryTone.of(c).settings);
            setChecked(checked);
            jumpDrawablesToCurrentState();
            hint(hint);
            setOnCheckedChangeListener((v,on)->{
                if(offHint!=null)hint(on?null:offHint);
                changed.accept(on);
            });
        }

        public void hintWhenOff(String text){
            offHint=text;
            hint(isChecked()?null:text);
        }

        public void hint(String text){
            Context c=getContext();
            boolean detail=!TextUtils.isEmpty(text);
            int x=Ui.dp(c,16),y=Ui.dp(c,8);
            setPaddingRelative(x,y,x,y);
            setMinimumHeight(Ui.dp(c,detail?62:48));
            setMinHeight(Ui.dp(c,detail?62:48));
            setLineSpacing(detail?Ui.dp(c,2):0,1);
            if(detail){
                SpannableString lines=new SpannableString(title+"\n"+text);
                lines.setSpan(new RelativeSizeSpan(13f/15),title.length()+1,lines.length(),
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                setText(lines);
            }else setText(title);
            setContentDescription(detail?title+"，"+text:title);
        }

        @Override public boolean performClick(){
            if(!isEnabled())return false;
            // CompoundButton toggles before View checks for an OnClickListener.
            // The native checked listener is our only writer.
            super.performClick();
            return true;
        }

        @Override public void setEnabled(boolean enabled){
            super.setEnabled(enabled);
            setAlpha(enabled?1f:.5f);
        }
    }

    /** Switch measures its travel using track padding. Both ends leave a 3dp inset. */
    private static final class Part extends Drawable {
        private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int width,height,inset,on,off;
        private final boolean thumb;

        Part(Context c,boolean thumb){
            this.thumb=thumb;
            width=Ui.dp(c,thumb?16:40);
            height=Ui.dp(c,thumb?16:22);
            inset=Ui.dp(c,3);
            GalleryPalette p=GalleryPalette.of(c);
            int active=p.fill;
            int idle=Ui.isLight(c)?0xff838b98:0xff707989;
            on=thumb?GalleryPalette.foreground(active):active;
            off=thumb?Color.WHITE:idle;
            paint.setColor(off);
        }

        @Override public int getIntrinsicWidth(){return width;}
        @Override public int getIntrinsicHeight(){return height;}
        @Override public boolean getPadding(Rect r){
            if(thumb){r.setEmpty();return false;}
            r.set(inset,0,inset,0);
            return true;
        }
        @Override public boolean isStateful(){return true;}
        @Override protected boolean onStateChange(int[] states){
            int color=off;
            for(int s:states)if(s==android.R.attr.state_checked){color=on;break;}
            if(paint.getColor()==color)return false;
            paint.setColor(color);
            invalidateSelf();
            return true;
        }
        @Override public void draw(Canvas canvas){
            Rect r=getBounds();
            if(thumb)canvas.drawCircle(r.exactCenterX(),r.exactCenterY(),width*.5f,paint);
            else canvas.drawRoundRect(r.left,r.top,r.right,r.bottom,r.height()*.5f,r.height()*.5f,paint);
        }
        @Override public void setAlpha(int alpha){paint.setAlpha(alpha);invalidateSelf();}
        @Override public void setColorFilter(ColorFilter filter){paint.setColorFilter(filter);invalidateSelf();}
        @Override public int getOpacity(){return PixelFormat.TRANSLUCENT;}
    }
}
