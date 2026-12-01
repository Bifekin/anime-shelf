package com.animeshelf.app;

import android.app.*;
import android.graphics.Typeface;
import android.util.TypedValue;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.function.*;

/** Dialog actions share the gallery's native text-button colors and touch targets. */
final class AssistDialogs {
    static Button button(Activity activity,String label){
        Button button=new Button(activity,null,android.R.attr.buttonBarButtonStyle);
        button.setText(label);button.setAllCaps(false);button.setTextColor(activity.getColor(R.color.dialog_action));
        button.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));button.setSingleLine(true);
        button.setMinWidth(0);button.setMinimumWidth(0);button.setMinHeight(Ui.dp(activity,52));button.setMinimumHeight(Ui.dp(activity,52));
        button.setPadding(Ui.dp(activity,6),0,Ui.dp(activity,6),0);
        button.setAutoSizeTextTypeUniformWithConfiguration(12,14,1,TypedValue.COMPLEX_UNIT_SP);
        return button;
    }
    static void fit(Activity activity,AlertDialog dialog,View scrolling,int contentHeight,float maximum){
        if(dialog.getWindow()==null)return;
        int width=Ui.dp(activity,Math.min(activity.getResources().getConfiguration().screenWidthDp-24,640));
        int cap=Ui.dp(activity,Math.round(activity.getResources().getConfiguration().screenHeightDp*maximum));
        LinearLayout.LayoutParams area=(LinearLayout.LayoutParams)scrolling.getLayoutParams();area.height=Math.min(contentHeight,cap);area.weight=0;scrolling.setLayoutParams(area);
        dialog.getWindow().setLayout(width,ViewGroup.LayoutParams.WRAP_CONTENT);
        View decor=dialog.getWindow().getDecorView();decor.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED));
        int natural=decor.getMeasuredHeight();
        if(natural>=cap){area.height=0;area.weight=1;scrolling.setLayoutParams(area);}
        dialog.getWindow().setLayout(width,Math.min(cap,Math.max(Ui.dp(activity,180),natural)));
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
    }
    static void fitList(Activity activity,AlertDialog dialog,ListView list,float maximum){
        int width=Ui.dp(activity,Math.min(activity.getResources().getConfiguration().screenWidthDp-72,592));
        int cap=Ui.dp(activity,Math.round(activity.getResources().getConfiguration().screenHeightDp*maximum)),height=0;
        ListAdapter adapter=list.getAdapter();View recycled=null;
        if(adapter!=null)for(int n=0;n<adapter.getCount()&&height<cap;n++){
            recycled=adapter.getView(n,recycled,list);recycled.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED));height+=recycled.getMeasuredHeight()+list.getDividerHeight();
        }
        fit(activity,dialog,list,Math.max(Ui.dp(activity,48),height),maximum);
    }
    static final class Navigator {
        private final List<AlertDialog> pages=new ArrayList<>();
        private boolean active=true;
        boolean active(){return active;}
        void back(){if(!pages.isEmpty())pages.get(pages.size()-1).dismiss();}
        void close(){
            active=false;
            List<AlertDialog> old=new ArrayList<>(pages);
            pages.clear();
            for(AlertDialog page:old)page.dismiss();
        }
        void push(AlertDialog dialog){
            if(!active)return;
            if(!pages.isEmpty())pages.get(pages.size()-1).hide();
            pages.add(dialog);dialog.setOnDismissListener(d->{
                if(!pages.remove(dialog))return;
                if(pages.isEmpty())active=false;else pages.get(pages.size()-1).show();
            });dialog.show();
        }
        void root(AlertDialog dialog){
            if(!active)return;
            List<AlertDialog> old=new ArrayList<>(pages);pages.clear();for(AlertDialog page:old)page.dismiss();push(dialog);
        }
    }
    static void input(Activity activity,Navigator nav,String title,String initial,BiConsumer<AlertDialog,String> saved){
        LinearLayout body=TagUi.column(activity);body.setPadding(Ui.dp(activity,20),0,Ui.dp(activity,20),Ui.dp(activity,8));
        EditText input=TagUi.field(activity,"标签名称");input.setText(initial);body.addView(input);
        AlertDialog dialog=new AlertDialog.Builder(activity).setTitle(title).setView(body).setNegativeButton("取消",null).setPositiveButton("保存",null).create();
        nav.push(dialog);dialog.getButton(-1).setOnClickListener(v->{String name=input.getText().toString().trim();if(name.isEmpty()){input.setError("请输入标签名称");return;}saved.accept(dialog,name);});
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
    }
    static <T> AlertDialog search(Activity activity,Navigator nav,String title,String hint,List<T> values,Function<T,String> name,Consumer<T> picked){
        if(!nav.active())return null;
        LinearLayout body=TagUi.column(activity);body.setPadding(Ui.dp(activity,16),0,Ui.dp(activity,16),Ui.dp(activity,4));
        if(hint!=null&&!hint.isEmpty()){TextView note=Ui.muted(activity,hint);note.setPadding(0,0,0,Ui.dp(activity,8));body.addView(note);}
        EditText query=TagUi.field(activity,"搜索");body.addView(query);
        ListView list=new ListView(activity);body.addView(list,new LinearLayout.LayoutParams(-1,0,1));
        AlertDialog dialog=new AlertDialog.Builder(activity).setTitle(title).setView(body).setNegativeButton("取消",null).create();
        List<T> visible=new ArrayList<>();java.util.concurrent.atomic.AtomicInteger generation=new java.util.concurrent.atomic.AtomicInteger();
        Runnable filter=()->{
            String text=query.getText().toString().trim().toLowerCase(Locale.ROOT);int request=generation.incrementAndGet();
            Runnable collect=()->{
                List<T> found=new ArrayList<>();List<String> labels=new ArrayList<>();
                for(T value:values){if(request!=generation.get())return;String label=name.apply(value);if(label.toLowerCase(Locale.ROOT).contains(text)){found.add(value);labels.add(label);if(found.size()>=160)break;}}
                activity.runOnUiThread(()->{if(dialog.isShowing()&&request==generation.get()){visible.clear();visible.addAll(found);list.setAdapter(new ArrayAdapter<>(activity,android.R.layout.simple_list_item_1,labels));fitList(activity,dialog,list,.78f);}});
            };
            if(values.size()>1500&&!text.isEmpty()){visible.clear();list.setAdapter(null);TaskUi.worker.execute(collect);}else collect.run();
        };
        query.addTextChangedListener(new android.text.TextWatcher(){public void beforeTextChanged(CharSequence s,int st,int c,int a){}public void onTextChanged(CharSequence s,int st,int b,int c){filter.run();}public void afterTextChanged(android.text.Editable e){}});
        list.setOnItemClickListener((p,v,pos,id)->picked.accept(visible.get(pos)));
        nav.push(dialog);filter.run();return dialog;
    }
}
