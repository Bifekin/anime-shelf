package com.animeshelf.app;

import android.content.Context;
import android.os.OperationCanceledException;

import com.animeshelf.app.Integrity.Control;
import com.animeshelf.app.Integrity.Result;
import com.animeshelf.app.Integrity.Row;
import com.animeshelf.app.Integrity.State;
import com.animeshelf.app.IntegrityDirectory.Entry;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.LongPredicate;
import java.util.function.Supplier;

/** A single serial, read-only check. No import, recovery, job-state writes or directory creation. */
final class IntegrityDisk implements AutoCloseable {
    private static final int MAX_XML=16*1024*1024;
    private static final Result CHANGED=new Result(State.BLOCKED,"文件正在变化","请在文件操作结束后复查。");
    private static final Result UNAVAILABLE=new Result(State.BLOCKED,"目录暂不可核实","请检查目录读取权限和存储状态。");
    private static final Result LOG=new Result(State.BLOCKED,"写入记录待核实","请先处理未完成的元数据任务，再复查。");
    private static final Result CLEAN=new Result(State.NORMAL,"","无标注，也未发现外部 XMP。");
    private static final Result SAME=new Result(State.UNCHANGED,"","大小和时间无变化，未逐项核实。");
    private static final Result PENDING=new Result(State.PENDING,"待保存","本地标注尚未保存到 XMP。");

    private final Context context;
    private final Control control;
    private final LongPredicate selected;
    private final StorageAccess access;
    private final File journal;
    private record Shared(RestoreSidecars.Stamp stamp, Packet packet, int remaining) {}
    private final Map<Entry,Shared> shared=new HashMap<>();
    private Set<String> intents=Set.of();
    private long journalTime=-1;
    private int journalAge;
    private String key;
    private IntegrityDirectory directory;
    private Result failure;
    private long files, reads, listings;

    // A pause releases the directory and streams. The next attempt may revisit a
    // shared sidecar from a completed page, so keep its identity for counting only.
    static final class Coverage {
        private String directory;
        private final Set<String> sharedNames=new HashSet<>();
        void clear() { directory=null; sharedNames.clear(); }
    }
    private final Coverage coverage;
    private final Set<String> pageShares=new HashSet<>();

    void finishPage() {
        if (!java.util.Objects.equals(coverage.directory,key)) coverage.clear();
        if (!pageShares.isEmpty()) {
            coverage.directory=key;
            coverage.sharedNames.addAll(pageShares);
            pageShares.clear();
        }
    }

    IntegrityDisk(Context context, Control control, LongPredicate selected) {
        this(context,control,selected,new Coverage());
    }

    IntegrityDisk(Context context, Control control, LongPredicate selected,Coverage coverage) {
        this.coverage=coverage;
        this.context=context.getApplicationContext();
        this.access=new StorageAccess(this.context);
        this.control=control;
        this.selected=selected;
        journal=new File(context.getApplicationInfo().dataDir,"files/sidecar-journal");
    }

    long files() { return files; }
    long reads() { return reads; }
    long listings() { return listings; }

    @Override public void close() {
        key=null;
        directory=null;
        failure=null;
        shared.clear();
        pageShares.clear();
        intents=Set.of();
        journalTime=-1;
    }

    Result inspect(Row row, Supplier<Set<String>> tags) {
        control.check();
        if (row.offline() || row.busy() || "WAITING_FILE".equals(row.status()))
            return new Result(State.BLOCKED,"暂缓核对","图片离线或有未完成的操作。");
        if (!IntegrityDirectory.valid(row.name())) return UNAVAILABLE;
        try {
            String next=row.dirKey();
            if (!next.equals(key)) {
                close();
                key=next;
                listings++;
                try {
                    directory=new IntegrityDirectory(context,control,row,selected);
                } catch (IntegrityDirectory.Changed e) {
                    throw e;
                } catch (IntegrityDirectory.Limit e) {
                    failure=new Result(State.BLOCKED,"目录超出检查预算","本次未能完整核实此目录。");
                } catch (IOException | SecurityException | IllegalArgumentException | IllegalStateException
                        | UnsupportedOperationException | java.nio.file.DirectoryIteratorException e) {
                    failure=UNAVAILABLE;
                }
            }
            if (failure!=null) return failure;
            Result result=check(row,tags);
            control.check();
            return result;
        } catch (OperationCanceledException e) {
            throw e;
        } catch (IntegrityDirectory.Changed e) {
            close();
            return CHANGED;
        } catch (IOException | SecurityException | UnsupportedOperationException e) {
            return new Result(State.BLOCKED,"读取未完成","文件状态或读取权限暂时无法核实。");
        }
    }

