package com.animeshelf.app;

import android.app.Activity;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;

final class RuleControls {
    static Button style(Activity activity,Button button){
        ActionStyle.secondary(button);
        button.setTextSize(14);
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
