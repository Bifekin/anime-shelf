package com.animeshelf.app;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;

final class RuleControls {
    static Button style(Activity activity,Button button){
        int foreground=activity.getColor(R.color.text);
        GradientDrawable fill=new GradientDrawable();
        fill.setColor(activity.getColor(R.color.surface2));
        fill.setCornerRadius(Ui.dp(activity,3));
        fill.setStroke(Ui.dp(activity,1),GalleryPalette.of(activity).outline);
        button.setBackgroundTintList(null);
        button.setBackground(new RippleDrawable(ColorStateList.valueOf((foreground&0x00ffffff)|0x26000000),fill,null));
        button.setTextColor(foreground);
        button.setTextSize(14);
        button.setAllCaps(false);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setGravity(Gravity.CENTER_VERTICAL|Gravity.START);
        button.setPaddingRelative(Ui.dp(activity,14),Ui.dp(activity,9),Ui.dp(activity,14),Ui.dp(activity,9));
        button.setMinimumHeight(Ui.dp(activity,48));
        return button;
    }

    static Button addAction(Activity activity,LinearLayout parent,String title){
        Button button=style(activity,Ui.button(activity,title));
        LinearLayout.LayoutParams size=new LinearLayout.LayoutParams(-1,-2);
        size.topMargin=Ui.dp(activity,8);
        parent.addView(button,size);
        return button;
    }

    static LinearLayout dialogForm(Activity activity){
        LinearLayout body=TagUi.column(activity);
        body.setPadding(Ui.dp(activity,20),0,Ui.dp(activity,20),Ui.dp(activity,12));
        return body;
    }
}
