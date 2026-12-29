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
    private boolean relationsDone, relationsOnly;
    private final Set<IntegrityRelations.Target> targets=new LinkedHashSet<>();
    private Set<IntegrityRelations.Target> retryTargets;
    private IntegrityRelationReview relations;
    private IntegrityFolderReview folderReview;
    private final IntegrityDisk.Coverage coverage=new IntegrityDisk.Coverage();
    private int processed;
    long files, reads, bytes, listings;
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
        if (relationsOnly && phase==Phase.DONE) {
            boolean invalid=targets.stream().anyMatch(t->t.type()==IntegrityRelations.Type.SMART);
            message=invalid ? "条件已失效，未检查媒体。请核对所选智能相册的条件。"
                    : "原条件已变化，未检查媒体。请重新选择相册并开始检查。";
        }
        return new Progress(scope,standard,recheck,phase,ids==null || relationsOnly ? -1 : ids.length,processed,
                count(State.BLOCKED),count(State.REVIEW),count(State.PENDING),count(State.VERIFIED),
                count(State.UNCHANGED),count(State.UNKNOWN),count(State.NORMAL),findings.count(),
                files,phase==Phase.DONE || phase==Phase.STOPPED || phase==Phase.FAILED
                        ? System.currentTimeMillis() : 0, message,
                folderReview==null ? new Extras(targets.size(),0,0,"")
                        : new Extras(targets.size(),folderReview.count(),folderReview.limited(),folderReview.reason()));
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
            if (standard && scope.orphans())
                folderReview=new IntegrityFolderReview(context,scope,recheck ? previous.folderReview : null);
            if (recheck) {
                if (epoch!=previous.epoch || previous.ids==null) throw new Invalid();
                relationsOnly=previous.relationsOnly;
                retryTargets=Set.copyOf(previous.targets);
                relationsDone=retryTargets.isEmpty();
                ids=previous.findings.subset(previous.ids,control);
                // Unaffected selected siblings remain possible owners, never new work.
                sorted=previous.sorted;
                previous.close();
                previous=null;
            } else {
                try {
                    ids=library.freeze(scope,standard);
                } catch (IntegrityLibrary.InvalidRule invalidRule) {
                    relationsOnly=true;
                    ids=new long[0];
                }
            }
            if (sorted==null) {
                sorted=ids.clone();
                Arrays.sort(sorted);
            }
        }
        valid();
        if (!recheck) library.verifyScope(scope);
        if (!relationsDone) {
            stage="正在核对图库关系";
            publish(true);
            var structural=new LinkedHashSet<IntegrityRelations.Target>();
            library.inspectTargets(scope,retryTargets,target->{
                // A reused album ID or a new invalid rule is not the original finding.
                if (retryTargets==null || retryTargets.contains(target)) structural.add(target);
            });
            valid();
            if (!recheck) library.verifyScope(scope);
            for (var target:structural) {
                findings.add(IntegrityRelationReview.id(targets.size()),null,
                        new Result(State.REVIEW,target.reason(),""),true);
                targets.add(target);
            }
            if (!targets.isEmpty()) relations=new IntegrityRelationReview(context,List.copyOf(targets),epoch);
            retryTargets=null;
            relationsDone=true;
        }
        valid();
        if (relationsOnly) return;
        stage=standard ? "正在核对目录与 XMP" : "正在核对图库记录";
        publish(true);
        long previousFiles=files, previousReads=reads, previousBytes=bytes, previousListings=listings;
        try (IntegrityDisk disk=standard ? new IntegrityDisk(context, control, this::contains,coverage) : null) {
            // An anomaly may have been repaired or replaced without changing length or mtime.
            if (disk!=null) disk.mode(scope.deep() || recheck,false);
            for (int start=processed;start<ids.length;start+=WIDTH) {
                valid();
                long[] batch=Arrays.copyOfRange(ids,start,Math.min(ids.length,start+WIDTH));
                process(batch,disk);
                if (disk!=null) {
                    disk.finishPage();
                    files=previousFiles+disk.files();
                    reads=previousReads+disk.reads();
                    bytes=previousBytes+disk.bytes();
                    listings=previousListings+disk.listings();
                }
                publish(false);
                if (start+WIDTH<ids.length) {
                    PerformanceBudget.refresh(context);
                    int delay=PerformanceBudget.yieldMillis(false);
                    if (delay>0) SystemClock.sleep(delay);
                }
            }
            if (BuildConfig.DEBUG && disk!=null) disk.debugStats();
        }
        coverage.clear();
        valid();
        if (folderReview!=null) {
            stage="核实目录内未配对的 XMP";
            publish(true);
            folderReview.finish(library,control,findings);
            valid();
            files+=folderReview.count();
            reads+=folderReview.reads();
            bytes+=folderReview.bytes();
        }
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
        disk.verifyPage(batch,rows,results);
        valid();
        Map<Long,Row> now=library.verify(batch);
        valid();
        for (int i=0;i<batch.length;i++) {
            long id=batch[i];
            Row row=rows.get(id);
            boolean current=row==null ? now.get(id)==null : row.sameEvidence(now.get(id));
            if (folderReview!=null && !recheck) folderReview.note(current ? row : null);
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

    private static final Result ABSENT = new Result(State.BLOCKED,"访问受限","请检查图片范围或访问权限");
    private static final Result OFFLINE = new Result(State.BLOCKED,"存储离线","存储恢复后请重新检查");
    private static final Result BUSY = new Result(State.BLOCKED,"等待原任务","文件或元数据任务尚未稳定，完成后请复查");
    private static final Result PENDING = new Result(State.PENDING,"待保存","有尚未保存到外部文件的修改");
    private static final Result NORMAL = new Result(State.NORMAL,"","图库记录未发现异常，未检查外部文件");
    private static final Result UNKNOWN = new Result(State.UNKNOWN,"无保存依据","图库有标注，缺少可靠的保存基线");

    static Result quick(Row row) {
        if (row==null) return ABSENT;
        if (row.offline()) return OFFLINE;
        if (row.busy() || "WAITING_FILE".equals(row.status())) return BUSY;
        Result task=switch (row.status()) {
            case "CONFLICT" -> new Result(State.REVIEW,"已有冲突","请到元数据任务中核对冲突");
            case "FAILED" -> new Result(State.REVIEW,"上次保存失败","本轮未修改失败记录");
            case "PENDING" -> PENDING;
            case "SAVED", "" -> (row.favorite() || row.rating()!=0 || row.tagCount()>0)
                    && (row.hash()==null || row.hash().length()!=64) ? UNKNOWN : NORMAL;
            default -> new Result(State.REVIEW,"任务状态异常","当前任务状态无法识别");
        };
        return row.relation().isEmpty() ? task :
                new Result(State.REVIEW,"图库关系异常",row.relation(),Flag.RELATION|task.flags());
    }

    private static Result inspect(Row row, IntegrityDisk disk, Tags tags) {
        Result db=quick(row);
        if (disk==null || db.state()==State.BLOCKED) return db;
        Result result=disk.inspect(row,()->tags.get(row.id()));
        if (result.state()!=State.BLOCKED && db.state()==State.REVIEW) {
            String extra=result.code().isEmpty() || result.code().equals(db.code())
                    || "元数据任务待核实".equals(result.code()) ? "" : " · "+result.code();
            return new Result(State.REVIEW,db.code()+extra,db.detail()
                    +(result.detail().isEmpty() ? "" : "\n"+result.detail()),db.flags()|result.flags());
        }
        return result.withFlags(db.flags());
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

    Page page(IntegrityLibrary current,Control signal,String code,String folder,int page) {
        return page(current,signal,code,folder,page,0);
    }

    Page page(IntegrityLibrary current,Control signal,String code,String folder,int page,long anchor) {
        return findings.page(current,signal,code,folder,page,
                folderReview==null ? null : folderReview.lookup(current,signal),relations,anchor);
    }

    android.content.Intent destination(Issue item, IntegrityLibrary current,Control signal) {
        return relations==null ? null : relations.destination(item,current,signal);
    }

    Issue detail(Issue selected, IntegrityLibrary current, Control signal) {
        long id=selected.id();
        if (IntegrityRelationReview.isRelation(id))
            return relations==null ? null : relations.detail(id,current,signal);
        if (id<0) return folderReview==null ? null : folderReview.detail(id,current,signal);
        Checked checked=evaluate(selected,current,signal,null);
        return checked==null ? null : checked.item();
    }

    record Checked(Issue item,State prior,long stamp,boolean clean) {}

    static boolean independent(Issue item) {
        return item!=null && item.id()>0 && (item.flags() & (Flag.DUAL|Flag.SHARED))==0;
    }

    Checked prepare(Issue selected,IntegrityLibrary current,Control signal) {
        if (!independent(selected)) return null;
        State prior=findings.original(selected.id(),signal);
        return prior==null ? null : evaluate(selected,current,signal,prior);
    }

    // Publish only after the foreground request, library and lock have been revalidated.
    void apply(Checked checked) {
        Issue item=checked.item();
        if (checked.prior()==null || !independent(item) || findings.isResolved(item.id())) return;
        if (checked.clean()) findings.resolved(item.id(),checked.prior());
        else findings.revised(item,checked.stamp());
        counts[checked.prior().ordinal()]--;
        counts[item.state().ordinal()]++;
    }

    private Checked evaluate(Issue selected,IntegrityLibrary current,Control signal,State prior) {
        long id=selected.id();
        if (!contains(id) || epoch!=current.epoch() || AppLockManager.needsUnlock(context)) return null;
        long[] one={id};
        Row row=current.rows(one).get(id);
        if (prior==null && row==null && (selected.flags()&Flag.DENIED)==0) return null;
        long stamp=IntegrityFindings.stamp(row);
        if (quick(row).state()==State.BLOCKED)
            return new Checked(IntegrityFindings.unavailable(id,row),prior,stamp,false);
        try (IntegrityDisk disk=standard ? new IntegrityDisk(context,signal,this::contains) : null) {
            if (disk!=null) disk.mode(true,true);
            Tags tags=new Tags(current,one);
            Result[] results={inspect(row,disk,tags)};
            if (disk!=null) disk.verifyPage(one,Map.of(id,row),results);
            var local=disk==null || results[0].state()==State.BLOCKED ? null : tags.get(id);
            signal.check();
            if (epoch!=current.epoch()) return null;
            if (!row.equals(current.rows(one).get(id))) {
                if (prior==null) return null;
                return new Checked(new Issue(id,"检查期间已变化","暂无法核实","","请重新核对本项",
                        State.BLOCKED),prior,0,false);
            }
            if (standard && local==null && results[0].state()!=State.BLOCKED)
                return new Checked(new Issue(id,"标签待核实","暂缓检查的项目","","未能完整读取标签，请稍后重试。",
                        State.BLOCKED),prior,stamp,false);
            Result result=results[0];
            boolean clean=result.code().isEmpty() && result.flags()==0
                    && (result.state()==State.NORMAL || result.state()==State.VERIFIED);
            return new Checked(IntegrityComparison.build(row,local,disk,result,epoch,standard),prior,stamp,clean);
        }
    }

    record Outcome(boolean changed,boolean resolved,boolean stale,String message) {
        static Outcome expired() { return new Outcome(false,false,true,"核对已失效，请重新打开此项"); }
        static Outcome failed() { return new Outcome(false,false,false,"处理未完成，请复核当前图片和元数据任务"); }
    }
    private static final Outcome STALE=new Outcome(false,false,true,"文件、标注或权限已变化，请重新核对");

    Outcome resolve(Issue item,String mode,IntegrityLibrary current,Control signal) {
        Decision decision=item.decision();
        if (!standard || decision==null || decision.epoch()!=epoch || item.id()!=decision.row().id()
                || !Set.of("library","external","merge").contains(mode)
                || decision.missing() && !"library".equals(mode)
                || "external".equals(mode) && !decision.externalAvailable()) return STALE;
        State old=findings.original(item.id(),signal);
        if (old==null) return STALE;
        signal.check();
        if (epoch!=current.epoch() || AppLockManager.needsUnlock(context)) return STALE;
        try {
            if (!new SidecarManager(context,AppDatabase.get(context)).resolveIntegrity(decision,mode,signal))
                return STALE;
        } catch (android.os.OperationCanceledException cancelled) {
            return Outcome.expired();
        } catch (XmpCodec.ExtensionConflict unsafe) {
            return new Outcome(false,false,false,unsafe.getMessage());
        } catch (Exception failed) {
            return Outcome.failed();
        }
        // Once the write is committed the dialog's signal can no longer cancel the
        // single-item verification. Do not carry the old grant or bypass visibility.
        try {
            Control finish=SidecarManager.commitControl();
            Issue after=detail(item,new IntegrityLibrary(context,finish),finish);
            if (after!=null && after.state()==State.VERIFIED && after.flags()==0) {
                findings.resolved(item.id(),old);
                if (decision.missing()) files++;
                counts[old.ordinal()]--;
                counts[State.VERIFIED.ordinal()]++;
                return new Outcome(true,true,false,"已处理并重新核实当前图片");
            }
            if (after!=null && after.decision()!=null) {
                findings.revised(after);
                counts[old.ordinal()]--;
                counts[after.state().ordinal()]++;
                if (after.state()==State.PENDING)
                    return new Outcome(true,false,false,"已采用外部提供的字段，其余标注仍待保存");
            }
        } catch (RuntimeException unavailable) { /* Keep the finding for explicit recheck. */ }
        return new Outcome(true,false,false,"已处理，请复查剩余差异");
    }

    @Override public void close() {
        if (previous!=null) { previous.close(); previous=null; }
        coverage.clear();
        targets.clear();
        relations=null;
        folderReview=null;
        findings.close();
        sorted=null;
        ids=null;
    }
}
