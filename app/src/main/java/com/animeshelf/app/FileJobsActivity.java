package com.animeshelf.app;

import android.app.*;
import android.content.*;
import android.graphics.Typeface;
import android.os.*;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;
import java.util.*;

public final class FileJobsActivity extends BaseGalleryActivity implements TaskFeedback.Detail {
    private String displayedTask;
    @Override public boolean showingTask(String tag,boolean needsReview){
        return resumed&&tag.equals(selected)&&tag.equals(displayedTask)&&!rendered.isEmpty();
    }
    private static final String RECOVERY_TITLE="核对中断的文件操作";
    private static final int DETAIL_PAGE_SIZE=200;
    final Handler handler=new Handler(Looper.getMainLooper());
    LinearLayout body;
    TextView title;
    ImageButton moreMenu;
    String selected,rendered="",renderedSelection;
    String itemFilter="all";
    boolean unfinished,loading,resumed;
    private boolean privateTask;
    private BatchWorkbench batches;

    @Override protected boolean themeArtRestricted(){
        return super.themeArtRestricted()||privateTask;
    }
    int page,generation,listPage,pageSize;
    String newest;
    final Set<String> selectedItemIds=new LinkedHashSet<>();

    private final Runnable poll=this::render;
    private long restartingUntil;
    private void watchRestart(){
        restartingUntil=android.os.SystemClock.uptimeMillis()+3000;
        handler.removeCallbacks(poll);
        handler.postDelayed(poll,500);
    }
    private FileTaskMedia.Stamp history;
    private AlertDialog itemDialog;
    private void clearHistory(){
        generation++;
        loading=false;
        history=null;
        rendered="";
        handler.removeCallbacks(poll);
        if(itemDialog!=null){itemDialog.dismiss();itemDialog=null;}
        if(body!=null&&selected!=null)body.removeAllViews();
    }
    @Override void onThemePrivacyChanged(){
        super.onThemePrivacyChanged();
        if(history!=null&&!history.current(this)){clearHistory();if(resumed)render();}
    }

