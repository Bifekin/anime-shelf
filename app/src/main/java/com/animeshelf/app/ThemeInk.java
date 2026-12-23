package com.animeshelf.app;

import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.LayerDrawable;
import android.text.Layout;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.core.graphics.ColorUtils;

/** Contrast is bounded once per binding, independently of the artwork and scroll position. */
final class ThemeInk {
    private ThemeInk(){}
    private static final class Saved {
        ColorStateList original,applied;
        Drawable background,wrapped;
    }

    static void restore(View view){
        if(!(view.getTag(R.id.themeInk) instanceof Saved old))return;
        // A reused row may already have been rebound with new colors or a selection drawable.
        if(old.applied!=null && view instanceof TextView text && text.getTextColors()==old.applied)
            text.setTextColor(old.original);
        if(old.wrapped!=null&&view.getBackground()==old.wrapped)
            replace(view,old.background);
        view.setTag(R.id.themeInk,null);
    }

    private static void replace(View view,Drawable background){
        int start=view.getPaddingStart(),end=view.getPaddingEnd();
        int top=view.getPaddingTop(),bottom=view.getPaddingBottom();
        view.setBackground(background);
        if(start!=view.getPaddingStart()||end!=view.getPaddingEnd()||
                top!=view.getPaddingTop()||bottom!=view.getPaddingBottom())
            view.setPaddingRelative(start,top,end,bottom);
    }

    static void protect(View view,ThemeSpec spec,int panel,boolean light){
        if(spec==null||!spec.enhance){restore(view);return;}
        // A light page can still have a dark toolbar with white controls.
        int iconInk=Color.WHITE;
        if(view instanceof ImageView image){
            ColorStateList tint=image.getImageTintList();
            if(tint!=null)iconInk=tint.getColorForState(image.getDrawableState(),tint.getDefaultColor());
            else if(image.getDrawable() instanceof ToolbarIcons.Icon glyph)iconInk=glyph.p.getColor();
        }
        protect(view,spec,panel,light,GalleryTone.of(view.getContext()).page,iconInk);
    }

    /** Preview colors can differ from the committed window in both palette and mode. */
    static void protect(View view,ThemeSpec spec,int panel,boolean light,int maskColor,int iconInk){
        restore(view);
        if(spec==null||!spec.enhance)return;
        Drawable background=view.getBackground();
        if(background instanceof ColorDrawable c&&Color.alpha(c.getColor())==255)return;
        if(background instanceof android.graphics.drawable.GradientDrawable shape&&shape.getColor()!=null
                &&Color.alpha(shape.getColor().getDefaultColor())==255)return;
        TextView label=view instanceof TextView t?t:null;
        boolean icon=label==null||label.getCompoundDrawablesRelative()[1]!=null;
        boolean iconOnly=label==null||(icon&&label.length()==0);
        int seed=iconOnly?iconInk:label.getCurrentTextColor();
        // Preserve drawable tints and state lists (pressed, selected, disabled). For these
        // controls, adjust only the local backing if their current color is unsafe.
        boolean field=view instanceof android.widget.EditText;
        boolean canRecolor=!iconOnly&&!field&&!label.getTextColors().isStateful();
        boolean darkInk=canRecolor?light&&Color.luminance(seed)<.45:Color.luminance(seed)<.179;
        int opacity=Color.alpha(panel)==0?0:spec.opacity;
        int bound=ThemeSurface.limit(maskColor,spec.mask,panel,opacity,darkInk);
        boolean needsBase=canRecolor
                ?ColorUtils.calculateContrast(darkInk?Color.BLACK:Color.WHITE,bound)<4.5
                :!readable(seed,bound,darkInk);
        if(canRecolor&&needsBase&&!icon){
            int opposite=ThemeSurface.limit(maskColor,spec.mask,panel,opacity,!darkInk);
            if(ColorUtils.calculateContrast(darkInk?Color.WHITE:Color.BLACK,opposite)>=4.5){
                darkInk=!darkInk;
                bound=opposite;
                needsBase=false;
            }
        }
        if(field&&!readable(label.getCurrentHintTextColor(),bound,darkInk))needsBase=true;
        int backing=0;
        if(needsBase){
            // Use only enough local fill for this mask/panel pair. There is no
            // per-frame sampling and no change to the user's opacity setting.
            int base=darkInk?Color.WHITE:Color.BLACK;
            int ink=canRecolor?(darkInk?Color.BLACK:Color.WHITE):seed;
            int start=field?130:28;
            for(int alpha=start;;alpha+=16){
                backing=ColorUtils.setAlphaComponent(base,Math.min(255,alpha));
                int protectedColor=ColorUtils.compositeColors(backing,bound);
                if(alpha>=255 || readable(ink,protectedColor,darkInk)
                        &&(!field||readable(label.getCurrentHintTextColor(),protectedColor,darkInk))){
                    bound=protectedColor;
                    break;
                }
            }
        }
        int safe=canRecolor&&!readable(seed,bound,darkInk)
                ?GalleryPalette.readable(seed,bound,darkInk):seed;
        if(!needsBase&&safe==seed)return;
        Saved saved=new Saved();
        if(safe!=seed){
            saved.original=label.getTextColors();
            label.setTextColor(safe);
            saved.applied=label.getTextColors();
        }
        if(needsBase){
            Drawable plate=new Plate(view,icon,backing);
            saved.background=background;
            if(background!=null){
                // Detach before reparenting the ripple so its callback points at the wrapper.
                int s=view.getPaddingStart(),t=view.getPaddingTop(),e=view.getPaddingEnd(),b=view.getPaddingBottom();
                view.setBackground(null);
                LayerDrawable layers=new LayerDrawable(new Drawable[]{plate,background});
                layers.setPaddingMode(LayerDrawable.PADDING_MODE_STACK);
                saved.wrapped=layers;
                view.setBackground(layers);
                view.setPaddingRelative(s,t,e,b);
            }else{
                saved.wrapped=plate;
                replace(view,plate);
            }
        }
        view.setTag(R.id.themeInk,saved);
    }