    private Result check(Row row, Supplier<Set<String>> tags) throws IOException {
        Entry original=directory.original(row);
        if (original==null) return new Result(State.BLOCKED,"原图位置待核实","目录内未找到唯一匹配的原图，请核对文件位置。");
        var source=directory.stamp(original);
        long modified=source.modified().toMillis();
        if (row.mediaSize()>0 && source.size()>=0 && source.size()!=row.mediaSize()
                || row.mediaModified()>0 && modified>0 && row.mediaModified()!=modified
                && !(row.mediaModified()%1000==0 && modified/1000==row.mediaModified()/1000))
            return new Result(State.BLOCKED,"图片身份变化","原图大小或修改时间已经改变，请核实原图。");
        Entry a=directory.canonical(row.name()), b=directory.legacy(row.name());
        if (a==b) b=null;
        if (a!=null && a.ambiguous || b!=null && b.ambiguous)
            return new Result(State.REVIEW,"XMP 命名歧义","发现同名或仅大小写不同的文件，未选取其中任何一份。");
        if (a!=null && a.inaccessible() || b!=null && b.inaccessible())
            return new Result(State.BLOCKED,"归属待核实","暂不能确认完整归属，未读取外部标注。");
        if (pending(row,a,b)) return LOG;
        directory.checkDirectory();
        if (a==null && b==null) {
            if (trusted(row)) directory.confirmAbsent(row.name());
            return absent(row);
        }
        count(a);
        count(b);
        Entry main=a!=null?a:b;
        var before=directory.stamp(main);
        if (a!=null && b==null && !a.shared() && row.relation().isEmpty()
                && "SAVED".equals(row.status()) && trusted(row) && row.size()>0 && row.size()<=MAX_XML && row.modified()>0
                && before.size()==row.size() && before.modified().toMillis()==row.modified()) return SAME;

        Packet one=read(main,before);
        Packet two=a!=null && b!=null?read(b,directory.stamp(b)):null;
        if (!source.equals(directory.stamp(original)) || !before.equals(directory.stamp(main)))
            throw new IntegrityDirectory.Changed();
        directory.checkDirectory();
        if (pending(row,a,b)) return LOG;
        if (one.error()!=null) return one.error();
        if (two!=null) {
            if (two.error()!=null) return two.error();
            return one.hash().equals(two.hash())
                    ?new Result(State.REVIEW,"双份 XMP 内容相同","规范命名和旧命名同时存在，已保留两份。")
                    :new Result(State.REVIEW,"双份 XMP 内容不同","两份文件摘要不同，未自动选择或合并。");
        }
        return compare(row,one,tags,a==null,main.shared());
    }

    private void count(Entry file) {
        if (file==null || file.counted) return;
        file.counted=true;
        if (file.shared()) {
            if (key.equals(coverage.directory) && coverage.sharedNames.contains(file.name)) return;
            pageShares.add(file.name);
        }
        files++;
    }

