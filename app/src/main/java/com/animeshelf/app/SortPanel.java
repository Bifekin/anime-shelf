package com.animeshelf.app;

import android.app.Activity;
import android.graphics.Rect;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.function.Consumer;

/** Anchored immediate sorting. The search screens embed the same controls in their drafts. */
final class SortPanel {
    final PopupWindow popup;
    final LinearLayout body;
    private final Activity host;
    private final SortControls controls;
    private String current;

    SortPanel(Activity a,View anchor,String heading,String[] keys,String[] labels,
              Consumer<String> choose,Consumer<Boolean> order){
        host=a;
        body=TagUi.column(a);
        body.setPadding(dp(14),dp(3),dp(14),dp(10));
        ScrollView scroll=new ScrollView(a);
        scroll.addView(body);
        Rect frame=new Rect();
        anchor.getWindowVisibleDisplayFrame(frame);
        int available=frame.width()>0?frame.width():a.getResources().getDisplayMetrics().widthPixels;
        // Leave enough room for the four time options together on a regular phone.
        int panelWidth=java.util.Arrays.asList(keys).contains("collected")?356:316;
        popup=ToolbarChoices.panel(a,scroll,Math.min(dp(panelWidth),available-dp(16)));
        controls=new SortControls(a,body,heading,keys,labels,key->{
            if(!key.equals(current))choose.accept(key);
        },asc->{
            order.accept(asc);
            popup.dismiss();
        });
    }

    private int dp(int size){return Ui.dp(host,size);}

    Button field(String key){return controls.field(key);}

    TextView hint(String text){
        return controls.hint(text);
    }

    void divider(){
        View line=new View(host);
        line.setBackgroundColor(GalleryTone.of(host).divider);
        var lp=Ui.lp(-1,Math.max(1,dp(1)/2));
        lp.setMargins(0,dp(10),0,dp(4));
        body.addView(line,lp);
    }

    CheckBox toggle(String label,boolean checked){
        CheckBox b=new CheckBox(host);
        b.setText(label);
        ActionStyle.sortToggle(b,controls);
        checked(b,checked);
        return b;
    }

    LinearLayout grouping(CheckBox check,Button mode){
        LinearLayout row=new LinearLayout(host);
        row.setGravity(Gravity.CENTER_VERTICAL);
        ActionStyle.sortMenuButton(mode,controls);
        mode.setSingleLine(false);
        mode.setHorizontallyScrolling(false);
        var arrow=new ToolbarIcons.Icon("down",controls.secondary);
        arrow.setBounds(0,0,dp(14),dp(14));
        mode.setCompoundDrawablesRelative(null,null,arrow,null);
        mode.setCompoundDrawablePadding(dp(4));
        mode.setCompoundDrawableTintList(mode.getTextColors());
        var field=new android.widget.FrameLayout(host);
        field.addView(ContextHelp.beside(check,ContextHelp.tip(host,"显示分组",
                "按排序字段分组。时间可选日、周、月或年，文件名可选前 1～8 字。主图优先时不分组。")));
        row.addView(field,Ui.lp(0,-2,1));
        row.addView(mode,Ui.lp(-2,-2));
        body.addView(row,Ui.lp(-1,-2));
        return row;
    }

    static void checked(CheckBox b,boolean checked){
        b.setChecked(checked);
        b.setSelected(checked);
    }

    void render(String field,boolean ascending,boolean fixed){
        current=field;
        controls.render(field,ascending,fixed);
    }

    PopupWindow show(View anchor){return show(anchor,false);}

    // Group menus have fixed choices. Media menus keep their width as grouping controls change.
    PopupWindow show(View anchor,boolean fitContent){
        int maximum=popup.getMaxAvailableHeight(anchor);
        if(maximum<=0)maximum=dp(Math.max(88,host.getResources().getConfiguration().screenHeightDp-112));
        // Resolve start icons before measuring the detached popup.
        if(fitContent)body.setLayoutDirection(anchor.getLayoutDirection());
        int widthMode=fitContent?View.MeasureSpec.AT_MOST:View.MeasureSpec.EXACTLY;
        body.measure(View.MeasureSpec.makeMeasureSpec(popup.getWidth(),widthMode),
                View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED));
        if(fitContent)popup.setWidth(Math.min(popup.getWidth(),Math.max(dp(192),body.getMeasuredWidth())));
        if(body.getMeasuredHeight()>maximum)popup.setHeight(maximum);
        popup.showAsDropDown(anchor,0,0,Gravity.END);
        return popup;
    }
}
