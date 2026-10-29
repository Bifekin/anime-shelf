package com.animeshelf.app;
import android.app.Activity;
import android.graphics.Color;
import android.text.*;
import android.view.*;
import android.view.inputmethod.InputMethodManager;
import android.widget.*;

/** Inline folder filtering with removable toolbar views. */
final class FolderHeader {
    final Activity activity;final FolderBrowser browser;final TextView title;final EditText input;final LinearLayout row;
    final int[] ids={R.id.btnNavigation,R.id.btnSearch,R.id.btnSort,R.id.btnView,R.id.topBadge};final int[] widths=new int[5];boolean expanded,detached;
    FolderHeader(Activity a,FolderBrowser browser,TextView title,boolean expanded){
        activity=a;this.browser=browser;this.title=title;this.expanded=expanded;row=(LinearLayout)title.getParent();
        input=new EditText(a);input.setSingleLine(true);input.setTextSize(14);input.setTextColor(Color.WHITE);input.setHintTextColor(0xffdce2ff);input.setHint("筛选文件夹");input.setContentDescription("按文件夹名称或路径实时筛选");input.setMinimumWidth(0);input.setPadding(Ui.dp(a,4),0,Ui.dp(a,4),0);input.setBackgroundTintList(android.content.res.ColorStateList.valueOf(0xffdce2ff));input.setText(browser.text);input.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
        row.addView(input,row.indexOfChild(title)+1,new LinearLayout.LayoutParams(0,Ui.dp(a,40),1));for(int i=0;i<ids.length;i++)widths[i]=a.findViewById(ids[i]).getLayoutParams().width;
        input.addTextChangedListener(new TextWatcher(){public void beforeTextChanged(CharSequence s,int start,int count,int after){}public void afterTextChanged(Editable s){}public void onTextChanged(CharSequence s,int start,int before,int count){browser.text=s.toString();browser.reload();}});
        input.setOnEditorActionListener((v,action,event)->{hideKeyboard();input.clearFocus();return true;});render();
    }
    void toggle(){expanded=!expanded;if(!expanded){hideKeyboard();input.setText("");input.clearFocus();}render();if(expanded){input.requestFocus();input.post(()->{if(!detached&&expanded&&!activity.isFinishing())keyboard().showSoftInput(input,InputMethodManager.SHOW_IMPLICIT);});}}
    InputMethodManager keyboard(){return (InputMethodManager)activity.getSystemService(Activity.INPUT_METHOD_SERVICE);}
    void hideKeyboard(){keyboard().hideSoftInputFromWindow(input.getWindowToken(),0);}
    void render(){title.setTextSize(expanded?16:18);title.setMaxWidth(expanded?Ui.dp(activity,64):Integer.MAX_VALUE);title.setLayoutParams(new LinearLayout.LayoutParams(expanded?-2:0,-2,expanded?0:1));input.setVisibility(expanded?View.VISIBLE:View.GONE);for(int i=0;i<ids.length;i++){View v=activity.findViewById(ids[i]);ViewGroup.LayoutParams p=v.getLayoutParams();p.width=expanded?Ui.dp(activity,40):widths[i];v.setLayoutParams(p);}ImageButton button=activity.findViewById(R.id.btnSearch);button.setImageDrawable(new ToolbarIcons.Icon(expanded?"close":"search",Color.WHITE));button.setContentDescription(expanded?"关闭文件夹筛选":"搜索文件夹");}
    void detach(){if(detached)return;detached=true;hideKeyboard();row.removeView(input);title.setTextSize(18);title.setMaxWidth(Integer.MAX_VALUE);title.setLayoutParams(new LinearLayout.LayoutParams(0,-2,1));for(int i=0;i<ids.length;i++){View v=activity.findViewById(ids[i]);ViewGroup.LayoutParams p=v.getLayoutParams();p.width=widths[i];v.setLayoutParams(p);}}
}