    // StorageAccess.journalDir() creates the directory. Probe its existing names only.
    private boolean pending(Row row,Entry a,Entry b) {
        try {
            long now=journal.lastModified();
            if (now!=journalTime || ++journalAge>=128) {
                if (Files.notExists(journal.toPath(), LinkOption.NOFOLLOW_LINKS)) intents=Set.of();
                else {
                    if (Files.isSymbolicLink(journal.toPath())) return true;
                    Set<String> pending=new HashSet<>();
                    try (var paths=Files.newDirectoryStream(journal.toPath(),"*.json")) {
                        for (var path:paths) {
                            control.check();
                            if (pending.size()>=4096) return true;
                            pending.add(path.getFileName().toString());
                        }
                    }
                    intents=pending;
                }
                journalTime=now;
                journalAge=0;
            }
            if (intents.isEmpty()) return false;
            StorageAccess.Ref dir=directory.location;
            return access.hasPendingWrite(dir,SidecarManager.baseName(row.name())+".xmp",intents)
                    || access.hasPendingWrite(dir,row.name()+".xmp",intents)
                    || a!=null && access.hasPendingWrite(dir,a.name,intents)
                    || b!=null && access.hasPendingWrite(dir,b.name,intents);
        } catch (OperationCanceledException | IntegrityScan.Invalid e) {
            throw e;
        } catch (Exception unavailable) {
            return true;
        }
    }

    private static boolean trusted(Row row) {
        if (row.hash()==null || row.hash().length()!=64) return false;
        for (int i=0; i<64; i++) if (Character.digit(row.hash().charAt(i),16)<0) return false;
        return true;
    }

    private static Result absent(Row row) {
        if (trusted(row)) return new Result(State.REVIEW,"原有 XMP 缺失","原图仍在，未找到上次核实的 XMP。图库标注保持不变。");
        return switch (row.status()) {
            case "PENDING" -> PENDING;
            case "CONFLICT", "FAILED" -> new Result(State.REVIEW,"元数据任务待核实","磁盘未找到 XMP，请核对现有任务。");
            default -> row.tagCount()>0 || row.rating()>0 || row.favorite()
                    ?new Result(State.UNKNOWN,"无外部保存依据","存在图库标注，未找到可信的外部保存记录。"):CLEAN;
        };
    }

    /** Shared entries retain only compact fingerprints and field presence, never XML or tags. */
    private record Packet(String hash, String tags, int count, Integer rating, Boolean favorite, Result error) {
        static Packet failure(State state,String code,String detail) {
            return new Packet(null,null,0,null,null,new Result(state,code,detail));
        }
    }

    private static final class TooLarge extends IOException {}

    private Packet read(Entry file, RestoreSidecars.Stamp stamp) throws IOException {
        Shared cached=file.shared()?shared.get(file):null;
        if (cached!=null) {
            if (!cached.stamp.equals(stamp)) throw new IntegrityDirectory.Changed();
            if (cached.remaining<=1) shared.remove(file);
            else shared.put(file,new Shared(stamp,cached.packet,cached.remaining-1));
            return cached.packet;
        }
        if (file.shared() && shared.size()>=8192)
            return Packet.failure(State.BLOCKED,"共享关系过多","本目录的共享文件已超过本轮核对上限。");
        Packet packet;
        try {
            if (stamp.size()>MAX_XML) throw new TooLarge();
            control.check();
            byte[] raw;
            try (InputStream in=directory.open(file)) {
                reads++;
                raw=readLimited(in,stamp.size());
            }
            control.check();
            if (!stamp.equals(directory.stamp(file))) throw new IntegrityDirectory.Changed();
            if (raw.length==0) packet=Packet.failure(State.REVIEW,"XMP 为空","零字节文件不能作为清空标注的依据。");
            else packet=parse(raw);
        } catch (TooLarge e) {
            packet=Packet.failure(State.BLOCKED,"XMP 超出读取上限","单份 XMP 最多读取 16 MiB。");
        }
        if (file.shared()) shared.put(file,new Shared(stamp,packet,file.owners-1));
        return packet;
    }

    private byte[] readLimited(InputStream in,long declared) throws IOException {
        if (declared>=0) {
            byte[] data=new byte[(int)declared];
            int offset=0;
            while (offset<data.length) {
                control.check();
                int n=in.read(data,offset,Math.min(65536,data.length-offset));
                if (n<=0) throw new IntegrityDirectory.Changed();
                offset+=n;
            }
            if (in.read()!=-1) throw new IntegrityDirectory.Changed();
            return data;
        }
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        byte[] buffer=new byte[16384];
        int n;
        while ((n=in.read(buffer))!=-1) {
            control.check();
            if (n==0) throw new IOException();
            if (out.size()+n>MAX_XML) throw new TooLarge();
            out.write(buffer,0,n);
        }
        return out.toByteArray();
    }

