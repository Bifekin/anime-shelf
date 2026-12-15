package com.animeshelf.app;

import android.app.Activity;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;

final class RuleControls {
    static Button style(Activity activity,Button button){
        ActionStyle.outline(button,false);
        button.setTextSize(14);
        button.setGravity(Gravity.CENTER_VERTICAL|Gravity.START);
        button.setTextColor(activity.getColor(R.color.text));
        button.setPaddingRelative(Ui.dp(activity,12),Ui.dp(activity,8),Ui.dp(activity,10),Ui.dp(activity,8));
        var arrow=new ToolbarIcons.Icon("down",activity.getColor(R.color.muted));
        arrow.setBounds(0,0,Ui.dp(activity,16),Ui.dp(activity,16));
        button.setCompoundDrawablesRelative(null,null,arrow,null);
        button.setCompoundDrawablePadding(Ui.dp(activity,8));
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
