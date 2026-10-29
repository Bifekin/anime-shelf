package com.animeshelf.app;
import android.app.Activity;
import android.content.SharedPreferences;
import android.graphics.Paint;
import android.graphics.drawable.ColorDrawable;
import android.view.*;
import android.widget.*;

/** Compact anchored sorting panel; changes apply immediately. */
final class FolderSort {
    static PopupWindow show(Activity a,View anchor,Runnable changed){
        return show(a,anchor,"folder",new String[]{"name","modified","count"},new String[]{"名称","修改日期","媒体文件数量"},changed);
    }
    static PopupWindow show(Activity a,View anchor,String category,String[] keys,String[] labels,Runnable changed){
        SharedPreferences prefs=a.getSharedPreferences("display",0);LinearLayout body=TagUi.column(a);body.setPadding(Ui.dp(a,8),Ui.dp(a,4),Ui.dp(a,8),Ui.dp(a,6));
        PopupWindow popup=new PopupWindow(body,Ui.dp(a,184),-2,true);popup.setBackgroundDrawable(new ColorDrawable(a.getColor(R.color.surface2)));popup.setOutsideTouchable(true);popup.setElevation(Ui.dp(a,8));
        RadioGroup fields=new RadioGroup(a);body.addView(fields);RadioButton[] buttons=new RadioButton[keys.length];
        Runnable render=()->{for(int i=0;i<keys.length;i++){boolean selected=keys[i].equals(prefs.getString(category+"Sort","name"));buttons[i].setChecked(selected);buttons[i].setPaintFlags(selected?buttons[i].getPaintFlags()|Paint.UNDERLINE_TEXT_FLAG:buttons[i].getPaintFlags()&~Paint.UNDERLINE_TEXT_FLAG);}};
        for(int i=0;i<keys.length;i++){final int index=i;RadioButton button=new RadioButton(a);buttons[i]=button;button.setText(labels[i]);button.setTextSize(14);button.setTextColor(a.getColor(R.color.text));fields.addView(button,new RadioGroup.LayoutParams(-1,Ui.dp(a,44)));button.setOnClickListener(v->{prefs.edit().putString(category+"Sort",keys[index]).apply();render.run();changed.run();});}render.run();
        LinearLayout directions=new LinearLayout(a);body.addView(directions);boolean asc=prefs.getBoolean(category+"Ascending",true);for(int i=0;i<2;i++){boolean ascending=i==0;Button button=Ui.button(a,ascending?"升序":"降序");if(asc==ascending)button.setPaintFlags(button.getPaintFlags()|Paint.UNDERLINE_TEXT_FLAG);directions.addView(button,new LinearLayout.LayoutParams(0,Ui.dp(a,44),1));button.setOnClickListener(v->{prefs.edit().putBoolean(category+"Ascending",ascending).apply();changed.run();popup.dismiss();});}
        popup.showAsDropDown(anchor,0,0,Gravity.END);return popup;
    }
}
