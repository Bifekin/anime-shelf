package com.animeshelf.app;

import android.app.AlertDialog;
import android.os.SystemClock;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;
import java.util.*;
import java.util.concurrent.CancellationException;
import com.animeshelf.app.AssistRank.Row;
import com.animeshelf.app.AssistStore.Confirmation;

/** Draft-only actions. Application still uses the presenter's checked, transactional path. */
final class AssistPending {
    private final AssistWorkflow flow;
    private final AssistActivity a;
    private final AssistStateHolder state;
    private volatile int generation;
    private AlertDialog dialog;
    // The first entry is in flight. Repeated taps on that row must not enqueue a second action.
    private final Map<String,Row> additions=new LinkedHashMap<>();
    private boolean openAfterAdding;
    private Receipt latest;
    private record Receipt(String key,Confirmation item){}

    AssistPending(AssistWorkflow flow){
        this.flow=flow;
        a=flow.a;
        state=flow.state;
    }

    boolean adding(){return !additions.isEmpty();}

    void cancel(){
        generation++;
        if(adding()){
            int remaining=additions.size();
            additions.clear();
            openAfterAdding=false;
            latest=null;
            if(a.alive()){
                a.updatePending();
                Ui.toast(a,"已停止快捷加入，剩余 "+remaining+" 项未加入");
            }
        }
        AlertDialog old=dialog;
        dialog=null;
        if(old!=null)old.dismiss();
    }

    private void open(AlertDialog next){
        AlertDialog old=dialog;
        dialog=next;
        if(old!=null)old.dismiss();
        next.setOnDismissListener(d->{if(dialog==next){dialog=null;generation++;}});
        next.show();
    }

    private boolean valid(int ticket){
        return generation==ticket&&a.alive()&&dialog!=null&&dialog.isShowing();
    }

    private int dp(int n){return Ui.dp(a,n);}
    private LinearLayout body(){
        LinearLayout column=TagUi.column(a);
        column.setPadding(dp(16),dp(6),dp(16),dp(8));
        return column;
    }

    private Button button(String label,boolean primary){
        Button button=Ui.dialogActionButton(a,label);
        if(primary)ActionStyle.primary(button);
        else ActionStyle.compactSize(button,0,32);
        return button;
    }

    private void failed(int ticket,String message){
        if(!valid(ticket))return;
        cancel();
        Ui.toast(a,message);
    }

    void show(){
        if(!a.requireRecommendations())return;
        if(adding()){
            openAfterAdding=true;
            Ui.toast(a,"正在加入推荐，完成后打开待应用清单");
            return;
        }
        cancel();
        new PendingList().show();
    }

    private record Target(String name,List<String> keys,int count,boolean adjusted){}
    private record Summary(List<Target> rows,int tags,int images,int links,int skipped,int adjusted){}

    private static String targetKey(Confirmation item){
        return item.tag>0?"t"+item.tag:"n"+item.name;
    }

    private static Summary summarize(AssistStore store,Map<String,Confirmation> snapshot,Set<String> unconfirmed){
        List<Confirmation> ready=new ArrayList<>();
        snapshot.forEach((key,item)->{if(!unconfirmed.contains(key))ready.add(item);});
        return summarize(snapshot,ready.isEmpty()?null:store.preview(ready,Set.of()),unconfirmed);
    }

    private static Summary summarize(Map<String,Confirmation> snapshot,AssistStore.Preview preview,Set<String> unconfirmed){
        Map<String,List<String>> keys=new LinkedHashMap<>();
        snapshot.forEach((key,item)->keys.computeIfAbsent(targetKey(item),k->new ArrayList<>()).add(key));
        Set<Long> images=new HashSet<>();
        Map<String,Integer> counts=new HashMap<>();
        if(preview!=null)for(Confirmation item:preview.decisions()){
            counts.merge(targetKey(item),item.images.size(),Integer::sum);
            for(var image:item.images)images.add(image.id);
        }
        var targets=new ArrayList<Target>();
        keys.forEach((key,entries)->targets.add(new Target(snapshot.get(entries.get(0)).name,
                entries,counts.getOrDefault(key,preview==null?-1:0),!Collections.disjoint(entries,unconfirmed))));
        int adjusted=0;
        for(Target item:targets)if(item.adjusted())adjusted++;
        if(preview==null)return new Summary(targets,0,0,0,0,adjusted);
        return new Summary(targets,preview.tags().size(),images.size(),preview.total(),preview.skipped(),adjusted);
    }

