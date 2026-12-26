package com.animeshelf.app;

import android.content.Context;
import android.os.OperationCanceledException;

import com.animeshelf.app.Integrity.*;
import com.animeshelf.app.security.AppLockManager;

import java.util.*;
import java.util.function.Consumer;
import java.util.function.LongFunction;
import java.util.function.Predicate;

/** Session-only keys for optional unpaired sidecars. Negative result IDs are never media IDs. */
final class IntegrityFolderReview {
    private static final long UNAVAILABLE=Long.MIN_VALUE;
    private static final String BLOCKED="目录暂无法核实";
    // Identity and reading outcome are independent. Do not retain paths, XML or tags.
    private record Key(String digest, String token, String hash, State state, int flags, String code) {
        Key(Orphan item) {
            this(item.key(),item.token(),item.hash(),item.state(),item.flags(),item.code());
        }

        int order() { return state==State.REVIEW?0:state==State.BLOCKED?1:2; }
    }

    private final Context context;
    private final Scope scope;
    private final boolean retry;
    private List<Key> keys;
    private long anchor;
    private long epoch;
    private boolean blocked, finished;
    private final IntegrityOrphans.Stats stats=new IntegrityOrphans.Stats();
    private int limited;
    private String reason=BLOCKED;

    IntegrityFolderReview(Context context, Scope scope, IntegrityFolderReview previous) {
        this.context=context.getApplicationContext();
        this.scope=scope;
        retry=previous!=null;
        keys=retry ? previous.keys : List.of();
        if (retry) {
            anchor=previous.anchor;
            epoch=previous.epoch;
            if (previous.blocked) reason=previous.reason;
            blocked=!previous.finished || previous.blocked && keys.isEmpty()
                    || !scope.key().equals(previous.scope.key());
        }
    }

    int count() { return finished && !blocked ? keys.size() : 0; }
    long reads() { return stats.reads; }
    long bytes() { return stats.bytes; }
    int limited() { return limited; }
    String reason() { return blocked ? reason : ""; }
    boolean blocked() { return blocked; }

    void note(Row row) {
        if (finished || blocked) return;
        if (row==null || row.offline() || row.busy() || "WAITING_FILE".equals(row.status())) blocked=true;
        else if (anchor==0) anchor=row.id();
    }

    private boolean requested() {
        return scope.orphans() && scope.kind()==Kind.FOLDER && !scope.recursive();
    }

    private Row anchor(IntegrityLibrary lib) {
        Row row=lib.verify(new long[]{anchor}).get(anchor);
        if (row==null || row.busy() || row.offline() || "WAITING_FILE".equals(row.status())) return null;
        var selected=ScanFolder.fromGallery(scope.key());
        return selected.size()==1 && selected.get(0).equals(new ScanFolder(row.volume(),row.folder())) ? row : null;
    }

    /** Recheck both sides of the enumeration. No names or labels from a provisional pass escape. */
    private boolean visit(IntegrityLibrary lib, Control control, boolean deep, Predicate<String> wanted,
                          Consumer<Orphan> accept, IntegrityOrphans.Stats counters) {
        control.check();
        if (blocked || anchor<=0 || !requested() || epoch!=lib.epoch() || AppLockManager.needsUnlock(context))
            return false;
        try {
            if (!lib.canInspectFolder(scope)) return false;
            Row before=anchor(lib);
            if (before==null) return false;
            IntegrityOrphans.inspect(context,control,before,deep,wanted,accept,counters);
            control.check();
            return lib.canInspectFolder(scope) && before.sameEvidence(anchor(lib)) && epoch==lib.epoch()
                    && !AppLockManager.needsUnlock(context);
        } catch (OperationCanceledException | IntegrityScan.Invalid | IntegrityFindings.Limit stop) {
            throw stop;
        } catch (IntegrityOrphans.Limit limit) {
            if (counters!=null) reason=limit.getMessage();
            return false;
        } catch (IllegalStateException | SecurityException unavailable) {
            return false;
        }
    }

