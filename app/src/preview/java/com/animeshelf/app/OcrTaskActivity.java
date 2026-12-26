package com.animeshelf.app;

import android.app.AlertDialog;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.*;
import com.animeshelf.app.security.AppLockManager;

import java.io.IOException;
import java.util.*;
import static com.animeshelf.app.OcrBatchPlan.Mode;
import static com.animeshelf.app.OcrBatchFiles.Action;
import static com.animeshelf.app.OcrBatchStore.Job;

/** Foreground tool. The activity observes durable work and never owns an inference task. */
public final class OcrTaskActivity extends BaseGalleryActivity {
    private SearchStyle ui;
    private LinearLayout body;
    private TextView status, details;
    private ProgressBar progress;
    private OcrBatchPlan.Scope scope;
    private String label;
    private OcrBatchPlan plan;
    private OcrBatchFiles.Stats stats;
    private Mode mode = Mode.FILL;
    private boolean japanese, visible, waiting, reading, auditGrants, recheckFiles;
    private long[] deferredIds = new long[0];
    private CancellationSignal request;
    private CancellationSignal failureRequest;
    private OcrFailurePage.Retry retry;
    private long revision;
    private OcrBatch observing;
    private Job displayedJob;
    private AlertDialog failures;
    private String error = "";
    private final Runnable observe = this::tick;

    @Override protected void onCreate(Bundle state) {
        Ui.prepare(this);
        super.onCreate(state);
        ui = new SearchStyle(this);
        var page = TagUi.column(this);
        page.setFitsSystemWindows(true);
        var toolbar = SettingsUi.toolbar(this,"图片文字识别");
        Button history = Ui.button(this,"任务记录");
        ActionStyle.toolbar(history);
        history.setOnClickListener(v -> history());
        toolbar.addView(history,new LinearLayout.LayoutParams(-2,-1));
        page.addView(toolbar);
        var scroll = new ScrollView(this);
        body = TagUi.column(this);
        body.setPadding(ui.side,ui.dp(6),ui.side,ui.dp(24));
        scroll.addView(body);
        page.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        setContentView(page);
        SettingsUi.chrome(this,page);
        if (getIntent().hasExtra("selection")) {
            String token = getIntent().getStringExtra("selection");
            scope = new OcrBatchPlan.Scope(token == null ? "" : token,null,0,false);
            label = "当前多选";
        }
        if (state != null) {
            japanese = state.getBoolean("ja");
            mode = Mode.valueOf(state.getString("mode","FILL"));
            if (state.containsKey("label")) {
                label = state.getString("label");
                scope = new OcrBatchPlan.Scope(state.getString("pick"),state.getString("folder"),
                        state.getLong("album"),state.getBoolean("all"));
                if (state.containsKey("retryId"))
                    retry = new OcrFailurePage.Retry(state.getLong("retryId"),state.getString("retryKey"),
                            state.getLong("retryJob"),state.getString("retryToken"),state.getString("retryStamp"));
            }
        }
    }

    @Override protected void onSaveInstanceState(Bundle b) {
        super.onSaveInstanceState(b);
        b.putBoolean("ja",japanese); b.putString("mode",mode.name());
        if (scope != null) {
            b.putString("label",label); b.putString("pick",scope.selection());
            b.putString("folder",scope.folder()); b.putLong("album",scope.album()); b.putBoolean("all",scope.all());
            if (retry != null) {
                b.putLong("retryId",retry.id()); b.putString("retryKey",retry.key());
                b.putLong("retryJob",retry.job()); b.putString("retryToken",retry.token());
                b.putString("retryStamp",retry.stamp());
            }
        }
    }

    @Override protected void onResume() {
        super.onResume();
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        if (AppLockManager.needsUnlock(this)) return;
        visible = true;
        auditGrants = true;
        reload();
        tick();
    }

