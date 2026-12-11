package com.animeshelf.app;

import android.content.Context;
import android.graphics.Color;
import android.view.Gravity;
import android.text.TextUtils;
import android.widget.AbsListView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.Locale;

/** Full-width section heading used by media thumbnail grids. */
public class MediaGroupHeader extends LinearLayout {
    public static final int HEIGHT_DP=34;
    private final TextView title,count;
    private final LinearLayout leftArea;
    private LinearLayout rightActions;
    private TextView btnStack,btnIgnore,check;

    public MediaGroupHeader(Context context){
        super(context);
        setGravity(Gravity.CENTER_VERTICAL);
        setPadding(Ui.dp(context,10),0,Ui.dp(context,10),0);
        setBackgroundColor(context.getColor(R.color.toolbar));
        setLayoutParams(new AbsListView.LayoutParams(-1,Ui.dp(context,HEIGHT_DP)));
        setAccessibilityHeading(true);
        leftArea=new LinearLayout(context);
        leftArea.setGravity(Gravity.CENTER_VERTICAL);
        addView(leftArea,new LayoutParams(0,-1,1));
        title=new TextView(context);
        title.setSingleLine();
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setTextColor(Color.WHITE);
        title.setTextSize(14);
        leftArea.addView(title,new LayoutParams(0,-2,1));
        count=new TextView(context);
        count.setTextColor(0xd9ffffff);
        count.setTextSize(12);
        leftArea.addView(count);
    }

    public void review(boolean active,boolean selecting,int picked,int total,
                       OnClickListener select,OnClickListener stack,OnClickListener ignore){
        setOnClickListener(active&&selecting?select:null);
        setClickable(active&&selecting);
        leftArea.setOnClickListener(active&&!selecting?select:null);
        leftArea.setClickable(active&&!selecting);
        if(!active&&rightActions==null)return;
        if(rightActions==null)createActions();
        rightActions.setVisibility(active?VISIBLE:GONE);
        btnStack.setVisibility(active&&!selecting?VISIBLE:GONE);
        btnIgnore.setVisibility(active&&!selecting?VISIBLE:GONE);
        btnStack.setOnClickListener(active&&!selecting?stack:null);
        btnIgnore.setOnClickListener(active&&!selecting?ignore:null);
        check.setVisibility(active&&selecting?VISIBLE:GONE);
        if(active&&selecting){
            check.setText(picked==0?"☐":picked>=total?"☑":"⊟");
            check.setContentDescription("已选 "+picked+" / "+total+" 张");
        }
    }

    private void createActions(){
        Context c=getContext();
        rightActions=new LinearLayout(c);
        rightActions.setGravity(Gravity.CENTER_VERTICAL);
        LayoutParams params=new LayoutParams(-2,-1);
        params.setMarginStart(Ui.dp(c,8));
        addView(rightActions,params);
        btnStack=action(c,"堆叠");
        btnIgnore=action(c,"忽略");
        check=new TextView(c);
        check.setTextSize(18);
        check.setTextColor(Color.WHITE);
        rightActions.addView(check);
    }

    private TextView action(Context c,String label){
        TextView button=new TextView(c);
        button.setText(label);
        button.setTextSize(12);
        button.setTextColor(Color.WHITE);
        button.setGravity(Gravity.CENTER);
        button.setMinWidth(Ui.dp(c,44));
        Ui.bg(button,0x33ffffff,13);
        LayoutParams lp=new LayoutParams(-2,Ui.dp(c,26));
        lp.setMarginStart(Ui.dp(c,4));
        rightActions.addView(button,lp);
        return button;
    }

    public void bind(String heading,int total,String action){
        title.setText(heading);
        count.setText(String.format(Locale.getDefault(),"%d",total));
        setContentDescription(heading+"，"+total+" 项"+action);
    }
}
