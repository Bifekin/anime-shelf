package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.os.*;
import android.widget.*;
import java.util.*;

public final class FileJobsActivity extends BaseGalleryActivity {
    final Handler handler=new Handler(Looper.getMainLooper());LinearLayout body;TextView title;String selected,rendered="",renderedSelection;
    boolean incomplete,loading,resumed;int page,generation;
    final Runnable poll=new Runnable(){public void run(){render();if(resumed)handler.postDelayed(this,1000);}};
    @Override public void onCreate(Bundle saved){Ui.prepare(this);super.onCreate(saved);selected=saved==null?getIntent().getStringExtra("task"):saved.getString("task");if(saved!=null){incomplete=saved.getBoolean("incomplete");page=Math.max(0,saved.getInt("page"));}
        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setFitsSystemWindows(true);
        LinearLayout bar=SettingsUi.toolbar(this,"文件任务与未完成项目");bar.getChildAt(0).setOnClickListener(v->onBackPressed());title=(TextView)bar.getChildAt(1);root.addView(bar);
        ScrollView scroll=new ScrollView(this);body=new LinearLayout(this);body.setOrientation(LinearLayout.VERTICAL);body.setPadding(0,0,0,Ui.dp(this,20));scroll.addView(body);root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));setContentView(root);Ui.blueChrome(this,root);
    }
    @Override protected void onResume(){super.onResume();resumed=true;handler.post(poll);}
    @Override protected void onPause(){resumed=false;generation++;loading=false;handler.removeCallbacks(poll);super.onPause();}
    @Override public void onBackPressed(){if(selected!=null){selected=null;page=0;render();}else super.onBackPressed();}
    @Override protected void onSaveInstanceState(Bundle out){out.putString("task",selected);out.putBoolean("incomplete",incomplete);out.putInt("page",page);super.onSaveInstanceState(out);}
    static String status(String s){switch(s){case "RUNNING":return "处理中，中断后可继续";case "COMPLETE":return "已完成";case "PARTIAL":return "部分未完成";case "PAUSED":return "已停止";case "LIBRARY_CHANGED":return "图库已更换，旧任务已停用";default:return "等待处理";}}
    void row(String name,String hint,Runnable action){body.addView(SettingsUi.row(this,name,hint,action));SettingsUi.divider(body);}
    void render(){
        if(loading)return;loading=true;int token=++generation;String requested=selected;int requestedPage=page;boolean requestedIncomplete=incomplete;
        TaskUi.worker.execute(()->{try{
            FileJobs store=FileJobs.get(this);List<FileJobs.Summary> tasks=store.list();List<FileJobs.Item> details=requested==null?Collections.emptyList():store.items(requested,requestedIncomplete,requestedPage*200,201);boolean running=requested!=null&&store.running(requested);
            runOnUiThread(()->{if(token!=generation||isFinishing()||isDestroyed())return;loading=false;if(!Objects.equals(requested,selected)||requestedPage!=page||requestedIncomplete!=incomplete){render();return;}display(tasks,details,running);});
        }catch(Exception e){runOnUiThread(()->{if(token==generation){loading=false;Ui.toast(this,"无法读取文件任务："+SidecarManager.message(e));}});}});
    }
    void display(List<FileJobs.Summary> tasks,List<FileJobs.Item> details,boolean running){
        StringBuilder stamp=new StringBuilder(String.valueOf(selected)).append('/').append(page).append(incomplete).append(running);
        for(FileJobs.Summary s:tasks)stamp.append(s.id).append(s.status).append(s.done).append('/').append(s.failed);
        for(FileJobs.Item i:details)stamp.append(i.id).append(i.status).append(i.error);
        if(rendered.equals(stamp.toString()))return;rendered=stamp.toString();String viewKey=selected+"/"+page+"/"+incomplete;ScrollView scroll=(ScrollView)body.getParent();int offset=Objects.equals(viewKey,renderedSelection)?scroll.getScrollY():0;renderedSelection=viewKey;body.removeAllViews();body.post(()->scroll.scrollTo(0,offset));
        if(selected==null){title.setText("文件任务与未完成项目");body.addView(SettingsUi.note(this,"图片与 XMP 一起整理。中断后可继续未完成项目，已完成的文件会自动跳过。"));if(tasks.isEmpty())body.addView(SettingsUi.note(this,"还没有文件任务"));else body.addView(SettingsUi.section(this,"最近任务"));for(FileJobs.Summary task:tasks)row(FileJobs.label(task.operation),status(task.status)+" · 完成 "+task.done+" / "+task.total+(task.failed>0?" · 未完成 "+task.failed:""),()->{selected=task.id;page=0;incomplete=false;render();});return;}
        FileJobs.Summary task=null;for(FileJobs.Summary s:tasks)if(selected.equals(s.id)){task=s;break;}if(task==null){selected=null;rendered="";render();return;}
        title.setText(FileJobs.label(task.operation));body.addView(SettingsUi.section(this,"任务状态"));body.addView(SettingsUi.note(this,status(task.status)+"\n完成 "+task.done+" / "+task.total+" · 未完成 "+task.failed));
        String id=task.id;if(running)row("安全停止","完成当前文件后停止，可稍后继续",()->{FileJobs.get(this).cancel(id);render();});
        else if(!"COMPLETE".equals(task.status)&&!"LIBRARY_CHANGED".equals(task.status))row("继续未完成项目","保留已完成的结果，重试其余文件",()->{FileJobService.start(this,id);render();});
        row(incomplete?"显示全部项目":"只看未完成项目",incomplete?"当前隐藏已完成文件":"当前显示任务中的所有文件",()->{incomplete=!incomplete;page=0;render();});
        body.addView(SettingsUi.section(this,"文件项目 · 第 "+(page+1)+" 页"));if(details.isEmpty())body.addView(SettingsUi.note(this,incomplete?"没有未完成的项目":"没有文件项目"));
        int shown=0;for(FileJobs.Item item:details){if(shown++>=200)break;String state="DONE".equals(item.status)?"已完成":"FAILED".equals(item.status)?"未完成："+item.error:"RUNNING".equals(item.status)?"正在处理，待核对":"等待处理";LinearLayout itemRow=SettingsUi.row(this,item.name,(item.target!=null&&!item.target.equals(item.name)?"新名称："+item.target+"\n":"")+state,()->{});itemRow.setClickable(false);itemRow.setFocusable(false);body.addView(itemRow);SettingsUi.divider(body);}
        if(page>0)row("上一页","每页最多 200 个项目",()->{page--;render();});if(details.size()>200)row("下一页","查看后续文件项目",()->{page++;render();});
        body.addView(SettingsUi.note(this,"任务编号："+task.id));
    }
}