    @Override protected void onPause() {
        visible = false;
        if (request != null) request.cancel();
        OcrBatch.UI.removeCallbacks(observe);
        cancelFailures();
        body.removeAllViews();
        super.onPause();
    }

    @Override protected void onFilesChanged() {
        cancelFailures();
        recheckFiles = true;
        if (visible && OcrBatch.active == null && !waiting) reload();
    }

    private void tick() {
        if (!visible) return;
        OcrBatch running = OcrBatch.active;
        if (observing != running || revision != OcrBatch.revision) reload();
        else if (running != null) drawProgress(running.job, running.progress);
        OcrBatch.UI.postDelayed(observe, 300);
    }

    private void reload() {
        cancelFailures();
        if (request != null) request.cancel();
        var signal = request = new CancellationSignal();
        plan = null;
        stats = null;
        error = "";
        revision = OcrBatch.revision;
        observing = OcrBatch.active;
        reading = observing == null;
        render();
        if (!reading) {
            auditGrants = true;
            return;
        }
        boolean audit = auditGrants;
        long[] revisit = recheckFiles && deferredIds.length > 0 ? deferredIds : null;
        var frozen = scope;
        var selectedFailure = retry;
        TaskUi.worker.execute(() -> {
            try {
                signal.throwIfCanceled();
                OcrLookup.drain(getApplicationContext(),signal);
                long[] deferred = audit ? OcrBatchFiles.audit(getApplicationContext(),signal)
                        : revisit == null ? null : OcrGrantAudit.run(getApplicationContext(),signal,revisit);
                signal.throwIfCanceled();
                var info = OcrBatchFiles.stats(this);
                Job last = info.history().isEmpty() ? null : info.history().get(0);
                boolean paused = last != null && last.state()==OcrBatchStore.READY;
                var draft = frozen == null || paused ? null : OcrBatchPlan.readAfterDrain(getApplicationContext(),frozen,signal);
                // A repeated failure belongs to the new job. Do not keep offering the
                // previous job's action or silently redirect it to another record.
                boolean reselect = selectedFailure != null && draft != null && draft.failed > 0
                        && !OcrBatch.matchesRetry(getApplicationContext(),draft,selectedFailure);
                runOnUiThread(() -> {
                    if (!visible || signal.isCanceled()) return;
                    if (revision != OcrBatch.revision || OcrBatch.active != null) {
                        reload();
                        return;
                    }
                    stats = info;
                    if (reselect) {
                        plan = null;
                        scope = null;
                        retry = null;
                        Ui.toast(this,"失败项已更新，请从任务记录或原范围重新选择");
                    } else {
                        plan = draft;
                    }
                    if (deferred != null) deferredIds = deferred;
                    recheckFiles = false;
                    auditGrants = false;
                    reading = false;
                    render();
                });
            } catch (IOException | RuntimeException e) {
                runOnUiThread(() -> {
                    if (!visible || signal.isCanceled()) return;
                    reading = false;
                    error = readError(e, frozen != null);
                    render();
                });
            }
        });
    }

    static String readError(Exception e, boolean selected) {
        if (e instanceof OcrBatchFiles.AuditUnavailable || e instanceof SecurityException)
            return "图片授权暂时不可用，请检查权限后重试";
        if (e instanceof OcrIndex.Corrupt)
            return "图片文字缓存损坏，请清理后重新识别";
        return selected ? "范围或权限已变化，请重新核对" : "暂时无法读取图片文字，请检查文件和存储空间后重试";
    }

    private TextView line(LinearLayout parent,String value,int size,int color,boolean bold) {
        var text = ui.text(value,size,color,bold);
        text.setPadding(0,ui.dp(4),0,ui.dp(4));
        parent.addView(text);
        return text;
    }

    private LinearLayout panel(String title) {
        var box = TagUi.column(this);
        box.setBackground(ui.shape(ui.field,8,ui.rule));
        box.setPadding(ui.dp(12),ui.dp(7),ui.dp(12),ui.dp(9));
        var params = new LinearLayout.LayoutParams(-1,-2);
        params.topMargin = ui.dp(9);
        body.addView(box,params);
        line(box,title,15,ui.ink,true).setAccessibilityHeading(true);
        return box;
    }

