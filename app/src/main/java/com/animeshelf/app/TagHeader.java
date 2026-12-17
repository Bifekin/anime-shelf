package com.animeshelf.app;

import android.app.Activity;
import android.graphics.Color;
import android.view.*;
import android.widget.*;

/** Keeps the selected group separate from the inline tag filter, even on narrow phones. */
final class TagHeader {
    final Activity activity;final TagBrowser browser;final TextView title;final LinearLayout row;final View spacer;final ImageButton selectionMenu;
    boolean detached;
    TagHeader(Activity a,TagBrowser browser,TextView title){
        this.activity=a;this.browser=browser;this.title=title;row=(LinearLayout)title.getParent();
        int index=row.indexOfChild(title)+1;row.addView(browser.groupButton,index++,new LinearLayout.LayoutParams(-2,Ui.dp(a,48)));
        row.addView(browser.search,index++,new LinearLayout.LayoutParams(0,Ui.dp(a,40),1));
        spacer=new View(a);row.addView(spacer,index,new LinearLayout.LayoutParams(0,1,1));
        selectionMenu=ToolbarIcons.button(a,"more","标签多选操作",browser::selectedMenu);selectionMenu.setImageDrawable(new ToolbarIcons.Icon("more",Color.WHITE));selectionMenu.setId(R.id.btnTagSelectionMenu);row.addView(selectionMenu);
        render();
    }
    void render(){
        if(detached)return;boolean selecting=browser.isSelecting(),filter=browser.searchExpanded&&!selecting;
        title.setVisibility(selecting?View.VISIBLE:View.GONE);
        if(selecting){
            SelectionUi.bindCountButton(title,browser.adapter.selected.size(),browser.selectionTotal(),"个标签",()->{
                if(browser.filtering())return;
                if(browser.adapter.selected.size()==browser.selectionTotal()){browser.cancelSelection();}
                else browser.selectVisible();
            });
        }else{
            title.setTextColor(Color.WHITE);
            title.setOnClickListener(null);
            title.setClickable(false);
        }
        String full=browser.groupLabel;browser.groupButton.setText(full);browser.groupButton.setContentDescription("选择标签组："+full);
        int controls=0;
        for(int id:new int[]{R.id.btnNavigation,R.id.btnSearch,R.id.btnSort,R.id.topBadge})
            controls+=activity.findViewById(id).getLayoutParams().width;
        int width=Ui.dp(activity,activity.getResources().getConfiguration().screenWidthDp);
        browser.groupButton.setMaxWidth(Math.max(0,width-controls));
        browser.groupButton.setVisibility(selecting||filter?View.GONE:View.VISIBLE);
        browser.search.setVisibility(filter?View.VISIBLE:View.GONE);spacer.setVisibility(filter||selecting?View.GONE:View.VISIBLE);
        selectionMenu.setVisibility(selecting?View.VISIBLE:View.GONE);for(int id:new int[]{R.id.btnSearch,R.id.btnSort,R.id.topBadge})activity.findViewById(id).setVisibility(selecting?View.GONE:View.VISIBLE);
        activity.findViewById(R.id.btnView).setVisibility(View.GONE);
        ImageButton button=activity.findViewById(R.id.btnSearch);ToolbarIcons.searchAction(button,browser.searchExpanded,browser.search.getHint().toString());
    }
    void detach(){
        if(detached)return;detached=true;row.removeView(browser.groupButton);row.removeView(browser.search);row.removeView(spacer);row.removeView(selectionMenu);
        title.setOnClickListener(null);title.setVisibility(View.VISIBLE);
    }
}
