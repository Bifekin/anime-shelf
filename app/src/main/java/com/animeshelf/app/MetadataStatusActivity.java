package com.animeshelf.app;

import android.app.*;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.util.*;

public final class MetadataStatusActivity extends BaseGalleryActivity implements TaskFeedback.Detail {
    @Override public boolean showingTask(String tag,boolean needsReview){
        return visible&&run!=null&&Long.toString(run.id).equals(tag);
    }
    static final int PAGE_SIZE=100;
    static final long POLL_INTERVAL_MS=900L;

    ScrollView scroll;
    LinearLayout body,rowsContainer,pagerBar,filterRow,quickRow,batchActionRow;
    HorizontalScrollView quickScroller;
    View bottomSpacer;
    TextView emptyNote,pageLabel;
    Button previousBtn,nextBtn;
    int page,progressGeneration,rowsGeneration;
    boolean loadingProgress,loadingRows,visible,rowsLoaded;
    boolean multiSelect;
    String statusFilter="ALL";
    final Set<Long> selectedConflictIds=new LinkedHashSet<>();

    Button batchConflicts,multiSelectBtn;
    TextView summary,runNote;
    ImageButton more,overflow;
    MetadataWriteBatch.Run run;
    long pending,conflicts,failedCount,pendingOnlyCount;
    String progressKey="";
    final List<RowSlot> rowSlots=new ArrayList<>();
    int progressQueries,rowQueries,rowViewsCreated,rowViewsUpdated;
    final Handler handler=new Handler(Looper.getMainLooper());
    final Runnable poll=()->loadProgress(false);

    static final class ProgressData {long total,conflicts,failed,pendingOnly;MetadataWriteBatch.Run run;}
    static final class RowSlot {
        long id;String name,status,error;boolean selecting,checked;
        final LinearLayout itemView;
        final CheckBox checkBox;
        final TextView titleView,detailView;
        final View dividerView;
        RowSlot(LinearLayout itemView,CheckBox checkBox,TextView titleView,TextView detailView,View dividerView){
            this.itemView=itemView;this.checkBox=checkBox;this.titleView=titleView;this.detailView=detailView;this.dividerView=dividerView;
        }
        boolean matches(MetadataSave.Row row,boolean selecting,boolean checked){
            return id==row.id
                    &&Objects.equals(name,row.name)
                    &&Objects.equals(status,row.status)
                    &&Objects.equals(error,row.error)
                    &&this.selecting==selecting
                    &&this.checked==checked;
        }
    }