    void finish(IntegrityLibrary lib, Control control, IntegrityFindings findings) {
        if (finished || !requested()) return;
        control.check();
        if (retry && keys.isEmpty() && !blocked) {
            finished=true;
            return;
        }
        if (!retry) epoch=lib.epoch();
        Map<String,Key> wanted=new HashMap<>();
        for (Key key:keys) wanted.put(key.digest,key);
        var provisional=new ArrayList<Key>();
        boolean verified=visit(lib,control,scope.deep() || retry,key->!retry || wanted.containsKey(key), orphan->{
            if (retry && !wanted.get(orphan.key()).token.equals(orphan.token())) throw new IllegalStateException();
            provisional.add(new Key(orphan));
        },stats);
        // A pause before this point cancels the whole directory. Publishing the keys and
        // their compact flags is one short, non-interruptible step, with no provider I/O.
        control.check();
        if (!verified) {
            blocked=true;
            findings.add(UNAVAILABLE,null,new Result(State.BLOCKED,reason,"",0),false);
        } else {
            // Match the report's risk order. A sparse invalid-only page then needs just
            // one authorization and directory pass, even if bad files were interleaved.
            provisional.sort(Comparator.comparingInt(Key::order).thenComparingInt(Key::flags));
            keys=List.copyOf(provisional);
            for (int n=0;n<keys.size();n++) {
                Key key=keys.get(n);
                if (key.state==State.BLOCKED) limited++;
                findings.add(-(n+1L),null,new Result(key.state,key.code,"",key.flags),false);
            }
        }
        finished=true;
    }

    private Issue unavailable(long id) {
        return new Issue(id,blocked?reason:BLOCKED,"受限项目","",
                "目录、权限或归属无法确认。请重新检查此文件夹。",
                State.BLOCKED,0);
    }

    private boolean valid(long id) {
        return finished && !blocked && id<0 && id>=-keys.size();
    }

    // A fresh callback belongs to one page request. At most one page of names plus the
    // lookahead is live at a time. Do not parse XML or hold a directory between page requests.
    LongFunction<Issue> lookup(IntegrityLibrary lib, Control control) {
        return new LongFunction<>() {
            private int start=-1, end;
            private final Map<Long,Issue> page=new HashMap<>();

            @Override public Issue apply(long id) {
                control.check();
                if (!valid(id) || epoch!=lib.epoch() || AppLockManager.needsUnlock(context)) return unavailable(id);
                int index=(int)(-id-1);
                if (index<start || index>=end) {
                    start=index;
                    end=Math.min(keys.size(),start+IntegrityFindings.PAGE+1);
                    page.clear();
                    Map<String,Integer> window=new HashMap<>();
                    for (int n=start;n<end;n++) window.put(keys.get(n).digest,n);
                    boolean verified=visit(lib,control,false,window::containsKey, orphan->{
                        int n=window.get(orphan.key());
                        long resultId=-(n+1L);
                        Key key=keys.get(n);
                        if (key.token.equals(orphan.token()))
                            page.put(resultId,new Issue(resultId,key.code,orphan.name(),folder(),"",
                                    key.state,key.flags));
                    },null);
                    if (!verified) page.clear();
                }
                Issue result=page.get(id);
                return result!=null ? result : unavailable(id);
            }
        };
    }

    private String folder() { return scope.key().substring(scope.key().indexOf('|')+1); }

    Issue detail(long id, IntegrityLibrary lib, Control control) {
        if (!valid(id)) return unavailable(id);
        Key key=keys.get((int)(-id-1));
        Issue[] detail={null};
        boolean verified=visit(lib,control,true,key.digest::equals, orphan->{
            if (!key.token.equals(orphan.token()) || (scope.deep() || retry) &&
                    (!Objects.equals(key.hash,orphan.hash()) || !key.code.equals(orphan.code()))) return;
            detail[0]=new Issue(id,orphan.code(),orphan.name(),folder(),orphan.detail(),orphan.state(),orphan.flags(),
                    IntegrityComparison.orphan(orphan.data()),null);
        },null);
        return verified && detail[0]!=null ? detail[0] : unavailable(id);
    }
}
