package com.animeshelf.app;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.*;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.widget.TextView;

/** A shared appearance for the tag chips and the group color preview. */
final class TagChipStyle {
    static final android.graphics.Typeface TYPEFACE=android.graphics.Typeface.create("sans-serif-medium",android.graphics.Typeface.NORMAL);
    private static final int DEFAULT=0xff6275c7;

    static void apply(TextView view,int color,int state,boolean dashed){
        Context context=view.getContext();
        boolean dark=(context.getResources().getConfiguration().uiMode&Configuration.UI_MODE_NIGHT_MASK)==Configuration.UI_MODE_NIGHT_YES;
        int accent=color==0?DEFAULT:color|0xff000000;
        int surface=context.getColor(R.color.ink);
        int fill=blend(surface,accent,dark?.17f:.11f);
        boolean selected=state==TagDraft.ALL;
        int text=readable(accent,fill,dark);
        int border=blend(accent,dark?Color.WHITE:Color.BLACK,dark?.24f:.13f);
        if(selected){
            fill=blend(accent,Color.BLACK,.24f);
            if(dark&&contrast(fill,surface)<1.6)fill=blend(fill,Color.WHITE,.34f);
            text=contrast(Color.WHITE,fill)>=contrast(Color.BLACK,fill)?Color.WHITE:Color.BLACK;
            border=fill;
        }
        int radius=Ui.dp(context,5),stroke=Ui.dp(context,1);
        GradientDrawable base=new GradientDrawable();
        base.setColor(fill);
        base.setCornerRadius(radius);
        if(dashed&&!selected)base.setStroke(stroke,border,Ui.dp(context,4),Ui.dp(context,3));
        else base.setStroke(stroke,border);
        view.setBackground(state==TagDraft.SOME
                ?new LayerDrawable(new Drawable[]{base,new Stripes(radius,Ui.dp(context,7),stroke,blend(fill,accent,.42f))})
                :base);
        view.setTypeface(TYPEFACE);
        view.setTextColor(text);
    }

    private static int readable(int accent,int background,boolean dark){
        if(contrast(accent,background)>=4.5)return accent;
        int toward=dark?Color.WHITE:Color.BLACK;
        for(int i=0;i<10;i++){
            int color=blend(accent,toward,(i+1)*.1f);
            if(contrast(color,background)>=4.5)return color;
        }
        return toward;
    }

    private static double contrast(int a,int b){
        double x=Color.luminance(a),y=Color.luminance(b);
        return (Math.max(x,y)+.05)/(Math.min(x,y)+.05);
    }

    private static int blend(int from,int to,float amount){
        float rest=1-amount;
        return Color.rgb(Math.round(Color.red(from)*rest+Color.red(to)*amount),
                Math.round(Color.green(from)*rest+Color.green(to)*amount),
                Math.round(Color.blue(from)*rest+Color.blue(to)*amount));
    }

    private static final class Stripes extends Drawable {
        final int radius,step,inset;
        final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        final Path clip=new Path();
        Stripes(int radius,int step,int inset,int color){
            this.radius=radius;this.step=step;this.inset=inset;
            paint.setColor(color);paint.setStrokeWidth(step*.43f);
        }
        @Override public void draw(Canvas canvas){
            Rect bounds=getBounds();
            RectF inside=new RectF(bounds);
            inside.inset(inset,inset);
            clip.reset();
            clip.addRoundRect(inside,Math.max(0,radius-inset),Math.max(0,radius-inset),Path.Direction.CW);
            int save=canvas.save();
            canvas.clipPath(clip);
            float end=inside.left+inside.width()*.26f;
            canvas.clipRect(inside.left,inside.top,end,inside.bottom);
            for(float x=inside.left-inside.height();x<end;x+=step)
                canvas.drawLine(x,inside.bottom,x+inside.height(),inside.top,paint);
            canvas.restoreToCount(save);
        }
        @Override public void setAlpha(int alpha){paint.setAlpha(alpha);}
        @Override public void setColorFilter(ColorFilter filter){paint.setColorFilter(filter);}
        @Override public int getOpacity(){return PixelFormat.TRANSLUCENT;}
    }
}
