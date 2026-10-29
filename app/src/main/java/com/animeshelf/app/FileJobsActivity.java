package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.os.*;
import android.widget.*;
import java.util.*;

public final class FileJobsActivity extends BaseGalleryActivity {
    final Handler handler=new Handler(Looper.getMainLooper());LinearLayout body;String selected,rendered="",renderedSelection;
    boolean incomplete;int page;
    final Runnable poll=new Runnable(){public void run(){render();handler.postDelayed(this,1000);}};
    static void open(Activity a,String id,boolean start){a.startActivity(new Intent(a,FileJobsActivity.class).putExtra("task",id));if(start)FileJobService.start(a,id);}
    @Override public void onCreate(Bundle saved){Ui.prepare(this);super.onCreate(saved);selected=saved==null?getIntent().getStringExtra("task"):saved.getString("task");LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setFitsSystemWindows(true);root.setBackgroundColor(getColor(R.color.ink));root.addView(Ui.toolbar(this,"文件任务",null,null));ScrollView scroll=new ScrollView(this);body=new LinearLayout(this);body.setOrientation(LinearLayout.VERTICAL);body.setPadding(24,16,24,24);scroll.addView(body);root.addView(scroll);setContentView(root);Ui.blueChrome(this,root);}
    @Override protected void onResume(){super.onResume();handler.post(poll);}
    @Override protected void onRestoreInstanceState(Bundle saved){super.onRestoreInstanceState(saved);incomplete=saved.getBoolean("incomplete");page=Math.max(0,saved.getInt("page"));rendered="";}
    @Override protected void onPause(){handler.removeCallbacks(poll);super.onPause();}
    @Override protected void onSaveInstanceState(Bundle out){out.putString("task",selected);out.putBoolean("incomplete",incomplete);out.putInt("page",page);super.onSaveInstanceState(out);}
    static String status(String s){switch(s){case "RUNNING":return "处理中／中断后可继续";case "COMPLETE":return "完成";case "PARTIAL":return "部分未完成";case "PAUSED":return "已停止";case "LIBRARY_CHANGED":return "图库已更换，旧任务停用";default:return "等待处理";}}
    void render(){
        FileJobs store=FileJobs.get(this);List<FileJobs.Summary> tasks=store.list();List<FileJobs.Item> details=selected==null?Collections.emptyList():store.items(selected,incomplete,page*200,201);StringBuilder stamp=new StringBuilder(String.valueOf(selected)).append(page).append(incomplete);
        for(FileJobs.Summary s:tasks)stamp.append(s.id).append(s.status).append(s.done).append('/').append(s.failed);
        for(FileJobs.Item i:details)stamp.append(i.id).append(i.status).append(i.error);stamp.append(selected!=null&&store.running(selected));
        if(rendered.equals(stamp.toString()))return;rendered=stamp.toString();String viewKey=selected+"/"+page+"/"+incomplete;ScrollView scroll=(ScrollView)body.getParent();int offset=Objects.equals(viewKey,renderedSelection)?scroll.getScrollY():0;renderedSelection=viewKey;body.removeAllViews();body.post(()->scroll.scrollTo(0,offset));
        if(selected==null){if(tasks.isEmpty())body.addView(Ui.muted(this,"还没有文件任务"));for(FileJobs.Summary task:tasks){Button b=Ui.button(this,FileJobs.label(task.operation)+" · "+task.done+" / "+task.total+" · "+status(task.status));body.addView(b);b.setOnClickListener(v->{selected=task.id;page=0;render();});}return;}
        FileJobs.Summary task=null;for(FileJobs.Summary s:tasks)if(selected.equals(s.id)){task=s;break;}if(task==null){selected=null;return;}
        body.addView(Ui.muted(this,FileJobs.label(task.operation)+"\n任务 "+task.id+"\n"+status(task.status)+"\n已完成 "+task.done+" / "+task.total+"，失败 "+task.failed));
        String id=task.id;if(store.running(id)){Button stop=Ui.button(this,"安全停止");body.addView(stop);stop.setOnClickListener(v->{store.cancel(id);stop.setEnabled(false);});}
        else if(!"COMPLETE".equals(task.status)&&!"LIBRARY_CHANGED".equals(task.status)){Button retry=Ui.button(this,"继续未完成项（跳过已完成）");body.addView(retry);retry.setOnClickListener(v->{FileJobService.start(this,id);retry.setEnabled(false);});}
        Button back=Ui.button(this,"全部任务");body.addView(back);back.setOnClickListener(v->{selected=null;render();});
        Button filter=Ui.button(this,incomplete?"显示全部项目":"只看未完成项目");body.addView(filter);filter.setOnClickListener(v->{incomplete=!incomplete;page=0;render();});
        LinearLayout navigation=new LinearLayout(this);Button previous=Ui.button(this,"上一页"),next=Ui.button(this,"下一页");navigation.addView(previous);navigation.addView(next);body.addView(navigation);previous.setEnabled(page>0);next.setEnabled(details.size()>200);previous.setOnClickListener(v->{page--;render();});next.setOnClickListener(v->{page++;render();});
        int shown=0;for(FileJobs.Item item:details){if(shown++>=200)break;body.addView(Ui.muted(this,item.name+(item.target!=null&&!item.target.equals(item.name)?" → "+item.target:"")+"\n"+("DONE".equals(item.status)?"完成":"FAILED".equals(item.status)?"未完成："+item.error:"RUNNING".equals(item.status)?"正在处理／待核对":"等待处理")));}
    }
}