    private final class PendingList extends BaseAdapter {
        final LinearLayout body=body();
        final TextView summary=Ui.muted(a,"");
        final ListView list=new ListView(a);
        final Button clear=button("移出全部",false),apply=button("应用标注",true),retry=button("重试保存",false);
        final AlertDialog window=new GalleryDialogBuilder(a).setTitle("待应用标注").setView(body).create();
        List<Target> items=List.of();
        Map<String,Confirmation> snapshot=Map.of(),undo=Map.of();
        Set<String> shortcuts=Set.of(),unconfirmed=Set.of();
        Map<String,AssistCheckSelection> removedEdits=Map.of();
        boolean previewFailed;

        void show(){
            summary.setPadding(0,0,0,dp(6));
            summary.setTextSize(14);
            body.addView(summary);
            list.setAdapter(this);
            body.addView(list,Ui.lp(-1,0,1));
            SearchWrap actions=new SearchWrap(a,Gravity.END);
            actions.setPadding(0,dp(8),0,0);
            body.addView(actions,Ui.lp(-1,-2));
            Button close=button("关闭",false);
            close.setOnClickListener(v->cancel());
            retry.setOnClickListener(v->{
                if(previewFailed)load();
                else {flow.retrySave();cancel();}
            });
            clear.setOnClickListener(v->clearOrUndo());
            apply.setOnClickListener(v->{
                if(!current()||!a.requireRecommendations())return;
                cancel();
                a.applyPending();
            });
            for(View child:List.of(clear,retry,close,apply))actions.addView(child,Ui.lp(-2,-2));
            open(window);
            load();
        }

        boolean current(){
            if(state.staged.equals(snapshot)&&unconfirmed.equals(flow.unconfirmedKeys()))return true;
            Ui.toast(a,"待应用内容已变化，已刷新清单");
            undo=Map.of();
            removedEdits=Map.of();
            shortcuts=Set.of();
            load();
            return false;
        }

        void load(){
            final int ticket=++generation;
            final int first=Math.max(0,list.getFirstVisiblePosition());
            final int offset=list.getChildCount()>0?list.getChildAt(0).getTop():0;
            snapshot=new LinkedHashMap<>(state.staged);
            unconfirmed=Set.copyOf(flow.unconfirmedKeys());
            previewFailed=false;
            retry.setText("重试保存");
            retry.setVisibility(state.draftQueue.failed()?View.VISIBLE:View.GONE);
            apply.setEnabled(false);
            clear.setText(undo.isEmpty()?"移出全部":"撤销移出");
            clear.setEnabled(!undo.isEmpty()||!snapshot.isEmpty());
            if(snapshot.isEmpty()){
                summary.setText(undo.isEmpty()?"暂无待应用标注":"已移出全部，图库标注未更改");
                items=List.of();
                notifyDataSetChanged();
                AssistDialogs.fitList(a,window,list,.86f);
                return;
            }
            summary.setText("正在核对可新增的标注…");
            items=List.of();
            notifyDataSetChanged();
            AssistDialogs.fit(a,window,list,dp(48)*Math.min(8,snapshot.size()),.86f);
            var selected=snapshot;
            var held=unconfirmed;
            var store=a.currentStore();
            var index=a.index();
            TaskUi.interactionWorker.execute(()->{
                if(generation!=ticket)return;
                try{
                    var result=summarize(store,selected,held);
                    a.runOnUiThread(()->{
                        if(!valid(ticket)||!current())return;
                        if(index!=a.index()||store!=a.currentStore()){
                            failed(ticket,"图片范围已变化，请重新打开待应用清单");
                            return;
                        }
                        String skipped=result.skipped()==0?"":a.getString(R.string.assist_pending_skipped,result.skipped());
                        if(result.adjusted()>0)skipped+="\n"+result.adjusted()+" 项调整未确认，暂不应用";
                        summary.setText(a.getString(R.string.assist_pending_summary,result.tags(),result.images(),result.links(),skipped));
                        items=result.rows();
                        apply.setEnabled(result.links()>0);
                        retry.setVisibility(state.draftQueue.failed()?View.VISIBLE:View.GONE);
                        notifyDataSetChanged();
                        AssistDialogs.fitList(a,window,list,.86f);
                        list.setSelectionFromTop(Math.min(first,items.size()-1),offset);
                    });
                }catch(Exception e){
                    // A deleted target or a database read failure must not lock the user
                    // out of inspecting/removing drafts. Do not invent a writable count.
                    var fallback=summarize(selected,null,held);
                    a.runOnUiThread(()->{
                        if(!valid(ticket)||!current())return;
                        summary.setText(a.getString(R.string.assist_pending_unavailable,SidecarManager.message(e)));
                        previewFailed=true;
                        retry.setText("重新核对");
                        retry.setVisibility(View.VISIBLE);
                        items=fallback.rows();
                        notifyDataSetChanged();
                        AssistDialogs.fitList(a,window,list,.86f);
                    });
                }
            });
        }

