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
    private final Map<String,Integer> keys = new HashMap<>();
    private final List<String> names = new ArrayList<>();
    private final Context context;
    private FileChannel spill;
    private int count, blocks;
    private boolean closed;
    private boolean relations;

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
    boolean hasRelations() { return relations; }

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
        Integer key = keys.get(result.code());
        if (key == null) {
            if (names.size() >= 4096) throw new Limit();
            key = names.size();
            keys.put(result.code(),key);
            names.add(result.code());
        }
        b.memory.putLong(id).putLong(stamp(row)).putInt(relation ? ~key : key);
        b.size++;
        count++;
        if (relation) relations = true;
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
                if (id > 0) marked[n++] = id;
            }
        }
        Arrays.sort(marked,0,n);
        long[] out = new long[Math.min(scope.length,n)];
        int used=0;
        for (long id : scope)
            if (Arrays.binarySearch(marked,0,n,id)>=0) out[used++]=id;
        return Arrays.copyOf(out,used);
    }

    Page page(IntegrityLibrary library, Control control, String code, String folder, int page) {
        String query = folder.trim().toLowerCase(Locale.ROOT);
        boolean filter = !query.isEmpty();
        boolean relationOnly = "RELATION".equals(code);
        int skip = Math.max(0,page) * PAGE;
        var out = new ArrayList<Issue>(PAGE);
        var scratch = ByteBuffer.allocate(ROW * BLOCK);
        for (int g=0;g<groups.size();g++) {
            var state = ORDER[g];
            boolean all = code.isEmpty() || code.equals(state.name()) || g >= 4 && "OPTIONAL".equals(code);
            for (Block b : groups.get(g)) {
                control.check();
                if (!filter && all && skip>=b.size) { skip-=b.size; continue; }
                ByteBuffer data = read(b,scratch);
                int[] offsets = new int[b.size];
                long[] ids = new long[b.size];
                int n=0;
                for (int i=0;i<b.size;i++) {
                    int pos=i*ROW, key=data.getInt(pos+16);
                    if (!all && !(relationOnly ? key<0 : names.get(key<0 ? ~key : key).contains(code))) continue;
                    if (!filter && skip>0) { skip--; continue; }
                    offsets[n]=pos;
                    ids[n++]=data.getLong(pos);
                    if (!filter && n+out.size()>PAGE) break;
                }
                if (n==0) continue;
                var rows=library.rows(Arrays.copyOf(ids,n));
                for (int i=0;i<n;i++) {
                    int at=offsets[i], key=data.getInt(at+16);
                    String reason=names.get(key<0 ? ~key : key);
                    long id=ids[i];
                    Row row=rows.get(id);
                    boolean available = row!=null && !row.offline() && !row.busy()
                            && stamp(row)==data.getLong(at+8);
                    String path=available ? row.folder() : "";
                    if (path==null) path="";
                    if (filter && !path.toLowerCase(Locale.ROOT).contains(query)) continue;
                    if (skip>0) { skip--; continue; }
                    if (out.size()==PAGE) return new Page(out,true);
                    if (id==0) out.add(new Issue(0,reason,"图库关系","","重新检查以确认当前状态",state));
                    else if (!available) out.add(new Issue(id,"暂无法核实","受限或已变化的项目","",
                            "请在恢复访问后复查",State.BLOCKED));
                    else out.add(new Issue(id,reason,row.name(),path,"",state));
                }
            }
        }
        return new Page(out,false);
    }

    @Override public void close() {
        closed=true;
        if(spill!=null) try { spill.close(); } catch (IOException ignored) {}
        groups.clear();
        names.clear();
        keys.clear();
    }
}
