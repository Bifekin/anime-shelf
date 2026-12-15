package com.animeshelf.app;

import android.app.*;
import android.os.*;
import android.text.*;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.function.Consumer;

/** Searchable media previews with bounded pages. */
final class CoverPicker {
    static final int PAGE_SIZE=60;
    final Activity activity;final LibraryQuery base;final Consumer<Models.MediaItem> selected;
    final Handler handler=new Handler(Looper.getMainLooper());final List<Models.MediaItem> items=new ArrayList<>();
    final EditText search;final GridView grid;final TextView status;final Button previous,next;final BaseAdapter adapter;final AlertDialog dialog;
    int page,generation;boolean closed,loading,hasNext;
    final Runnable searchChanged=()->load(0);
    CoverPicker(Activity a,LibraryQuery query,Consumer<Models.MediaItem> callback){
        activity=a;base=LibraryQuery.parse(query.json());selected=callback;
        LinearLayout body=new LinearLayout(a);body.setOrientation(LinearLayout.VERTICAL);body.setPadding(Ui.dp(a,12),0,Ui.dp(a,12),0);
        search=new EditText(a);search.setHint("搜索文件名或标签");search.setSingleLine(true);search.setTextSize(15);body.addView(search,new LinearLayout.LayoutParams(-1,Ui.dp(a,48)));
        status=Ui.muted(a,"正在加载…");status.setPadding(0,Ui.dp(a,8),0,Ui.dp(a,8));body.addView(status);
        grid=new GridView(a);grid.setNumColumns(a.getResources().getConfiguration().screenWidthDp>=600?5:3);grid.setHorizontalSpacing(Ui.dp(a,3));grid.setVerticalSpacing(Ui.dp(a,3));
        adapter=new BaseAdapter(){public int getCount(){return items.size();}public Models.MediaItem getItem(int n){return items.get(n);}public long getItemId(int n){return items.get(n).id;}public View getView(int n,View old,ViewGroup parent){Models.MediaItem m=getItem(n);
                String detail=m.video?"▶"+(m.duration>0?" "+android.text.format.DateUtils.formatElapsedTime(m.duration/1000):""):m.relativePath;
                return CoverCards.bind(a,old,parent,0,m.name,detail,m.uri);}};
        grid.setAdapter(adapter);int height=Math.max(120,Math.min(360,a.getResources().getConfiguration().screenHeightDp-300));body.addView(grid,new LinearLayout.LayoutParams(-1,Ui.dp(a,height)));
        LinearLayout pages=new LinearLayout(a);pages.setGravity(Gravity.CENTER);previous=Ui.button(a,"上一页");next=Ui.button(a,"下一页");pages.addView(previous,new LinearLayout.LayoutParams(0,Ui.dp(a,48),1));pages.addView(next,new LinearLayout.LayoutParams(0,Ui.dp(a,48),1));body.addView(pages);
        dialog=new GalleryDialogBuilder(a).setTitle("选择缩略图").setView(body).setNegativeButton("取消",null).create();
        dialog.setOnDismissListener(d->{closed=true;generation++;handler.removeCallbacks(searchChanged);});
        previous.setOnClickListener(v->{if(!loading&&page>0)load(page-1);});next.setOnClickListener(v->{if(!loading&&hasNext)load(page+1);});
        grid.setOnItemClickListener((p,v,n,id)->{if(loading||n>=items.size())return;Models.MediaItem m=items.get(n);selected.accept(m);dialog.dismiss();});
        search.addTextChangedListener(new TextWatcher(){public void beforeTextChanged(CharSequence s,int start,int count,int after){}public void afterTextChanged(Editable e){}public void onTextChanged(CharSequence s,int start,int before,int count){generation++;loading=true;grid.setEnabled(false);previous.setEnabled(false);next.setEnabled(false);handler.removeCallbacks(searchChanged);handler.postDelayed(searchChanged,180);}});
    }
    void show(){dialog.show();load(0);}
    void load(int target){
        if(closed)return;int token=++generation;loading=true;grid.setEnabled(false);previous.setEnabled(false);next.setEnabled(false);status.setText("正在加载…");
        LibraryQuery q=LibraryQuery.parse(base.json());q.text=search.getText().toString();
        TaskUi.worker.execute(()->{
            try{List<Models.MediaItem> rows=q.page(AppDatabase.get(activity),target*PAGE_SIZE,PAGE_SIZE+1);activity.runOnUiThread(()->{
                if(closed||token!=generation||activity.isFinishing()||activity.isDestroyed())return;
                page=target;hasNext=rows.size()>PAGE_SIZE;items.clear();items.addAll(rows.subList(0,Math.min(rows.size(),PAGE_SIZE)));adapter.notifyDataSetChanged();grid.setSelection(0);loading=false;grid.setEnabled(true);previous.setEnabled(page>0);next.setEnabled(hasNext);
                status.setText(items.isEmpty()?"没有可用媒体，可更改搜索条件":"第 "+(page+1)+" 页 · 点击媒体设为缩略图");
            });}catch(Exception e){activity.runOnUiThread(()->{if(closed||token!=generation||activity.isFinishing())return;items.clear();adapter.notifyDataSetChanged();loading=false;status.setText("加载失败："+SidecarManager.message(e));previous.setEnabled(target>0);});}
        });
    }
}