    private Packet parse(byte[] raw) {
        // The codec already rejects DTDs, external entities and excessive nesting. Bound
        // very broad XML as well before SAX allocates a large set of tag strings.
        int marks=0;
        for (int i=0; i<raw.length; i++) {
            if ((i&65535)==0) control.check();
            if (raw[i]=='<' && ++marks>131072)
                return Packet.failure(State.BLOCKED,"XMP 结构过大","内容超出本次解析预算。");
        }
        try {
            XmpCodec.Data data=XmpCodec.read(raw);
            control.check();
            return new Packet(StorageAccess.hash(raw),data.updatesTags()?tagDigest(data.tags):null,
                    data.tags.size(),data.rating,data.favorite,null);
        } catch (OperationCanceledException | IntegrityScan.Invalid e) {
            throw e;
        } catch (Exception malformed) {
            return Packet.failure(State.REVIEW,"XMP 无法解析","文件格式或标注字段无效，原文件和图库均未改动。");
        }
    }

    private static String tagDigest(Set<String> tags) {
        if (tags.isEmpty()) return "";
        MessageDigest digest;
        try { digest=MessageDigest.getInstance("SHA-256"); }
        catch (java.security.NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
        for (String tag:new TreeSet<>(tags)) {
            byte[] bytes=tag.getBytes(StandardCharsets.UTF_8);
            for (int shift=24;shift>=0;shift-=8) digest.update((byte)(bytes.length>>>shift));
            digest.update(bytes);
        }
        return StorageAccess.hex(digest.digest());
    }

    private static Result compare(Row row,Packet p,Supplier<Set<String>> tags,boolean legacy,boolean shared) {
        boolean hasTags=p.tags()!=null;
        Set<String> local=hasTags?tags.get():Set.of();
        if (local==null) return new Result(State.BLOCKED,"标签待核实","暂时无法完整核对图库标签。");
        boolean tagDiff=hasTags && (p.count()!=local.size() || !p.tags().equals(tagDigest(local)));
        boolean ratingDiff=p.rating()!=null && p.rating()!=row.rating();
        boolean favoriteDiff=p.favorite()!=null && p.favorite()!=row.favorite();
        boolean partial=!hasTags || p.rating()==null || p.favorite()==null;
        String detail=(legacy?"旧命名。":"")+(shared?"共享 XMP。":"")
                +"标签"+(!hasTags?"未提供":p.count()==0?"明确为空":tagDiff?"不同":"一致")
                +" · 评分"+(p.rating()==null?"未提供":ratingDiff?"不同":"一致")
                +" · 收藏"+(p.favorite()==null?"未提供":favoriteDiff?"不同":"一致");
        if (!trusted(row)) return new Result(State.REVIEW,"外部 XMP 未确认",detail+"。没有可信的保存基线。");
        boolean changed=!p.hash().equalsIgnoreCase(row.hash());
        if ("PENDING".equals(row.status())) {
            if (changed) return new Result(State.REVIEW,"两边均有变化",detail+"。外部摘要改变，本地尚未保存。");
            return new Result(State.PENDING,"待保存",detail+"。文件摘要未变，本地有待保存标注。");
        }
        if ("CONFLICT".equals(row.status()) || "FAILED".equals(row.status()))
            return new Result(State.REVIEW,"元数据任务待核实",detail);
        if (tagDiff || ratingDiff || favoriteDiff)
            return new Result(State.REVIEW,shared?"共享 XMP 差异":"标注不一致",detail);
        if (partial) return new Result(State.UNKNOWN,"外部字段不全",detail+(changed?"。文件摘要已变化。":""));
        return new Result(State.VERIFIED,changed?"仅文件内容变化":legacy?"旧命名 XMP":"",detail);
    }
}