        private void clearOrUndo(){
            if(!current())return;
            if(!undo.isEmpty()){
                state.staged.putAll(undo);
                flow.memory.shortcuts.addAll(shortcuts);
                removedEdits.forEach(flow.memory.edits::putIfAbsent);
                removedEdits=Map.of();
                undo=Map.of();
                shortcuts=Set.of();
            }else{
                undo=snapshot;
                shortcuts=new HashSet<>(flow.memory.shortcuts);
                removedEdits=clearKeys(undo.keySet());
            }
            flow.changed();
            load();
        }

        private void edit(Target item){
            if(!current()||!a.requireRecommendations())return;
            cancel();
            if(item.keys().size()==1){flow.edit(item.keys().get(0));return;}
            String[] labels=new String[item.keys().size()];
            for(int i=0;i<labels.length;i++){
                var c=snapshot.get(item.keys().get(i));
                labels[i]=(c.feature==null?c.name:c.feature)+" · "+c.images.size()+" 张";
            }
            open(new GalleryDialogBuilder(a).setTitle(item.name()+" · 选择来源")
                    .setItems(labels,(d,i)->{
                        cancel();
                        flow.edit(item.keys().get(i));
                    }).setNegativeButton("返回清单",(d,i)->AssistPending.this.show()).create());
        }

        @Override public int getCount(){return items.size();}
        @Override public Target getItem(int i){return items.get(i);}
        @Override public long getItemId(int i){return i;}
        @Override public View getView(int i,View convert,ViewGroup parent){
            LinearLayout row=(LinearLayout)convert;
            if(row==null){
                row=new LinearLayout(a);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(0,dp(4),0,dp(4));
                TextView name=new TextView(a);
                name.setTextSize(15);
                name.setTextColor(a.getColor(R.color.text));
                name.setMinHeight(dp(40));
                name.setGravity(Gravity.CENTER_VERTICAL);
                name.setFocusable(true);
                name.setBackgroundResource(android.R.drawable.list_selector_background);
                row.addView(name,Ui.lp(0,-2,1));
                row.addView(button("移出",false),Ui.lp(-2,-2));
            }
            Target item=items.get(i);
            TextView name=(TextView)row.getChildAt(0);
            name.setText(a.getString(R.string.assist_pending_target,item.name(),
                    item.adjusted()?"调整未确认":item.count()>0?item.count()+" 张":item.count()==0?"暂无新增":"待复核"));
            name.setContentDescription("重新核对 "+name.getText());
            name.setOnClickListener(v->edit(item));
            View remove=row.getChildAt(1);
            remove.setContentDescription("移出本批 "+item.name());
            remove.setOnClickListener(v->{
                if(!current())return;
                clearKeys(item.keys());
                flow.changed();
                load();
            });
            return row;
        }
    }

    private Map<String,AssistCheckSelection> clearKeys(Collection<String> keys){
        Set<Long> targets=new HashSet<>();
        Set<String> removed=new HashSet<>(keys);
        for(String key:keys){
            var item=state.staged.remove(key);
            if(item!=null&&item.tag>0)targets.add(item.tag);
            flow.memory.shortcuts.remove(key);
        }
        flow.memory.mapped.forEach((key,target)->{
            if(targets.contains(target.id()))removed.add(key);
        });
        // Keep only references removed by this operation. Closing the list releases its undo.
        Map<String,AssistCheckSelection> edits=new LinkedHashMap<>();
        for(String key:removed){
            var edit=flow.memory.edits.remove(key);
            if(edit!=null)edits.put(key,edit);
        }
        return edits;
    }

    private static final String FILTER="当前筛选结果";
    private static final String THRESHOLD="batchConfidence";

