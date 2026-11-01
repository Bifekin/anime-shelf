package com.animeshelf.app;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.*;
import java.util.function.Consumer;

/** Shared controls for actual media results, independent of their category. */
final class MediaBrowseUi {
    final Activity activity;
    final TextView title;
    final ImageButton button;
    final EditText input;
    private boolean expanded, selecting;

    MediaBrowseUi(Activity a, TextView title, ImageButton button, String value, boolean expanded, Consumer<String> changed) {
        this.activity=a;this.title=title;this.button=button;this.expanded=expanded;
        input=new EditText(a);input.setId(R.id.mediaFilenameFilter);input.setSingleLine(true);
        input.setTextSize(14);input.setTextColor(Color.WHITE);input.setHintTextColor(0xffdce2ff);
        input.setHint("筛选文件名");input.setContentDescription("按文件名实时筛选");
        input.setPadding(Ui.dp(a,4),0,Ui.dp(a,4),0);input.setMinimumWidth(0);
        input.setBackgroundTintList(android.content.res.ColorStateList.valueOf(0xffdce2ff));
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
        input.setText(value);
        LinearLayout row=(LinearLayout)title.getParent();row.addView(input,row.indexOfChild(title)+1,new LinearLayout.LayoutParams(0,Ui.dp(a,40),1));
        input.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int start,int count,int after){}
            public void onTextChanged(CharSequence s,int start,int before,int count){changed.accept(s.toString());}
            public void afterTextChanged(Editable text){}
        });
        input.setOnEditorActionListener((v,action,event)->{hideKeyboard();input.clearFocus();return true;});
        button.setOnClickListener(v->toggle());render();
    }

    boolean expanded(){return expanded;}
    void toggle(){
        if(selecting)return;
        expanded=!expanded;
        if(!expanded){hideKeyboard();input.setText("");input.clearFocus();}
        render();
        if(expanded){input.requestFocus();input.post(()->{if(expanded&&!selecting&&!activity.isFinishing())keyboard().showSoftInput(input,InputMethodManager.SHOW_IMPLICIT);});}
    }
    void selecting(boolean value){if(value&&!selecting){hideKeyboard();input.clearFocus();}selecting=value;render();}
    private InputMethodManager keyboard(){return (InputMethodManager)activity.getSystemService(Context.INPUT_METHOD_SERVICE);}
    private void hideKeyboard(){keyboard().hideSoftInputFromWindow(input.getWindowToken(),0);}
    private void render(){
        title.setVisibility(expanded&&!selecting?View.GONE:View.VISIBLE);
        input.setVisibility(expanded&&!selecting?View.VISIBLE:View.GONE);
        button.setVisibility(selecting?View.GONE:View.VISIBLE);
        button.setImageDrawable(new ToolbarIcons.Icon(expanded?"close":"filter",Color.WHITE));
        button.setContentDescription(expanded?"关闭文件名筛选":"筛选文件名");button.setTooltipText(button.getContentDescription());
    }
    void close(){hideKeyboard();title.setVisibility(View.VISIBLE);((ViewGroup)input.getParent()).removeView(input);}

    static void saveAction(Activity a,boolean visible){
        ImageButton save=a.findViewById(R.id.btnSaveMetadata);
        if(save==null&&visible){save=ToolbarIcons.button(a,"save","保存全部元数据",()->MetadataSave.confirm(a));save.setId(R.id.btnSaveMetadata);save.setImageDrawable(new ToolbarIcons.Icon("save",Color.WHITE));View sort=a.findViewById(R.id.btnSort);LinearLayout bar=(LinearLayout)sort.getParent();bar.addView(save,bar.indexOfChild(sort));}
        if(save!=null)save.setVisibility(visible?View.VISIBLE:View.GONE);
    }
    static PopupMenu menu(Activity a,View anchor,LibraryQuery query,Runnable presentation,Runnable customOrder){
        return menu(a,anchor,query,presentation,customOrder,null);
    }
    static PopupMenu menu(Activity a,View anchor,LibraryQuery query,Runnable presentation,Runnable customOrder,Consumer<PopupMenu> customize){
        PopupMenu popup=new PopupMenu(a,anchor);
        android.view.SubMenu views=popup.getMenu().addSubMenu(0,0,0,"更改视图");
        String[] labels={"网格视图","大缩略图","紧凑网格"};int[] columns={3,2,5};
        int current=a.getSharedPreferences("display",0).getInt("columns",3);
        for(int i=0;i<labels.length;i++)views.add(1,10+i,i,labels[i]).setCheckable(true).setChecked(current==columns[i]);
        popup.getMenu().add(0,1,1,"切换文件名可见");
        popup.getMenu().add(0,2,2,"设置自定义排序");
        if("pending".equals(query.filter)){
            popup.getMenu().add(0,5,5,"元数据保存状态");
        }
        popup.getMenu().add(0,6,6,"保存为智能相册").setEnabled(SmartSource.supported(query));
        popup.setOnMenuItemClickListener(item->{
            int n=item.getItemId();
            if(n>=10&&n<=12){a.getSharedPreferences("display",0).edit().putInt("columns",columns[n-10]).apply();presentation.run();}
            else if(n==1){boolean visible=a.getSharedPreferences("display",0).getBoolean("showFilenames",false);a.getSharedPreferences("display",0).edit().putBoolean("showFilenames",!visible).apply();presentation.run();}
            else if(n==2)customOrder.run();
            else if(n==5)a.startActivity(new android.content.Intent(a,MetadataStatusActivity.class));
            else if(n==6)a.startActivity(new android.content.Intent(a,SmartAlbumActivity.class).putExtra("sourceQuery",query.json()));
            return n!=0;
        });if(customize!=null)customize.accept(popup);popup.show();return popup;
    }
}
