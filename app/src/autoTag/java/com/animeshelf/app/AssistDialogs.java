package com.animeshelf.app;

import android.app.*;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.function.*;

/** Dialog actions share the gallery's native text-button colors and touch targets. */
final class AssistDialogs {
    static Button button(Activity activity,String label){
        return Ui.dialogActionButton(activity,label);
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
        if(adapter!=null){
            int total=adapter.getCount();
            int sample=Math.min(total,12);
            for(int n=0;n<sample&&height<cap;n++){
                recycled=adapter.getView(n,recycled,list);
                recycled.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED));
                height+=recycled.getMeasuredHeight()+list.getDividerHeight();
            }
            if(total>sample&&sample>0&&height<cap){
                int avg=Math.max(1,height/sample);
                height=Math.min(cap,avg*total);
            }
        }
        fit(activity,dialog,list,Math.max(Ui.dp(activity,48),height),maximum);
    }
    static final class Navigator {
        private final List<AlertDialog> pages=new ArrayList<>();
        private boolean active=true;
        Runnable closed;
        boolean active(){return active;}
        boolean top(AlertDialog dialog){
            return active&&!pages.isEmpty()&&pages.get(pages.size()-1)==dialog&&dialog.isShowing();
        }
        void back(){if(!pages.isEmpty())pages.get(pages.size()-1).dismiss();}
        void close(){
            active=false;
            List<AlertDialog> old=new ArrayList<>(pages);
            pages.clear();
            for(AlertDialog page:old)page.dismiss();
            if(closed!=null)closed.run();
        }
        void push(AlertDialog dialog){
            if(!active)return;
            if(!pages.isEmpty())pages.get(pages.size()-1).hide();
            pages.add(dialog);dialog.setOnDismissListener(d->{
                if(!pages.remove(dialog))return;
                if(pages.isEmpty()){active=false;if(closed!=null)closed.run();}else pages.get(pages.size()-1).show();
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
        AlertDialog dialog=new GalleryDialogBuilder(activity).setTitle(title).setView(body).setNegativeButton("取消",null).setPositiveButton("保存",null).create();
        nav.push(dialog);dialog.getButton(-1).setOnClickListener(v->{String name=input.getText().toString().trim();if(name.isEmpty()){input.setError("请输入标签名称");return;}saved.accept(dialog,name);});
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
    }

    private static final class SearchListAdapter extends BaseAdapter {
        private final LayoutInflater inflater;
        private List<String> items=Collections.emptyList();
        SearchListAdapter(Activity activity){inflater=LayoutInflater.from(activity);}
        void submit(List<String> labels){items=labels;notifyDataSetChanged();}
        @Override public int getCount(){return items.size();}
        @Override public String getItem(int position){return items.get(position);}
        @Override public long getItemId(int position){return position;}
        @Override public View getView(int position,View convertView,ViewGroup parent){
            TextView tv=(TextView)(convertView!=null?convertView:inflater.inflate(android.R.layout.simple_list_item_1,parent,false));
            tv.setText(items.get(position));
            return tv;
        }
    }

    static <T> AlertDialog search(Activity activity,Navigator nav,String title,String hint,List<T> values,Function<T,String> name,Consumer<T> picked){
        return search(activity,nav,title,hint,()->values,name,picked,null,null);
    }

    /** The optional header can switch scopes. Each search reads a single stable list snapshot. */
    static <T> AlertDialog search(Activity activity,Navigator nav,String title,String hint,Supplier<List<T>> scope,
                                  Function<T,String> name,Consumer<T> picked,Function<Runnable,View> header,
                                  BiPredicate<T,String> matchesAlias){
        if(!nav.active())return null;
        LinearLayout body=TagUi.column(activity);body.setPadding(Ui.dp(activity,16),0,Ui.dp(activity,16),Ui.dp(activity,4));
        if(hint!=null&&!hint.isEmpty()){TextView note=Ui.muted(activity,hint);note.setPadding(0,0,0,Ui.dp(activity,8));body.addView(note);}
        EditText query=TagUi.field(activity,"搜索");body.addView(query);
        TextView countLabel=Ui.muted(activity,"");
        countLabel.setPadding(Ui.dp(activity,4),Ui.dp(activity,2),Ui.dp(activity,4),Ui.dp(activity,4));
        body.addView(countLabel);
        ListView list=new ListView(activity);
        list.setFastScrollEnabled(true);
        SearchListAdapter adapter=new SearchListAdapter(activity);
        list.setAdapter(adapter);
        body.addView(list,new LinearLayout.LayoutParams(-1,0,1));
        AlertDialog dialog=new GalleryDialogBuilder(activity).setTitle(title).setView(body).setNegativeButton(header==null?"取消":"关闭",null).create();
        List<T> visible=new ArrayList<>();java.util.concurrent.atomic.AtomicInteger generation=new java.util.concurrent.atomic.AtomicInteger();
        Runnable filter=()->{
            List<T> values=scope.get();
            String text=query.getText().toString().trim().toLowerCase(Locale.ROOT);int request=generation.incrementAndGet();
            Runnable collect=()->{
                List<T> exact=new ArrayList<>(),prefix=new ArrayList<>(),partial=new ArrayList<>();
                List<String> exactLbl=new ArrayList<>(),prefixLbl=new ArrayList<>(),partialLbl=new ArrayList<>();
                for(T value:values){
                    if(request!=generation.get())return;
                    String label=name.apply(value);
                    String lower=label.toLowerCase(Locale.ROOT);
                    if(text.isEmpty()){
                        partial.add(value);partialLbl.add(label);
                    }else if(lower.equals(text)){
                        exact.add(value);exactLbl.add(label);
                    }else if(lower.startsWith(text)){
                        prefix.add(value);prefixLbl.add(label);
                    }else if(lower.contains(text)||matchesAlias!=null&&matchesAlias.test(value,text)){
                        partial.add(value);partialLbl.add(label);
                    }
                }
                List<T> found=new ArrayList<>(exact.size()+prefix.size()+partial.size());
                List<String> labels=new ArrayList<>(found.size());
                found.addAll(exact);labels.addAll(exactLbl);
                found.addAll(prefix);labels.addAll(prefixLbl);
                found.addAll(partial);labels.addAll(partialLbl);
                activity.runOnUiThread(()->{
                    if(dialog.isShowing()&&request==generation.get()){
                        visible.clear();visible.addAll(found);
                        adapter.submit(labels);
                        countLabel.setText(text.isEmpty()?(header==null?"共 "+found.size()+" 项（可滑动或搜索）":
                                found.isEmpty()?"暂无记录":"共 "+found.size()+" 项 · 点按查看图片"):"匹配 "+found.size()+" / "+values.size()+" 项");
                        fitList(activity,dialog,list,.78f);
                    }
                });
            };
            if(values.size()>300||matchesAlias!=null&&!text.isEmpty()){
                visible.clear();
                adapter.submit(Collections.emptyList());
                countLabel.setText("正在筛选…");
                TaskUi.worker.execute(collect);
            }else collect.run();
        };
        if(header!=null)body.addView(header.apply(()->{list.setSelection(0);filter.run();}),0);
        query.addTextChangedListener(new android.text.TextWatcher(){public void beforeTextChanged(CharSequence s,int st,int c,int a){}public void onTextChanged(CharSequence s,int st,int b,int c){filter.run();}public void afterTextChanged(android.text.Editable e){}});
        list.setOnItemClickListener((p,v,pos,id)->{if(pos>=0&&pos<visible.size())picked.accept(visible.get(pos));});
        nav.push(dialog);filter.run();return dialog;
    }
}
