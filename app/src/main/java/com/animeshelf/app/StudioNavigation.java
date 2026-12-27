package com.animeshelf.app;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Reuses the home shortcuts and their feedback on the wide-screen rail. */
final class StudioNavigation {
    final boolean rail;
    private final LinearLayout container;
    private final FrameLayout content;
    private final GalleryPalette palette;
    private final int width;
    private final TextView search;

    StudioNavigation(Activity activity,Runnable openSearch){
        container=activity.findViewById(R.id.bottomNavContainer);
        content=activity.findViewById(R.id.content);
        LinearLayout tabs=activity.findViewById(R.id.bottomNav);
        var config=activity.getResources().getConfiguration();
        palette=GalleryPalette.of(activity);
        rail=config.screenWidthDp>=720&&config.screenHeightDp>=520&&config.fontScale<=1.4f;
        width=Ui.dp(activity,config.fontScale>1.15f?112:92);
        container.setElevation(0);
        for(int i=0;i<tabs.getChildCount();i++){
            View tab=tabs.getChildAt(i);
            tab.setFocusable(true);
            tab.setTooltipText(tab.getContentDescription());
            // At larger text sizes use the spare height inside the existing bar.
            // Keep the content inset and the five equal-width slots unchanged.
            if(!rail && config.fontScale>1.05f){
                tab.getLayoutParams().height=Ui.dp(activity,54);
                tab.setPaddingRelative(tab.getPaddingStart(),0,tab.getPaddingEnd(),0);
            }
        }
        if(!rail){search=null;return;}
        container.setLayoutParams(new FrameLayout.LayoutParams(width,-1,Gravity.START));
        container.setOrientation(LinearLayout.HORIZONTAL);
        View edge=activity.findViewById(R.id.bottomNavDivider);
        container.removeView(edge);
        container.addView(edge,new LinearLayout.LayoutParams(Ui.dp(activity,1),-1));
        tabs.setLayoutParams(new LinearLayout.LayoutParams(0,-1,1));
        tabs.setOrientation(LinearLayout.VERTICAL);
        tabs.setGravity(Gravity.TOP);
        int inset=Ui.dp(activity,6);
        tabs.setPadding(inset,inset,inset,inset);
        search=new TextView(activity);
        search.setText(R.string.nav_tab_search);
        search.setTextColor(palette.accent);
        search.setTextSize(12);
        search.setGravity(Gravity.CENTER);
        search.setContentDescription(activity.getString(R.string.nav_tab_search_desc));
        search.setTooltipText(search.getText()+"  Ctrl+K");
        var icon=new ToolbarIcons.Icon("search",palette.accent);
        int size=Ui.dp(activity,20);
        icon.setBounds(0,0,size,size);
        search.setCompoundDrawablesRelative(null,icon,null,null);
        search.setCompoundDrawablePadding(Ui.dp(activity,3));
        search.setOnClickListener(v->openSearch.run());
        search.setFocusable(true);
        tabs.addView(search,0);
        mark(search,false);
        for(int i=0;i<tabs.getChildCount();i++){
            var params=new LinearLayout.LayoutParams(-1,Ui.dp(activity,config.fontScale>1.15f?60:54));
            params.bottomMargin=Ui.dp(activity,6);
            tabs.getChildAt(i).setLayoutParams(params);
        }
    }

    void mark(View tab,boolean active){
        int r=Ui.dp(tab.getContext(),4);
        int fill=active?palette.soft:Color.TRANSPARENT;
        GradientDrawable background=Ui.roundRect(fill,r);
        tab.setBackground(ActionStyle.feedback(background,fill,palette.accent,r));
    }

    void enabled(boolean enabled){if(search!=null)search.setEnabled(enabled);}

    void present(boolean visible){
        if(!rail)return;
        container.setVisibility(visible?View.VISIBLE:View.GONE);
        var lp=(FrameLayout.LayoutParams)content.getLayoutParams();
        int start=visible?width:0;
        if(lp.getMarginStart()!=start){
            lp.setMarginStart(start);
            content.setLayoutParams(lp);
        }
    }
}
