package com.animeshelf.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.database.Cursor;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.Future;
import java.util.function.Consumer;
import static com.animeshelf.app.BatchStore.*;

/** Only the batch id survives activity recreation. Decisions and membership live in SQLite. */
public final class BatchWorkbench {
    private final Activity a;
    private final SearchStyle ui;
    private final Runnable refresh;
    private RulePage page;
    private String id;
    private int offset,filter;
    private static final int PAGE=32;
    private static final String[] FILTER={"全部","只看例外","只看失败","已跳过","同画面候选"};

    public BatchWorkbench(Activity activity,Runnable refresh){
        this.a=activity;this.refresh=refresh;ui=new SearchStyle(a);
    }
    public String openId(){return id;}
    private boolean alive(){return !a.isDestroyed()&&!a.isFinishing();}
    private LinearLayout column(){
        var v=TagUi.column(a);v.setPadding(ui.side,ui.dp(10),ui.side,ui.dp(10));return v;
    }
    private TextView note(LinearLayout parent,String text){
        var t=ui.text(text,13,ui.muted,false);t.setPadding(0,ui.dp(5),0,ui.dp(6));parent.addView(t);return t;
    }
    private Button action(LinearLayout row,String title,boolean primary,Runnable click){
        Button b=ui.action(row,title,click);
        ui.choice(b,primary);b.setSingleLine(false);
        b.setLayoutParams(new LinearLayout.LayoutParams(-2,-2));
        return b;
    }
    private AlertDialog dialog(String title,View body,String positive,Runnable run){
        ScrollView scroll=new ScrollView(a);scroll.addView(body);
        var d=new AlertDialog.Builder(a).setTitle(title).setView(scroll).setNegativeButton("取消",null);
        if(positive!=null)d.setPositiveButton(positive,(x,i)->run.run());
        var result=d.show();ui.dialog(result);return result;
    }
    public void start(LibraryQuery scope,String run,Long leader,List<Long> selected,boolean stackOnly){
        List<Long> snapshot=List.copyOf(selected);
        LinearLayout body=column();
        note(body,"处理范围");
        RuleChoice range=new RuleChoice(ui,"仅已选 · "+snapshot.size()+" 张",leader==null?"当前筛选全部":"本组全部命中项");
        body.addView(range);
        if(leader!=null)range.setSelection(1);
        note(body,"只处理当前筛选命中的图片。文件内容完全相同筛选不包含缩放或重压缩版本。");
        RuleChoice type=new RuleChoice(ui,"合并同图","只堆叠");
        if(stackOnly)type.setSelection(1);
        body.addView(type);
        note(body,"合并同图默认仅回收字节一致副本，异字节候选需对比并选定。只堆叠保留全部文件和各自的标注。");
        var d=dialog("批次整理",body,"后台预检",()->{});
        d.getButton(-1).setOnClickListener(v->{
            boolean all=range.getSelectedItemPosition()==1;
            if(!all&&snapshot.isEmpty()){Ui.toast(a,"尚未选择图片，请明确选择筛选范围");return;}
            boolean merge=type.getSelectedItemPosition()==0;
            offset=filter=0;
            d.dismiss();
            runWork("正在固定成员范围",true,(s,progress)->{
                String batch=s.freeze(scope,all?null:snapshot,leader,run,merge);
                progress.id=batch;
                progress.runner=new BatchRunner(s,batch,progress::update);
                progress.runner.scan(false);
            });
        });
    }
    private interface Work {void run(BatchStore s,Progress progress)throws Exception;}
    private final class Progress {
        volatile String id=BatchWorkbench.this.id;
        volatile BatchRunner runner;
        volatile boolean stopped;
        TextView message;
        volatile long last;
        void update(String text){
            long now=android.os.SystemClock.elapsedRealtime();
            if(now-last<150)return;last=now;
            a.runOnUiThread(()->{if(alive())message.setText(text);});
        }
    }
    private void runWork(String title,boolean scan,Work work){
        Progress p=new Progress();
        LinearLayout body=column();
        p.message=note(body,title);
        var bar=new ProgressBar(a,null,android.R.attr.progressBarStyleHorizontal);bar.setIndeterminate(true);body.addView(bar);
        var d=new AlertDialog.Builder(a).setTitle("批次整理").setView(body).setCancelable(false)
                .setNegativeButton(scan?"取消预检":"暂停",null).show();
        ui.dialog(d);
        Future<?> task=BatchRunner.lane.submit(()->{
            String message="";
            try{work.run(new BatchStore(a),p);}catch(Exception e){message=SidecarManager.message(e);}
            finally{Thread.interrupted();}
            String result=message;
            a.runOnUiThread(()->{
                if(!alive()||p.stopped)return;
                d.dismiss();
                if(!result.isEmpty())Ui.toast(a,result);
                if(!scan)refresh.run();
                if(p.id!=null)open(p.id);
            });
        });
        d.getButton(-1).setOnClickListener(v->{
            v.setEnabled(false);
            p.message.setText("正在停止，已完成的文件操作会保留");
            if(scan){
                p.stopped=true;task.cancel(true);d.dismiss();Ui.toast(a,"已取消，已固定的范围可在批次记录继续");
            }else if(p.runner!=null)TaskUi.interactionWorker.execute(p.runner::pause);
            else {
                p.stopped=true;
                if(task.cancel(false))d.dismiss();
                if(p.runner!=null)TaskUi.interactionWorker.execute(p.runner::pause);
            }
        });
    }
    public void history(int start){
        TaskUi.loadRead(a,"读取批次",()->{
            var s=new BatchStore(a);
            Map<String,String> list=new LinkedHashMap<>();
            try(Cursor c=s.sql.rawQuery("SELECT b.id,b.state,b.created,b.merge_files,COUNT(g.leader),SUM(g.count) FROM review_batch b "
                    +"JOIN review_group g ON b.id=g.batch WHERE b.epoch=? GROUP BY b.id ORDER BY b.created DESC LIMIT 21 OFFSET ?",
                    new String[]{""+s.epoch,""+start})){
                while(c.moveToNext())list.put(c.getString(0),android.text.format.DateFormat.format("MM-dd HH:mm",c.getLong(2))
                        +" · "+(c.getInt(3)==1?"同图":"堆叠")+" · "+c.getInt(5)+" 张 / "+c.getInt(4)+" 组 · "+status(c.getString(1)));
            }
            return list;
        },list->{
            if(list.isEmpty()){Ui.toast(a,"还没有批次");return;}
            var ids=new ArrayList<>(list.keySet());var names=new ArrayList<>(list.values());
            if(names.size()>20)names.set(20,"下一页");
            new AlertDialog.Builder(a).setTitle("批次记录").setItems(names.toArray(new String[0]),(d,i)->{
                if(i==20)history(start+20);else {offset=filter=0;open(ids.get(i));}
            }).show();
        });
    }
    private static String status(String key){
        return switch(key){
            case "SCAN","NEW"->"待预检";case "DRAFT"->"待决定";case "READY"->"可执行";
            case "CLAIMED","OUTBOX"->"待投递";case "QUEUED"->"已入队";case "RUNNING"->"执行中";
            case "PARTIAL"->"部分完成";case "DONE"->"完成";case "BLOCKED"->"暂不可执行";
            case "FAILED"->"失败";case "PAUSED"->"已暂停";case "SKIP"->"已跳过";default->key;
        };
    }
    record Entry(long leader,String text){}
    record Screen(Batch batch,List<Entry> rows,String totals,int chosen,boolean more,int ready,int blocked,int offers){}
    static Screen read(BatchStore s,String id,int offset,int filter)throws Exception{
        Batch b=s.get(id);ArrayList<Entry> rows=new ArrayList<>();
        try(Cursor c=s.sql.rawQuery("SELECT leader,state,count,visible,trash,moves,reason,offers,chosen FROM review_group WHERE batch=?"
                +" AND CASE ? WHEN '0' THEN 1 WHEN '1' THEN (reason<>'' OR offers>0)"
                +" WHEN '2' THEN state IN ('FAILED','BLOCKED') WHEN '3' THEN state='SKIP' WHEN '4' THEN offers>0 ELSE 0 END"
                +" ORDER BY leader LIMIT ? OFFSET ?",new String[]{id,""+filter,""+(PAGE+1),""+offset})){
            while(c.moveToNext()){
                String title="组 "+c.getLong(0)+" · 命中 "+c.getInt(2)+" / "+c.getInt(3)+" · "+status(c.getString(1));
                if(c.getInt(7)>0)title+=" · 同画面 "+c.getInt(8)+"/"+c.getInt(7);
                title+="\n"+(c.getString(6).isEmpty()?"拟回收 "+c.getInt(4)+" 张 · 移动 "+c.getInt(5)+" 张":c.getString(6));
                rows.add(new Entry(c.getLong(0),title));
            }
        }
        String totals;int chosen,ready,blocked,offers;
        try(Cursor c=s.sql.rawQuery("SELECT COUNT(*),SUM(count),SUM(exact),SUM(offers),SUM(chosen),SUM(trash),SUM(stacks),SUM(moves),"
                +"SUM(state='BLOCKED'),SUM(state='DONE'),SUM(state='FAILED'),SUM(state='SKIP'),SUM(state='READY') FROM review_group WHERE batch=?",
                new String[]{id})){
            c.moveToFirst();
            chosen=c.getInt(4);ready=c.getInt(12);blocked=c.getInt(8);offers=c.getInt(3);
            totals=c.getInt(1)+" 张 · "+c.getInt(0)+" 组　"+status(b.state())+"\n"
                    +(b.merge()?"字节重复 "+c.getInt(2)+" 单元 · 同画面候选 "+c.getInt(3)+" · 选定 "+chosen+"\n":"只堆叠，不合并标注\n")
                    +"计划保留 "+(c.getInt(1)-c.getInt(5))+" 张 · 回收 "+c.getInt(5)+" 张\n堆叠 "+c.getInt(6)+" 组 · 移动 "+c.getInt(7)+" 张"
                    +"\n完成 "+c.getInt(9)+" · 阻塞 "+c.getInt(8)+" · 失败 "+c.getInt(10)+" · 跳过 "+c.getInt(11);
        }
        boolean more=rows.size()>PAGE;
        if(more)rows.remove(PAGE);
        return new Screen(b,rows,totals,chosen,more,ready,blocked,offers);
    }
    private int token;
    public void open(String batch){
        int seq=++token;
        id=batch;
        TaskUi.loadRead(a,"读取批次决定",()->read(new BatchStore(a),batch,offset,filter),screen->{
            if(seq!=token||!alive())return;
            if(page!=null)page.dismiss();
            id=batch;
            var body=TagUi.column(a);
            body.setBackgroundColor(ui.bg);
            var list=new ListView(a);
            var top=column();
            String[] lines=screen.totals.split("\n");
            top.addView(ui.text(lines[0],18,ui.ink,true));
            note(top,lines[1]);
            var result=ui.text(lines[2]+"\n"+lines[3],15,ui.accent,true);
            result.setBackground(ui.shape(ui.tint,5,0));
            result.setPadding(ui.dp(12),ui.dp(9),ui.dp(12),ui.dp(9));top.addView(result);
            note(top,lines[4]);
            var controls=new SearchWrap(a);top.addView(controls);
            boolean draft=screen.batch.state().equals("DRAFT");
            if(draft){
                action(controls,"批次规则",false,()->rules(screen.batch));
                if(screen.blocked>0)action(controls,"复检阻塞项",false,()->resume(screen,true));
                if(screen.offers>0)action(controls,"成对比图",true,()->offers(screen.batch,0));
            }
            if(!screen.batch.state().equals("DONE")&&!draft)action(controls,"刷新",false,()->open(batch));
            if(screen.blocked>0&&screen.batch.state().equals("PARTIAL"))
                action(controls,"仅复检阻塞项",false,()->runWork("创建待确认草稿",true,(s,p)->{
                    p.id=s.retryBlocked(batch);
                    p.runner=new BatchRunner(s,p.id,p::update);p.runner.scan(false);
                }));
            action(controls,FILTER[filter],filter!=0,()->new AlertDialog.Builder(a).setTitle("查看批次").setItems(FILTER,(d,i)->{
                filter=i;offset=0;open(batch);
            }).show());
            note(top,"点组查看保留图、标注与例外。异字节候选默认不回收。");
            list.addHeaderView(top,null,false);
            list.setAdapter(new BaseAdapter(){
                public int getCount(){return screen.rows.size();}
                public Entry getItem(int position){return screen.rows.get(position);}
                public long getItemId(int position){return getItem(position).leader;}
                public View getView(int position,View old,ViewGroup parent){
                    LinearLayout row;
                    if(old instanceof LinearLayout cached)row=cached;
                    else{
                        row=column();row.addView(ui.text("",14,ui.ink,true));row.addView(ui.text("",13,ui.muted,false));
                        row.getChildAt(1).setPadding(0,ui.dp(4),0,0);
                    }
                    String[] lines=getItem(position).text.split("\n",2);
                    ((TextView)row.getChildAt(0)).setText(lines[0]);
                    ((TextView)row.getChildAt(1)).setText(lines.length<2?"":lines[1]);
                    return row;
                }
            });
            list.setOnItemClickListener((parent,v,i,l)->{
                if(i>0)review(screen.batch,screen.rows.get(i-1).leader);
            });
            body.addView(list,new LinearLayout.LayoutParams(-1,0,1));
            var footer=TagUi.column(a);
            footer.setPadding(ui.side,ui.dp(4),ui.side,ui.dp(6));body.addView(footer);
            var bottom=new SearchWrap(a,true);footer.addView(bottom);
            if(offset>0)action(bottom,"上一页",false,()->{offset-=PAGE;open(batch);});
            if(screen.more)action(bottom,"下一页",false,()->{offset+=PAGE;open(batch);});
            if(draft){
                Button submit=action(bottom,"确认执行",true,()->confirm(screen));
                if(screen.ready==0){submit.setEnabled(false);submit.setAlpha(.45f);}
            }
            else if(!screen.batch.state().equals("DONE"))action(bottom,"继续未完成项",true,()->resume(screen,false));
            action(bottom,"批次记录",false,()->history(0));
            RulePage shown=new RulePage(a,"批次整理",body);
            page=shown;shown.confirm.setVisibility(View.GONE);
            shown.close.setOnClickListener(v->shown.dismiss());
            shown.setOnDismissListener(d->{if(page==shown){page=null;id=null;token++;}});
            shown.show();
        });
    }
    private void confirm(Screen screen){
        var b=screen.batch;
        var body=column();
        body.addView(ui.text(screen.totals,15,ui.ink,true));
        if(b.merge())note(body,"只在各单元内合并正式标签、普通相册、收藏和最高评分。低清候选可能有细微差分，文件恢复不会撤销标注并集。");
        note(body,b.rule().optBoolean("stack",true)?"剩余版本按组堆叠。跨目录移至"+(b.rule().optBoolean("fewest")?"存活成员最多":"最新存活图片所在")+"的目录，同名自动编号。":"剩余版本留在原处，不再堆叠。");
        if(screen.chosen>0)note(body,"你已在对比中选定 "+screen.chosen+" 个同画面单元。请核对保留图，局部检查不能保证没有差分。");
        dialog("核对固定计划",body,screen.chosen>0?"确认所选同画面并执行":"确认执行",()->resume(screen,false));
    }
    private void resume(Screen screen,boolean retry){
        boolean scan=retry||"SCAN".equals(screen.batch.state());
        runWork(scan?"继续预检":"正在核对并执行",scan,(s,p)->{
            p.runner=new BatchRunner(s,screen.batch.id(),p::update);
            if(p.stopped)return;
            if(scan)p.runner.scan(retry);else p.runner.execute(screen.batch);
        });
    }
    private CheckBox choice(LinearLayout parent,String label,boolean value,Consumer<Boolean> change){
        var box=new CheckBox(a);box.setText(label);ui.choice(box,value);
        box.setOnCheckedChangeListener((v,on)->{ui.choice(box,on);change.accept(on);});
        parent.addView(box,new LinearLayout.LayoutParams(-1,-2));
        return box;
    }
    record PairView(Group group,BatchPlan plan,JSONObject offer,Models.MediaItem keeper,Models.MediaItem donor){}
    record PairPage(List<PairView> pairs,boolean more){}
    private void offers(Batch b,int start){
        TaskUi.loadRead(a,"读取候选",()->{
            BatchStore s=new BatchStore(a);
            List<PairView> out=new ArrayList<>();
            boolean more=false;
            try(Cursor c=s.sql.rawQuery("SELECT leader FROM review_group WHERE batch=? AND state='READY' AND offers>0 ORDER BY leader LIMIT 5 OFFSET ?",
                    new String[]{b.id(),""+start})){
                while(c.moveToNext()){
                    if(c.getPosition()==4){more=true;break;}
                    Group g=s.group(b.id(),c.getLong(0));
                    BatchPlan p=new BatchPlan(g.plan());
                    if(p.doc.has("manualUnit")||p.doc.optBoolean("keepAll"))continue;
                    var proposals=p.doc.getJSONArray("offers");
                    for(int i=0;i<proposals.length();i++){
                        var o=proposals.getJSONObject(i);
                        var keeper=s.db.getMedia(o.getLong("keep"));var donor=s.db.getMedia(o.getLong("donor"));
                        if(keeper==null||donor==null||keeper.hidden||donor.hidden||keeper.offline||donor.offline)continue;
                        out.add(new PairView(g,p,o,keeper,donor));
                    }
                }
            }
            return new PairPage(out,more);
        },page->{
            List<PairView> pairs=page.pairs();
            if(pairs.isEmpty()){Ui.toast(a,"本页没有可供对比的候选");return;}
            var body=column();
            note(body,"左侧为建议保留图，右侧为拟回收版本。点图放大，核对局部差异。只选确定属于同画面的配对。");
            Set<JSONObject> chosen=new HashSet<>();
            for(PairView pair:pairs){
                var row=ui.row();body.addView(row);
                for(var m:List.of(pair.keeper,pair.donor)){
                    var col=TagUi.column(a);row.addView(col,new LinearLayout.LayoutParams(0,-2,1));
                    var image=new ImageView(a);image.setScaleType(ImageView.ScaleType.FIT_CENTER);
                    image.setContentDescription("放大 "+m.name);
                    image.setOnClickListener(v->StackConflictWorkbenchDialog.preview(a,m));
                    col.addView(image,new LinearLayout.LayoutParams(-1,ui.dp(136)));
                    ThumbnailLoader.get(a).load(m,image,480);
                    note(col,"#"+m.id+" "+m.name+"\n"+m.width+" × "+m.height+" · "+m.mime+"\n"+android.text.format.Formatter.formatFileSize(a,m.size));
                }
                note(body,pair.offer.optString("reason")+" · 仅核验 192 × 192 采样，可能遗漏差分");
                if(pair.offer.optBoolean("selected"))chosen.add(pair.offer);
                choice(body,"选定为同画面 · 保留左图",chosen.contains(pair.offer),on->{
                    if(on)chosen.add(pair.offer);else chosen.remove(pair.offer);
                });
                ui.line(body,0);
            }
            var dialog=dialog("同画面对比 · 第 "+(start/4+1)+" 页",body,"保存本页决定",()->{});
            var nav=new SearchWrap(a);body.addView(nav);
            if(start>0)action(nav,"上一页",false,()->{dialog.dismiss();offers(b,start-4);});
            if(page.more)action(nav,"下一页",false,()->{dialog.dismiss();offers(b,start+4);});
            note(body,"保存后仍需确认执行。未选异字节版本保留，字节副本仍按规则处理。");
            dialog.getButton(-1).setOnClickListener(v->{
                dialog.dismiss();
                runWork("保存候选",true,(s,progress)->{
                    Map<Long,PairView> changed=new LinkedHashMap<>();
                    for(var pair:pairs){
                        if(pair.offer.optBoolean("selected")!=chosen.contains(pair.offer)){
                            pair.offer.put("selected",chosen.contains(pair.offer));
                            changed.put(pair.group.leader(),pair);
                        }
                    }
                    for(var pair:changed.values()){
                        pair.plan.calculate();
                        pair.plan.preflight(s,pair.group);
                    }
                    s.sql.beginTransactionNonExclusive();
                    try{
                        check(s.get(b.id()).revision()==b.revision());
                        for(var pair:changed.values())s.save(pair.group,pair.plan,"READY",pair.group.reason());
                        s.sql.setTransactionSuccessful();
                    }finally{s.sql.endTransaction();}
                });
            });
        });
    }
    private void rules(Batch b){
        var body=column();
        if(b.merge())note(body,"字节一致时保留");
        RuleChoice keep=new RuleChoice(ui,"已有堆叠优先","较新文件优先");
        keep.setSelection(b.rule().optBoolean("newest")?1:0);
        if(b.merge())body.addView(keep);
        boolean[] stack={!b.merge()||b.rule().optBoolean("stack",true)};
        if(b.merge())choice(body,"剩余版本按组堆叠",stack[0],v->stack[0]=v);
        note(body,"跨目录目标 · 同名自动编号");
        RuleChoice dest=new RuleChoice(ui,"最新图片目录","移动最少");
        dest.setSelection(b.rule().optBoolean("fewest")?1:0);
        body.addView(dest);
        note(body,"只改可执行项，保留手选保留图、全部保留和跳过决定。");
        EditText exclusions=new EditText(a);
        if(b.merge()){
            note(body,"仅存履历的版本标签 ID（可选，逗号隔开，按组已排除的标签保留）");
            ui.searchField(exclusions);exclusions.setHint("例如 12, 37");body.addView(exclusions);
        }
        dialog("批次规则",body,"更新预览",()->{
            boolean newest=keep.getSelectedItemPosition()==1,fewest=dest.getSelectedItemPosition()==1;
            String input=exclusions.getText().toString().trim();
            runWork("更新计划",true,(s,p)->{
                JSONArray tags=new JSONArray();
                if(!input.isEmpty())for(String part:input.split("[,， ]+")){
                    if(!part.matches("[0-9]{1,17}")||tags.length()>=128)throw new IOException("请填写最多 128 个有效标签 ID");
                    tags.put(Long.parseLong(part));
                }
                new BatchRunner(s,b.id(),p::update).rules(b,new JSONObject().put("stack",stack[0])
                        .put("newest",newest).put("fewest",fewest).put("excluded",tags));
            });
        });
    }
    record Detail(Group g,BatchPlan plan,Map<Long,Models.MediaItem> rows,String receipts){}
    private void review(Batch b,long leader){
        TaskUi.loadRead(a,"读取本组",()->{
            var s=new BatchStore(a);
            Group g=s.group(b.id(),leader);
            BatchPlan plan=new BatchPlan(g.plan());
            Map<Long,Models.MediaItem> rows=new HashMap<>();
            if(!plan.members.isEmpty())for(var item:new StackRepository(s.db).selected(plan.members.keySet(),null)){
                if(!item.hidden)rows.put(item.id,item);
            }
            StringBuilder detail=new StringBuilder();
            try(Cursor c=s.sql.rawQuery("SELECT request,state,detail FROM review_action WHERE batch=? AND leader=?",
                    new String[]{b.id(),""+leader})){
                while(c.moveToNext())detail.append("\n").append(status(c.getString(1))).append(" · ").append(c.getString(2)).append("\n").append(c.getString(0));
            }
            if(!rows.keySet().containsAll(plan.members.keySet())&&"DRAFT".equals(b.state()))throw BatchStore.changed();
            return new Detail(g,plan,rows,detail.toString());
        },d->{
            try{compare(b,d);}catch(Exception e){Ui.toast(a,SidecarManager.message(e));}
        });
    }
    private void save(Detail d,String state){
        runWork("保存决定",true,(s,progress)->{
            BatchPlan p=d.plan;
            p.calculate();
            if(state.equals("READY"))p.preflight(s,d.g);
            else {p.trash=p.stacks=p.moves=p.chosen=p.offers=p.exact=0;}
            s.save(d.g,p,state,p.doc.optString("note"));
        });
    }
    private void compare(Batch b,Detail d)throws Exception{
        var g=d.g;var p=d.plan;
        LinearLayout body=column();
        note(body,"命中 "+g.count()+" / 可见 "+g.visible()+" · "+status(g.state())+" "+g.reason()+d.receipts);
        boolean editable=b.state().equals("DRAFT")&&("READY".equals(g.state())||"SKIP".equals(g.state()));
        if(!editable){dialog("处理详情",body,null,null);return;}
        LinkedHashSet<Long> selected=new LinkedHashSet<>();
        long[] keeper={0};
        Set<Long> excluded=p.excluded();
        if(p.doc.has("manualUnit")){
            JSONObject m=p.doc.getJSONObject("manualUnit");
            keeper[0]=m.getLong("keep");selected.addAll(ids(m.getJSONArray("ids")));
        }
        if(p.moves>0)note(body,"拟移动 "+p.moves+" 张至 "+p.members.get(p.target).getString("label")+" · 同名编号");
        TextView summary=ui.text("",14,ui.accent,true);body.addView(summary);
        Runnable update=()->{
            try{
                p.calculate();
                StringBuilder text=new StringBuilder("保留 "+p.survivors.size()+" 张 · 拟回收 "+p.trash+" 张");
                for(JSONObject u:p.units)text.append("\n留 #").append(u.getLong("keep")).append(" · ").append(u.getString("reason")).append(" · 成员 ").append(u.getJSONArray("ids"));
                summary.setText(text);
            }catch(Exception e){summary.setText("决定冲突，请重新选择");}
        };
        update.run();
        var offers=p.doc.getJSONArray("offers");
        if(b.merge()&&offers.length()>0){
            note(body,"默认不选。逐项对比后可选多个同画面单元，选中后将同时纳入各自的字节副本。");
            for(int i=0;i<offers.length();i++){
                JSONObject o=offers.getJSONObject(i);
                choice(body,"留 #"+o.getLong("keep")+" · 回收 #"+o.getLong("donor")+"\n"+o.getString("reason"),
                        o.optBoolean("selected"),on->{
                            try{
                                o.put("selected",on);p.doc.remove("manualUnit");p.doc.put("keepAll",false);
                                selected.clear();keeper[0]=0;update.run();
                            }catch(JSONException ex){throw new IllegalStateException(ex);}
                        });
            }
        }
        note(body,b.merge()?"点击图片放大。手选时勾选成员并指定保留图，手选单元取代本组画面建议。":"点击图片放大。只堆叠不传播标注。");
        var cards=TagUi.column(a);body.addView(cards);
        List<Long> keys=new ArrayList<>(p.members.keySet());
        int[] start={0};
        Runnable draw=()->{
            cards.removeAllViews();
            for(int n=start[0];n<Math.min(start[0]+6,keys.size());n++){
                long key=keys.get(n);
                var item=d.rows.get(key);
                if(item==null)continue;
                var row=ui.row();cards.addView(row);
                ImageView thumb=new ImageView(a);thumb.setScaleType(ImageView.ScaleType.FIT_CENTER);
                thumb.setContentDescription("查看 "+item.name);
                row.addView(thumb,new LinearLayout.LayoutParams(ui.dp(106),ui.dp(112)));
                ThumbnailLoader.get(a).load(item,thumb,480);
                thumb.setOnClickListener(v->StackConflictWorkbenchDialog.preview(a,item));
                var fields=TagUi.column(a);row.addView(fields,new LinearLayout.LayoutParams(0,-2,1));
                note(fields,"#"+key+" "+item.name+"\n"+item.width+" × "+item.height+" · "+item.mime+" · "
                        +android.text.format.Formatter.formatFileSize(a,item.size)+"\n"+p.members.get(key).optString("label"));
                if(b.merge()){
                    choice(fields,"手选成员",selected.contains(key),on->{if(on)selected.add(key);else selected.remove(key);});
                    Button pick=action(fields,"保留此图",keeper[0]==key,()->{
                        keeper[0]=key;selected.add(key);summary.setText("手选保留 #"+key+" · 请点下方「应用手选」");
                    });
                    pick.setContentDescription("指定保留图 "+item.name);
                    JSONObject m=p.members.get(key);
                    var albums=m.optJSONArray("albums");
                    List<String> albumNames=new ArrayList<>();
                    for(int j=0;albums!=null&&j<albums.length();j++)albumNames.add(albums.optJSONObject(j).optString("name"));
                    note(cards,"评级 "+item.rating+" 星 · "+(item.favorite?"已收藏":"未收藏")
                            +" · 相册 "+(albumNames.isEmpty()?"无":String.join("、",albumNames)));
                    JSONArray tags=m.optJSONArray("tags");
                    if(tags!=null&&tags.length()>0){
                        note(cards,"点选仅存履历的版本标签（按标签 ID 对本组生效）");
                        var chips=new SearchWrap(a,true);cards.addView(chips);
                        for(int i=0;i<Math.min(tags.length(),60);i++){
                            var tag=tags.optJSONObject(i);long tid=tag.optLong("tag_id");
                            CheckBox chip=choice(chips,tag.optString("name")+" #"+tid,excluded.contains(tid),on->{
                                if(on)excluded.add(tid);else excluded.remove(tid);
                            });
                            chip.setLayoutParams(new LinearLayout.LayoutParams(-2,-2));
                        }
                        if(tags.length()>60)note(cards,"仅列出前 60 个。其余标签默认并入，请核对后决定或保留全部。");
                    }
                }
                ui.line(cards,0);
            }
        };
        draw.run();
        if(keys.size()>6){
            var nav=new SearchWrap(a);body.addView(nav);
            action(nav,"前 6 张",false,()->{start[0]=Math.max(0,start[0]-6);draw.run();});
            action(nav,"后 6 张",false,()->{if(start[0]+6<keys.size())start[0]+=6;draw.run();});
        }
        var tools=new SearchWrap(a,true);body.addView(tools);
        var dialog=dialog("组 "+g.leader()+" · 对比",body,"保存决定",()->{});
        dialog.getButton(-1).setOnClickListener(v->{
            try{
                p.doc.put("excluded",new JSONArray(excluded));
                if(!selected.isEmpty()){
                    if(!selected.contains(keeper[0])||selected.size()<2){Ui.toast(a,"至少选两张，并指定其中一张保留");return;}
                    p.manual(new ArrayList<>(selected),keeper[0]);
                }
                dialog.dismiss();save(d,"READY");
            }catch(Exception e){Ui.toast(a,SidecarManager.message(e));}
        });
        if(b.merge()){
            dialog.getButton(-1).setText("应用手选 / 保存");
            action(tools,"全部保留",false,()->{
                try{p.doc.put("keepAll",true);p.doc.remove("manualUnit");dialog.dismiss();save(d,"READY");}
                catch(Exception e){Ui.toast(a,SidecarManager.message(e));}
            });
        }
        boolean skipped=g.state().equals("SKIP");
        action(tools,skipped?"恢复跳过项":"跳过此组",false,()->{dialog.dismiss();save(d,skipped?"READY":"SKIP");});
    }
}