    private SearchWrap actions(LinearLayout box) {
        var row = new SearchWrap(this,Gravity.START,7);
        row.setPadding(0,ui.dp(5),0,ui.dp(2));
        box.addView(row,new LinearLayout.LayoutParams(-1,-2));
        return row;
    }

    private Button button(LinearLayout row,String name,boolean selected,Runnable click) {
        Button button = ui.action(row,name,click);
        ui.tool(button,null,selected);
        return button;
    }
    private void primary(LinearLayout row,String name,Runnable click) {
        Button b = button(row,name,false,click);
        ActionStyle.primary(b);
    }

    private Job latest() {
        return stats == null || stats.history().isEmpty() ? null : stats.history().get(0);
    }

    private void render() {
        if (!visible) return;
        body.removeAllViews();
        status = null;
        displayedJob = null;
        Job last = latest();
        boolean paused = last != null && last.state()==OcrBatchStore.READY;
        if (waiting || reading && scope == null) {
            line(body,waiting ? "正在更新图片文字…" : "正在核对任务…",14,ui.muted,false);
            return;
        }
        if (!error.isEmpty()) {
            line(body,error,14,ui.accent,false);
            button(actions(body),"重新核对",false,() -> { auditGrants = true; reload(); });
        }
        if (observing != null || paused) {
            var task = panel(observing != null ? "批量识别" : "待继续任务");
            status = line(task,"",14,ui.ink,true);
            progress = new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);
            task.addView(progress,new LinearLayout.LayoutParams(-1,ui.dp(12)));
            details = line(task,"",13,ui.muted,false);
            if (observing != null) {
                var current = observing;
                drawProgress(current.job,current.progress);
                var row = actions(task);
                primary(row,"暂停",() -> {
                    current.pause();
                    drawProgress(current.job,current.progress);
                });
                line(task,"可切换到相册其他页面。离开应用或锁屏将暂停。",13,ui.muted,false);
                return;
            }
            drawProgress(last,OcrBatch.notice.isEmpty() ? "已暂停" : OcrBatch.notice);
            var row = actions(task);
            button(row,"结束任务",false,() -> Ui.confirmDanger(this,"结束本次识别？",
                    "未处理的图片将不再继续，已经保存的结果会保留。",() -> update(Action.STOP,last)));
            primary(row,"继续",() -> start(false,last));
            if (scope != null) line(task,"请先处理上次任务，再为新选区建立任务。",13,ui.muted,false);
        } else {
            if (!OcrBatch.notice.isEmpty()) line(body,OcrBatch.notice,14,ui.accent,true);
            if (last != null) {
                var recent = panel(last.state()==OcrBatchStore.CANCELLED?"最近任务 · 已结束":"最近任务");
                line(recent,summary(last),13,ui.muted,false);
                if (last.failed()>0) button(actions(recent),"失败项",false,() -> failures(last,0));
            }
            chooseScope();
            if (plan != null && !plan.rows.isEmpty()) controls();
        }
        if (!reading) storage(paused);
    }

    private void chooseScope() {
        LinearLayout box = panel("图片范围");
        if (scope != null) line(box,label + (scope.folder()!=null ? " · 含子目录" : ""),14,ui.ink,false);
        var row = actions(box);
        button(row,"文件夹",scope != null && scope.folder()!=null,() -> choose(true));
        button(row,"普通相册",scope != null && scope.album()>0,() -> choose(false));
        button(row,"全部图片",scope != null && scope.all(),() ->
                chooseScope(new OcrBatchPlan.Scope(null,null,0,true),"全部符合条件的图片"));
        if (reading) line(box,"正在核对范围…",13,ui.muted,false);
        else if (plan != null) {
            line(box,Ui.integer(plan.rows.size()) + " 张可用 · 含范围内堆叠成员 · 已排除 " + plan.excluded + " 张",13,ui.muted,false);
            line(box,"有文字 " + plan.text + "    无文字 " + plan.empty + "    待补全 " + plan.missing
                    + (plan.low > 0 ? "\n低负载结果 " + plan.low + " 张，可重新识别" : ""),13,ui.muted,false);
            if (plan.failed > 0) line(box,"可重试 " + plan.failed + " 张"
                    + (plan.failedWithCache > 0 ? " · 其中 " + plan.failedWithCache + " 张已有识别结果" : ""),
                    13,ui.accent,false);
            if (plan.rows.isEmpty()) line(box,"没有可识别的静态图片，请检查格式和读取权限。",13,ui.muted,false);
        } else line(box,"选择普通图库的静态图片，或从缩略图多选菜单带入选区。",13,ui.muted,false);
    }

    private void chooseScope(OcrBatchPlan.Scope next,String name) {
        // Repeating the same tap should not restart a large scope while it is loading.
        if (reading && next.equals(scope)) return;
        scope = next;
        retry = null;
        label = name;
        reload();
    }

    private void choose(boolean folders) {
        var signal = request;
        TaskUi.worker.execute(() -> {
            try {
                var picker = new ImageSearchScopePicker(AppDatabase.get(this),folders);
                runOnUiThread(() -> {
                    if (!visible || request != signal || signal.isCanceled()) return;
                    picker.show(this,new LibraryQuery(),(q,name) -> {
                        if (!"folder".equals(q.mode) && !"album".equals(q.mode)) {
                            Ui.toast(this,"仅支持普通相册");
                            return;
                        }
                        chooseScope(new OcrBatchPlan.Scope(null,folders ? q.folder : null,folders ? 0 : q.id,false),name);
                    });
                });
            } catch (RuntimeException ignored) { runOnUiThread(() -> { if (visible) Ui.toast(this,"无法读取图片范围"); }); }
        });
    }

    private String modeLabel(Mode value) {
        return switch (value) {
            case FILL -> "补全识别";
            case RETRY -> "重试失败";
            case REPLACE -> "重新识别";
        };
    }

    static String noWorkMessage(OcrBatchPlan plan, Mode mode) {
        if (mode == Mode.RETRY) return "当前范围没有可重试的失败项";
        if (plan.failed > 0) return "暂无待补全，仍有 " + plan.failed + " 张可重试";
        return "当前范围已补全，不会重复识别";
    }

    private void controls() {
        var box = panel("识别语言");
        var languages = actions(box);
        button(languages,"中文",!japanese,() -> { japanese = false; render(); });
        button(languages,"日文",japanese,() -> { japanese = true; render(); });
        line(box,"每张仅用一种语言。补全时保留其他语言的有效结果。",13,ui.muted,false);
        var section = panel("处理方式");
        var modes = actions(section);
        for (var value : Mode.values()) button(modes,modeLabel(value),mode==value,() -> {mode=value;render();});
        int count = plan.count(mode);
        if (count == 0) {
            line(section,noWorkMessage(plan,mode),13,ui.muted,false);
            return;
        }
        line(section,"本次处理 " + Ui.integer(count) + " 张 · 仅在应用前台运行",13,ui.muted,false);
        if (count>=100) {
            String estimate = "清单约 " + Ui.size(count*96L);
            for (Job sample : stats.history()) {
                if (sample.japanese()!=japanese || sample.attempted()<100 || sample.spent()<=0) continue;
                estimate += " · 参考上次速度约 " + duration(sample.spent()/1000d*count/sample.attempted());
                break;
            }
            line(section,estimate,12,ui.muted,false);
        }
        var buttons = actions(section);
        if (mode == Mode.FILL && count>100) button(buttons,"先识别 100 张",false,() -> confirm(true));
        primary(buttons,mode == Mode.FILL ? "开始补全" : modeLabel(mode)+"图片",() -> confirm(false));
    }

    private void confirm(boolean trial) {
        var shown = plan;
        String note = mode == Mode.REPLACE ? "将重新识别全部 " + shown.rows.size() + " 张，涉及现有结果 "
                + (shown.text+shown.empty) + " 张，切换语言 " + (japanese ? shown.text+shown.empty-shown.japanese : shown.japanese)
                + " 张。非空新结果将替换旧文字。识别失败或无文字时保留同版本旧文字。" :
                (trial ? "从待补全范围抽取 100 张，结果直接保存。确认继续后仅处理剩余图片。" :
                        "本次" + modeLabel(mode) + " " + Ui.integer(shown.count(mode)) + " 张。");
        if (mode == Mode.RETRY && shown.failedWithCache > 0)
            note += "其中 " + shown.failedWithCache + " 张已有结果，非空新结果将替换旧文字。";
        Ui.confirm(this,"保存图片文字？",note + "\n\n文字和位置将保存在本机供搜索，可能包含账号或私密信息。"
                + "不会改写图片、标签或 XMP，可随时清除。只想临时复制时请使用图片详情。",() -> {
            if (visible && shown == plan) start(trial,null);
            else Ui.toast(this,"范围已变化，请重新确认");
        });
    }

    private void start(boolean trial, Job prior) {
        var single = prior == null && mode == Mode.RETRY ? retry : null;
        if (!OcrBatch.start(this,plan,mode,japanese,trial,prior,single)) Ui.toast(this,"请等其他模型任务结束后重试");
        else reload();
    }

    private static String summary(Job job) {
        return job.scope() + " · " + (job.japanese() ? "日文" : "中文") + "    " + Ui.integer(job.done())
                + " / " + Ui.integer(job.total()) + "\n有文字 " + job.text() + "    无文字 " + job.empty()
                + "    复用 " + job.reused() + "\n失败 " + job.failed() + "    跳过 " + job.skipped()
                + "    保留旧文字 " + job.kept() + (job.low()>0?"    低负载 " + job.low():"")
                + (job.state()==OcrBatchStore.CANCELLED ? "\n未执行 " + job.remaining() : "");
    }

    private static String duration(double seconds) {
        if (seconds<60) return (long)Math.ceil(seconds)+" 秒";
        if (seconds<3600) return (long)Math.ceil(seconds/60)+" 分钟";
        return String.format(Locale.ROOT,"%.1f 小时",seconds/3600);
    }

    private void drawProgress(Job job, String message) {
        if (status==null) return;
        if (!android.text.TextUtils.equals(status.getText(),message)) status.setText(message);
        progress.setIndeterminate(job==null);
        if (job==null || job==displayedJob) return;
        displayedJob=job;
        progress.setMax(job.total());
        progress.setProgress(job.done());
        String text = summary(job);
        if (job.trial()>0) text += "\n试识别剩余 " + job.trial() + " 张";
        if (job.attempted()>=100 && job.spent()>0) {
            double mean = job.attempted()*1000d/job.spent();
            double recent = observing == null ? 0 : observing.recentRate;
            if (recent<=0) recent = mean;
            String lower = duration(job.remaining()/Math.max(recent,mean));
            String upper = duration(job.remaining()/Math.min(recent,mean));
            text += String.format(Locale.ROOT,"\n约 %.1f 张/秒    预计剩余 %s",recent,
                    lower.equals(upper) ? upper : lower+" 至 "+upper);
            if (job.bytes()>0) text += "\n预计再用 " + Ui.size(job.bytes()*job.remaining()/Math.max(1,job.text()+job.empty()));
        } else if (job.attempted()>0 && job.spent()>0) {
            text += "\n已用时 " + duration(job.spent()/1000d);
        }
        details.setText(text);
    }

    private void storage(boolean paused) {
        var box = panel("缓存空间");
        int limit = OcrBatch.limit(this);
        if (stats != null) {
            long bytes = stats.bytes();
            line(box,Ui.size(bytes)+" / "+limit+" MiB    设备可用 "+Ui.size(stats.available()),13,ui.ink,false);
            var bar = new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);
            bar.setMax(100);
            bar.setProgress((int)Math.min(100, bytes*100/(limit*OcrBatch.MIB)));
            box.addView(bar,new LinearLayout.LayoutParams(-1,ui.dp(10)));
            if (bytes*5>=limit*OcrBatch.MIB*4) line(box,"接近额度，达到上限后会暂停",13,ui.accent,true);
            line(box,"主文件 "+Ui.size(Math.max(0,bytes-stats.wal()-stats.shm()))+" · WAL "+Ui.size(stats.wal())
                    +" · SHM "+Ui.size(stats.shm()),12,ui.muted,false);
        }
        var row = actions(box);
        button(row,"调整额度",false,this::quota);
        if (!paused && stats!=null && stats.entries()>0) {
            button(row,"清理失效记录",false,() -> Ui.confirmDanger(this,"清理失效记录？",
                    "核对文件和权限，仅清除已确认失效的记录。暂时无法核实的文字保留，恢复访问后才能查看。",() -> update(Action.INVALID,null)));
            if (plan!=null && !plan.rows.isEmpty()) button(row,"清除当前范围",false,() -> {
                var shown=plan;
                Ui.confirmDanger(this,"清除选区图片文字？","其他相册引用相同图片也将失去该文字结果。空闲空间可复用，文件大小可能不变。",() -> {
                    if (shown==plan) update(Action.RANGE,null);
                });
            });
        }
        if (stats==null || stats.bytes()>0) button(row,"清除全部",false,() -> Ui.confirmDanger(this,"清除全部图片文字？",
                "将移除本机全部图片文字、位置、索引和识别任务。不会改写原图或正式元数据。",() -> update(Action.ALL,null)));
    }

    private void quota() {
        String[] labels={"128 MiB","256 MiB","512 MiB","1 GiB","自定义"};
        new GalleryDialogBuilder(this).setTitle("缓存额度").setItems(labels,(d,i) -> {
            if (i<4) setQuota(128<<i);
            else Ui.input(this,"自定义额度","MiB，128–16384",Integer.toString(OcrBatch.limit(this)),value -> {
                try { setQuota(Integer.parseInt(value)); }
                catch (NumberFormatException e) { Ui.toast(this,"请输入数字"); }
            });
        }).show();
    }
    private void setQuota(int mib) {
        if (mib<128 || mib>16384) { Ui.toast(this,"额度范围为 128–16384 MiB"); return; }
        getSharedPreferences("ocr_budget",0).edit().putInt("mib",mib).apply();
        render();
    }

    private void history() {
        if (stats == null || stats.history().isEmpty()) {
            Ui.toast(this, observing == null ? "暂无任务记录" : "任务进行中，请稍后查看");
            return;
        }
        List<Job> jobs=stats.history();
        String[] labels=new String[jobs.size()];
        for (int i=0; i<labels.length; i++) {
            Job j=jobs.get(i);
            labels[i]=Ui.date(j.created())+" · "+(j.state()==OcrBatchStore.READY?"待继续":j.state()==OcrBatchStore.DONE?"已处理":"已结束")
                    +"\n"+summary(j);
        }
        new GalleryDialogBuilder(this).setTitle("最近任务").setItems(labels,(d,i) -> {
            Job selected=jobs.get(i);
            if (selected.failed()>0) failures(selected,0);
            else SettingsUi.showHelp(this,"处理结果",labels[i]);
        }).setNegativeButton("关闭",null).setNeutralButton("清除记录",(d,w)->Ui.confirmDanger(this,
                "清除已结束的记录？","识别结果与待重试的失败项将保留。",()->update(Action.HISTORY,null))).show();
    }

    private void cancelFailures() {
        if (failureRequest != null) failureRequest.cancel();
        failureRequest = null;
        if (failures != null) failures.dismiss();
        failures = null;
    }

    private boolean active(CancellationSignal signal) {
        return visible && signal == failureRequest && !signal.isCanceled()
                && !isFinishing() && !isDestroyed() && !AppLockManager.needsUnlock(this);
    }

    private void failures(Job job,int page) {
        cancelFailures();
        var signal = failureRequest = new CancellationSignal();
        TaskUi.worker.execute(() -> {
            try {
                var result = OcrFailurePage.read(getApplicationContext(),job,page,signal);
                runOnUiThread(() -> {
                    if (!active(signal)) return;
                    if (result.rows().isEmpty()) {
                        Ui.toast(this,page>0 ? "列表已更新，已返回首页" : "当前没有待重试的图片");
                        if (page>0) failures(job,0);
                        return;
                    }
                    String[] labels = new String[result.rows().size()];
                    for (int i=0;i<labels.length;i++) labels[i] = result.rows().get(i).label();
                    var builder = new GalleryDialogBuilder(this).setTitle("失败项 · 第 "+(page+1)+" 页")
                            .setItems(labels,(d,n) -> {
                                if (active(signal)) retry(job,result.rows().get(n).retry(),signal);
                            }).setNegativeButton("关闭",null);
                    if (result.hasNext()) builder.setPositiveButton("下一页",(d,w) -> {
                        if (active(signal)) failures(job,page+1);
                    });
                    if (page>0) builder.setNeutralButton("上一页",(d,w) -> {
                        if (active(signal)) failures(job,page-1);
                    });
                    failures = builder.create();
                    failures.setOnDismissListener(d -> { if (failures == d) failures = null; });
                    failures.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
                    failures.show();
                });
            } catch (RuntimeException e) {
                runOnUiThread(() -> { if (active(signal)) Ui.toast(this,"任务记录已变化，请重新核对"); });
            }
        });
    }

    private void retry(Job job, OcrFailurePage.Retry row, CancellationSignal signal) {
        if (row == null) { Ui.toast(this,"图片暂不可用，请核对文件和权限"); return; }
        if (latest()!=null && latest().state()==OcrBatchStore.READY) {
            Ui.toast(this,"请先完成或结束待继续任务");
            return;
        }
        TaskUi.worker.execute(() -> {
            if (signal.isCanceled()) return;
            var app = getApplicationContext();
            String selection = null;
            try {
                if (row.current(app) && !signal.isCanceled())
                    selection = SelectionStore.save(app,new long[]{row.id()});
            } catch (RuntimeException ignored) { /* Do not forward provider errors. */ }
            String pick = selection;
            runOnUiThread(() -> {
                if (!active(signal)) return;
                if (pick == null || pick.isEmpty()) {
                    Ui.toast(this,"失败项已变化或不可用，请重新核对");
                    return;
                }
                scope = new OcrBatchPlan.Scope(pick,null,0,false);
                retry = row;
                label = "所选失败项";
                mode = Mode.RETRY;
                japanese = job.japanese();
                reload();
            });
        });
    }

    private void update(Action action, Job job) {
        String token = UUID.randomUUID().toString();
        if (waiting || !ModelGate.acquire(token)) { Ui.toast(this,"请等当前任务结束后操作"); return; }
        cancelFailures();
        waiting = true;
        var captured = plan;
        render();
        TaskUi.worker.execute(() -> {
            boolean ok;
            try {
                OcrBatchFiles.update(getApplicationContext(),action,captured,job);
                ok=true;
            } catch (RuntimeException failure) { ok=false; }
            finally { ModelGate.release(token); }
            boolean success=ok;
            runOnUiThread(() -> {
                waiting=false;
                OcrBatch.notice="";
                OcrBatch.revision++;
                if (visible) {
                    Ui.toast(this,success?"已更新":"任务或缓存已变化，请重试");
                    reload();
                }
            });
        });
    }
}
