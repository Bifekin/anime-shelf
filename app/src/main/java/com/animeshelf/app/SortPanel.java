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

/** Shared anchored choices for media, collections and management screens. */
final class SortPanel {
    final PopupWindow popup;
    final LinearLayout body;
    private final Activity host;
    private final GalleryPalette palette;
    private final String[] keys;
    private final Button[] fields;
    private final Button[] arrows=new Button[2];
    private final LinearLayout direction;
    private final TextView directionTitle;
    private final int columnWidth;

    SortPanel(Activity a,View anchor,String heading,String[] keys,String[] labels,
              Consumer<String> choose,Consumer<Boolean> order){
        host=a;
        palette=GalleryPalette.of(a);
        this.keys=keys;
        body=TagUi.column(a);
        body.setPadding(dp(9),dp(6),dp(9),dp(8));
        ScrollView scroll=new ScrollView(a);
        scroll.addView(body);
        Rect frame=new Rect();
        anchor.getWindowVisibleDisplayFrame(frame);
        int available=frame.width()>0?frame.width():a.getResources().getDisplayMetrics().widthPixels;
        popup=ToolbarChoices.panel(a,scroll,Math.min(dp(316),available-dp(16)));
        columnWidth=(popup.getWidth()-2*dp(9))/2;
        section(heading);
        fields=new Button[keys.length];
        for(int i=0;i<fields.length;i++){
            String key=keys[i];
            Button field=fields[i]=button(labels[i]);
            field.setOnClickListener(v->choose.accept(key));
        }
        for(int i=0;i<fields.length;i++){
            Button first=fields[i];
            if(i+1<fields.length&&fits(first)&&fits(fields[i+1]))pair(first,fields[++i]);
            else body.addView(first,new LinearLayout.LayoutParams(-1,-2));
        }
        directionTitle=section("排列方向");
        for(int i=0;i<2;i++){
            boolean asc=i==0;
            Button b=arrows[i]=button(asc?"升序":"降序");
            b.setOnClickListener(v->{order.accept(asc);popup.dismiss();});
        }
        direction=pair(arrows[0],arrows[1]);
    }

    private int dp(int size){return Ui.dp(host,size);}

    Button field(String key){
        for(int i=0;i<keys.length;i++)if(key.equals(keys[i]))return fields[i];
        throw new IllegalArgumentException(key);
    }

    TextView hintAfter(Button field,String text){
        TextView hint=Ui.muted(host,text);
        hint.setPadding(dp(4),0,dp(4),dp(4));
        View row=field.getParent()==body?field:(View)field.getParent();
        body.addView(hint,body.indexOfChild(row)+1,new LinearLayout.LayoutParams(-1,-2));
        return hint;
    }

    private boolean fits(TextView b){
        return b.getPaint().measureText(b.getText().toString())+dp(26)<=columnWidth;
    }

    TextView section(String label){
        TextView title=Ui.title(host,label,14);
        title.setPadding(dp(4),dp(8),dp(4),dp(2));
        title.setGravity(Gravity.CENTER_VERTICAL);
        title.setAccessibilityHeading(true);
        body.addView(title,new LinearLayout.LayoutParams(-1,-2));
        return title;
    }

    Button button(String label){
        Button b=new Button(host,null,0);
        b.setText(label);
        b.setSingleLine(false);
        b.setHorizontallyScrolling(false);
        ActionStyle.choice(b,false,palette,3);
        return b;
    }

    CheckBox toggle(String label,boolean checked){
        CheckBox b=new CheckBox(host,null,0);
        b.setText(label);
        style(b,checked);
        return b;
    }

    void style(TextView b,boolean selected){
        ActionStyle.choice(b,selected,palette,3);
    }

    LinearLayout pair(View first,View second){
        LinearLayout row=new LinearLayout(host);
        row.addView(first,new LinearLayout.LayoutParams(0,-1,1));
        row.addView(second,new LinearLayout.LayoutParams(0,-1,1));
        body.addView(row,new LinearLayout.LayoutParams(-1,-2));
        return row;
    }

    void render(String field,boolean ascending,boolean fixed){
        for(int i=0;i<fields.length;i++){
            boolean active=keys[i].equals(field);
            if(fields[i].isSelected()!=active)style(fields[i],active);
        }
        direction.setVisibility(fixed?View.GONE:View.VISIBLE);
        directionTitle.setVisibility(direction.getVisibility());
        for(int i=0;i<2;i++){
            Button b=arrows[i];
            boolean active=ascending==(i==0);
            style(b,active);
            b.setTextSize(14);
            ToolbarIcons.Icon icon=new ToolbarIcons.Icon(i==0?"ascending":"descending",b.getCurrentTextColor());
            icon.setBounds(0,0,dp(16),dp(16));
            b.setCompoundDrawablesRelative(icon,null,null,null);
            b.setCompoundDrawablePadding(dp(4));
            int padding=Math.max(dp(6),(columnWidth-dp(20)-(int)Math.ceil(b.getPaint().measureText(b.getText().toString())))/2);
            b.setPadding(padding,b.getPaddingTop(),padding,b.getPaddingBottom());
        }
    }

    PopupWindow show(View anchor){
        int maximum=popup.getMaxAvailableHeight(anchor);
        if(maximum<=0)maximum=dp(Math.max(88,host.getResources().getConfiguration().screenHeightDp-112));
        body.measure(View.MeasureSpec.makeMeasureSpec(popup.getWidth(),View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED));
        if(body.getMeasuredHeight()>maximum)popup.setHeight(maximum);
        popup.showAsDropDown(anchor,0,0,Gravity.END);
        return popup;
    }
}