    private SearchWrap choices(LinearLayout parent,String label,List<String> values,int selected){
        TextView hint=Ui.muted(a,label);
        hint.setPadding(0,dp(6),0,dp(6));
        parent.addView(hint);
        SearchWrap row=new SearchWrap(a);
        for(int i=0;i<values.size();i++){
            TextView chip=Ui.chip(a,values.get(i),i==selected);
            chip.setFocusable(true);
            row.addView(chip,Ui.lp(-2,-2));
            chip.setOnClickListener(v->{
                for(int n=0;n<row.getChildCount();n++)
                    ActionStyle.choice((TextView)row.getChildAt(n),row.getChildAt(n)==v);
            });
        }
        parent.addView(row,Ui.lp(-1,-2));
        return row;
    }

    void batch(String group,List<Row> rows,boolean shortcut){
        if(!a.requireRecommendations())return;
        if(rows.isEmpty()){Ui.toast(a,"当前范围没有可加入的推荐");return;}
        if(shortcut){
            Row row=rows.get(0);
            if(flow.reviewing()||dialog!=null||flow.resolve(row.key())!=row&&!a.filteredRows().contains(row)){
                Ui.toast(a,"推荐已变化，请重新选择");return;
            }
            var edit=flow.memory.edits.get(row.key());
            if(edit!=null&&edit.manual){
                flow.review.chooseKnown(row);
                return;
            }
            if(additions.putIfAbsent(row.key(),row)==null&&additions.size()==1){
                a.updatePending();
                prepare(group,List.of(row),0,true);
            }
            return;
        }
        if(adding()){Ui.toast(a,"正在加入推荐，请稍候");return;}
        cancel();
        var source=a.currentResult();
        var index=a.index();
        LinearLayout column=body();
        SearchWrap scope=choices(column,"加入范围",FILTER.equals(group)?List.of(FILTER):List.of(group,FILTER),0);
        var prefs=a.getSharedPreferences("assist",0);
        int percent=prefs.getInt(THRESHOLD,95);
        List<Integer> values=List.of(80,85,90,95);
        int selected=values.indexOf(percent);
        SearchWrap cut=choices(column,"每张图片的最低置信度",List.of("80%","85%","90%","95%","自定义"),
                selected<0?4:selected);
        EditText custom=TagUi.field(a,"最低置信度（1–100）");
        custom.setInputType(InputType.TYPE_CLASS_NUMBER);
        custom.setText(String.valueOf(percent));
        custom.setVisibility(selected<0?View.VISIBLE:View.GONE);
        column.addView(custom);
        for(int i=0;i<cut.getChildCount();i++){
            int which=i;
            cut.getChildAt(i).setOnClickListener(v->{
                for(int n=0;n<cut.getChildCount();n++)
                    ActionStyle.choice((TextView)cut.getChildAt(n),cut.getChildAt(n)==v);
                custom.setVisibility(which==4?View.VISIBLE:View.GONE);
                if(which==4){custom.requestFocus();custom.selectAll();}
            });
        }
        TextView note=Ui.muted(a,"保留人工选择和已有草稿。未关联、分级和缺少分数的图片不会自动加入。");
        note.setPadding(0,dp(10),0,0);
        column.addView(note);
        ScrollView scroll=new ScrollView(a);
        scroll.addView(column);
        AlertDialog options=new GalleryDialogBuilder(a).setTitle("批量加入高置信推荐").setView(scroll)
                .setNegativeButton("取消",null).setPositiveButton("预览",null).create();
        open(options);
        options.getButton(-1).setOnClickListener(v->{
            if(options!=dialog||!options.isShowing())return;
            if(source!=a.currentResult()||index!=a.index()){stale();return;}
            int p=0;
            for(int n=0;n<values.size();n++)if(cut.getChildAt(n).isSelected())p=values.get(n);
            if(p==0){
                try{p=Integer.parseInt(custom.getText().toString());}
                catch(NumberFormatException ignored){ /* show an inline range hint below */ }
                if(p<1||p>100){custom.setError("请输入 1 至 100 的整数");return;}
            }
            if(!a.requireRecommendations())return;
            boolean all=scope.getChildCount()>1&&scope.getChildAt(1).isSelected();
            List<Row> selectedRows=all?a.filteredRows():rows;
            if(selectedRows.isEmpty()){Ui.toast(a,"筛选结果为空，请重新选择范围");return;}
            prefs.edit().putInt(THRESHOLD,p).apply();
            prepare(all?FILTER:group,selectedRows,p,false);
        });
    }

    private record Scope(AssistStore store,AssistSelectionIndex index,AssistRank.Result result,
                         Map<String,Confirmation> staged,Map<String,Set<Long>> excluded,Set<String> edits){}

