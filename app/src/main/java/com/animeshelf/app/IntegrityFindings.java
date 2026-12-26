package com.animeshelf.app;

import android.content.Context;
import android.os.OperationCanceledException;

import com.animeshelf.app.Integrity.*;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.StandardOpenOption;
import java.util.*;

/**
 * Session-local, ordered index. Only IDs, small reason codes and revision fingerprints
 * are stored. Never write file names, paths, tag text or XMP into temporary storage.
 * The last block of each risk level is mutable only on the worker.
 */
final class IntegrityFindings implements AutoCloseable {
    static final int PAGE = 100;
    private static final int BLOCK = 256, ROW = 20, MEMORY_BLOCKS = 32;
    private static final State[] ORDER = {State.REVIEW, State.BLOCKED, State.PENDING, State.UNKNOWN,
            State.VERIFIED, State.UNCHANGED, State.NORMAL};
    private final List<List<Block>> groups = new ArrayList<>();
    private final Map<Label,Integer> keys = new HashMap<>();
    private final List<Label> names = new ArrayList<>();
    private final Context context;
    private FileChannel spill;
    private int count, blocks;
    private boolean closed;

    private static final class Block {
        ByteBuffer memory = ByteBuffer.allocate(ROW * BLOCK);
        long position;
        int size;
    }

    IntegrityFindings(Context context) {
        this.context = context;
        for (State ignored : ORDER) groups.add(new ArrayList<>());
    }

    int count() { return count; }

    void add(long id, Row row, Result result, boolean relation) {
        if (result.code().isEmpty()) return;
        int slot = 0;
        while (slot < ORDER.length && ORDER[slot] != result.state()) slot++;
        if (slot == ORDER.length) return;
        if (count >= 1_000_000) throw new Limit();
        var list = groups.get(slot);
        if (list.isEmpty() || list.get(list.size()-1).size == BLOCK) {
            list.add(new Block());
            blocks++;
        }
        Block b = list.get(list.size()-1);
        Label label=new Label(result.code(),result.flags() | (relation ? Flag.RELATION : 0));
        Integer key = keys.get(label);
        if (key == null) {
            if (names.size() >= 4096) throw new Limit();
            key = names.size();
            keys.put(label,key);
            names.add(label);
        }
        b.memory.putLong(id).putLong(stamp(row)).putInt(key);
        b.size++;
        count++;
        if (b.size == BLOCK && blocks > MEMORY_BLOCKS) spill(b);
    }

    private void spill(Block b) {
        try {
            if (spill == null) {
                // Unlinked on open, so process death cannot resurrect another library's report.
                File tmp = File.createTempFile("integrity-", ".tmp", context.getCacheDir());
                try {
                    spill = FileChannel.open(tmp.toPath(), StandardOpenOption.READ,
                            StandardOpenOption.WRITE, StandardOpenOption.DELETE_ON_CLOSE);
                } finally {
                    if (tmp.exists() && !tmp.delete() && spill == null) throw new Limit();
                }
            }
            b.position = spill.position();
            ByteBuffer frozen = b.memory.duplicate();
            frozen.flip();
            while (frozen.hasRemaining()) if (spill.write(frozen) <= 0) throw new IOException();
            b.memory = null;
        } catch (IOException | SecurityException e) { throw new Limit(); }
    }

    static final class Limit extends RuntimeException {}

    // A fast change detector for list display only. Authorization is checked again
    // in the library page and the detail view always obtains fresh evidence.
    static long stamp(Row r) {
        if (r == null) return 0;
        long a = r.hashCode(), b = r.revision() ^ r.mediaModified() ^ r.mediaSize();
        return ((a << 32) ^ b ^ 1L);
    }

    private ByteBuffer read(Block b, ByteBuffer scratch) {
        if (closed) throw new OperationCanceledException();
        if (b.memory != null) {
            ByteBuffer copy = b.memory.duplicate();
            copy.flip();
            return copy;
        }
        scratch.clear();
        try {
            while (scratch.hasRemaining())
                if (spill.read(scratch, b.position + scratch.position()) <= 0) throw new IOException();
        } catch (IOException e) { throw new Limit(); }
        scratch.flip();
        return scratch;
    }