    @Override public void onCreate(Bundle saved){
        Ui.prepare(this);super.onCreate(saved);
        page=saved==null?0:saved.getInt("page");
        String initial=getIntent().getStringExtra("initialFilter");
        if(initial!=null&&Arrays.asList("ALL","CONFLICT","FAILED","PENDING").contains(initial)){
            statusFilter=initial;
        }
        if(saved!=null){
            statusFilter=saved.getString("statusFilter","ALL");
            multiSelect=saved.getBoolean("multiSelect",false);
            long[] savedSel=saved.getLongArray("selectedConflictIds");
            if(savedSel!=null)for(long id:savedSel)selectedConflictIds.add(id);
        }

        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setFitsSystemWindows(true);
        LinearLayout bar=SettingsUi.toolbar(this,"元数据任务");
        more=ToolbarIcons.button(this,"metadataUpdate","保存全部元数据",this::confirmSave);
        more.setImageDrawable(new ToolbarIcons.Icon("metadataUpdate",Color.WHITE));
        bar.addView(more);
        overflow=ToolbarIcons.button(this,"more","更多操作",this::menu);
        overflow.setImageDrawable(new ToolbarIcons.Icon("more",Color.WHITE));
        bar.addView(overflow);
        root.addView(bar);

        LinearLayout heading=new LinearLayout(this);heading.setOrientation(LinearLayout.VERTICAL);
        int settings=GalleryTone.of(this).settings;
        Ui.themeOverlay(heading,settings);
        heading.setPadding(Ui.dp(this,16),Ui.dp(this,12),Ui.dp(this,16),Ui.dp(this,10));
        summary=Ui.title(this,"正在读取保存状态…",16);summary.setTypeface(summary.getTypeface(),Typeface.NORMAL);heading.addView(summary);
        runNote=Ui.muted(this,"");runNote.setTextSize(13);runNote.setPadding(0,Ui.dp(this,4),0,0);runNote.setVisibility(View.GONE);heading.addView(runNote);

        Ui.themeText(summary,settings);
        Ui.themeText(runNote,settings);

        // Compact active batch controls (shown only when a batch is active)
        batchActionRow=new SearchWrap(this);
        batchActionRow.setPadding(0,Ui.dp(this,8),0,0);
        batchActionRow.setVisibility(View.GONE);
        heading.addView(batchActionRow);

        // Quick conflict batch actions (shown only when conflicts > 0)
        quickRow=new LinearLayout(this);
        quickRow.setOrientation(LinearLayout.HORIZONTAL);
        quickRow.setPadding(0,Ui.dp(this,8),0,0);

        batchConflicts=Ui.button(this,"批量处理冲突");
        batchConflicts.setVisibility(View.GONE);
        batchConflicts.setOnClickListener(v->conflictMenu());
        quickRow.addView(batchConflicts,new LinearLayout.LayoutParams(-2,-2));

        multiSelectBtn=Ui.button(this,"多选");
        multiSelectBtn.setVisibility(View.GONE);
        multiSelectBtn.setOnClickListener(v->toggleMultiSelect());
        LinearLayout.LayoutParams msLp=new LinearLayout.LayoutParams(-2,-2);
        msLp.leftMargin=Ui.dp(this,6);
        quickRow.addView(multiSelectBtn,msLp);

        quickScroller=new HorizontalScrollView(this);
        quickScroller.setHorizontalScrollBarEnabled(false);
        quickScroller.setVisibility(View.GONE);
        quickScroller.addView(quickRow);
        heading.addView(quickScroller);

        // Four filter chips: 冲突 / 失败 / 待保存 / 全部
        HorizontalScrollView filterScroller=new HorizontalScrollView(this);
        filterScroller.setHorizontalScrollBarEnabled(false);
        filterRow=new LinearLayout(this);
        filterRow.setOrientation(LinearLayout.HORIZONTAL);
        filterRow.setPadding(0,Ui.dp(this,8),0,0);
        filterScroller.addView(filterRow);
        heading.addView(filterScroller);

        root.addView(heading);SettingsUi.divider(root);

        scroll=new ScrollView(this);
        Ui.themeOverlay(scroll,settings);
        scroll.setFillViewport(true);
        body=new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(0,0,0,Ui.dp(this,12));
        emptyNote=SettingsUi.note(this,"");
        emptyNote.setVisibility(View.GONE);
        body.addView(emptyNote);
        rowsContainer=new LinearLayout(this);rowsContainer.setOrientation(LinearLayout.VERTICAL);
        body.addView(rowsContainer);
        bottomSpacer=SettingsUi.spacer(this);
        body.addView(bottomSpacer);

        pagerBar=new LinearLayout(this);
        pagerBar.setGravity(Gravity.CENTER);
        pagerBar.setPadding(Ui.dp(this,12),Ui.dp(this,8),Ui.dp(this,12),Ui.dp(this,4));
        pagerBar.setVisibility(View.GONE);
        previousBtn=Ui.button(this,"上一页");nextBtn=Ui.button(this,"下一页");
        pageLabel=Ui.muted(this,"第 1 页");pageLabel.setGravity(Gravity.CENTER);
        Ui.themeText(pageLabel,settings);
        pageLabel.setPadding(Ui.dp(this,8),0,Ui.dp(this,8),0);
        pagerBar.addView(previousBtn,new LinearLayout.LayoutParams(-2,-2));
        pagerBar.addView(pageLabel,new LinearLayout.LayoutParams(-2,-2));
        pagerBar.addView(nextBtn,new LinearLayout.LayoutParams(-2,-2));
        previousBtn.setOnClickListener(v->{page--;rowsLoaded=false;loadRows(true);});
        nextBtn.setOnClickListener(v->{page++;rowsLoaded=false;loadRows(true);});
        scroll.addView(body,new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        setContentView(root);SettingsUi.chrome(this,root);
    }

    void confirmSave(){if(!loadingProgress)MetadataSave.confirm(this,run);}

    private void showHelp(){
        ContextHelp.explain(this,"元数据任务说明",
                "• 点击右上角「保存」图标可批量写回全部未保存改动；右上角更多菜单支持「清理空 XMP」（仅清理无标签、未收藏、未评级的冗余空文件）。\n\n"
                        +"• 点击红色冲突项可进入连续差异核对（支持保留图库 / 采用外部 / 自动合并）；长按任意冲突项可开启多选批量处理。\n\n"
                        +"• 颜色含义：绿色表示已保存，黄色表示待处理或已跳过，红色表示外部冲突或写入失败，蓝色表示正在处理。\n\n采用外部只导入 XMP 中提供的字段。还原磁盘数据是另一项操作，确认外部 XMP 不存在时会清除图库暂存的标注。",AppGuideActivity.Topic.METADATA);
    }

    private void toggleMultiSelect(){
        multiSelect=!multiSelect;
        if(!multiSelect)selectedConflictIds.clear();
        renderRun();
        loadRows(true);
    }

    private void conflictMenu(){
        List<Long> selection=multiSelect&&!selectedConflictIds.isEmpty()?new ArrayList<>(selectedConflictIds):null;
        long targetCount=selection!=null?selection.size():conflicts;
        if(targetCount<=0){
            Ui.toast(this,"没有需要处理的冲突");
            return;
        }
        ToolbarChoices.choose(this,batchConflicts,
                new String[]{"批量无损合并（推荐）","批量采用图库数据","批量采用外部 XMP"},-1,index->
                TaskUi.load(this,"核对冲突范围",()->ConflictSelection.preview(
                        new MetadataWriteBatch(this),selection,index==0),frozen->{
                    int count=frozen.entries.size();
                    if(count==0){Ui.toast(this,"没有需要处理的冲突");reload();return;}
                    if(index==0)confirmBatchMerge(frozen);
                    else if(index==1)Ui.confirm(this,"批量采用图库数据",
                            "确认用图库数据覆盖 "+count+" 项冲突对应的 XMP 标注？\n共享标注有分歧或确认后变化的项目留待核对。",
                            ()->startConflictBatch(frozen,MetadataWriteBatch.CONFLICT_LIBRARY));
                    else confirmBatchExternal(frozen,count);
                }));
    }

    private void confirmBatchMerge(ConflictSelection frozen){
        String msg="确认合并 "+frozen.entries.size()+" 项冲突？已详细预检 "+frozen.inspected+" 项。"
                +"\n标签取并集，保留收藏和较高评分。外部 XMP 已删时保留图库标注并重建文件。"
                +(frozen.missing>0?"\n预检发现 "+frozen.missing+" 项外部 XMP 已删。":"")
                +(frozen.unreadable>0?"\n有 "+frozen.unreadable+" 项未能核实。":"")
                +"\n逐项核对，版本变化或无法保留扩展字段的项目不写入。";
        Ui.confirm(this,"批量无损合并（推荐）",msg,
                ()->startConflictBatch(frozen,MetadataWriteBatch.CONFLICT_MERGE));
    }

    private void confirmBatchExternal(ConflictSelection selection,long targetCount){
        LinearLayout content=new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(Ui.dp(this,20),Ui.dp(this,12),Ui.dp(this,20),Ui.dp(this,4));

        TextView desc=new TextView(this);
        desc.setText("将对 "+targetCount+" 项冲突采用外部 XMP 数据。\n\n默认跳过外部 XMP 已删除的项，保留图库标注。确认后发生变化的项目留待核对。");
        desc.setTextSize(14);
        desc.setTextColor(getColor(R.color.text));
        content.addView(desc);

        CheckBox clearDeleted=new CheckBox(this);
        clearDeleted.setTag("checkbox_clear_deleted_external");
        clearDeleted.setText("同时清空外部已删除项的图库标注");
        clearDeleted.setChecked(false);
        LinearLayout.LayoutParams cbLp=new LinearLayout.LayoutParams(-1,-2);
        cbLp.topMargin=Ui.dp(this,12);
        content.addView(clearDeleted,cbLp);

        new GalleryDialogBuilder(this)
                .setTitle("批量采用外部 XMP")
                .setView(content)
                .setNegativeButton("取消",null)
                .setPositiveButton("开始处理",(d,w)->{
                    int policy=clearDeleted.isChecked()
                            ?MetadataWriteBatch.CONFLICT_EXTERNAL
                            :MetadataWriteBatch.CONFLICT_EXTERNAL_SKIP_DELETED;
                    startConflictBatch(selection,policy);
                }).show();
    }

    private void startConflictBatch(ConflictSelection selection,int policy){
        TaskUi.load(this,"准备冲突处理",()->new MetadataWriteBatch(this).startConflicts(selection,policy),batch->{
            multiSelect=false;
            selectedConflictIds.clear();
            MetadataWriteService.start(this,batch.id);
            reload();
        });
    }

    void startCleanEmptyXmp(){
        if(MetadataWriteService.busy()){
            Ui.toast(this,"元数据任务正在运行，请稍后清理");
            return;
        }
        TaskUi.result(this,"预检空 XMP",progress->EmptyXmpCleaner.preview(this,progress),preview->{
            if(preview==null||preview.cleanableFiles==0){
                StringBuilder none=new StringBuilder("未发现可安全清理的空 XMP 文件。");
                if(preview!=null&&(preview.skippedThirdParty>0||preview.skippedPendingOrSibling>0)){
                    none.append("\n\n已自动跳过：");
                    if(preview.skippedThirdParty>0)none.append(preview.skippedThirdParty).append(" 个含第三方字段的 XMP");
                    if(preview.skippedThirdParty>0&&preview.skippedPendingOrSibling>0)none.append("、");
                    if(preview.skippedPendingOrSibling>0)none.append(preview.skippedPendingOrSibling).append(" 个存在共享伙伴或待保存改动的 XMP");
                    none.append("。");
                }
                new GalleryDialogBuilder(this).setTitle("清理空 XMP").setMessage(none.toString())
                        .setPositiveButton("知道了",null).show();
                return;
            }
            StringBuilder msg=new StringBuilder();
            msg.append("发现 ").append(preview.cleanableFiles)
                    .append(" 个可安全清理的空 XMP 文件（无标签、未收藏、0 星且无第三方字段）。");
            if(preview.skippedThirdParty>0||preview.skippedPendingOrSibling>0){
                msg.append("\n\n已自动跳过 ");
                if(preview.skippedThirdParty>0){
                    msg.append(preview.skippedThirdParty).append(" 个含第三方字段的 XMP");
                    if(preview.skippedPendingOrSibling>0)msg.append("、");
                }
                if(preview.skippedPendingOrSibling>0){
                    msg.append(preview.skippedPendingOrSibling).append(" 个存在共享伙伴或待保存改动的 XMP");
                }
                msg.append("。");
            }
            msg.append("\n\n清理后会自动重置同步基线，下次扫描不会报假冲突，也不影响相册、封面或模型推荐。");
            Ui.confirm(this,"清理空 XMP",msg.toString(),()->
                    TaskUi.notice(this,"清理空 XMP",progress->{
                        EmptyXmpCleaner.Summary cleaned=EmptyXmpCleaner.clean(this,progress);
                        return "已清理 "+cleaned.cleanedFiles+" 个空 XMP 文件";
                    },this::reload));
        });
    }

    private void resumeBatch(){
        MetadataWriteBatch.Run pendingRun=run;
        if(pendingRun==null||!pendingRun.active()||MetadataWriteService.busy())return;
        if(!pendingRun.restoring()){
            MetadataWriteService.start(this,pendingRun.id);
            reload();
            return;
        }
        int left=pendingRun.total-pendingRun.processed;
        Ui.confirmDanger(this,"继续还原","已还原 "+pendingRun.saved+" 张，失败 "+pendingRun.failed
                +" 张。继续从当前磁盘读取剩余 "+left+" 张，不会重复处理已完成项。"
                +"\n\n未找到 XMP 且原图通过核对时，会清空对应标签、评分和收藏。暂停后有新改动的项目保留原标注。",()->{
            MetadataWriteService.start(this,pendingRun.id,true);
            reload();
        });
    }

    private void confirmEndBatch(long id){
        Ui.confirm(this,"结束当前批次","已处理的结果保留，其他项目可稍后重新处理。",()->TaskUi.load(this,"结束当前批次",()->{
            new MetadataWriteBatch(this).cancel(id);
            return true;
        },ignored->reload()));
    }

    PopupMenu menu(){
        PopupMenu menu=new PopupMenu(this,overflow!=null?overflow:more);
        android.view.Menu items=menu.getMenu();
        items.setGroupDividerEnabled(true);
        boolean active=run!=null&&run.active(),running=MetadataWriteService.busy();
        if(active){
            if(running)items.add(1,2,1,"安全暂停");
            else{items.add(1,1,1,run.restoring()?"继续还原":"继续保存");items.add(1,3,2,"结束当前批次");}
        }
        items.add(2,19,9,"完整性检查");
        items.add(2,20,10,"清理空 XMP").setEnabled(!running);
        items.add(2,30,20,"说明");
        menu.setOnMenuItemClickListener(item->{switch(item.getItemId()){
            case 1:resumeBatch();break;
            case 2:MetadataWriteService.pause(this);reload();break;
            case 3:if(run!=null)confirmEndBatch(run.id);break;
            case 19:startActivity(new android.content.Intent(this, IntegrityActivity.class));break;
            case 20:startCleanEmptyXmp();break;
            case 30:showHelp();break;
        }return true;});
        menu.show();
        return menu;
    }

    private void renderFilterChips(){
        filterRow.removeAllViews();
        filterRow.addView(filterChip("CONFLICT","冲突 ("+conflicts+")",SettingsUi.dangerColor(this),conflicts>0));
        filterRow.addView(filterChip("FAILED","失败 ("+failedCount+")",SettingsUi.dangerColor(this),failedCount>0));
        filterRow.addView(filterChip("PENDING","待保存 ("+pendingOnlyCount+")",SettingsUi.skippedColor(this),pendingOnlyCount>0));
        filterRow.addView(filterChip("ALL","全部 ("+pending+")",0,false));
    }

    private View filterChip(String key,String label,int accentColor,boolean emphasize){
        TextView chip=SettingsUi.capsuleChip(this,label,key.equals(statusFilter),accentColor,emphasize,()->{
            if(!key.equals(statusFilter)){
                statusFilter=key;
                page=0;
                rowsLoaded=false;
                renderFilterChips();
                loadRows(true);
            }
        });
        chip.setTag("meta_filter_"+key);
        return chip;
    }

    private void renderBatchActions(){
        batchActionRow.removeAllViews();
        boolean active=run!=null&&run.active();
        if(!active){
            batchActionRow.setVisibility(View.GONE);
            return;
        }
        batchActionRow.setVisibility(View.VISIBLE);
        if(MetadataWriteService.busy()){
            batchActionRow.addView(SettingsUi.actionPill(this,"暂停",SettingsUi.skippedColor(this),false,()->{
                MetadataWriteService.pause(this);
                reload();
            }));
        }else{
            long id=run.id;
            batchActionRow.addView(SettingsUi.actionPill(this,run.restoring()?"继续还原":"继续",
                    SettingsUi.runningColor(this),true,this::resumeBatch));
            batchActionRow.addView(SettingsUi.actionPill(this,"结束批次",SettingsUi.dangerColor(this),false,()->confirmEndBatch(id)));
        }
    }

    void renderRun(){
        summary.setText(pending==0?"没有待保存的改动":"待保存 "+pending+" 张");
        summary.setTextColor(pending==0?SettingsUi.doneColor(this):getColor(R.color.text));

        boolean canConflictBatch=conflicts>0&&!MetadataWriteService.busy()&&(run==null||!run.active());
        quickScroller.setVisibility(conflicts>0?View.VISIBLE:View.GONE);
        batchConflicts.setVisibility(conflicts>0?View.VISIBLE:View.GONE);
        batchConflicts.setEnabled(canConflictBatch);
        int selCount=selectedConflictIds.size();
        batchConflicts.setText(multiSelect&&selCount>0?"批量处理已选冲突 · "+selCount:"批量处理冲突 · "+conflicts);
        multiSelectBtn.setVisibility(conflicts>0?View.VISIBLE:View.GONE);
        multiSelectBtn.setEnabled(canConflictBatch);
        multiSelectBtn.setText(multiSelect?"取消多选":"多选");
        if(conflicts==0){multiSelect=false;selectedConflictIds.clear();}

        renderBatchActions();
        renderFilterChips();

        String text="";
        int noteColor=getColor(R.color.settings_secondary);
        if(run!=null){
            String action=run.conflictsOnly()?"冲突处理":"保存";
            String modeLabel=run.merge()?" · 无损合并":run.external()?" · 采用外部 XMP":run.force?" · 采用图库数据":"";
            if(run.restoring()){
                text=MetadataWriteService.busy()?MetadataWriteService.progressText(run):MetadataWriteService.restoreOutcome(run);
                noteColor=run.failed>0||"INVALIDATED".equals(run.status)?SettingsUi.dangerColor(this)
                        :MetadataWriteService.busy()?SettingsUi.runningColor(this)
                        :"COMPLETED".equals(run.status)?SettingsUi.doneColor(this):SettingsUi.skippedColor(this);
            }else if(run.active()){
                text=(MetadataWriteService.busy()?MetadataWriteService.progressText(run)
                        :action+"已暂停或中断 · "+run.processed+" / "+run.total+" 张"
                        +(run.skipped()==0?"":" · 跳过 "+run.skipped()+" 张")
                        +(run.failed==0?"":" · 失败 "+run.failed+" 张"))+modeLabel;
                noteColor=MetadataWriteService.busy()?SettingsUi.runningColor(this):SettingsUi.skippedColor(this);
            }else if("COMPLETED".equals(run.status)){
                text="上次"+action+" · "+run.saved+" 张成功"+(run.failed==0?"":"，"+run.failed+" 张未完成")+" · "+Ui.operationTime(run.updated);
                int skipped=run.skipped();
                if(skipped>0)text+=" · "+skipped+(run.conflictsOnly()?" 张跳过待核对":" 张跳过");
                noteColor=run.failed>0?SettingsUi.dangerColor(this):skipped>0?SettingsUi.skippedColor(this):SettingsUi.doneColor(this);
            }else if("INVALIDATED".equals(run.status)){
                text="图库已还原，请重新开始保存";
                noteColor=SettingsUi.dangerColor(this);
            }else{
                text="上次批次已结束，未保存的改动仍保留";
                noteColor=SettingsUi.skippedColor(this);
            }
            if(run.error!=null&&!run.error.isEmpty()){
                text+="\n"+run.error;
                noteColor=SettingsUi.dangerColor(this);
            }
        }
        runNote.setText(text);
        runNote.setTextColor(noteColor);
        runNote.setVisibility(text.isEmpty()?View.GONE:View.VISIBLE);
    }

    @Override protected void onResume(){super.onResume();visible=true;reload();}
    @Override protected void onPause(){visible=false;progressGeneration++;rowsGeneration++;loadingProgress=false;loadingRows=false;handler.removeCallbacks(poll);super.onPause();}
    @Override protected void onFilesChanged(){progressGeneration++;rowsGeneration++;loadingProgress=false;loadingRows=false;rowsLoaded=false;page=0;reload();}
    @Override protected void onSaveInstanceState(Bundle out){
        out.putInt("page",page);
        out.putString("statusFilter",statusFilter);
        out.putBoolean("multiSelect",multiSelect);
        long[] ids=new long[selectedConflictIds.size()];
        int i=0;for(long id:selectedConflictIds)ids[i++]=id;
        out.putLongArray("selectedConflictIds",ids);
        super.onSaveInstanceState(out);
    }

    void reload(){
        loadProgress(true);
    }

    void loadProgress(boolean forceRows){
        if(body==null||!visible||loadingProgress)return;
        loadingProgress=true;
        int token=++progressGeneration;
        handler.removeCallbacks(poll);
        (MetadataRestore.running()?TaskUi.interactionWorker:TaskUi.worker).execute(()->{try{
            ProgressData data=new ProgressData();
            data.run=new MetadataWriteBatch(this).latest();
            try(Cursor q=AppDatabase.get(this).getReadableDatabase().rawQuery(
                    "SELECT COUNT(*),COALESCE(SUM(j.status='CONFLICT'),0),COALESCE(SUM(j.status='FAILED'),0),COALESCE(SUM(j.status IN('PENDING','WAITING_FILE')),0)"
                            +MetadataSave.pendingFrom(),null)){
                q.moveToFirst();
                data.total=q.getLong(0);
                data.conflicts=q.getLong(1);
                data.failed=q.getLong(2);
                data.pendingOnly=q.getLong(3);
            }
            runOnUiThread(()->{
                if(!visible||token!=progressGeneration||isFinishing()||isDestroyed())return;
                loadingProgress=false;
                progressQueries++;
                pending=data.total;conflicts=data.conflicts;failedCount=data.failed;pendingOnlyCount=data.pendingOnly;
                run=data.run;
                renderRun();
                String nextKey=progressSignature(data);
                boolean changed=!nextKey.equals(progressKey);
                progressKey=nextKey;
                if(forceRows||!rowsLoaded||changed)loadRows(forceRows);
                if(MetadataWriteService.busy())handler.postDelayed(poll,POLL_INTERVAL_MS);
            });
        }catch(Exception error){runOnUiThread(()->{
            if(!visible||token!=progressGeneration)return;
            loadingProgress=false;
            summary.setText("暂时无法读取保存状态");
            runNote.setText(SidecarManager.message(error));
            runNote.setTextColor(SettingsUi.dangerColor(this));
            runNote.setVisibility(View.VISIBLE);
        });}});
    }

    private static String progressSignature(ProgressData data){
        MetadataWriteBatch.Run r=data.run;
        return data.total+"|"+data.conflicts+"|"+data.failed+"|"+data.pendingOnly+"|"+(r==null?"none":r.id+":"+r.status+":"+r.processed+":"+r.saved+":"+r.failed);
    }

    void loadRows(boolean force){
        if(body==null||!visible)return;
        if(loadingRows&&!force)return;
        loadingRows=true;
        int token=++rowsGeneration,requestedPage=page;
        String requestedFilter=statusFilter;
        TaskUi.worker.execute(()->{try{
            List<MetadataSave.Row> rows=MetadataSave.rows(this,requestedFilter,requestedPage*PAGE_SIZE,PAGE_SIZE+1);
            runOnUiThread(()->{
                if(!visible||token!=rowsGeneration||isFinishing()||isDestroyed())return;
                loadingRows=false;
                if(!Objects.equals(requestedFilter,statusFilter)||requestedPage!=page){loadRows(true);return;}
                rowsLoaded=true;
                rowQueries++;
                renderRows(rows);
            });
        }catch(Exception error){runOnUiThread(()->{
            if(!visible||token!=rowsGeneration)return;
            loadingRows=false;
        });}});
    }

    static String stateLabel(String status){
        return "CONFLICT".equals(status)?"需要核对"
                :"FAILED".equals(status)?"保存失败"
                :"WAITING_FILE".equals(status)?"等待文件任务"
                :"等待保存";
    }

    void renderRows(List<MetadataSave.Row> rows){
        int visibleCount=Math.min(PAGE_SIZE,rows.size());
        boolean hasNext=rows.size()>PAGE_SIZE;
        if(visibleCount==0){
            String msg=page>0?"本页已处理完，可返回上一页。"
                    :"CONFLICT".equals(statusFilter)?"当前没有需要核对的冲突。"
                    :"FAILED".equals(statusFilter)?"当前没有保存失败的项目。"
                    :"PENDING".equals(statusFilter)?"当前没有待保存的项目。"
                    :"图库中的新改动会显示在这里。";
            emptyNote.setText(msg);
            emptyNote.setVisibility(View.VISIBLE);
        }else{
            emptyNote.setVisibility(View.GONE);
        }

        for(int i=0;i<visibleCount;i++){
            MetadataSave.Row row=rows.get(i);
            boolean isConflict="CONFLICT".equals(row.status);
            boolean showCheck=multiSelect&&isConflict;
            boolean checked=showCheck&&selectedConflictIds.contains(row.id);
            RowSlot slot;
            if(i<rowSlots.size()){
                slot=rowSlots.get(i);
                if(slot.matches(row,showCheck,checked))continue;
                bindSlot(slot,row,showCheck,checked);
                rowViewsUpdated++;
            }else{
                slot=createSlot(row,showCheck,checked);
                rowSlots.add(slot);
                rowsContainer.addView(slot.itemView);
                rowsContainer.addView(slot.dividerView);
                rowViewsCreated++;
            }
        }
        while(rowSlots.size()>visibleCount){
            RowSlot removed=rowSlots.remove(rowSlots.size()-1);
            rowsContainer.removeView(removed.dividerView);
            rowsContainer.removeView(removed.itemView);
        }

        boolean showPager=page>0||hasNext;
        if(showPager){
            if(pagerBar.getParent()==null)body.addView(pagerBar);
            pagerBar.setVisibility(View.VISIBLE);
            previousBtn.setEnabled(page>0);
            nextBtn.setEnabled(hasNext);
            pageLabel.setText("第 "+(page+1)+" 页");
        }else if(pagerBar.getParent()==body){
            body.removeView(pagerBar);
        }
    }

    private String rowHint(MetadataSave.Row row){
        if("CONFLICT".equals(row.status)){
            return "["+MetadataSave.conflictBadge(row.error)+"] "+row.error;
        }
        if(row.error==null||row.error.isEmpty())return stateLabel(row.status);
        return stateLabel(row.status)+" · "+row.error;
    }

    private int rowStatusColor(String status){
        if("CONFLICT".equals(status)||"FAILED".equals(status))return SettingsUi.dangerColor(this);
        if("SAVED".equals(status))return SettingsUi.doneColor(this);
        return SettingsUi.skippedColor(this);
    }

    private RowSlot createSlot(MetadataSave.Row row,boolean showCheck,boolean checked){
        LinearLayout container=new LinearLayout(this);
        container.setOrientation(LinearLayout.HORIZONTAL);
        container.setGravity(Gravity.CENTER_VERTICAL);

        CheckBox checkBox=new CheckBox(this);
        LinearLayout.LayoutParams cbLp=new LinearLayout.LayoutParams(-2,-2);
        cbLp.leftMargin=Ui.dp(this,12);
        container.addView(checkBox,cbLp);

        String hint=rowHint(row);
        LinearLayout inner=SettingsUi.compactRow(this,row.name,hint,rowStatusColor(row.status),
                "CONFLICT".equals(row.status)||"FAILED".equals(row.status),null);
        TextView titleView=(TextView)inner.getChildAt(0);
        TextView detailView=(TextView)inner.getChildAt(1);
        container.addView(inner,new LinearLayout.LayoutParams(0,-2,1));

        View divider=new View(this);
        divider.setBackgroundColor(getColor(R.color.line));
        divider.setLayoutParams(new LinearLayout.LayoutParams(-1,Ui.dp(this,1)));
        RowSlot slot=new RowSlot(container,checkBox,titleView,detailView,divider);
        bindSlot(slot,row,showCheck,checked);
        return slot;
    }

    private void bindSlot(RowSlot slot,MetadataSave.Row row,boolean showCheck,boolean checked){
        boolean isConflict="CONFLICT".equals(row.status);
        boolean isDanger=isConflict||"FAILED".equals(row.status);
        String hint=rowHint(row);
        slot.id=row.id;slot.name=row.name;slot.status=row.status;slot.error=row.error;
        slot.selecting=showCheck;slot.checked=checked;

        slot.checkBox.setOnCheckedChangeListener(null);
        slot.checkBox.setVisibility(showCheck?View.VISIBLE:View.GONE);
        slot.checkBox.setChecked(checked);
        if(showCheck){
            slot.checkBox.setOnCheckedChangeListener((b,isChecked)->{
                if(isChecked)selectedConflictIds.add(row.id);
                else selectedConflictIds.remove(row.id);
                slot.checked=isChecked;
                renderRun();
            });
        }

        slot.titleView.setText(row.name);
        slot.detailView.setText(hint);
        slot.detailView.setTextColor(rowStatusColor(row.status));
        slot.detailView.setTypeface(null,isDanger?Typeface.BOLD:Typeface.NORMAL);
        slot.itemView.setContentDescription(row.name+"，"+hint);
        slot.itemView.setClickable(true);
        slot.itemView.setFocusable(true);
        slot.itemView.setOnClickListener(v->{
            if(multiSelect&&isConflict){
                if(selectedConflictIds.contains(row.id))selectedConflictIds.remove(row.id);
                else selectedConflictIds.add(row.id);
                renderRun();
                loadRows(true);
            }else if(isConflict){
                openConflictPipeline(row.id);
            }else{
                openRowDialog(row.id,row.name,row.status,row.error);
            }
        });
        slot.itemView.setOnLongClickListener(v->{
            if(!isConflict)return false;
            multiSelect=true;
            selectedConflictIds.add(row.id);
            renderRun();
            loadRows(true);
            return true;
        });
    }

    private void openConflictPipeline(long startId){
        TaskUi.load(this,"读取冲突列表",()->MetadataSave.conflictIds(this),ids->{
            if(ids.isEmpty()){
                MetadataConflict.show(this,startId,"",this::reload);
                return;
            }
            int idx=ids.indexOf(startId);
            if(idx<0){
                ids=new ArrayList<>(ids);
                ids.add(0,startId);
                idx=0;
            }
            MetadataConflict.showQueue(this,ids,idx,this::reload);
        });
    }

    private void openRowDialog(long id,String name,String status,String error){
        String state=stateLabel(status);
        new GalleryDialogBuilder(this).setTitle(name).setMessage(state+"\n\n"+error)
                .setPositiveButton("比较并处理",(d,n)->MetadataConflict.show(this,id,name,this::reload))
                .setNegativeButton("关闭",null).show();
    }
}
