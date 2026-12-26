package com.animeshelf.app;

import android.content.Context;
import android.os.SystemClock;

import com.animeshelf.app.Integrity.*;
import com.animeshelf.app.security.AppLockManager;

import java.util.*;
import java.util.function.Consumer;

/** One foreground scan. Each batch reads the database, releases it before directory I/O,
 * then verifies the records before publishing any conclusion based on disk evidence. */
final class IntegrityScan implements AutoCloseable {
    static final int WIDTH = 256;
    private final Context context;
    private final Control control;
    private IntegrityLibrary library;
    private final int[] counts = new int[State.values().length];
    final Scope scope;
    final boolean standard, recheck;
    final IntegrityFindings findings;
    private long[] ids, sorted;
    long epoch = -1;
    private boolean relationsDone;
    private final IntegrityDisk.Coverage coverage=new IntegrityDisk.Coverage();
    private int processed;
    long files, reads, listings;
    private long nextTick;
    private String stage = "正在确定检查范围";
    private IntegrityScan previous;
    private final Consumer<Progress> observer;

    IntegrityScan(Context context, Control control, Scope scope, boolean standard,
                  IntegrityScan previous, Consumer<Progress> observer) {
        this.context=context;
        this.scope=scope;
        this.control=control;
        this.standard=standard;
        this.previous=previous;
        recheck=previous!=null;
        this.observer=observer;
        findings=new IntegrityFindings(context);
    }

    static final class Invalid extends RuntimeException {}

    private void valid() {
        control.check();
        if (epoch!=library.epoch() || AppLockManager.needsUnlock(context)) throw new Invalid();
    }

    Progress progress(Phase phase, String message) {
        return new Progress(scope,standard,recheck,phase,ids==null ? -1 : ids.length,processed,
                count(State.BLOCKED),count(State.REVIEW),count(State.PENDING),count(State.VERIFIED),
                count(State.UNCHANGED),count(State.UNKNOWN),count(State.NORMAL),findings.count(),
                files,phase==Phase.DONE || phase==Phase.STOPPED || phase==Phase.FAILED
                        ? System.currentTimeMillis() : 0, message);
    }

    private int count(State s) { return counts[s.ordinal()]; }

    private void publish(boolean force) {
        long now=SystemClock.uptimeMillis();
        if (force || now>=nextTick) {
            nextTick=now+240;
            observer.accept(progress(Phase.RUNNING,stage));
        }
    }

    private boolean contains(long id) {
        return sorted!=null && Arrays.binarySearch(sorted,id)>=0;
    }

    void run() {
        control.check();
        library=new IntegrityLibrary(context, control);
        if (epoch<0) epoch=library.epoch();
        valid();
        if (ids==null) {
            if (recheck) {
                if (epoch!=previous.epoch || previous.ids==null) throw new Invalid();
                relationsDone=!previous.findings.hasRelations();
                ids=previous.findings.subset(previous.ids,control);
                // Unaffected selected siblings remain possible owners, never new work.
                sorted=previous.sorted;
                previous.close();
                previous=null;
            } else ids=library.freeze(scope,standard);
            if (sorted==null) {
                sorted=ids.clone();
                Arrays.sort(sorted);
            }
        }
        valid();
        if (!relationsDone) {
            stage="正在核对图库关系";
            publish(true);
            var structural=new LinkedHashSet<String>();
            library.relations(scope,(id,reason)->structural.add(reason));
            valid();
            for(String reason:structural)
                findings.add(0,null,new Result(State.REVIEW,reason,""),true);
            relationsDone=true;
        }
        valid();
        stage=standard ? "正在核对目录与 XMP" : "正在核对图库记录";
        publish(true);
        long previousFiles=files, previousReads=reads, previousListings=listings;
        try (IntegrityDisk disk=standard ? new IntegrityDisk(context, control, this::contains,coverage) : null) {
            for (int start=processed;start<ids.length;start+=WIDTH) {
                valid();
                long[] batch=Arrays.copyOfRange(ids,start,Math.min(ids.length,start+WIDTH));
                process(batch,disk);
                if (disk!=null) {
                    disk.finishPage();
                    files=previousFiles+disk.files();
                    reads=previousReads+disk.reads();
                    listings=previousListings+disk.listings();
                }
                publish(false);
                if (start+WIDTH<ids.length) {
                    PerformanceBudget.refresh(context);
                    int delay=PerformanceBudget.yieldMillis(false);
                    if (delay>0) SystemClock.sleep(delay);
                }
            }
        }
        coverage.clear();
        valid();
    }

