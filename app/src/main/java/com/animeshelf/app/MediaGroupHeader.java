package com.animeshelf.app;

import android.content.Context;
import android.graphics.Color;
import android.view.Gravity;
import android.widget.AbsListView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.Locale;

/** Full-width section heading used by media thumbnail grids. */
public class MediaGroupHeader extends LinearLayout {
    private final TextView title,count;

    public MediaGroupHeader(Context context){
        super(context);
        setGravity(Gravity.CENTER_VERTICAL);
        setPadding(Ui.dp(context,10),0,Ui.dp(context,10),0);
        setBackgroundColor(context.getColor(R.color.toolbar));
        setLayoutParams(new AbsListView.LayoutParams(-1,Ui.dp(context,36)));
        setAccessibilityHeading(true);
        title=new TextView(context);
        title.setTextColor(Color.WHITE);
        title.setTextSize(16);
        addView(title,new LayoutParams(0,-2,1));
        count=new TextView(context);
        count.setTextColor(Color.WHITE);
        count.setTextSize(13);
        addView(count);
    }

    public void bind(String heading,int total,String action){
        title.setText(heading);
        count.setText(String.format(Locale.getDefault(),"%d",total));
        setContentDescription(heading+"，"+total+" 项"+action);
    }
}