    private Set<String> manualEdits(){
        Set<String> keys=new HashSet<>();
        flow.memory.edits.forEach((key,edit)->{if(edit.manual)keys.add(key);});
        return keys;
    }

    Set<String> unconfirmedKeys(){
        var edits=manualEdits();
        if(edits.isEmpty())return Set.of();
        var targets=editedTargets(edits);
        Set<String> held=new HashSet<>();
        state.staged.forEach((key,c)->{
            if(edits.contains(key)||c.tag>0&&targets.contains(c.tag))held.add(key);
        });
        return held;
    }

    private Scope capture(){
        Map<String,Set<Long>> excluded=new HashMap<>();
        flow.memory.excluded.forEach((k,v)->excluded.put(k,Set.copyOf(v)));
        return new Scope(a.currentStore(),a.index(),a.currentResult(),new LinkedHashMap<>(state.staged),
                excluded,manualEdits());
    }
    private boolean current(Scope scope){
        return a.alive()&&a.recommendationsReady()&&scope.store()==a.currentStore()&&scope.index()==a.index()
                &&scope.result()==a.currentResult()&&scope.staged().equals(state.staged)
                &&scope.excluded().equals(flow.memory.excluded)&&scope.edits().equals(manualEdits());
    }

    private TextView loading(String title){
        LinearLayout body=body();
        ProgressBar progress=new ProgressBar(a,null,android.R.attr.progressBarStyleHorizontal);
        progress.setIndeterminate(true);
        body.addView(progress,Ui.lp(-1,dp(8)));
        TextView label=Ui.muted(a,title);
        label.setPadding(0,dp(8),0,0);
        body.addView(label);
        open(new GalleryDialogBuilder(a).setTitle("正在核对推荐").setView(body)
                .setNegativeButton("取消",(d,w)->cancel()).create());
        return label;
    }

    private Set<Long> editedTargets(Set<String> edits){
        Set<Long> editedTargets=new HashSet<>();
        for(String key:edits){
            var mapped=flow.memory.mapped.get(key);
            if(mapped!=null)editedTargets.add(mapped.id());
            else {
                Row edited=flow.resolve(key);
                if(edited!=null&&edited.tag>0)editedTargets.add(edited.tag);
            }
        }
        return editedTargets;
    }

    private void prepare(String group,List<Row> rows,int percent,boolean shortcut){
        Scope scope=capture();
        int sourceFilter=state.home.source;
        int ticket=++generation;
        TextView status=shortcut?null:loading(group+" · "+rows.size()+" 项");
        Set<Long> editedTargets=editedTargets(scope.edits());
        List<Row> eligible=new ArrayList<>();
        int protectedCount=0;
        for(Row row:rows){
            if(scope.edits().contains(row.key())||editedTargets.contains(row.tag)||state.ignored.containsKey(row.key()))
                protectedCount+=row.scores.size();
            else eligible.add(row);
        }
        int held=protectedCount;
        TaskUi.interactionWorker.execute(()->{
            long[] last={0};
            try{
                var proposal=AssistAcceptance.prepare(scope.store(),scope.index(),eligible,percent,
                        scope.staged(),scope.excluded(),()->ticket!=generation,done->{
                            if(shortcut)return;
                            long now=SystemClock.elapsedRealtime();
                            if(done!=1&&done!=eligible.size()&&now-last[0]<100)return;
                            last[0]=now;
                            a.runOnUiThread(()->{
                                if(valid(ticket))status.setText(a.getString(R.string.assist_pending_progress,group,done,eligible.size()));
                            });
                        },shortcut,sourceFilter);
                a.runOnUiThread(()->{
                    if(shortcut){
                        finishShortcut(ticket,scope,rows.get(0),proposal,null);
                        return;
                    }
                    if(!valid(ticket))return;
                    if(!current(scope)){stale();return;}
                    String summary=group+"\n"+proposal.summary()+
                            (held==0?"":"\n另有临时选择或忽略 · "+held+" 条已保留")+
                            "\n\n加入后可在待应用清单中编辑，暂不写入图库。";
                    var builder=new GalleryDialogBuilder(a).setTitle("批量加入预览")
                            .setMessage(summary).setNegativeButton(proposal.links()>0?"取消":"关闭",null);
                    if(proposal.links()>0)builder.setPositiveButton("加入本批",(d,w)->verify(scope,proposal));
                    open(builder.create());
                });
            }catch(CancellationException ignored){
                // Cancellation never publishes a partial proposal.
                if(shortcut)a.runOnUiThread(()->{if(ticket==generation)cancel();});
            }catch(Exception error){
                a.runOnUiThread(()->{
                    if(shortcut)finishShortcut(ticket,scope,rows.get(0),null,SidecarManager.message(error));
                    else failed(ticket,SidecarManager.message(error));
                });
            }
        });
    }

