package com.animeshelf.app;

import android.app.Activity;
import android.graphics.Color;
import android.view.*;
import android.widget.*;

/** Keeps the selected group separate from the inline tag filter, even on narrow phones. */
final class TagHeader {
    final Activity activity;final TagBrowser browser;final TextView title;final LinearLayout row;final View spacer;final ImageButton selectionMenu;
    final int[] ids={R.id.btnNavigation,R.id.btnSearch,R.id.btnSort,R.id.btnView,R.id.topBadge};
    final int[] widths=new int[ids.length];boolean detached;
    TagHeader(Activity a,TagBrowser browser,TextView title){
        this.activity=a;this.browser=browser;this.title=title;row=(LinearLayout)title.getParent();
        int index=row.indexOfChild(title)+1;row.addView(browser.groupButton,index++,new LinearLayout.LayoutParams(-2,Ui.dp(a,48)));
        row.addView(browser.search,index++,new LinearLayout.LayoutParams(0,Ui.dp(a,40),1));
        spacer=new View(a);row.addView(spacer,index,new LinearLayout.LayoutParams(0,1,1));
        selectionMenu=ToolbarIcons.button(a,"more","标签多选操作",browser::selectedMenu);selectionMenu.setImageDrawable(new ToolbarIcons.Icon("more",Color.WHITE));selectionMenu.setId(R.id.btnTagSelectionMenu);row.addView(selectionMenu);
        for(int i=0;i<ids.length;i++)widths[i]=a.findViewById(ids[i]).getLayoutParams().width;
        render();
    }
    static String shortName(String full){int count=full.codePointCount(0,full.length());return full.substring(0,full.offsetByCodePoints(0,Math.min(8,count)));}
    void render(){
        if(detached)return;boolean selecting=browser.isSelecting(),filter=browser.searchExpanded&&!selecting;
        title.setTextSize(selecting?18:16);title.setMaxWidth(selecting?Integer.MAX_VALUE:Ui.dp(activity,48));title.setLayoutParams(new LinearLayout.LayoutParams(selecting?0:-2,-2,selecting?1:0));title.setVisibility(filter?View.GONE:View.VISIBLE);
        if(!selecting)title.setText("标签组");
        String full=TagGroupUi.label(activity,browser.group);browser.groupButton.setText((filter?"":" · ")+shortName(full));browser.groupButton.setContentDescription("选择标签组："+full);
        int screen=activity.getResources().getConfiguration().screenWidthDp;boolean compact=filter||screen<360;int controls=compact?200:232;
        browser.groupButton.setMaxWidth(Ui.dp(activity,Math.max(48,Math.min(144,screen-controls-48))));browser.groupButton.setVisibility(selecting&&!filter?View.GONE:View.VISIBLE);
        browser.search.setVisibility(filter?View.VISIBLE:View.GONE);spacer.setVisibility(filter||selecting?View.GONE:View.VISIBLE);
        selectionMenu.setVisibility(selecting?View.VISIBLE:View.GONE);for(int id:new int[]{R.id.btnSearch,R.id.btnSort,R.id.btnView,R.id.topBadge})activity.findViewById(id).setVisibility(selecting?View.GONE:View.VISIBLE);
        ImageButton button=activity.findViewById(R.id.btnSearch);button.setImageDrawable(new ToolbarIcons.Icon(browser.searchExpanded?"close":"filter",Color.WHITE));button.setContentDescription(browser.searchExpanded?"关闭标签筛选":"筛选标签");
        for(int i=0;i<ids.length;i++){View v=activity.findViewById(ids[i]);ViewGroup.LayoutParams p=v.getLayoutParams();p.width=filter||activity.getResources().getConfiguration().screenWidthDp<360?Ui.dp(activity,40):widths[i];v.setLayoutParams(p);}
    }
    void detach(){
        if(detached)return;detached=true;row.removeView(browser.groupButton);row.removeView(browser.search);row.removeView(spacer);row.removeView(selectionMenu);
        title.setVisibility(View.VISIBLE);title.setTextSize(18);title.setMaxWidth(Integer.MAX_VALUE);title.setLayoutParams(new LinearLayout.LayoutParams(0,-2,1));
        for(int i=0;i<ids.length;i++){View v=activity.findViewById(ids[i]);ViewGroup.LayoutParams p=v.getLayoutParams();p.width=widths[i];v.setLayoutParams(p);}
    }
}