    /** Return only previous media findings, restoring the original directory order. */
    long[] subset(long[] scope, Control control) {
        long[] marked = new long[count];
        int n=0;
        var scratch = ByteBuffer.allocate(ROW * BLOCK);
        for (var list : groups) for (Block b : list) {
            control.check();
            var data = read(b,scratch);
            for (int i=0;i<b.size;i++) {
                long id = data.getLong(i*ROW);
                if (id>0 && !resolved.containsKey(id)) marked[n++]=id;
            }
        }
        Arrays.sort(marked,0,n);
        long[] out = new long[Math.min(scope.length,n)];
        int used=0;
        for (long id : scope)
            if (Arrays.binarySearch(marked,0,n,id)>=0) out[used++]=id;
        return Arrays.copyOf(out,used);
    }

    private record Start(int group,int block,int row) {}
    private final List<Start> pages = new ArrayList<>();
    private String activeCode,activeFolder;
    private final Map<Long,State> resolved = new HashMap<>();
    private record Revision(State state,Label label,long stamp) {}
    // Only explicitly processed items with remaining differences need an override.
    // Keep the original order and do not retain paths, filenames, tags or decisions.
    private final Map<Long,Revision> revisions=new HashMap<>();

    void revised(Issue item) {
        revised(item,stamp(item.decision().row()));
    }

    void revised(Issue item,long evidence) {
        revisions.put(item.id(),new Revision(item.state(),new Label(item.code(),item.flags()),evidence));
        resetPages();
    }
    int loadedBlocks;

    void resetPages() {
        pages.clear();
        activeCode=null;
        activeFolder=null;
    }

    // Only used for an explicit single-item action. No per-image heap map on large scans.
    State original(long id,Control control) {
        if (id<=0 || resolved.containsKey(id)) return null;
        Revision revised=revisions.get(id);
        if (revised!=null) return revised.state;
        var scratch=ByteBuffer.allocate(ROW*BLOCK);
        for (int g=0;g<groups.size();g++) for (Block b:groups.get(g)) {
            control.check();
            var data=read(b,scratch);
            for (int i=0;i<b.size;i++) if (data.getLong(i*ROW)==id) return ORDER[g];
        }
        return null;
    }

    boolean isResolved(long id) { return resolved.containsKey(id); }

    void resolved(long id,State state) {
        if (resolved.putIfAbsent(id,state)==null) {
            revisions.remove(id);
            count--;
            resetPages();
        }
    }

    Page page(IntegrityLibrary library, Control control, String code, String folder, int page) {
        return page(library,control,code,folder,page,null);
    }

    // Page starts contain positions in the immutable report only. Even on a cache
    // hit every item is authorized and matched to its original revision again.
    Page page(IntegrityLibrary library, Control control, String code, String folder, int page,
              java.util.function.LongFunction<Issue> orphan) {
        return page(library,control,code,folder,page,orphan,null);
    }