    /** Serialize drafts, not just reads. Each following job must see every earlier artist/tag decision. */
    private void finishShortcut(int ticket,Scope scope,Row row,AssistAcceptance.Result proposal,String error){
        if(ticket!=generation||additions.get(row.key())!=row)return;
        if(!current(scope)||flow.reviewing()||proposal!=null&&!proposal.revision().sameVisibility(scope.store())){
            boolean changed=latest!=null;
            cancel();
            if(changed&&a.alive()&&!a.isBusy())a.render();
            return;
        }
        additions.remove(row.key());
        Confirmation item=proposal==null?null:proposal.choices().get(row.key());
        if(item==null||item.tag!=row.tag||state.staged.containsKey(row.key())||state.ignored.containsKey(row.key())){
            Ui.toast(a,"「"+row.title+"」"+(error==null?"没有可直接加入的推荐，请打开标签核对":error));
        }else{
            state.staged.put(row.key(),item);
            flow.memory.edits.remove(row.key());
            flow.memory.shortcuts.add(row.key());
            latest=new Receipt(row.key(),item);
            a.persistReviewDraft();
        }
        if(adding()){
            Row next=additions.values().iterator().next();
            prepare(next.title,List.of(next),0,true);
            return;
        }
        Receipt receipt=latest;
        latest=null;
        a.render();
        if(openAfterAdding){
            openAfterAdding=false;
            new PendingList().show();
        }else if(receipt!=null){
            var added=receipt.item();
            ActionSnackbar.show(a,"已加入待应用 · "+added.images.size()+" 张\n"+added.name,
                    "撤回",ActionSnackbar.DEFAULT_DURATION_MS,()->undoShortcut(receipt));
        }
    }

    private void undoShortcut(Receipt receipt){
        if(!a.alive()||!a.requireRecommendations())return;
        var manual=manualEdits();
        if(adding()||flow.reviewing()||dialog!=null||manual.contains(receipt.key())
                ||editedTargets(manual).contains(receipt.item().tag)
                ||state.staged.get(receipt.key())!=receipt.item()||!flow.memory.shortcuts.contains(receipt.key())){
            Ui.toast(a,"待应用内容已变化，请打开清单核对");
            return;
        }
        state.staged.remove(receipt.key());
        flow.memory.shortcuts.remove(receipt.key());
        flow.changed();
    }

    private void stale(){
        cancel();
        Ui.toast(a,"图库或本批选择已变化，请重新预览");
    }

    private void verify(Scope scope,AssistAcceptance.Result proposal){
        if(!current(scope)){stale();return;}
        int ticket=++generation;
        loading("正在复核 "+proposal.links()+" 条关联…");
        TaskUi.interactionWorker.execute(()->{
            try{
                if(ticket!=generation)return;
                AssistStore store=scope.store();
                boolean verified=proposal.current(store)&&store.previewBatch(
                        new ArrayList<>(proposal.choices().values()),Set.of(),()->ticket!=generation
                ).total()==proposal.links()&&proposal.current(store);
                a.runOnUiThread(()->{
                    if(!valid(ticket))return;
                    if(!verified||!current(scope)){stale();return;}
                    merge(scope,proposal);
                });
            }catch(CancellationException ignored){
                // Nothing was staged.
            }catch(Exception error){
                a.runOnUiThread(()->failed(ticket,SidecarManager.message(error)));
            }
        });
    }

    private void merge(Scope scope,AssistAcceptance.Result proposal){
        if(!current(scope)||!Collections.disjoint(proposal.choices().keySet(),state.staged.keySet())){
            stale();return;
        }
        cancel();
        state.staged.putAll(proposal.choices());
        for(String key:proposal.choices().keySet()){
            flow.memory.edits.remove(key);
            flow.memory.shortcuts.remove(key);
        }
        flow.changed();
        TaskFeedback.confirmation(a,"已加入待应用 · "+proposal.tags()+" 个标签，"+proposal.links()+" 条关联");
    }
}
