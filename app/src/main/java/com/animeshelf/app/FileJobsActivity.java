package com.animeshelf.app;

import android.app.*;
import android.content.*;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.*;
import android.view.Gravity;
import android.view.View;
import android.widget.*;
import java.util.*;

public final class FileJobsActivity extends BaseGalleryActivity {
    private static final String RECOVERY_TITLE="核对中断的文件操作";
    final Handler handler=new Handler(Looper.getMainLooper());
    LinearLayout body;
    TextView title;
    String selected,rendered="",renderedSelection;
    String itemFilter="all";
    boolean unfinished,loading,resumed;
    int page,generation,listPage,pageSize;
    String newest;
    final Set<String> selectedItemIds=new LinkedHashSet<>();

    final Runnable poll=new Runnable(){public void run(){render();if(resumed)handler.postDelayed(this,1000);}};

    @Override public void onCreate(Bundle saved){
        Ui.prepare(this);super.onCreate(saved);
        selected=saved==null?getIntent().getStringExtra("task"):saved.getString("task");
        pageSize=getSharedPreferences("display",0).getInt("fileLogPageSize",20);
        unfinished=getIntent().getBooleanExtra("onlyUnfinished",false);
        String initialFilter=getIntent().getStringExtra("filter");
        if(initialFilter!=null&&Arrays.asList("all","failed","skipped","done").contains(initialFilter)){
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
        SettingsUi.taskHistoryMenu(this,bar,this::clearCompleted);root.addView(bar);
        ScrollView scroll=new ScrollView(this);body=new LinearLayout(this);body.setOrientation(LinearLayout.VERTICAL);body.setPadding(0,0,0,Ui.dp(this,20));scroll.addView(body);root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));setContentView(root);SettingsUi.chrome(this,root);
    }

    @Override protected void onResume(){super.onResume();resumed=true;handler.post(poll);}

    private void clearCompleted(){
        TaskUi.notice(this,"清理任务记录",p->{
            int count=FileJobs.get(this).deleteCompleted();
            return count==0?"没有已完成任务":"已删除 "+count+" 条任务记录";
        },()->{generation++;loading=false;listPage=0;render();});
    }

    @Override protected void onPause(){resumed=false;generation++;loading=false;handler.removeCallbacks(poll);super.onPause();}
    @Override protected void onFilesChanged(){if(resumed)render();}
    @Override public void onBackPressed(){if(selected!=null){selected=null;selectedItemIds.clear();page=0;itemFilter="all";render();}else super.onBackPressed();}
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
            case "PAUSED":return "已停止";
            case "LIBRARY_CHANGED":return "图库已更换，旧任务已停用";
            default:return "等待处理";
        }
    }

    private boolean isDarkTheme(){
        return (getResources().getConfiguration().uiMode&Configuration.UI_MODE_NIGHT_MASK)==Configuration.UI_MODE_NIGHT_YES;
    }

    private int dangerColor(){
        return isDarkTheme()?0xFFF87171:0xFFDC2626;
    }

    private int skippedColor(){
        return isDarkTheme()?0xFF94A3B8:0xFF475569;
    }

    private int doneColor(){
        return isDarkTheme()?0xFF6EE7B7:0xFF15803D;
    }

    void row(String name,String hint,Runnable action){body.addView(SettingsUi.row(this,name,hint,action));SettingsUi.divider(body);}

    void render(){
        if(loading)return;loading=true;int token=++generation;
        String requested=selected;
        String requestedFilter=itemFilter;
        int requestedPage=page,requestedListPage=listPage,requestedSize=pageSize;
        boolean requestedUnfinished=unfinished;
        TaskUi.worker.execute(()->{try{
            FileJobs store=FileJobs.get(this);
            List<FileJobs.Summary> latest=store.list(false,0,1);
            String latestKey=latest.isEmpty()?"":latest.get(0).id+":"+latest.get(0).updated;
            FileJobs.Summary task=requested==null?null:store.summary(requested);
            int totalPages=requested==null?Math.max(1,(store.countLogs(requestedUnfinished)+requestedSize-1)/requestedSize):1;
            List<FileJobs.Summary> tasks=requested==null?store.list(requestedUnfinished,requestedListPage*requestedSize,requestedSize+1):Collections.emptyList();
            List<FileJobs.Item> details=task==null||VaultMoveJobs.OPERATION.equals(task.operation)
                    ?Collections.emptyList()
                    :store.itemsByFilter(requested,requestedFilter,requestedPage*200,201);
            Map<Long,Models.MediaItem> liveMedia=resolveLiveMedia(details.subList(0,Math.min(200,details.size())));
            boolean running=requested!=null&&(store.running(requested)||VaultMoveJobs.session(requested)!=null);
            int recoverable=requested==null?FileOperations.recoverableCount(this):0;
            runOnUiThread(()->{
                if(token!=generation||isFinishing()||isDestroyed())return;
                loading=false;
                if(!Objects.equals(requested,selected)||requestedPage!=page||!Objects.equals(requestedFilter,itemFilter)
                        ||requestedListPage!=listPage||requestedSize!=pageSize||requestedUnfinished!=unfinished){
                    render();return;
                }
                boolean updated=newest!=null&&!newest.equals(latestKey);
                newest=latestKey;
                if(selected==null&&listPage>0&&(updated||tasks.isEmpty())){listPage=0;render();return;}
                display(tasks,task,details,liveMedia,running,totalPages,recoverable);
            });
        }catch(Exception e){
            runOnUiThread(()->{if(token==generation){loading=false;Ui.toast(this,"无法读取文件任务："+SidecarManager.message(e));}});
        }});
    }

    private Map<Long,Models.MediaItem> resolveLiveMedia(List<FileJobs.Item> items){
        if(items==null||items.isEmpty())return Collections.emptyMap();
        Set<Long> unique=new LinkedHashSet<>();
        for(FileJobs.Item item:items)if(item.media>0)unique.add(item.media);
        if(unique.isEmpty())return Collections.emptyMap();
        AppDatabase db=AppDatabase.get(this);
        Map<Long,Models.MediaItem> found=new HashMap<>(unique.size()*2);
        List<Long> idList=new ArrayList<>(unique);
        for(int offset=0;offset<idList.size();offset+=BulkMetadataEdit.PAGE){
            List<Long> chunk=idList.subList(offset,Math.min(offset+BulkMetadataEdit.PAGE,idList.size()));
            String[] args=new String[chunk.size()];
            for(int i=0;i<chunk.size();i++)args[i]=Long.toString(chunk.get(i));
            for(Models.MediaItem m:db.rawMedia(
                    "SELECT * FROM media WHERE deleted=0 AND offline=0 AND id IN("+BulkMetadataEdit.marks(chunk.size())+")",
                    args,false)){
                if(mediaFileExists(m))found.put(m.id,m);
            }
        }
        return found;
    }

    private boolean mediaFileExists(Models.MediaItem item){
        if(item==null||item.offline)return false;
        if(item.path!=null&&!item.path.isEmpty())return new java.io.File(item.path).isFile();
        if(item.uri==null||item.uri.isEmpty())return false;
        try(android.content.res.AssetFileDescriptor afd=getContentResolver().openAssetFileDescriptor(android.net.Uri.parse(item.uri),"r")){
            return afd!=null;
        }catch(Exception unavailable){
            return false;
        }
    }

    private void openTaskMedia(List<Long> viewableIds,long selectedId){
        if(viewableIds.isEmpty())return;
        int index=viewableIds.indexOf(selectedId);
        if(index<0)index=0;
        String token=SelectionStore.save(this,viewableIds);
        startActivity(new Intent(this,ViewerActivity.class)
                .putExtra("selection",token)
                .putExtra("selectedId",selectedId)
                .putExtra("index",index));
    }

    void display(List<FileJobs.Summary> tasks,FileJobs.Summary task,List<FileJobs.Item> details,
                 Map<Long,Models.MediaItem> liveMedia,boolean running,int totalPages,int recoverable){
        boolean stopPending=task!=null&&FileJobs.get(this).stopRequested(task.id);
        StringBuilder stamp=new StringBuilder(String.valueOf(selected)).append('/').append(page)
                .append(itemFilter).append(running).append(stopPending).append(listPage).append(pageSize)
                .append(unfinished).append(totalPages).append('/').append(recoverable)
                .append(':').append(selectedItemIds.size());
        if(task!=null)stamp.append(task.id).append(task.status).append(task.done).append('/').append(task.skipped).append('/').append(task.failed).append(task.updated);
        for(FileJobs.Summary s:tasks)stamp.append(s.id).append(s.status).append(s.done).append('/').append(s.skipped).append('/').append(s.failed).append(s.updated);
        for(FileJobs.Item i:details)stamp.append(i.id).append(i.status).append(i.error).append(i.target).append(liveMedia.containsKey(i.media)?'1':'0').append(selectedItemIds.contains(i.id)?'s':'n');
        if(rendered.equals(stamp.toString()))return;
        rendered=stamp.toString();
        String viewKey=selected+"/"+page+"/"+itemFilter+"/"+listPage+"/"+pageSize+"/"+unfinished;
        ScrollView scroll=(ScrollView)body.getParent();
        int offset=Objects.equals(viewKey,renderedSelection)?scroll.getScrollY():0;
        renderedSelection=viewKey;
        body.removeAllViews();
        body.post(()->scroll.scrollTo(0,offset));

        if(selected==null){showRecent(tasks,totalPages,recoverable);return;}
        if(task==null){selected=null;selectedItemIds.clear();rendered="";render();return;}

        title.setText(FileJobs.label(task.operation));
        body.addView(SettingsUi.section(this,"任务状态"));
        String summaryLine=status(task.status)+"\n完成 "+task.done+" / "+task.total
                +(task.skipped>0?" · 已跳过 "+task.skipped:"")
                +(task.failed>0?" · 冲突/失败 "+task.failed:"");
        body.addView(SettingsUi.note(this,summaryLine));

        String id=task.id;
        boolean vaultMove=VaultMoveJobs.OPERATION.equals(task.operation);
        boolean unfinishedTask=!"COMPLETE".equals(task.status)&&!"LIBRARY_CHANGED".equals(task.status);
        boolean supportsBatchConflict=!running&&!vaultMove&&"PARTIAL".equals(task.status)
                &&task.failed>0&&TransferConflictResolver.supportsConflictBatch(task.operation);

        // Keep selectedItemIds pruned to currently failed items.
        if(supportsBatchConflict){
            Set<String> validFailed=new HashSet<>();
            for(FileJobs.Item item:details)if("FAILED".equals(item.status))validFailed.add(item.id);
            selectedItemIds.retainAll(validFailed);
        }else{
            selectedItemIds.clear();
        }

        if(!running)row("删除任务",unfinishedTask?"放弃剩余操作并移出列表":"从文件任务列表移除",()->confirmDeleteTask(id,unfinishedTask));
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
        }else if(unfinishedTask){
            row("继续未完成项目",vaultMove?"解锁原保险箱后继续移入":"保留已完成的结果，按任务中的名称重试其余文件",()->{
                if(vaultMove)startActivity(new Intent(this,VaultActivity.class).putExtra(VaultMoveJobs.EXTRA,id));
                else FileWorkUi.restart(this,id,false);
                render();
            });
        }

        if(vaultMove){body.addView(SettingsUi.note(this,"任务编号："+task.id));return;}

        if(supportsBatchConflict){
            addBatchConflictBar(task,details);
        }

        addFilterChips(task);

        body.addView(SettingsUi.section(this,"文件项目 · 第 "+(page+1)+" 页"));
        if(details.isEmpty()){
            String emptyHint="failed".equals(itemFilter)?"没有冲突或未完成的项目"
                    :"skipped".equals(itemFilter)?"没有已跳过的项目"
                    :"done".equals(itemFilter)?"没有已完成的项目":"没有文件项目";
            body.addView(SettingsUi.note(this,emptyHint));
        }

        List<FileJobs.Item> pageItems=details.subList(0,Math.min(200,details.size()));
        List<Long> viewableIds=new ArrayList<>();
        Set<Long> seenViewable=new HashSet<>();
        for(FileJobs.Item item:pageItems){
            if(liveMedia.containsKey(item.media)&&seenViewable.add(item.media))viewableIds.add(item.media);
        }
        for(FileJobs.Item item:pageItems){
            addItemRow(task,item,liveMedia.get(item.media),viewableIds,running,supportsBatchConflict);
        }
        if(page>0)row("上一页","每页最多 200 个项目",()->{page--;render();});
        if(details.size()>200)row("下一页","查看后续文件项目",()->{page++;render();});
        body.addView(SettingsUi.note(this,"任务编号："+task.id));
    }

    private void addBatchConflictBar(FileJobs.Summary task,List<FileJobs.Item> visibleDetails){
        body.addView(SettingsUi.section(this,"批量冲突处理"));
        int checkedCount=selectedItemIds.size();
        String scopeText=checkedCount>0
                ?"已勾选 "+checkedCount+" 项（仅作用于已勾选项目）"
                :"将作用于全部 "+task.failed+" 个冲突/失败项目（可在下方勾选单项）";

        LinearLayout header=new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(Ui.dp(this,16),Ui.dp(this,4),Ui.dp(this,16),Ui.dp(this,6));
        TextView scope=Ui.muted(this,scopeText);
        scope.setTextSize(12);
        header.addView(scope,new LinearLayout.LayoutParams(0,-2,1));

        TextView toggle=new TextView(this);
        toggle.setText(checkedCount>0?"取消勾选":"全选当前失败项");
        toggle.setTextSize(12);
        toggle.setTypeface(null,Typeface.BOLD);
        toggle.setTextColor(getColor(R.color.dialog_action));
        toggle.setPadding(Ui.dp(this,8),Ui.dp(this,4),Ui.dp(this,4),Ui.dp(this,4));
        toggle.setOnClickListener(v->{
            if(!selectedItemIds.isEmpty()){
                selectedItemIds.clear();
            }else{
                for(FileJobs.Item item:visibleDetails){
                    if("FAILED".equals(item.status))selectedItemIds.add(item.id);
                }
            }
            rendered="";
            render();
        });
        header.addView(toggle);
        body.addView(header);

        Collection<String> scopeIds=checkedCount>0?new ArrayList<>(selectedItemIds):null;
        String id=task.id;

        row("批量重名编号并重试",
                "遇到目标重名时从 (1) 起自动编号，媒体与 XMP 同步编号并保留目标原文件",
                ()->Ui.confirm(this,"批量重名编号并重试",
                        (checkedCount>0?"将对已勾选的 "+checkedCount+" 项":"将对全部未完成项")
                                +"执行重名自动编号重试（支持复制、移动与回收站恢复）。媒体与 XMP 同步编号，目标已有文件保留。",
                        ()->{
                            FileWorkUi.restart(this,id,true,scopeIds);
                            selectedItemIds.clear();
                            rendered="";
                            render();
                        }));

        row("批量跳过冲突并结束",
                "将"+(checkedCount>0?"已勾选的 "+checkedCount+" 项":"全部冲突/失败项")+"标记为已跳过；无剩余失败项时任务直接完成",
                ()->Ui.confirm(this,"批量跳过冲突并结束",
                        "确定跳过"+(checkedCount>0?"已勾选的 "+checkedCount+" 个失败项":"全部冲突/失败项")+"？源文件和目标文件均不改动。",
                        ()->TaskUi.notice(this,"跳过冲突",p->{
                            TransferConflictResolver.Outcome out=TransferConflictResolver.skipConflicts(this,id,scopeIds);
                            return "已跳过 "+out.skipped+" 项";
                        },()->{
                            selectedItemIds.clear();
                            rendered="";
                            render();
                        })));

        row("批量安全覆盖（旧文件入回收站）",
                "仅对已入库本机目标执行：先把旧目标移入私有回收站，再提交新文件",
                ()->TaskUi.load(this,"检查可覆盖目标",
                        ()->TransferConflictResolver.countSafeOverwriteTargets(this,id,scopeIds),
                        targetCount->{
                            if(targetCount<=0){
                                Ui.toast(this,"当前没有可安全覆盖的重名冲突项");
                                return;
                            }
                            Ui.confirm(this,"批量安全覆盖（旧文件入回收站）",
                                    "预计将 "+targetCount+" 个目标位置的旧文件（及独享旧 XMP）先安全移入私有回收站，再提交新文件。\n\n未入库的外部文件或不支持的 SAF 路径会被自动保护并跳过，绝不直接裸删。",
                                    ()->TaskUi.notice(this,"安全覆盖",p->{
                                        TransferConflictResolver.Outcome out=TransferConflictResolver.safeOverwrite(this,id,scopeIds,p);
                                        StringBuilder msg=new StringBuilder("覆盖成功 ").append(out.resolved).append(" 项");
                                        if(out.skipped>0)msg.append("，跳过 ").append(out.skipped).append(" 项");
                                        if(out.failed>0)msg.append("，保留失败 ").append(out.failed).append(" 项");
                                        return msg.toString();
                                    },()->{
                                        selectedItemIds.clear();
                                        rendered="";
                                        render();
                                    }));
                        }));
    }

    private void addFilterChips(FileJobs.Summary task){
        HorizontalScrollView scroller=new HorizontalScrollView(this);
        scroller.setHorizontalScrollBarEnabled(false);
        LinearLayout row=new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(Ui.dp(this,12),Ui.dp(this,8),Ui.dp(this,12),Ui.dp(this,8));
        row.addView(filterChip("all","全部 ("+task.total+")",false));
        row.addView(filterChip("failed","冲突与失败 ("+task.failed+")",task.failed>0));
        row.addView(filterChip("skipped","已跳过 ("+task.skipped+")",false));
        row.addView(filterChip("done","已完成 ("+task.done+")",false));
        scroller.addView(row);
        body.addView(scroller);
        SettingsUi.divider(body);
    }

    private View filterChip(String key,String label,boolean highlightDanger){
        boolean active=key.equals(itemFilter);
        TextView chip=new TextView(this);
        chip.setTag("filter_chip_"+key);
        chip.setText(label);
        chip.setTextSize(13);
        chip.setTypeface(null,active||highlightDanger?Typeface.BOLD:Typeface.NORMAL);
        int textColor=active
                ?(highlightDanger?android.graphics.Color.WHITE:getColor(R.color.dialog_action))
                :(highlightDanger?dangerColor():getColor(R.color.text));
        chip.setTextColor(textColor);
        chip.setPadding(Ui.dp(this,12),Ui.dp(this,6),Ui.dp(this,12),Ui.dp(this,6));

        GradientDrawable bg=new GradientDrawable();
        bg.setCornerRadius(Ui.dp(this,16));
        if(active){
            bg.setColor(highlightDanger?dangerColor():getColor(R.color.surface2));
            bg.setStroke(Ui.dp(this,1),highlightDanger?dangerColor():getColor(R.color.dialog_action));
        }else{
            bg.setColor(getColor(R.color.surface));
            bg.setStroke(Ui.dp(this,1),highlightDanger?dangerColor():getColor(R.color.line));
        }
        chip.setBackground(bg);
        chip.setOnClickListener(v->{
            if(!key.equals(itemFilter)){
                itemFilter=key;
                page=0;
                render();
            }
        });
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-2,-2);
        lp.rightMargin=Ui.dp(this,8);
        chip.setLayoutParams(lp);
        return chip;
    }

    private void addItemRow(FileJobs.Summary task,FileJobs.Item item,Models.MediaItem media,
                            List<Long> viewableIds,boolean running,boolean selectable){
        boolean failed="FAILED".equals(item.status);
        boolean skipped="SKIPPED".equals(item.status);
        boolean done="DONE".equals(item.status);
        boolean interrupted="RUNNING".equals(item.status)&&!running;
        boolean hasDetails=failed||interrupted;
        boolean isConflict=TransferConflictResolver.isConflictItem(item);

        LinearLayout line=new LinearLayout(this);
        line.setOrientation(LinearLayout.HORIZONTAL);
        line.setGravity(Gravity.CENTER_VERTICAL);

        if(failed){
            View strip=new View(this);
            strip.setTag("failed_strip");
            strip.setBackgroundColor(dangerColor());
            line.addView(strip,new LinearLayout.LayoutParams(Ui.dp(this,4),LinearLayout.LayoutParams.MATCH_PARENT));
        }

        if(selectable&&failed){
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
        thumb.setContentDescription(item.name);
        LinearLayout.LayoutParams thumbLp=new LinearLayout.LayoutParams(Ui.dp(this,48),Ui.dp(this,48));
        thumbLp.leftMargin=Ui.dp(this,selectable&&failed?4:(failed?12:16));
        thumbLp.topMargin=Ui.dp(this,8);
        thumbLp.bottomMargin=Ui.dp(this,8);
        line.addView(thumb,thumbLp);

        Runnable openViewer=media==null?null:()->openTaskMedia(viewableIds,media.id);
        if(media!=null){
            ThumbnailLoader.get(this).load(media,thumb,160);
            thumb.setClickable(true);
            thumb.setFocusable(true);
            thumb.setOnClickListener(v->openViewer.run());
        }

        String stateText;
        if(done)stateText="已完成";
        else if(skipped)stateText="已跳过"+(item.error==null||item.error.isEmpty()?"":"："+item.error);
        else if(failed)stateText=(isConflict?"● 重名冲突：":"● 未完成：")+item.error;
        else if("RUNNING".equals(item.status))stateText=interrupted?"上次处理已中断":"正在处理";
        else stateText="等待处理";

        String renamed=item.target!=null&&!item.target.equals(item.name)?"新名称："+item.target+"\n":"";
        String detailText=renamed+stateText+(hasDetails?"\n查看文件位置和处理建议":"");

        Runnable rowClick=hasDetails?()->showItem(task,item):openViewer;
        LinearLayout itemRow=SettingsUi.row(this,item.name,detailText,rowClick!=null?rowClick:()->{});
        itemRow.setClickable(rowClick!=null);
        itemRow.setFocusable(rowClick!=null);
        if(itemRow.getChildCount()>=2&&itemRow.getChildAt(1) instanceof TextView detailView){
            if(failed){
                detailView.setTextColor(dangerColor());
                detailView.setTypeface(null,Typeface.BOLD);
            }else if(skipped){
                detailView.setTextColor(skippedColor());
            }else if(done){
                detailView.setTextColor(doneColor());
            }
        }
        line.addView(itemRow,new LinearLayout.LayoutParams(0,-2,1));
        body.addView(line);
        SettingsUi.divider(body);
    }

    private void showRecent(List<FileJobs.Summary> tasks,int totalPages,int recoverable){
        title.setText("文件任务");
        if(recoverable>0)row(RECOVERY_TITLE+"（"+recoverable+" 项）",
                "核验残留记录并处理可安全恢复的文件",this::confirmRecovery);
        row(unfinished?"仅显示未完成":"显示全部任务","点击切换任务范围",()->{unfinished=!unfinished;listPage=0;render();});
        body.addView(SettingsUi.section(this,"最近任务 · 第 "+(listPage+1)+" 页"));
        if(tasks.isEmpty())body.addView(SettingsUi.note(this,unfinished?"没有未完成的任务":"还没有文件任务"));
        for(FileJobs.Summary task:tasks.subList(0,Math.min(pageSize,tasks.size()))){
            Runnable open=()->{selected=task.id;selectedItemIds.clear();page=0;itemFilter=task.failed>0?"failed":"all";render();};
            LinearLayout line=new LinearLayout(this);line.setGravity(Gravity.CENTER_VERTICAL);
            String hint=status(task.status)+" · 完成 "+task.done+" / "+task.total
                    +(task.skipped>0?" · 跳过 "+task.skipped:"")
                    +(task.failed>0?" · 冲突/失败 "+task.failed:"");
            LinearLayout itemRow=SettingsUi.row(this,FileJobs.label(task.operation),hint,open);
            if(task.failed>0&&itemRow.getChildCount()>=2&&itemRow.getChildAt(1) instanceof TextView sub){
                sub.setTextColor(dangerColor());
                sub.setTypeface(null,Typeface.BOLD);
            }
            line.addView(itemRow,new LinearLayout.LayoutParams(0,-2,1));
            TextView time=Ui.muted(this,Ui.operationTime(task.updated));time.setTextSize(11);time.setGravity(Gravity.END);
            time.setPadding(0,0,Ui.dp(this,16),0);time.setOnClickListener(v->open.run());line.addView(time);
            body.addView(line);SettingsUi.divider(body);
        }
        pagination(totalPages);
    }

    private void confirmRecovery(){
        new AlertDialog.Builder(this).setTitle(RECOVERY_TITLE)
                .setMessage("检查中断的复制、移动、重命名及回收站操作。对尚未提交的操作，尝试恢复原位置或清理可确认的临时副本。对已提交的操作，先核验目标文件，再清理可确认的源文件。文件已变化或无法核实时，会保留文件供核对。")
                .setNegativeButton("取消",null)
                .setPositiveButton("开始恢复",(dialog,button)->startRecovery()).show();
    }

    private void startRecovery(){
        Context context=getApplicationContext();
        String feedback=UUID.randomUUID().toString();
        TaskFeedback.started(this,feedback,"正在核对文件操作");
        TaskUi.result(this,RECOVERY_TITLE,progress->{
            String status="正在核对文件记录";
            progress.set(status);
            FileJobService.recoveryNotice(context,status,true);
            String details;
            try{
                int count=new FileOperations(context).recover(progress);
                status=details=count==0?"没有待核对操作":"已核对 "+count+" 项操作";
            }catch(Exception error){
                status=progress.cancelled?"核对已暂停":"核对失败";
                details=status+" · "+SidecarManager.message(error);
            }finally{
                context.sendBroadcast(new Intent(context.getPackageName()+".FILES_CHANGED").setPackage(context.getPackageName()));
            }
            TaskFeedback.finished(context,feedback,status);
            FileJobService.recoveryNotice(context,details,false);
            return status;
        },result->render());
    }

    private void pagination(int total){
        LinearLayout footer=new LinearLayout(this);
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
        footer.addView(size,new LinearLayout.LayoutParams(-2,Ui.dp(this,44)));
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
        button.setSelected(current);button.setEnabled(enabled);
        button.setTextColor(getColor(enabled?R.color.text:R.color.muted));
        if(current){
            GradientDrawable box=new GradientDrawable();
            box.setColor(getColor(R.color.surface2));box.setStroke(Ui.dp(this,1),getColor(R.color.dialog_action));
            button.setBackground(box);
        }
        if(enabled)button.setOnClickListener(v->action.run());
        int width=Math.max(36,12+text.length()*9);
        parent.addView(button,new LinearLayout.LayoutParams(Ui.dp(this,width),Ui.dp(this,40)));
    }

    private void go(int page){listPage=page;render();}

    private void jump(int total){
        EditText input=new EditText(this);
        input.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        input.setHint("1–"+total);
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("跳转页码").setView(input)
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
        TaskUi.load(this,"读取文件位置",()->FileJobs.get(this).sourceLocation(task,item),source->{
            String reason=item.error.isEmpty()?"上次处理已中断，文件状态待核对。":item.error;
            String target=FileJobs.targetLocation(item);
            String message="来源位置\n"+source
                    +(target==null?"":"\n\n目标位置\n"+target)
                    +"\n\n未完成原因\n"+reason+"\n\n处理建议\n"+itemAdvice(task,item);
            AlertDialog dialog=new AlertDialog.Builder(this).setTitle(item.name).setMessage(message)
                    .setPositiveButton("关闭",null).show();
            TextView detail=dialog.findViewById(android.R.id.message);
            if(detail!=null)detail.setTextIsSelectable(true);
        });
    }

    private static String itemAdvice(FileJobs.Summary task,FileJobs.Item item){
        String reason=item.error;
        if("LIBRARY_CHANGED".equals(task.status))return "核对当前图库后，重新选择媒体创建任务。";
        if(reason.contains("目标已有")||reason.contains("目标共享")||reason.contains("目标位置已有")){
            String advice="可在顶部使用「批量重名编号并重试」「批量跳过冲突并结束」或「批量安全覆盖（旧文件入回收站）」处理。";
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
        new AlertDialog.Builder(this).setTitle("删除任务").setMessage(message)
                .setNegativeButton("取消",null).setPositiveButton("删除任务",(dialog,button)->TaskUi.notice(this,"删除任务",p->{
                    FileJobs store=FileJobs.get(this);
                    if(!store.deleteTask(id)&&store.summary(id)!=null)
                        throw new IllegalStateException("任务正在处理，请先安全停止");
                    return "已删除任务";
                },()->{selected=null;selectedItemIds.clear();listPage=0;render();})).show();
    }
}
