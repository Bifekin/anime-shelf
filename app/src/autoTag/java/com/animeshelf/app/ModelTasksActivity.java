package com.animeshelf.app;

import android.content.*;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.*;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;
import java.util.*;
import com.animeshelf.app.imagesearch.ImageSearchActivity;
import com.animeshelf.app.imagesearch.ImageSearchModel;
import com.animeshelf.app.imagesearch.ImageSearchService;

public final class ModelTasksActivity extends BaseGalleryActivity {
    private static final int PAGE=30,IMPORT=197,IMPORT_DINO=198,IMPORT_SSCD=199;
    private final Handler handler=new Handler(Looper.getMainLooper());
    private ModelTasks store;
    private LinearLayout body;
    private ScrollView scroll;
    private ImageButton moreMenu;
    private boolean resumed,loading,unfinished;
    private int generation,page;
    private long selected,importTask;
    private String stamp="";
    private final Runnable poll=new Runnable(){@Override public void run(){load();if(resumed)handler.postDelayed(this,1200);}};
    private final BroadcastReceiver changes=new BroadcastReceiver(){@Override public void onReceive(Context c,Intent i){load();}};
    @Override protected void onCreate(Bundle saved){
        Ui.prepare(this);super.onCreate(saved);store=new ModelTasks(AppDatabase.get(this));
        if(saved!=null){selected=saved.getLong("task");page=saved.getInt("page");unfinished=saved.getBoolean("unfinished");importTask=saved.getLong("import");}
        LinearLayout root=TagUi.column(this);root.setFitsSystemWindows(true);
        LinearLayout bar=SettingsUi.toolbar(this,"模型任务");bar.getChildAt(0).setOnClickListener(v->onBackPressed());
        moreMenu=SettingsUi.taskMenu(this,bar,this::clearCompleted,this::showHelp);
        moreMenu.setVisibility(selected==0?View.VISIBLE:View.GONE);
        root.addView(bar);
        scroll=new ScrollView(this);
        scroll.setFillViewport(true);
        body=TagUi.column(this);
        body.setPadding(0,0,0,Ui.dp(this,12));
        scroll.addView(body,new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));setContentView(root);SettingsUi.chrome(this,root);
    }
    @Override protected void onResume(){
        super.onResume();resumed=true;IntentFilter f=new IntentFilter(getPackageName()+ModelTasks.CHANGED);
        if(Build.VERSION.SDK_INT>=33)registerReceiver(changes,f,Context.RECEIVER_NOT_EXPORTED);else registerReceiver(changes,f);
        load();handler.postDelayed(poll,1200);
    }
    @Override protected void onPause(){resumed=false;generation++;loading=false;handler.removeCallbacks(poll);unregisterReceiver(changes);super.onPause();}
    @Override protected void onSaveInstanceState(Bundle out){out.putLong("task",selected);out.putInt("page",page);out.putBoolean("unfinished",unfinished);out.putLong("import",importTask);super.onSaveInstanceState(out);}
    @Override public void onBackPressed(){if(selected!=0)go(0,page);else super.onBackPressed();}
    private void clearCompleted(){
        TaskUi.notice(this,"清理任务记录",p->{
            int count=store.deleteCompleted(this);
            if(count>0)AutoTagScanService.changed(this,"tasks");
            return count==0?"没有已完成任务":"已删除 "+count+" 条任务记录";
        },()->{generation++;loading=false;go(selected,0);});
    }
    private void showHelp(){
        SettingsUi.showHelp(this,"模型任务说明",
                "• 记录本地 AI 视觉索引、自动标签识别与以图搜图等后台模型任务的进度与结果。\n\n"
                        +"• 任务中断或暂停后，点进对应任务即可从上次位置继续，已完成的项目不会重复计算。\n\n"
                        +"• 颜色含义：绿色表示已完成，黄色表示已暂停或跳过，红色表示异常或部分失败，蓝色表示运行中。");
    }
    private void go(long id,int next){selected=id;page=next;stamp="";scroll.scrollTo(0,0);load();}
    private record Entry(AutoTagStore.Scan task,String title,String scope,String status,boolean live,boolean pausing,String indexProgress) {
        String progress(){
            if(indexProgress!=null){
                return (task.preparing>=0?"正在准备模型 · "+task.preparing+"%\n":"")+indexProgress
                        +(task.failed==0?"":" · 未能处理 "+task.failed+" 张");
            }
            if(live&&task.preparing>=0)return "正在准备模型"+(task.preparing>0?" · "+task.preparing+"%":"");
            if(task.total==0&&task.done==0&&task.failed==0&&!"DONE".equals(task.state))return "尚无处理进度";
            return (recognition(task)?"已识别 "+task.done+" / "+task.total+" 张":"本次已新增索引 "+task.done+" 张 · 范围 "+task.total+" 张")
                    +(task.failed==0?"":" · 未能处理 "+task.failed+" 张");
        }
    }
    private int stateColor(Entry e){
        if(e.live)return SettingsUi.runningColor(this);
        if("DONE".equals(e.task.state))return SettingsUi.doneColor(this);
        if("ERROR".equals(e.task.state)||"PARTIAL".equals(e.task.state))return SettingsUi.dangerColor(this);
        return SettingsUi.skippedColor(this);
    }
    private boolean stateBold(Entry e){
        return e.live||"ERROR".equals(e.task.state)||"PARTIAL".equals(e.task.state);
    }
    private void load(){
        if(!resumed||loading)return;loading=true;int token=++generation,requestedPage=page;long id=selected;boolean filter=unfinished;
        TaskUi.worker.execute(()->{
            try{
                List<Entry> rows=new ArrayList<>();
                if(id==0)for(AutoTagStore.Scan t:store.list(filter,requestedPage*PAGE,PAGE+1))rows.add(entry(t));
                AutoTagStore.Scan t=id==0?null:store.get(id);Entry detail=t==null?null:entry(t);int count=store.count();
                runOnUiThread(()->{
                    if(token!=generation||!resumed)return;loading=false;
                    if(id!=selected||requestedPage!=page||filter!=unfinished){load();return;}
                    if(id!=0&&detail==null){go(0,0);return;}
                    if(id==0&&rows.isEmpty()&&page>0){go(0,page-1);return;}
                    display(rows,detail,count);
                });
            }catch(Exception e){runOnUiThread(()->{if(token==generation){loading=false;if(body.getChildCount()==0)body.addView(SettingsUi.note(this,"无法读取模型任务："+SidecarManager.message(e)));}});}
        });
    }
    private Entry entry(AutoTagStore.Scan task){
        boolean assist=recognition(task),imageSearch=imageSearch(task);
        boolean live=task.active()&&task.token.equals(liveToken(task));
        boolean pausing=live&&(imageSearch?ImageSearchService.pausing:assist?AssistScanService.pausing:AutoTagScanService.pause);
        String title=imageSearch?"图像搜索索引":assist?AssistEngine.ofRequest(task.scope).title:"CLIP · 视觉索引";
        String status=switch(task.state){
            case "RUNNING","PAUSING"->live?(pausing?"正在暂停…":"正在处理"):"上次任务已中断，可继续";
            case "INTERRUPTED"->"上次任务已中断，可继续";
            case "PAUSED"->"已暂停";
            case "PARTIAL"->"部分未完成";
            case "ERROR"->"未完成 · 出错";
            default->"已完成";
        };
        String scope="识别范围不可用";
        try{
            String key=selection(task);
            if(imageSearch)scope=ImageSearchIndex.scopeLabel(store.library,LibraryQuery.parse(task.scope));
            else if(key!=null)scope="选中的图片";
            else{
                AutoTagScanService.Request request=AutoTagScanService.Request.parse(assist?AssistEngine.payload(task.scope):task.scope);
                LibraryQuery q=request.query;Models.Tag tag=store.library.getTag(request.tag);
                if("folder".equals(q.mode))scope=SmartValues.folderLabel(q.folder)+(q.descendants?"（含子目录）":"");
                else if("album".equals(q.mode)||"smart".equals(q.mode)){Models.Album a=AlbumRules.definition(store.library,q.id);scope=a==null?"已删除的相册":a.name;}
                else scope="全库";
                if(tag!=null)scope+=" · 标签「"+tag.name+"」";
            }
        }catch(Exception ignored){}
        ImageSearchService.Progress snapshot=imageSearch&&live?ImageSearchService.progress():null;
        String progress=snapshot!=null&&task.token.equals(snapshot.token())?snapshot.summary(this):null;
        return new Entry(task,title,scope,status,live,pausing,progress);
    }
    private static boolean recognition(AutoTagStore.Scan task){return ModelTasks.RECOGNITION.equals(task.kind);}
    private static boolean imageSearch(AutoTagStore.Scan task){return ModelTasks.IMAGE_SEARCH.equals(task.kind);}
    private static String liveToken(AutoTagStore.Scan task){
        return imageSearch(task)?ImageSearchService.liveToken:recognition(task)?AssistScanService.liveToken:AutoTagScanService.liveToken;
    }
    private static String selection(AutoTagStore.Scan task){
        String payload=recognition(task)?AssistEngine.payload(task.scope):"";return payload.startsWith("selection:")?payload.substring(10):null;
    }
    private void row(String title,String hint,Runnable click){body.addView(SettingsUi.compactRow(this,title,hint,0,false,click));SettingsUi.divider(body);}
    private void display(List<Entry> rows,Entry detail,int count){
        if(moreMenu!=null)moreMenu.setVisibility(detail==null?View.VISIBLE:View.GONE);
        StringBuilder state=new StringBuilder().append(selected).append('/').append(page).append('/').append(unfinished).append('/').append(count);
        for(Entry e:detail==null?rows:List.of(detail))state.append(e.task.id).append(e.status).append(e.progress()).append(e.task.message).append(e.scope).append(e.task.updated);
        if(stamp.contentEquals(state))return;stamp=state.toString();int y=scroll.getScrollY();body.removeAllViews();
        if(detail==null){
            if(BuildConfig.MODEL_ACCEL)row("Haruka 加速设置","CPU／GPU／NPU · 测速记录与后端选择",()->TagInference.settings(this));
            LinearLayout scopeRow=new LinearLayout(this);
            scopeRow.setOrientation(LinearLayout.HORIZONTAL);
            scopeRow.setPadding(Ui.dp(this,16),Ui.dp(this,10),Ui.dp(this,16),Ui.dp(this,8));
            TextView allChip=SettingsUi.capsuleChip(this,"全部",!unfinished,0,false,()->{
                if(unfinished){unfinished=false;go(0,0);}
            });
            allChip.setTag("model_scope_all");
            TextView unfinishedChip=SettingsUi.capsuleChip(this,"未完成 ("+count+")",unfinished,SettingsUi.skippedColor(this),count>0&&unfinished,()->{
                if(!unfinished){unfinished=true;go(0,0);}
            });
            unfinishedChip.setTag("model_scope_unfinished");
            scopeRow.addView(allChip);
            scopeRow.addView(unfinishedChip);
            body.addView(scopeRow);
            SettingsUi.divider(body);

            body.addView(SettingsUi.section(this,"最近任务 · 第 "+(page+1)+" 页"));
            if(rows.isEmpty())body.addView(SettingsUi.note(this,unfinished?"没有未完成的模型任务":"还没有模型任务"));
            for(Entry e:rows.subList(0,Math.min(PAGE,rows.size()))){
                String subtitle=e.status+" · "+e.scope+" · "+e.progress().replace('\n',' ');
                body.addView(SettingsUi.compactRow(this,e.title,subtitle,stateColor(e),stateBold(e),()->go(e.task.id,page)));
                SettingsUi.divider(body);
            }
            body.addView(SettingsUi.spacer(this));
            boolean hasNext=rows.size()>PAGE;
            if(page>0||hasNext){
                LinearLayout pager=new LinearLayout(this);
                pager.setTag("model_pager_bar");
                pager.setGravity(Gravity.CENTER);
                pager.setPadding(Ui.dp(this,12),Ui.dp(this,8),Ui.dp(this,12),Ui.dp(this,4));
                Button prev=Ui.button(this,"上一页");
                prev.setEnabled(page>0);
                prev.setOnClickListener(v->go(0,page-1));
                TextView pageText=Ui.muted(this,"第 "+(page+1)+" 页");
                pageText.setGravity(Gravity.CENTER);
                Button next=Ui.button(this,"下一页");
                next.setEnabled(hasNext);
                next.setOnClickListener(v->go(0,page+1));
                pageText.setPadding(Ui.dp(this,8),0,Ui.dp(this,8),0);
                pager.addView(prev,new LinearLayout.LayoutParams(-2,-2));
                pager.addView(pageText,new LinearLayout.LayoutParams(-2,-2));
                pager.addView(next,new LinearLayout.LayoutParams(-2,-2));
                body.addView(pager);
            }
        }else{
            AutoTagStore.Scan t=detail.task;
            body.addView(SettingsUi.section(this,detail.title));
            TextView detailNote=SettingsUi.note(this,detail.scope+"\n"+detail.status+"\n"+detail.progress()
                    +(t.message.isEmpty()?"":"\n"+t.message)+"\n更新于 "+Ui.operationTime(t.updated));
            detailNote.setTextColor(stateColor(detail));
            if(stateBold(detail))detailNote.setTypeface(null,Typeface.BOLD);
            body.addView(detailNote);
            if(detail.live&&!detail.pausing)row("暂停任务","已完成的识别或索引会保留",()->{
                if(t.token.equals(AssistScanService.liveToken))AssistScanService.requestPause(this);
                else if(t.token.equals(AutoTagScanService.liveToken))AutoTagScanService.requestPause(this);
                else if(t.token.equals(ImageSearchService.liveToken))ImageSearchService.requestPause(this);load();
            });
            if(!detail.live&&ModelTasks.unfinished(t.state))row("继续任务","按原范围处理尚未完成的图片",()->resume(t,null,false));
            row("打开结果",imageSearch(t)?"打开以图搜图":recognition(t)?"回到推荐或补标页面":"回到自动补标页面",()->open(t));
            if(!detail.live)row("删除任务",ModelTasks.unfinished(t.state)?"放弃续跑并移出任务列表":"从任务列表移除",()->delete(t));
        }
        body.post(()->scroll.scrollTo(0,y));
    }
    private void open(AutoTagStore.Scan task){
        try{
            if(imageSearch(task)){startActivity(new Intent(this,ImageSearchActivity.class));return;}
            String key=selection(task);
            if(key!=null){startActivity(new Intent(this,AssistActivity.class).putExtra("selection",key).putExtra("taskModel",task.scope).putExtra("autoStarted",true));return;}
            String request=recognition(task)?AssistEngine.payload(task.scope):task.scope;
            long tag=AutoTagScanService.Request.parse(request).tag;
            if(store.library.getTag(tag)==null){Ui.toast(this,"原任务的标签已不存在");return;}
            Intent result=new Intent(this,AutoTagActivity.class).putExtra("tag",tag).putExtra("request",request);
            if(recognition(task))result.putExtra("taskModel",task.scope);
            startActivity(result);
        }catch(Exception e){Ui.toast(this,SidecarManager.message(e));}
    }
    private void resume(AutoTagStore.Scan task,Uri uri,boolean mirror){
        if(ImageSearchService.modelBusy()){Ui.toast(this,"已有模型任务正在处理，请先暂停或等待完成");return;}
        if(imageSearch(task)){
            LibraryQuery scope=LibraryQuery.parse(task.scope);
            ImageSearchActivity.prepareModel(this,scope,model->{
                importTask=task.id;
                startActivityForResult(AssistActivity.importIntent(),model==ImageSearchModel.Kind.DINO?IMPORT_DINO:IMPORT_SSCD);
            });
            return;
        }
        boolean assist=recognition(task);AssistEngine engine=assist?AssistEngine.ofRequest(task.scope):null;
        if(uri==null&&!(assist?AssistModel.installed(this,engine):AutoTagModel.installed(this))){
            Runnable download=()->launch(task,null,false),alternate=()->launch(task,null,true),pick=()->{
                importTask=task.id;startActivityForResult(AssistActivity.importIntent(),IMPORT);
            };
            if(assist)AssistActivity.modelDialog(this,engine,download,alternate,pick);
            else new GalleryDialogBuilder(this).setTitle("准备视觉模型").setMessage("需先下载约 89 MB 的本地视觉模型，也可以导入模型文件。")
                    .setPositiveButton("下载模型",(d,w)->download.run()).setNeutralButton("使用镜像",(d,w)->alternate.run())
                    .setNegativeButton("导入文件",(d,w)->pick.run()).show();
            return;
        }
        launch(task,uri,mirror);
    }
    private void launch(AutoTagStore.Scan task,Uri uri,boolean mirror){
        if(ImageSearchService.modelBusy()){Ui.toast(this,"已有模型任务正在处理");return;}
        try{
            if(recognition(task))AssistScanService.launch(this,task.scope,uri,mirror);
            else AutoTagScanService.start(this,task.scope,uri,mirror);
        }catch(RuntimeException e){Ui.toast(this,SidecarManager.message(e));}
    }
    @Override protected void onActivityResult(int code,int result,Intent data){
        super.onActivityResult(code,result,data);
        if(code!=IMPORT&&code!=IMPORT_DINO&&code!=IMPORT_SSCD)return;long id=importTask;importTask=0;
        if(result!=RESULT_OK||data==null||data.getData()==null)return;
        AutoTagStore.Scan task=store.get(id);if(task==null)return;
        if(code==IMPORT)resume(task,data.getData(),false);
        else ImageSearchService.launch(this,LibraryQuery.parse(task.scope),
                code==IMPORT_DINO?ImageSearchModel.Kind.DINO:ImageSearchModel.Kind.SSCD,data.getData());
    }
    private void delete(AutoTagStore.Scan task){
        Ui.confirmDanger(this,"删除模型任务？","移除这条任务记录，已识别的结果、索引和正式标签会保留。",()->TaskUi.worker.execute(()->{
            try{
                boolean deleted=store.delete(task,liveToken(task));
                if(deleted)SelectionStore.releaseUnusedModelTask(this,store::usesSelection,selection(task));
                if(deleted)AutoTagScanService.changed(this,"tasks");
                runOnUiThread(()->{if(!resumed)return;if(deleted)go(0,0);else Ui.toast(this,"任务状态已变化，请刷新后重试");});
            }catch(Exception e){runOnUiThread(()->{if(resumed)Ui.toast(this,SidecarManager.message(e));});}
        }));
    }
}