    Page page(IntegrityLibrary library, Control control, String code, String folder, int page,
              java.util.function.LongFunction<Issue> orphan,IntegrityRelationReview relations) {
        control.check();
        String query=folder.trim().toLowerCase(Locale.ROOT);
        if (!code.equals(activeCode) || !query.equals(activeFolder)) {
            resetPages();
            activeCode=code;
            activeFolder=query;
            pages.add(new Start(0,0,0));
        }
        int target=Math.max(0,page);
        int current=Math.min(target,pages.size()-1);
        Start start=pages.get(current);
        boolean filter=!query.isEmpty();
        int mask=Flag.filter(code);
        int skipped=0;
        var out=new ArrayList<Issue>(PAGE);
        var scratch=ByteBuffer.allocate(ROW*BLOCK);
        for (int g=start.group;g<groups.size();g++) {
            State state=ORDER[g];
            var list=groups.get(g);
            boolean all=matchesState(code,state);
            for (int block=g==start.group ? start.block : 0;block<list.size();block++) {
                control.check();
                Block b=list.get(block);
                int first=g==start.group && block==start.block ? start.row : 0;
                ByteBuffer data=read(b,scratch);
                int[] offsets=new int[b.size];
                long[] ids=new long[b.size];
                int n=0;
                for (int i=first;i<b.size;i++) {
                    int pos=i*ROW;
                    long id=data.getLong(pos);
                    if (id>0 && resolved.containsKey(id) || filter && IntegrityRelationReview.isRelation(id)) continue;
                    Revision revision=revisions.isEmpty() ? null : revisions.get(id);
                    Label label=revision==null ? names.get(data.getInt(pos+16)) : revision.label;
                    if (!(revision==null ? all : matchesState(code,revision.state))
                            && (mask!=0 ? (label.flags & mask)==0 : !label.code.contains(code))) continue;
                    // Without a folder predicate membership is entirely in this compact
                    // index. Jumping to page 90 need not load 9,000 library records.
                    if (!filter && current<target) {
                        if (++skipped==PAGE) {
                            current++;
                            if (pages.size()==current) pages.add(new Start(g,block,i+1));
                            skipped=0;
                        }
                        continue;
                    }
                    offsets[n]=pos;
                    ids[n++]=id;
                    if (!filter && current==target && n+out.size()>PAGE) break;
                }
                if (n==0) continue;
                loadedBlocks++;
                int mediaCount=0;
                long[] media=new long[n];
                int related=0;
                for (int i=0;i<n;i++) {
                    if (ids[i]>0) media[mediaCount++]=ids[i];
                    else if (IntegrityRelationReview.isRelation(ids[i])) related++;
                }
                Map<Long,Issue> objects=Map.of();
                if (related!=0 && relations!=null) {
                    long[] keys=new long[related];
                    int index=0;
                    for (int i=0;i<n;i++) if (IntegrityRelationReview.isRelation(ids[i])) keys[index++]=ids[i];
                    objects=relations.page(keys,library,control);
                }
                Map<Long,Row> rows=mediaCount==0 ? Map.of() :
                        library.rows(mediaCount==n ? media : Arrays.copyOf(media,mediaCount));
                for (int i=0;i<n;i++) {
                    int pos=offsets[i];
                    long id=ids[i];
                    Label label=names.get(data.getInt(pos+16));
                    Issue item;
                    if (IntegrityRelationReview.isRelation(id)) {
                        item=objects.get(id);
                        if (item==null) item=new Issue(id,label.code,"图库关系","",
                                "对象已变化，请复查异常。",State.BLOCKED,Flag.RELATION);
                    } else if (id<0 && orphan!=null) item=orphan.apply(id);
                    else if (id==0) item=new Issue(0,label.code,"图库关系","",
                            "复查仅核对本次发现的引用",state,label.flags);
                    else {
                        Revision revision=revisions.isEmpty() ? null : revisions.get(id);
                        item=revision==null ? present(id,rows.get(id),data.getLong(pos+8),state,label)
                                : present(id,rows.get(id),revision.stamp,revision.state,revision.label);
                    }
                    if (filter && !item.folder().toLowerCase(Locale.ROOT).contains(query)) continue;
                    if (current==target) {
                        if (out.size()==PAGE) return new Page(out,true);
                        out.add(item);
                    }
                    if (++skipped==PAGE) {
                        current++;
                        if (pages.size()==current) pages.add(new Start(g,block,pos/ROW+1));
                        skipped=0;
                        if (current>target) {
                            // The lookahead tests membership; it belongs to the following page.
                            current=target;
                        }
                    }
                }
            }
        }
        return new Page(out,false);
    }

    private static boolean matchesState(String code,State state) {
        return code.isEmpty() || code.equals(state.name()) || "OPTIONAL".equals(code)
                && (state==State.VERIFIED || state==State.UNCHANGED || state==State.NORMAL);
    }

    private record Label(String code,int flags) {}
    private static Issue present(long id,Row row,long stamp,State state,Label label) {
        if (row==null || row.offline() || row.busy() || "WAITING_FILE".equals(row.status()))
            return unavailable(id,row);
        if (state==State.BLOCKED && (label.flags & Flag.DENIED)!=0)
            return new Issue(id,"访问受限","不可访问的项目","",
                    "请检查目录读取权限后复查。",state,label.flags);
        if (stamp(row)!=stamp)
            return new Issue(id,"记录已变化","需重新核对的项目","","请复查最新状态",State.BLOCKED);
        return new Issue(id,label.code,row.name(),row.folder(),"",state,label.flags);
    }

    static Issue unavailable(long id,Row row) {
        if (row==null) return new Issue(id,"访问受限","不可访问的项目","",
                "当前授权或可见范围不包含此项，请核对访问权限后复查。",State.BLOCKED,Flag.DENIED);
        Result reason=IntegrityScan.quick(row);
        return new Issue(id,reason.code(),"暂缓检查的项目","",reason.detail(),State.BLOCKED,reason.flags());
    }

    @Override public void close() {
        closed=true;
        if(spill!=null) try { spill.close(); } catch (IOException ignored) {}
        groups.clear();
        names.clear();
        keys.clear();
        resolved.clear();
        revisions.clear();
        resetPages();
    }
}