    private static boolean readable(int color,int bound,boolean dark){
        return (dark?Color.luminance(color)<Color.luminance(bound):Color.luminance(color)>Color.luminance(bound))
                &&ColorUtils.calculateContrast(color,bound)>=4.5;
    }

    /** No per-frame allocation or pixel sampling, including for full-height empty states. */
    private static final class Plate extends Drawable {
        private final View view;
        private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        private final boolean icon;
        private final float pad;
        Plate(View v,boolean hasIcon,int color){
            view=v;
            icon=hasIcon;
            paint.setColor(color);
            pad=Ui.dp(v.getContext(),4);
        }
        // Compare absolute edges only after resolving START/END for this label.
        @android.annotation.SuppressLint("RtlHardcoded")
        private static float lineStart(TextView text,int boxWidth,float width){
            int flags=Gravity.getAbsoluteGravity(text.getGravity(),text.getLayoutDirection())
                    &Gravity.HORIZONTAL_GRAVITY_MASK;
            float left=text.getCompoundPaddingLeft(),right=boxWidth-text.getCompoundPaddingRight();
            return flags==Gravity.CENTER_HORIZONTAL?(left+right-width)/2:flags==Gravity.RIGHT?right-width:left;
        }
        @Override public void draw(Canvas canvas){
            Rect b=getBounds();
            float l=b.left,t=b.top,r=b.right,bot=b.bottom;
            if(view instanceof android.widget.EditText){
                t+=pad;bot-=pad;
            }else if(!icon&&view instanceof TextView text){
                Layout layout=text.getLayout();
                if(layout==null||text.length()==0)return;
                float width=0;
                for(int i=0;i<layout.getLineCount();i++)width=Math.max(width,layout.getLineMax(i));
                width=Math.min(width,layout.getWidth());
                float start=lineStart(text,b.width(),width);
                l=Math.max(l,start-pad);
                r=Math.min(r,start+width+pad);
                t=Math.max(t,text.getTotalPaddingTop()-pad/2);
                bot=Math.min(bot,b.height()-text.getTotalPaddingBottom()+pad/2);
            }else{
                float rad=4*pad;
                if(view instanceof TextView text&&text.length()>0){
                    rad=Math.max(rad,text.getPaint().measureText(text.getText(),0,text.length())/2+pad);
                    t+=pad/2;bot-=pad/2;
                }else{
                    t=Math.max(t,b.exactCenterY()-rad);
                    bot=Math.min(bot,b.exactCenterY()+rad);
                }
                l=Math.max(l,b.exactCenterX()-rad);
                r=Math.min(r,b.exactCenterX()+rad);
            }
            if(l<r&&t<bot)canvas.drawRoundRect(l,t,r,bot,pad,pad,paint);
        }
        @Override public void setAlpha(int alpha){}
        @Override public void setColorFilter(ColorFilter filter){}
        @Override public int getOpacity(){return PixelFormat.TRANSLUCENT;}
    }
}
