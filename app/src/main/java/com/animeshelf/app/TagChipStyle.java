package com.animeshelf.app;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.widget.TextView;

final class TagChipStyle {
    static final Typeface TYPEFACE=Typeface.create("sans-serif",Typeface.NORMAL);

    static void apply(TextView view,int state,boolean pending){
        Context context=view.getContext();
        int fill=Color.TRANSPARENT;
        int text=context.getColor(R.color.tag_state_text);
        if(state==TagDraft.ALL){
            GalleryPalette palette=GalleryPalette.of(context);
            fill=palette.fill;text=palette.onFill;
        }else if(state==TagDraft.SOME){
            fill=context.getColor(R.color.tag_partial_fill);
        }
        GradientDrawable background=background(context,fill);
        int outline=context.getColor(R.color.tag_outline);
        int stroke=Ui.dp(context,1);
        if(pending){
            int border=state==TagDraft.ALL?context.getColor(R.color.tag_selected_dash):outline;
            background.setStroke(stroke,border,Ui.dp(context,4),Ui.dp(context,3));
        }else if(state==TagDraft.NONE){
            background.setStroke(stroke,outline);
        }
        view.setBackground(background);
        view.setTextColor(text);
    }

    static void applyColorPreview(TextView view,int color){
        view.setBackground(background(view.getContext(),color));
        view.setTextColor(Color.luminance(color)>.179f?Color.BLACK:Color.WHITE);
    }

    private static GradientDrawable background(Context context,int fill){
        GradientDrawable drawable=new GradientDrawable();
        drawable.setColor(fill);
        drawable.setCornerRadius(Ui.dp(context,2));
        return drawable;
    }
}