    private void process(long[] batch, IntegrityDisk disk) {
        if (!standard) {
            var checked=library.quickRows(batch);
            valid();
            if (checked.isEmpty()) {
                counts[State.NORMAL.ordinal()]+=batch.length;
                processed+=batch.length;
                return;
            }
            for (long id:batch) {
                Row row=checked.get(id);
                Result result=checked.containsKey(id) ? quick(row) : NORMAL;
                record(id,row,result);
            }
            return;
        }
        Map<Long,Row> rows=library.rows(batch);
        Tags tags=new Tags(library,batch);
        Result[] results=new Result[batch.length];
        for (int i=0;i<batch.length;i++) {
            control.check();
            Row row=rows.get(batch[i]);
            results[i]=inspect(row,disk,tags);
            if ((i & 15)==0) publish(false);
        }
        valid();
        Map<Long,Row> now=library.verify(batch);
        valid();
        for (int i=0;i<batch.length;i++) {
            long id=batch[i];
            Row row=rows.get(id);
            boolean current=row==null ? now.get(id)==null : row.sameEvidence(now.get(id));
            record(id,row,current ? results[i] :
                    new Result(State.BLOCKED,"检查期间已变化","请重新核对本项"));
        }
    }

    private void record(long id,Row row,Result result) {
        if (!result.code().isEmpty()) {
            boolean relation=row!=null && !row.relation().isEmpty() && result.state()!=State.BLOCKED;
            findings.add(id,row,result,relation);
        }
        counts[result.state().ordinal()]++;
        processed++;
    }

    private static final Result ABSENT = new Result(State.BLOCKED,"暂无法核实","请检查图片范围或访问权限");
    private static final Result OFFLINE = new Result(State.BLOCKED,"存储离线","存储恢复后请重新检查");
    private static final Result BUSY = new Result(State.BLOCKED,"等待原任务","文件或元数据任务尚未稳定，完成后请复查");
    private static final Result PENDING = new Result(State.PENDING,"待保存","有尚未保存到外部文件的修改");
    private static final Result NORMAL = new Result(State.NORMAL,"","图库记录未发现异常，未检查外部文件");
    private static final Result UNKNOWN = new Result(State.UNKNOWN,"无保存依据","图库有标注，缺少可靠的保存基线");

    static Result quick(Row row) {
        if (row==null) return ABSENT;
        if (row.offline()) return OFFLINE;
        if (row.busy() || "WAITING_FILE".equals(row.status())) return BUSY;
        if (!row.relation().isEmpty()) return new Result(State.REVIEW,"图库关系异常",row.relation());
        return switch (row.status()) {
            case "CONFLICT" -> new Result(State.REVIEW,"已有冲突","请到元数据任务中核对冲突");
            case "FAILED" -> new Result(State.REVIEW,"上次保存失败","本轮未修改失败记录");
            case "PENDING" -> PENDING;
            case "SAVED", "" -> (row.favorite() || row.rating()!=0 || row.tagCount()>0)
                    && (row.hash()==null || row.hash().length()!=64) ? UNKNOWN : NORMAL;
            default -> new Result(State.REVIEW,"任务状态异常","当前任务状态无法识别");
        };
    }

    private static Result inspect(Row row, IntegrityDisk disk, Tags tags) {
        Result db=quick(row);
        if (disk==null || db.state()==State.BLOCKED) return db;
        Result result=disk.inspect(row,()->tags.get(row.id()));
        if (result.state()==State.BLOCKED) return result;
        if (db.state()==State.REVIEW) {
            return new Result(State.REVIEW,db.code(),db.detail()
                    + (result.detail().isEmpty() ? "" : "\n"+result.detail()));
        }
        return result;
    }

    private static final class Tags {
        final IntegrityLibrary library;
        final long[] batch;
        Map<Long,Set<String>> values;
        Tags(IntegrityLibrary library,long[] batch) { this.library=library; this.batch=batch; }
        Set<String> get(long id) {
            if (values==null) values=library.tags(batch);
            return values.get(id);
        }
    }

    Issue detail(Issue selected, IntegrityLibrary current, Control signal) {
        long id=selected.id();
        if (id==0) return new Issue(0,selected.code(),"图库关系","",
                "该问题涉及图库结构。请用「复查异常」重新核对，检查不会修复或删除记录。",State.REVIEW);
        if (!contains(id)) return null;
        long[] one={id};
        Row row=current.rows(one).get(id);
        if (row==null || row.offline() || row.busy()) return null;
        try (IntegrityDisk disk=standard ? new IntegrityDisk(context,signal,this::contains) : null) {
            Result result=inspect(row,disk,new Tags(current,one));
            signal.check();
            if (!row.equals(current.rows(one).get(id)) || epoch!=current.epoch()) return null;
            String title = result.code().isEmpty() ? switch (result.state()) {
                case NORMAL -> standard ? "无需侧车" : "图库记录未发现异常";
                case VERIFIED -> "已逐项核实";
                case UNCHANGED -> "大小和时间未变";
                default -> "复查结果";
            } : result.code();
            if (result.state()==State.BLOCKED)
                return new Issue(id,title,"暂无法核实","",result.detail(),State.BLOCKED);
            return new Issue(id,title,row.name(),row.folder(),result.detail(),result.state());
        }
    }

    @Override public void close() {
        if (previous!=null) { previous.close(); previous=null; }
        coverage.clear();
        findings.close();
        sorted=null;
        ids=null;
    }
}