    @Override public void onCreate(Bundle saved){
        Ui.prepare(this);super.onCreate(saved);
        selected=saved==null?getIntent().getStringExtra("task"):saved.getString("task");
        // A direct launch has only a task ID until the normal summary query returns.
        privateTask=selected!=null;
        pageSize=getSharedPreferences("display",0).getInt("fileLogPageSize",20);
        unfinished=getIntent().getBooleanExtra("onlyUnfinished",false);
        String initialFilter=getIntent().getStringExtra("filter");
        if(initialFilter!=null&&Arrays.asList("all","failed","pending","skipped","done").contains(initialFilter)){
            itemFilter=initialFilter;
        }
        if(saved!=null){
            itemFilter=saved.getString("itemFilter","all");
            unfinished=saved.getBoolean("unfinished");
            listPage=saved.getInt("listPage");
            page=Math.max(0,saved.getInt("page"));
            ArrayList<String> checked=saved.getStringArrayList("selectedItemIds");
            if(checked!=null)selectedItemIds.addAll(checked);
        }
        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setFitsSystemWindows(true);
        LinearLayout bar=SettingsUi.toolbar(this,"文件任务");bar.getChildAt(0).setOnClickListener(v->onBackPressed());title=(TextView)bar.getChildAt(1);
        moreMenu=SettingsUi.taskMenu(this,bar,this::clearCompleted,this::showHelp);
        moreMenu.setVisibility(selected==null?View.VISIBLE:View.GONE);
        root.addView(bar);

        ScrollView scroll=new ScrollView(this);
        Ui.themeOverlay(scroll,GalleryTone.of(this).settings);
        scroll.setFillViewport(true);
        body=new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(0,0,0,Ui.dp(this,12));
        scroll.addView(body,new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        setContentView(root);SettingsUi.chrome(this,root);
        if(getLastNonConfigurationInstance() instanceof BatchWorkbench retained)batches=retained;
    }

    @Override protected void onStart(){
        super.onStart();
        if(batches!=null)batches.attach(this,this::render);
    }
    @Override protected void onStop(){
        if(batches!=null)batches.detach(isChangingConfigurations());
        super.onStop();
    }
    @Override public Object onRetainNonConfigurationInstance(){return batches;}
    @Override protected void onDestroy(){
        if(batches!=null&&!isChangingConfigurations())batches.close();
        super.onDestroy();
    }
    private void quickTask(String id,boolean discard){
        if(!resumed||!id.equals(selected)||history==null||!history.current(this))return;
        if(batches==null)batches=new BatchWorkbench(this,0,this::render);
        batches.fileTask(id,discard);
    }
    @Override protected void onResume(){super.onResume();resumed=true;handler.post(poll);}

    private void clearCompleted(){
        TaskUi.notice(this,"清理任务记录",p->{
            int count=FileJobs.get(this).deleteCompleted();
            return count==0?"没有已完成任务":"已删除 "+count+" 条任务记录";
        },()->{generation++;loading=false;listPage=0;render();});
    }

    private void showHelp(){
        ContextHelp.explain(this,"文件任务说明",
                "• 主界面执行复制、移动时不会弹窗打断；遇到同名文件冲突时，冲突项会安全保留在此处供集中处理。\n\n"
                        +"• 共享 XMP 在核对成员和磁盘版本后合并。未保存、损坏或含无法保留的字段时，请单独核对或编号重试。\n\n"
                        +"• 进入失败任务详情后，可点开仍可见的失败项核对位置。编号、跳过和安全覆盖只处理重名冲突，其他失败需先解决原因再重试。\n\n"
                        +"• 颜色含义：绿色表示已完成，黄色表示已跳过或已暂停，红色表示重名冲突或失败，蓝色表示处理中。\n\n中断后先核对文件操作，再继续未完成项目。文件位置或内容改变时，请重新扫描并选择。",AppGuideActivity.Topic.TASKS);
    }

    @Override protected void onPause(){resumed=false;clearHistory();super.onPause();}
    @Override protected void onFilesChanged(){
        if(history!=null&&!history.current(this))clearHistory();
        if(resumed)render();
    }
    @Override public void onBackPressed(){
        if(batches!=null&&batches.stopForeground())return;
        if(selected!=null){selected=null;selectedItemIds.clear();page=0;itemFilter="all";render();}else super.onBackPressed();
    }
    @Override protected void onSaveInstanceState(Bundle out){
        out.putString("task",selected);
        out.putString("itemFilter",itemFilter);
        out.putInt("page",page);
        out.putBoolean("unfinished",unfinished);
        out.putInt("listPage",listPage);
        out.putStringArrayList("selectedItemIds",new ArrayList<>(selectedItemIds));
        super.onSaveInstanceState(out);
    }

    static String status(String s){
        switch(s){
            case "RUNNING":return "处理中，中断后可继续";
            case "COMPLETE":return "已完成";
            case "PARTIAL":return "部分未完成";
            case "PAUSED":return "已暂停";
            case "LIBRARY_CHANGED":return "图库已更换，旧任务已停用";
            default:return "等待处理";
        }
    }

    private int summaryColor(FileJobs.Summary task,boolean running){
        if(running||"RUNNING".equals(task.status))return SettingsUi.runningColor(this);
        if(task.failed>0||"LIBRARY_CHANGED".equals(task.status))return SettingsUi.dangerColor(this);
        if("COMPLETE".equals(task.status)&&task.skipped==0)return SettingsUi.doneColor(this);
        return SettingsUi.skippedColor(this);
    }

    void row(String name,String hint,Runnable action){body.addView(SettingsUi.compactRow(this,name,hint,0,false,action));SettingsUi.divider(body);}

    void render(){
        if(loading)return;loading=true;int token=++generation;
        String requested=selected;
        String requestedFilter=itemFilter;
        int requestedPage=page,requestedListPage=listPage,requestedSize=pageSize;
        boolean requestedUnfinished=unfinished;
        TaskUi.worker.execute(()->{try{
            FileJobs store=FileJobs.get(this);
            var stamp=FileTaskMedia.stamp(this);
            String latestKey=requested==null?store.newestKey():"";
            FileJobs.Summary row=requested==null?null:store.summary(requested);
            FileJobs.Summary task=row!=null&&row.epoch==stamp.epoch()?row:null;
            if(task!=null&&task.batchProtected){
                var batch=BatchRecovery.owner(new BatchStore(this),task.id);
                task.batchBusy=batch!=null&&BatchRunner.busy(batch.id());
                task.batchRevoked=batch!=null&&BatchRecovery.REVOKED.equals(batch.state());
            }
            int totalPages=requested==null?Math.max(1,(store.countLogs(requestedUnfinished)+requestedSize-1)/requestedSize):1;
            List<FileJobs.Summary> tasks=requested==null?store.list(requestedUnfinished,requestedListPage*requestedSize,requestedSize+1):Collections.emptyList();
            int currentPage=task==null?0:Math.min(requestedPage,detailPages(task,requestedFilter)-1);
            List<FileJobs.Item> details=task==null||VaultMoveJobs.OPERATION.equals(task.operation)
                    ?Collections.emptyList()
                    :store.itemsByFilter(requested,requestedFilter,currentPage*DETAIL_PAGE_SIZE,DETAIL_PAGE_SIZE+1);
            boolean allRemainingConflicts=task!=null&&!task.batchProtected&&TransferConflictResolver.supportsConflictBatch(task.operation)
                    &&"PARTIAL".equals(task.status)&&store.onlyConflicts(task);
            Map<Long,Models.MediaItem> liveMedia=new HashMap<>();
            for(var item:details)if(item.preview!=null)liveMedia.put(item.media,item.preview);
            boolean watch=store.isWorking()||task!=null&&task.batchBusy;
            boolean running=requested!=null&&(store.running(requested)||VaultMoveJobs.session(requested)!=null);
            int recoverable=requested==null?FileOperations.recoverableCount(this):0;
            runOnUiThread(()->{
                if(token!=generation||isFinishing()||isDestroyed())return;
                loading=false;
                if(!stamp.current(this)){clearHistory();if(resumed)render();return;}
                history=stamp;
                handler.removeCallbacks(poll);
                if(resumed&&(watch||android.os.SystemClock.uptimeMillis()<restartingUntil))handler.postDelayed(poll,1000);
                if(!Objects.equals(requested,selected)||requestedPage!=page||!Objects.equals(requestedFilter,itemFilter)
                        ||requestedListPage!=listPage||requestedSize!=pageSize||requestedUnfinished!=unfinished){
                    render();return;
                }
                boolean updated=newest!=null&&!newest.equals(latestKey);
                if(requested==null)newest=latestKey;
                else page=currentPage;
                if(selected==null&&listPage>0&&(updated||tasks.isEmpty())){listPage=0;render();return;}
                display(tasks,task,details,liveMedia,running,totalPages,recoverable,allRemainingConflicts);
            });
        }catch(Exception e){
            runOnUiThread(()->{if(token==generation){loading=false;Ui.toast(this,"无法读取文件任务："+SidecarManager.message(e));}});
        }});
    }

    private void openTaskMedia(List<Long> viewableIds,long selectedId){
        int token=generation;
        var stamp=history;
        if(stamp==null||!stamp.current(this))return;
        TaskUi.loadRead(this,"核对媒体",()->{
            var allowed=FileTaskMedia.visible(AppDatabase.get(this),viewableIds);
            List<Long> result=new ArrayList<>();
            for(long id:viewableIds)if(allowed.containsKey(id))result.add(id);
            return result;
        },ids->{
            if(!resumed||token!=generation||!stamp.current(this))return;
            int index=ids.indexOf(selectedId);
            if(index<0){clearHistory();render();return;}
            startActivity(new Intent(this,ViewerActivity.class)
                    .putExtra("ids",ids.stream().mapToLong(Long::longValue).toArray())
                    .putExtra(FileTaskMedia.EPOCH,stamp.epoch()).putExtra(FileTaskMedia.VISIBILITY,stamp.visibility())
                    .putExtra("fileHistoryHidden",stamp.hidden()).putExtra("selectedId",selectedId).putExtra("index",index));
        });
    }

    void display(List<FileJobs.Summary> tasks,FileJobs.Summary task,List<FileJobs.Item> details,
                 Map<Long,Models.MediaItem> liveMedia,boolean running,int totalPages,int recoverable,
                 boolean allRemainingConflicts){
        if(moreMenu!=null)moreMenu.setVisibility(selected==null?View.VISIBLE:View.GONE);
        boolean stopPending=task!=null&&FileJobs.get(this).stopRequested(task.id);
        StringBuilder stamp=new StringBuilder(String.valueOf(selected)).append('/').append(page)
                .append(itemFilter).append(running).append(stopPending).append(listPage).append(pageSize)
                .append(unfinished).append(totalPages).append('/').append(recoverable)
                .append(':').append(selectedItemIds.size()).append(':').append(allRemainingConflicts);
        if(task!=null)stamp.append(task.id).append(task.status).append(task.done).append('/').append(task.skipped).append('/').append(task.failed).append(task.updated).append(task.postResult)
                .append(task.batchProtected).append(task.batchBusy).append(task.batchRevoked);
        for(FileJobs.Summary s:tasks)stamp.append(s.id).append(s.status).append(s.done).append('/').append(s.skipped).append('/').append(s.failed).append(s.updated);
        for(FileJobs.Item i:details)stamp.append(i.id).append(i.status).append(i.error).append(i.target).append(liveMedia.containsKey(i.media)?'1':'0').append(selectedItemIds.contains(i.id)?'s':'n');
        if(rendered.equals(stamp.toString()))return;
        rendered=stamp.toString();
        displayedTask=task==null?null:task.id;
        String viewKey=selected+"/"+page+"/"+itemFilter+"/"+listPage+"/"+pageSize+"/"+unfinished;
        ScrollView scroll=(ScrollView)body.getParent();
        int offset=Objects.equals(viewKey,renderedSelection)?scroll.getScrollY():0;
        renderedSelection=viewKey;
        body.removeAllViews();
        boolean vaultMove=task!=null&&VaultMoveJobs.OPERATION.equals(task.operation);
        if(privateTask!=vaultMove){
            privateTask=vaultMove;
            recheckThemeArt();
        }
        body.post(()->scroll.scrollTo(0,offset));

        if(selected==null){showRecent(tasks,totalPages,recoverable);return;}
        if(task==null){selected=null;selectedItemIds.clear();rendered="";render();return;}

        title.setText(task.postPending||task.postResult!=null?StackConvergeCoordinator.TITLE:FileJobs.label(task.operation));
        body.addView(SettingsUi.section(this,task.batchProtected?"快速堆叠 · 任务状态":"任务状态"));
        String summaryLine=task.allSkipped()?task.skippedMessage():status(task.status)+" · 完成 "+task.done+" / "+task.total
                +(task.skipped>0?" · 已跳过 "+task.skipped:"")
                +(task.failed>0?" · 冲突/失败 "+task.failed:"");
        TextView statusNote=SettingsUi.note(this,summaryLine);
        statusNote.setTextColor(summaryColor(task,running));
        if(task.failed>0||running)statusNote.setTypeface(null,Typeface.BOLD);
        body.addView(statusNote);

        String id=task.id;
        if(task.postResult!=null||task.retryStack()){
            body.addView(SettingsUi.note(this,task.postResult==null?"文件已移动，堆叠待重试":task.postResult));
            if(task.retryStack()&&!running&&!task.batchProtected)
                row("重试堆叠","使用目标目录内已移动的图片",()->TaskUi.notice(this,"汇聚堆叠",progress->{
                    return FileJobs.get(this).retryStack(id);
                },this::render));
        }
        boolean unfinishedTask=!"COMPLETE".equals(task.status)&&!"LIBRARY_CHANGED".equals(task.status);
        boolean supportsBatchConflict=!running&&!vaultMove&&!task.batchProtected&&"PARTIAL".equals(task.status)
                &&task.conflicts()>0&&TransferConflictResolver.supportsConflictBatch(task.operation);

        // The extra row is a pagination sentinel, never a selectable task item.
        List<FileJobs.Item> pageItems=details.subList(0,Math.min(DETAIL_PAGE_SIZE,details.size()));
        if(supportsBatchConflict){
            Set<String> validFailed=new HashSet<>();
            for(FileJobs.Item item:pageItems)if(!item.redacted&&TransferConflictResolver.isConflictItem(item))validFailed.add(item.id);
            selectedItemIds.retainAll(validFailed);
        }else{
            selectedItemIds.clear();
        }

        if(!running){
            if(task.batchBusy){
                body.addView(SettingsUi.note(this,"快速堆叠正在处理此批任务…"));
            }else if(task.batchRevoked){
                row("继续清理任务记录","已放弃本批，不再移动或回收图片",()->quickTask(id,true));
            }else if(task.batchProtected){
                row("继续未完成项目","重新核对本批已确认的操作，跳过已完成项",()->quickTask(id,false));
                row("删除任务","核对并放弃本批剩余操作，释放占用的图片",()->quickTask(id,true));
            }else row("删除任务",unfinishedTask?"放弃剩余操作并移出列表":"从文件任务列表移除",()->confirmDeleteTask(id,unfinishedTask));
        }
        if(running&&stopPending){
            body.addView(SettingsUi.note(this,"正在安全停止…"));
        }else if(running){
            row("安全停止",vaultMove?"停止清理后续原文件，解锁保险箱后可继续":"完成当前文件后停止，可稍后继续",()->{
                if(vaultMove){FileJobs.get(this).cancel(id);render();return;}
                FileJobService.cancelAsync(this,id,error->{
                    if(isFinishing()||isDestroyed())return;
                    if(error!=null)Ui.toast(this,"无法停止任务："+SidecarManager.message(error));
                    render();
                });
                render();
            });
        }else if(!task.batchProtected&&unfinishedTask&&!task.retryStack()&&!(supportsBatchConflict&&allRemainingConflicts)){
            row("继续未完成项目",vaultMove?"解锁原保险箱后继续移入":"保留已完成的结果，按任务中的名称重试其余文件",()->{
                if(vaultMove)startActivity(new Intent(this,VaultActivity.class).putExtra(VaultMoveJobs.EXTRA,id));
                else {FileWorkUi.restart(this,id,false);watchRestart();}
                render();
            });
        }

        if(vaultMove){body.addView(SettingsUi.note(this,"任务编号："+task.id));return;}

        if(supportsBatchConflict){
            addBatchConflictBar(task,pageItems);
        }

        addFilterChips(task);

        body.addView(SettingsUi.section(this,"文件项目 · 第 "+(page+1)+" 页"));
        if(details.isEmpty()){
            String emptyHint="failed".equals(itemFilter)?"没有冲突或执行失败的项目"
                    :"pending".equals(itemFilter)?"没有待处理项目"
                    :"skipped".equals(itemFilter)?"没有已跳过的项目"
                    :"done".equals(itemFilter)?"没有已完成的项目":"没有文件项目";
            body.addView(SettingsUi.note(this,emptyHint));
        }

        List<Long> viewableIds=new ArrayList<>();
        Set<Long> seenViewable=new HashSet<>();
        for(FileJobs.Item item:pageItems){
            if(liveMedia.containsKey(item.media)&&seenViewable.add(item.media))viewableIds.add(item.media);
        }
        for(FileJobs.Item item:pageItems){
            addItemRow(task,item,liveMedia.get(item.media),viewableIds,running,supportsBatchConflict);
        }

        body.addView(SettingsUi.note(this,"任务编号："+task.id));
        body.addView(SettingsUi.spacer(this));
        int detailTotalPages=detailPages(task,itemFilter);
        if(page>0||details.size()>DETAIL_PAGE_SIZE||detailTotalPages>1){
            detailPagination(Math.max(detailTotalPages,page+(details.size()>DETAIL_PAGE_SIZE?2:1)));
        }
    }

    private static int detailPages(FileJobs.Summary task,String filter){
        int count=switch(filter){
            case "failed" -> task.failed;
            case "pending" -> task.pending();
            case "skipped" -> task.skipped;
            case "done" -> task.done;
            default -> task.total;
        };
        return Math.max(1,(count+DETAIL_PAGE_SIZE-1)/DETAIL_PAGE_SIZE);
    }

    private void addBatchConflictBar(FileJobs.Summary task,List<FileJobs.Item> visibleDetails){
        body.addView(SettingsUi.section(this,"批量冲突处理"));
        int checkedCount=selectedItemIds.size();
        String scopeText=checkedCount>0
                ?"已勾选 "+checkedCount+" 项"
                :"作用于全部 "+task.conflicts()+" 个重名冲突";

        LinearLayout header=new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(Ui.dp(this,16),Ui.dp(this,2),Ui.dp(this,16),Ui.dp(this,6));
        TextView scope=Ui.muted(this,scopeText);
        Ui.themeText(scope,GalleryTone.of(this).settings);
        scope.setTextSize(12);
        header.addView(scope,new LinearLayout.LayoutParams(0,-2,1));

        TextView toggle=new TextView(this);
        toggle.setText(checkedCount>0?"取消勾选":"全选本页冲突");
        toggle.setTextSize(12);
        toggle.setTypeface(null,Typeface.BOLD);
        toggle.setTextColor(getColor(R.color.dialog_action));
        Ui.themeText(toggle,GalleryTone.of(this).settings);
        toggle.setPadding(Ui.dp(this,8),Ui.dp(this,4),Ui.dp(this,4),Ui.dp(this,4));
        toggle.setOnClickListener(v->{
            if(!selectedItemIds.isEmpty()){
                selectedItemIds.clear();
            }else{
                for(FileJobs.Item item:visibleDetails){
                    if(!item.redacted&&TransferConflictResolver.isConflictItem(item))selectedItemIds.add(item.id);
                }
            }
            rendered="";
            render();
        });
        header.addView(toggle);
        body.addView(header);

        Collection<String> scopeIds=checkedCount>0?new ArrayList<>(selectedItemIds):null;
        String id=task.id;

        SearchWrap actionsRow=new SearchWrap(this);
        actionsRow.setPadding(Ui.dp(this,16),Ui.dp(this,2),Ui.dp(this,16),Ui.dp(this,10));

        TextView btnNumber=SettingsUi.actionPill(this,"编号重试",getColor(R.color.dialog_action),true,()->
                Ui.confirm(this,"批量重名编号并重试",
                        (checkedCount>0?"将对已勾选的 "+checkedCount+" 项":"将对全部重名冲突项")
                                +"执行重名自动编号重试（支持复制、移动与回收站恢复）。媒体与 XMP 同步编号，目标已有文件保留。",
                        ()->{
                            FileWorkUi.restart(this,id,true,scopeIds);
                            watchRestart();
                            selectedItemIds.clear();
                            rendered="";
                            render();
                        }));
        btnNumber.setTag("btn_batch_number_retry");
        actionsRow.addView(btnNumber);

        TextView btnSkip=SettingsUi.actionPill(this,"跳过并结束",SettingsUi.skippedColor(this),false,()->
                Ui.confirm(this,"批量跳过冲突并结束",
                        "确定跳过"+(checkedCount>0?"已勾选的 "+checkedCount+" 个重名冲突":"全部重名冲突项")+"？源文件和目标文件均不改动，无剩余失败项时任务直接完成。",
                        ()->TaskUi.notice(this,"跳过冲突",p->{
                            TransferConflictResolver.Outcome out=TransferConflictResolver.skipConflicts(this,id,scopeIds);
                            String result=FileJobs.get(this).convergeResult(id);
                            return result==null?"已跳过 "+out.skipped+" 项":result;
                        },()->{
                            selectedItemIds.clear();
                            rendered="";
                            render();
                        })));
        btnSkip.setTag("btn_batch_skip_conflicts");
        actionsRow.addView(btnSkip);

        TextView btnOverwrite=SettingsUi.actionPill(this,"安全覆盖",SettingsUi.dangerColor(this),false,()->
                TaskUi.load(this,"检查可覆盖目标",
                        ()->TransferConflictResolver.previewSafeOverwrite(this,id,scopeIds),
                        preview->{
                            if(preview.overwriteable<=0){
                                String reason=preview.protectedCount>0
                                        ?"当前范围内 "+preview.protectedCount+" 个冲突项无法确认源文件或已入库的本地目标，已自动保护。\n\n请改用「编号重试」或「跳过并结束」。"
                                        :"当前没有可安全覆盖的重名冲突项。";
                                new GalleryDialogBuilder(this).setTitle("无法执行安全覆盖").setMessage(reason)
                                        .setPositiveButton("知道了",null).show();
                                return;
                            }
                            StringBuilder msg=new StringBuilder();
                            msg.append("将把 ").append(preview.overwriteable)
                                    .append(" 个已入库的旧目标文件（及独享旧 XMP）先安全移入私有回收站，再提交新文件。");
                            if(preview.protectedCount>0){
                                msg.append("\n\n另有 ").append(preview.protectedCount)
                                        .append(" 个无法确认的目标将受保护，保留在失败列表中。确认后目标变化也不会覆盖。");
                            }
                            Ui.confirmDanger(this,"批量安全覆盖（旧文件入回收站）",msg.toString(),
                                    ()->TaskUi.notice(this,"安全覆盖",p->{
                                        TransferConflictResolver.Outcome out=TransferConflictResolver.safeOverwrite(this,id,preview,p);
                                        StringBuilder res=new StringBuilder("覆盖成功 ").append(out.resolved).append(" 项");
                                        if(out.skipped>0)res.append("，跳过 ").append(out.skipped).append(" 项");
                                        if(out.failed>0)res.append("，保留失败 ").append(out.failed).append(" 项");
                                        if(out.recoveryRequired())return res+"\n"+TransferConflictResolver.RECOVERY;
                                        String result=FileJobs.get(this).convergeResult(id);
                                        return result==null?res.toString():result;
                                    },()->{
                                        selectedItemIds.clear();
                                        rendered="";
                                        render();
                                    }));
                        }));
        ActionStyle.danger(btnOverwrite,true);
        btnOverwrite.setTag("btn_batch_safe_overwrite");
        actionsRow.addView(btnOverwrite);

        body.addView(actionsRow,new LinearLayout.LayoutParams(-1,-2));
        SettingsUi.divider(body);
    }

    private void addFilterChips(FileJobs.Summary task){
        HorizontalScrollView scroller=new HorizontalScrollView(this);
        scroller.setHorizontalScrollBarEnabled(false);
        LinearLayout row=new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(Ui.dp(this,12),Ui.dp(this,8),Ui.dp(this,12),Ui.dp(this,8));
        row.addView(filterChip("all","全部 ("+task.total+")",0,false));
        row.addView(filterChip("failed","冲突与失败 ("+task.failed+")",SettingsUi.dangerColor(this),task.failed>0));
        if(task.pending()>0||"pending".equals(itemFilter))
            row.addView(filterChip("pending","待处理 ("+task.pending()+")",0,false));
        row.addView(filterChip("skipped","已跳过 ("+task.skipped+")",SettingsUi.skippedColor(this),task.skipped>0));
        row.addView(filterChip("done","已完成 ("+task.done+")",SettingsUi.doneColor(this),false));
        scroller.addView(row);
        body.addView(scroller);
        SettingsUi.divider(body);
    }

    private View filterChip(String key,String label,int accentColor,boolean emphasize){
        TextView chip=SettingsUi.capsuleChip(this,label,key.equals(itemFilter),accentColor,emphasize,()->{
            if(!key.equals(itemFilter)){
                itemFilter=key;
                page=0;
                render();
            }
        });
        chip.setTag("filter_chip_"+key);
        return chip;
    }

    private void addItemRow(FileJobs.Summary task,FileJobs.Item item,Models.MediaItem media,
                            List<Long> viewableIds,boolean running,boolean selectable){
        boolean failed="FAILED".equals(item.status);
        boolean skipped="SKIPPED".equals(item.status);
        boolean done="DONE".equals(item.status);
        boolean interrupted="RUNNING".equals(item.status)&&!running;
        boolean inProgress="RUNNING".equals(item.status)&&running;
        boolean hasDetails=!item.redacted&&(failed||interrupted);
        boolean isConflict=TransferConflictResolver.isConflictItem(item);

        LinearLayout line=new LinearLayout(this);
        line.setOrientation(LinearLayout.HORIZONTAL);
        line.setGravity(Gravity.CENTER_VERTICAL);

        if(failed){
            View strip=new View(this);
            strip.setTag("failed_strip");
            strip.setBackgroundColor(SettingsUi.dangerColor(this));
            line.addView(strip,new LinearLayout.LayoutParams(Ui.dp(this,4),LinearLayout.LayoutParams.MATCH_PARENT));
        }

        if(selectable&&isConflict&&!item.redacted){
            CheckBox check=new CheckBox(this);
            check.setChecked(selectedItemIds.contains(item.id));
            check.setOnCheckedChangeListener((button,isChecked)->{
                if(isChecked)selectedItemIds.add(item.id);
                else selectedItemIds.remove(item.id);
                rendered="";
                render();
            });
            LinearLayout.LayoutParams clp=new LinearLayout.LayoutParams(-2,-2);
            clp.leftMargin=Ui.dp(this,8);
            line.addView(check,clp);
        }

        ImageView thumb=new ImageView(this);
        thumb.setTag(media!=null?media.id:null);
        thumb.setBackgroundColor(android.graphics.Color.BLACK);
        thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
        thumb.setContentDescription(item.redacted?null:item.name);
        LinearLayout.LayoutParams thumbLp=new LinearLayout.LayoutParams(Ui.dp(this,44),Ui.dp(this,44));
        thumbLp.leftMargin=Ui.dp(this,selectable&&failed?4:(failed?12:16));
        thumbLp.topMargin=Ui.dp(this,6);
        thumbLp.bottomMargin=Ui.dp(this,6);
        line.addView(thumb,thumbLp);

        Runnable openViewer=media==null?null:()->openTaskMedia(viewableIds,media.id);
        if(media!=null){
            ThumbnailLoader.get(this).load(media,thumb,160);
            thumb.setClickable(true);
            thumb.setFocusable(true);
            thumb.setOnClickListener(v->openViewer.run());
        }

        String stateText;
        int stateColor;
        if(done){
            stateText="已完成";
            stateColor=SettingsUi.doneColor(this);
        }else if(skipped){
            stateText="已跳过"+(item.error==null||item.error.isEmpty()?"":"："+item.error);
            stateColor=SettingsUi.skippedColor(this);
        }else if(failed){
            stateText=item.redacted?"未完成":(isConflict?"● 重名冲突：":"● 执行失败：")+item.error;
            stateColor=SettingsUi.dangerColor(this);
        }else if(inProgress){
            stateText="正在处理";
            stateColor=SettingsUi.runningColor(this);
        }else if(interrupted){
            stateText="上次处理已中断";
            stateColor=SettingsUi.skippedColor(this);
        }else{
            stateText="等待处理";
            stateColor=SettingsUi.skippedColor(this);
        }

        String displayTitle=item.target!=null&&!item.target.isEmpty()&&!item.target.equals(item.name)
                ?item.name+" → "+item.target:item.name;
        Runnable rowClick=hasDetails?()->showItem(task,item):openViewer;
        LinearLayout itemRow=SettingsUi.compactRow(this,displayTitle,stateText,stateColor,failed||inProgress,rowClick);
        line.addView(itemRow,new LinearLayout.LayoutParams(0,-2,1));
        body.addView(line);
        SettingsUi.divider(body);
    }

    private void showRecent(List<FileJobs.Summary> tasks,int totalPages,int recoverable){
        title.setText("文件任务");
        if(recoverable>0)row(RECOVERY_TITLE+"（"+recoverable+" 项）",
                "核验残留记录并处理可安全恢复的文件",this::confirmRecovery);

        LinearLayout scopeRow=new LinearLayout(this);
        scopeRow.setOrientation(LinearLayout.HORIZONTAL);
        scopeRow.setPadding(Ui.dp(this,16),Ui.dp(this,10),Ui.dp(this,16),Ui.dp(this,8));
        TextView allChip=SettingsUi.capsuleChip(this,"全部",!unfinished,0,false,()->{
            if(unfinished){unfinished=false;listPage=0;render();}
        });
        allChip.setTag("file_scope_all");
        TextView unfinishedChip=SettingsUi.capsuleChip(this,"未完成",unfinished,SettingsUi.skippedColor(this),unfinished,()->{
            if(!unfinished){unfinished=true;listPage=0;render();}
        });
        unfinishedChip.setTag("file_scope_unfinished");
        scopeRow.addView(allChip);
        scopeRow.addView(unfinishedChip);
        body.addView(scopeRow);
        SettingsUi.divider(body);

        body.addView(SettingsUi.section(this,"最近任务 · 第 "+(listPage+1)+" 页"));
        if(tasks.isEmpty())body.addView(SettingsUi.note(this,unfinished?"没有未完成的任务":"还没有文件任务"));
        for(FileJobs.Summary task:tasks.subList(0,Math.min(pageSize,tasks.size()))){
            Runnable open=()->{selected=task.id;selectedItemIds.clear();page=0;itemFilter=task.failed>0?"failed":"all";render();};
            LinearLayout line=new LinearLayout(this);line.setGravity(Gravity.CENTER_VERTICAL);
            String hint=task.allSkipped()?task.skippedMessage():status(task.status)+" · 完成 "+task.done+" / "+task.total
                    +(task.skipped>0?" · 跳过 "+task.skipped:"")
                    +(task.failed>0?" · 冲突/失败 "+task.failed:"");
            int subColor=summaryColor(task,"RUNNING".equals(task.status));
            boolean boldSub=task.failed>0||"RUNNING".equals(task.status);
            LinearLayout itemRow=SettingsUi.compactRow(this,FileJobs.label(task.operation),hint,subColor,boldSub,open);
            line.addView(itemRow,new LinearLayout.LayoutParams(0,-2,1));
            TextView time=Ui.muted(this,Ui.operationTime(task.updated));time.setTextSize(11);time.setGravity(Gravity.END);
            Ui.themeText(time,GalleryTone.of(this).settings);
            time.setPadding(0,0,Ui.dp(this,16),0);time.setOnClickListener(v->open.run());line.addView(time);
            body.addView(line);SettingsUi.divider(body);
        }
        body.addView(SettingsUi.spacer(this));
        pagination(totalPages);
    }

    private void confirmRecovery(){
        new GalleryDialogBuilder(this).setTitle(RECOVERY_TITLE)
                .setMessage("检查中断的复制、移动、重命名及回收站操作。对尚未提交的操作，尝试恢复原位置或清理可确认的临时副本。对已提交的操作，先核验目标文件，再清理可确认的源文件。文件已变化或无法核实时，会保留文件供核对。")
                .setNegativeButton("取消",null)
                .setPositiveButton("开始恢复",(dialog,button)->startRecovery()).show();
    }

    private void startRecovery(){
        Context context=getApplicationContext();
        String feedback=UUID.randomUUID().toString();
        TaskUi.result(this,RECOVERY_TITLE,progress->{
            String status="正在核对文件记录";
            progress.set(status);
            FileJobService.recoveryProgress(context,feedback,status);
            String details;
            boolean review=false;
            try{
                int count=new FileOperations(context).recover(progress);
                status=details=count==0?"没有待核对操作":"已核对 "+count+" 项操作";
            }catch(Exception error){
                review=true;
                status=progress.cancelled?"核对已取消":"核对失败";
                details=status+" · "+SidecarManager.message(error);
            }finally{
                context.sendBroadcast(new Intent(context.getPackageName()+".FILES_CHANGED").setPackage(context.getPackageName()));
            }
            FileJobService.recoveryNotice(context,feedback,details,review);
            return status;
        },result->render());
    }

    private void detailPagination(int total){
        LinearLayout footer=new LinearLayout(this);
        footer.setTag("detail_pager_bar");
        footer.setGravity(Gravity.CENTER_VERTICAL);
        footer.setPadding(Ui.dp(this,8),Ui.dp(this,8),Ui.dp(this,8),0);
        body.addView(footer);
        pageButton(footer,"‹","上一页",page>0,false,()->{page--;render();});
        LinearLayout pages=new LinearLayout(this);
        HorizontalScrollView scroller=new HorizontalScrollView(this);
        scroller.setHorizontalScrollBarEnabled(false);
        scroller.addView(pages);footer.addView(scroller,new LinearLayout.LayoutParams(0,-2,1));

        int first=Math.max(0,Math.min(page-1,total-4)),last=Math.min(total-1,first+3);
        if(first>0){
            pageButton(pages,"1","第 1 页",true,false,()->{page=0;render();});
            if(first>1)pageButton(pages,"…","跳转页码",true,false,()->jumpDetail(total));
        }
        for(int i=first;i<=last;i++){
            int destination=i;
            pageButton(pages,""+(i+1),"第 "+(i+1)+" 页",true,i==page,()->{page=destination;render();});
        }
        if(last<total-1){
            if(last<total-2)pageButton(pages,"…","跳转页码",true,false,()->jumpDetail(total));
            pageButton(pages,""+total,"第 "+total+" 页",true,false,()->{page=total-1;render();});
        }
        pageButton(footer,"›","下一页",page+1<total,false,()->{page++;render();});
    }

    private void jumpDetail(int total){
        EditText input=new EditText(this);
        input.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        input.setHint("1–"+total);
        AlertDialog dialog=new GalleryDialogBuilder(this).setTitle("跳转页码").setView(input)
                .setPositiveButton("跳转",null).setNegativeButton("取消",null).show();
        dialog.getButton(-1).setOnClickListener(v->{
            try{
                int dest=Integer.parseInt(input.getText().toString());
                if(dest>=1&&dest<=total){dialog.dismiss();page=dest-1;render();return;}
            }catch(NumberFormatException ignored){}
            input.setError("请输入 1 到 "+total+" 之间的页码");
        });
    }

    private void pagination(int total){
        LinearLayout footer=new LinearLayout(this);
        footer.setTag("home_pager_bar");
        footer.setGravity(Gravity.CENTER_VERTICAL);
        footer.setPadding(Ui.dp(this,8),Ui.dp(this,8),Ui.dp(this,8),0);
        body.addView(footer);
        pageButton(footer,"‹","上一页",listPage>0,false,()->go(listPage-1));
        LinearLayout pages=new LinearLayout(this);
        HorizontalScrollView scroller=new HorizontalScrollView(this);
        scroller.setHorizontalScrollBarEnabled(false);
        scroller.addView(pages);footer.addView(scroller,new LinearLayout.LayoutParams(0,-2,1));

        int first=Math.max(0,Math.min(listPage-1,total-4)),last=Math.min(total-1,first+3);
        if(first>0){
            pageButton(pages,"1","第 1 页",true,false,()->go(0));
            if(first>1)pageButton(pages,"…","跳转页码",true,false,()->jump(total));
        }
        for(int i=first;i<=last;i++){
            int destination=i;
            pageButton(pages,""+(i+1),"第 "+(i+1)+" 页",true,i==listPage,()->go(destination));
        }
        if(last<total-1){
            if(last<total-2)pageButton(pages,"…","跳转页码",true,false,()->jump(total));
            pageButton(pages,""+total,"第 "+total+" 页",true,false,()->go(total-1));
        }
        pageButton(footer,"›","下一页",listPage+1<total,false,()->go(listPage+1));
        Button size=Ui.button(this,pageSize+" 条 ▾");
        size.setMinWidth(0);size.setMinimumWidth(0);size.setPadding(Ui.dp(this,8),0,Ui.dp(this,8),0);
        size.setOnClickListener(v->{
            PopupMenu menu=new PopupMenu(this,size);
            for(int count:new int[]{10,20,50,100})menu.getMenu().add(0,count,count,count+" 条 / 页");
            menu.setOnMenuItemClickListener(item->{
                pageSize=item.getItemId();
                getSharedPreferences("display",0).edit().putInt("fileLogPageSize",pageSize).apply();
                go(0);return true;
            });
            menu.show();
        });
        footer.addView(size,new LinearLayout.LayoutParams(-2,Ui.dp(this,48)));
        scroller.post(()->{
            for(int i=0;i<pages.getChildCount();i++){
                View child=pages.getChildAt(i);
                if(child.isSelected()){scroller.scrollTo(Math.max(0,child.getLeft()-scroller.getWidth()/2),0);break;}
            }
        });
    }

    private void pageButton(LinearLayout parent,String text,String description,boolean enabled,boolean current,Runnable action){
        TextView button=new TextView(this);
        button.setText(text);button.setGravity(Gravity.CENTER);button.setTextSize(14);
        button.setContentDescription(current?description+"，当前页":description);
        if("‹".equals(text)||"›".equals(text))ActionStyle.icon(button);
        else ActionStyle.sortChoice(button,current);
        button.setEnabled(enabled);
        button.setPadding(Ui.dp(this,6),0,Ui.dp(this,6),0);
        if(enabled)button.setOnClickListener(v->action.run());
        int width=Math.max(48,16+text.length()*9);
        parent.addView(button,new LinearLayout.LayoutParams(Ui.dp(this,width),Ui.dp(this,48)));
    }

    private void go(int page){listPage=page;render();}

    private void jump(int total){
        EditText input=new EditText(this);
        input.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        input.setHint("1–"+total);
        AlertDialog dialog=new GalleryDialogBuilder(this).setTitle("跳转页码").setView(input)
                .setPositiveButton("跳转",null).setNegativeButton("取消",null).show();
        dialog.getButton(-1).setOnClickListener(v->{
            try{
                int page=Integer.parseInt(input.getText().toString());
                if(page>=1&&page<=total){dialog.dismiss();go(page-1);return;}
            }catch(NumberFormatException ignored){}
            input.setError("请输入 1 到 "+total+" 之间的页码");
        });
    }

    private void showItem(FileJobs.Summary task,FileJobs.Item item){
        var stamp=history;
        if(stamp==null||item.redacted||!stamp.current(this))return;
        String requested=selected;
        TaskUi.load(this,"读取文件位置",()->FileJobs.get(this).sourceLocation(task,item),source->{
            if(source==null||!resumed||!Objects.equals(requested,selected)||!stamp.current(this))return;
            String reason=item.error.isEmpty()?"上次处理已中断，文件状态待核对。":item.error;
            String target=FileJobs.targetLocation(item);
            String message="来源位置\n"+source
                    +(target==null?"":"\n\n目标位置\n"+target)
                    +"\n\n未完成原因\n"+reason+"\n\n处理建议\n"+itemAdvice(task,item);
            AlertDialog dialog=itemDialog=new GalleryDialogBuilder(this).setTitle(item.name).setMessage(message)
                    .setPositiveButton("关闭",null).show();
            TextView detail=dialog.findViewById(android.R.id.message);
            if(detail!=null)detail.setTextIsSelectable(true);
        });
    }

    private static String itemAdvice(FileJobs.Summary task,FileJobs.Item item){
        String reason=item.error;
        if("LIBRARY_CHANGED".equals(task.status))return "核对当前图库后，重新选择媒体创建任务。";
        if(reason.contains("目标已有")||reason.contains("目标共享")||reason.contains("目标位置已有")||reason.contains("重名")){
            String advice="可在顶部使用「编号重试」「跳过并结束」或「安全覆盖」处理。";
            if(!TransferConflictResolver.supportsConflictBatch(task.operation))
                advice="先核对目标位置的媒体与 XMP，再选择重试。";
            return advice;
        }
        if(reason.contains("元数据保存")||reason.contains("两种 XMP"))
            return "先在「元数据任务」核对该文件的 XMP 和保存状态，再重试。";
        if(reason.contains("位置或记录已改变")||reason.contains("记录已不存在")||reason.contains("记录不存在"))
            return "刷新图库后，重新选择目前仍可访问的媒体创建任务。";
        if(reason.contains("权限")||reason.contains("授权")||reason.contains("读取")||reason.contains("写入"))
            return "检查文件是否仍可访问、目录授权和剩余空间，再重试。";
        return "核对文件位置。若文件操作中断，可回到文件任务列表，在「核对中断的文件操作」中核对搬运状态，再重试。";
    }

    private void confirmDeleteTask(String id,boolean unfinishedTask){
        String message=unfinishedTask
                ?"放弃剩余操作并删除任务？任务会从列表移除，主菜单的未完成计数会更新。已完成的文件操作会保留。"
                :"从列表删除这项任务？已完成的文件操作会保留。";
        new GalleryDialogBuilder(this,true).setTitle("删除任务").setMessage(message)
                .setNegativeButton("取消",null).setPositiveButton("删除任务",(dialog,button)->TaskUi.notice(this,"删除任务",p->{
                    FileJobs store=FileJobs.get(this);
                    if(!store.deleteTask(id)&&store.summary(id)!=null)
                        throw new IllegalStateException(store.running(id)?"任务正在处理，请先安全停止":"任务保护状态已变化，请刷新后重试");
                    return "已删除任务";
                },()->{selected=null;selectedItemIds.clear();listPage=0;render();})).show();
    }
}
