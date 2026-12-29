package com.animeshelf.app;

import android.content.Context;
import android.os.OperationCanceledException;

import com.animeshelf.app.Integrity.Control;
import com.animeshelf.app.Integrity.Document;
import com.animeshelf.app.Integrity.Flag;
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
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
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

    private static final Result OVER_BUDGET=new Result(State.BLOCKED,"目录超出检查预算",
            "本目录剩余项目超过检查预算，请缩小范围或分拆目录。");
    private static final Result FAMILY_LIMIT=new Result(State.BLOCKED,"同名关联超出预算",
            "无法完整核实这一组同名文件的归属。");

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
    private IntegrityDirectory.Windows windows;
    private Result failure;
    private long files, reads, listings, bytes;
    private boolean deep, details, exclusive, safDirty;
    private long debugReadNanos,debugCheckNanos;
    private String sourceToken;
    private final List<Document> evidence=new ArrayList<>(2);
    private final Set<String> staleDirectories=new HashSet<>();

    void mode(boolean deep,boolean details) {
        this.deep=deep;
        this.details=details;
    }
    List<Document> documents() { return safDirty?List.of():List.copyOf(evidence); }
    boolean exclusive() { return exclusive; }
    String originalToken() { return sourceToken; }

    private void resetEvidence() {
        evidence.clear();
        sourceToken=null;
        exclusive=false;
    }

    // Revalidate SAF listings and bounded local windows at page and window boundaries.
    private void verifySaf() {
        if (!safDirty) return;
        safDirty=false;
        long start=BuildConfig.DEBUG ? System.nanoTime() : 0;
        try {
            if (directory.location.file==null) listings++;
            directory.verifyListing();
        } catch (OperationCanceledException | IntegrityScan.Invalid stopped) {
            throw stopped;
        } catch (IOException | RuntimeException unavailable) {
            staleDirectories.add(key);
            resetEvidence();
            failure=CHANGED;
        } finally {
            if (BuildConfig.DEBUG) debugCheckNanos+=System.nanoTime()-start;
        }
    }

    void verifyPage(long[] ids, Map<Long,Row> rows, Result[] results) {
        verifySaf();
        if (staleDirectories.isEmpty()) return;
        for (int i=0;i<ids.length;i++) {
            Row row=rows.get(ids[i]);
            if (row!=null && staleDirectories.contains(row.dirKey())) results[i]=CHANGED.withFlags(
                    results[i].flags() & (Flag.CONFLICT|Flag.PENDING|Flag.FAILED|Flag.RELATION));
        }
        if (staleDirectories.contains(key) && failure==null) close();
        staleDirectories.clear();
    }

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
    long bytes() { return bytes; }
    long listings() { return listings; }
    void debugStats() {
        if (BuildConfig.DEBUG) android.util.Log.d("Integrity", "listings="+listings+" reads="+reads
                +" bytes="+bytes+" readAndParseMs="+debugReadNanos/1_000_000+" verifyMs="+debugCheckNanos/1_000_000);
    }

    @Override public void close() {
        resetEvidence();
        safDirty=false;
        key=null;
        directory=null;
        windows=null;
        failure=null;
        shared.clear();
        pageShares.clear();
        intents=Set.of();
        journalTime=-1;
    }

    private boolean nextWindow(Row row) throws IOException {
        int width=details?1:windows.width;
        while (true) {
            control.check();
            windows.begin();
            listings++;
            try {
                directory=new IntegrityDirectory(context,control,row,selected,width,windows);
                windows.width=width;
                return true;
            } catch (IntegrityDirectory.Limit full) {
                width=windows.smaller(full,row);
                if (width==0) return false;
            }
        }
    }

    Result inspect(Row row, Supplier<Set<String>> tags) {
        control.check();
        resetEvidence();
        if (row.offline() || row.busy() || "WAITING_FILE".equals(row.status()))
            return new Result(State.BLOCKED,"暂缓核对","图片离线或有未完成的操作。");
        if (!IntegrityDirectory.valid(row.name())) return UNAVAILABLE;
        try {
            String next=row.dirKey();
            boolean entering=!next.equals(key);
            if (!entering && failure==null && windows!=null && windows.excluded(row.name())) return FAMILY_LIMIT;
            if (entering || failure==null && (directory==null || !directory.covers(row))) {
                verifySaf();
                if (entering) {
                    close();
                    key=next;
                } else {
                    if (failure!=null) return failure;
                    directory=null;
                    shared.clear();
                }
                try {
                    if (entering) {
                        listings++;
                        try {
                            directory=new IntegrityDirectory(context,control,row,selected);
                        } catch (IntegrityDirectory.Limit full) {
                            if (!full.local) throw full;
                            windows=new IntegrityDirectory.Windows(full);
                        }
                    }
                    if (windows!=null && !nextWindow(row)) return FAMILY_LIMIT;
                } catch (IntegrityDirectory.Changed e) {
                    staleDirectories.add(key);
                    failure=CHANGED;
                } catch (IntegrityDirectory.Limit e) {
                    failure=OVER_BUDGET;
                } catch (OperationCanceledException | IntegrityScan.Invalid stopped) {
                    throw stopped;
                } catch (SecurityException denied) {
                    failure=UNAVAILABLE.withFlags(Flag.DENIED);
                } catch (IOException | RuntimeException e) {
                    failure=UNAVAILABLE;
                }
            }
            if (failure!=null) return failure;
            safDirty=directory.location.file==null || directory.windowed();
            Result result=check(row,tags);
            if (result.state()==State.BLOCKED) resetEvidence();
            else if (details && (result.flags() & Flag.SHARED)!=0) {
                String impact=directory.sharedImpact(row.name());
                if (!impact.isEmpty())
                    result=new Result(result.state(),result.code(),impact+"\n"+result.detail(),result.flags());
            }
            control.check();
            return result;
        } catch (OperationCanceledException e) {
            throw e;
        } catch (IntegrityDirectory.Changed e) {
            if (safDirty) staleDirectories.add(key);
            if (directory!=null && directory.windowed()) {
                resetEvidence();
                safDirty=false;
                failure=CHANGED;
            } else close();
            return CHANGED;
        } catch (IOException | SecurityException | UnsupportedOperationException e) {
            resetEvidence();
            return new Result(State.BLOCKED,"读取未完成","文件状态或读取权限暂时无法核实。");
        }
    }

    static boolean sourceMatches(Row row,RestoreSidecars.Stamp source) {
        long modified=source.modified().toMillis();
        if (row.mediaSize()>0 && source.size()>=0 && source.size()!=row.mediaSize()) return false;
        return row.mediaModified()<=0 || modified<=0 || row.mediaModified()==modified
                || row.mediaModified()%1000==0 && modified/1000==row.mediaModified()/1000;
    }

    private Result check(Row row, Supplier<Set<String>> tags) throws IOException {
        Entry original=directory.original(row);
        if (original==null) return new Result(State.BLOCKED,"原图位置待核实","目录内未找到唯一匹配的原图，请核对文件位置。");
        var source=directory.stamp(original);
        if (!sourceMatches(row,source))
            return new Result(State.BLOCKED,"图片身份变化","原图大小或修改时间已经改变，请核实原图。");
        Entry a=directory.canonical(row.name()), b=directory.legacy(row.name());
        if (a==b) b=null;
        int pairing=(a!=null && b!=null?Flag.DUAL:0) | (b!=null?Flag.LEGACY:0)
                | (a!=null && a.shared() || b!=null && b.shared()?Flag.SHARED:0);
        if (a!=null && a.ambiguous || b!=null && b.ambiguous)
            return new Result(State.REVIEW,"XMP 命名歧义","发现同名或仅大小写不同的文件，未选取其中任何一份。");
        if (a!=null && a.inaccessible() || b!=null && b.inaccessible())
            return new Result(State.BLOCKED,"归属待核实","暂不能确认完整归属，未读取外部标注。");
        if (pending(row,a,b)) return LOG;
        directory.checkDirectory();
        if (a==null && b==null) {
            if (trusted(row)) {
                directory.confirmAbsent(row.name());
                if (details) authorize(row,original,source,null);
            }
            return absent(row);
        }
        count(a);
        count(b);
        Entry main=a!=null?a:b;
        var before=directory.stamp(main);
        if (!deep && !details && a!=null && b==null && !a.shared() && row.relation().isEmpty()
                && "SAVED".equals(row.status()) && trusted(row) && row.size()>0 && row.size()<=MAX_XML && row.modified()>0
                && before.size()==row.size() && before.modified().toMillis()==row.modified()) return SAME;

        Packet one=read(main,before);
        var second=a!=null && b!=null?directory.stamp(b):null;
        Packet two=second==null?null:read(b,second);
        if (!source.equals(directory.stamp(original)) || !before.equals(directory.stamp(main))
                || second!=null && !second.equals(directory.stamp(b)))
            throw new IntegrityDirectory.Changed();
        directory.checkDirectory();
        if (pending(row,a,b)) return LOG;
        if (details) {
            evidence.add(document(main,before,one,a==null));
            if (two!=null) evidence.add(document(b,second,two,true));
        }
        Result primary=one.error()!=null?one.error():compare(row,one,tags,a==null,main.shared());
        if (two!=null) {
            Result other=two.error()!=null?two.error():compare(row,two,tags,true,b.shared());
            int both=pairing|primary.flags()|other.flags();
            if (primary.state()==State.BLOCKED || other.state()==State.BLOCKED)
                return (primary.state()==State.BLOCKED?primary:other).withFlags(both);
            if (one.error()!=null || two.error()!=null)
                return (one.error()!=null?one.error():two.error()).withFlags(both);
            Result result=one.hash().equals(two.hash())
                    ?new Result(State.REVIEW,"双份 XMP 内容相同","规范命名和旧命名同时存在，已保留两份。")
                    :new Result(State.REVIEW,"双份 XMP 内容不同","两份文件摘要不同，未自动选择或合并。");
            return result.withFlags(both);
        }
        if (one.error()!=null) return primary.withFlags(pairing);
        Result result=primary.withFlags(pairing);
        if (deep && main.shared() && result.state()==State.VERIFIED && result.code().isEmpty())
            result=new Result(State.VERIFIED,"共享 XMP",result.detail(),result.flags());
        if (details && a!=null && b==null && result.state()!=State.BLOCKED)
            authorize(row,original,source,a);
        return result;
    }

    private Document document(Entry entry, RestoreSidecars.Stamp stamp,Packet packet,boolean legacy) {
        return new Document(entry.name,directory.token(entry,stamp),packet.hash(),packet.data(),entry.shared(),legacy,
                packet.error()==null?"":packet.error().code());
    }

    private void authorize(Row row,Entry original,RestoreSidecars.Stamp source,Entry canonical) throws IOException {
        sourceToken=directory.token(original,source);
        if (source.key().isEmpty() || !directory.exclusive(row,canonical,null)) return;
        directory.checkDirectory();
        exclusive=source.equals(directory.stamp(original)) && !pending(row,canonical,null);
    }

    private void count(Entry file) {
        if (file==null || file.counted) return;
        file.counted=true;
        if (file.shared()) {
            if (key.equals(coverage.directory) && coverage.sharedNames.contains(file.name)) return;
            if (!pageShares.add(file.name)) return;
        }
        files++;
    }

    // StorageAccess.journalDir() creates the directory. Probe its existing names only.
    private boolean pending(Row row,Entry a,Entry b) {
        return pending(SidecarManager.baseName(row.name())+".xmp",row.name()+".xmp",a,b);
    }

    private boolean pending(String canonical, String legacy, Entry a,Entry b) {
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
            return access.hasPendingWrite(dir,canonical,intents)
                    || access.hasPendingWrite(dir,legacy,intents)
                    || a!=null && access.hasPendingWrite(dir,a.name,intents)
                    || b!=null && access.hasPendingWrite(dir,b.name,intents);
        } catch (OperationCanceledException | IntegrityScan.Invalid e) {
            throw e;
        } catch (Exception unavailable) {
            return true;
        }
    }

    Integrity.Orphan orphan(IntegrityDirectory source,Entry file,RestoreSidecars.Stamp stamp,boolean parse)
            throws IOException {
        directory=source;
        String canonical=SidecarManager.baseName(file.name)+".xmp";
        if (pending(canonical,null,file,null)) throw new IOException();
        Packet packet=parse?read(file,stamp):null;
        if (!stamp.equals(source.stamp(file)) || pending(canonical,null,file,null)) throw new IOException();
        Result problem=packet==null?null:packet.error();
        String note=problem!=null?problem.code():packet==null?"未读正文":"正文可读";
        return new Integrity.Orphan(source.locationKey(file),file.name,"疑似未配对 · "+note,
                "未找到可能的原图。"+note+"。"+(problem==null?"":problem.detail())+"请核实来源，勿据此直接删除。",
                packet==null?null:packet.data(),source.token(file,stamp),problem==null?State.NORMAL:problem.state(),
                Flag.ORPHAN | (problem==null?0:problem.flags()),packet==null?null:packet.hash());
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
    private record Packet(String hash, String tags, int count, Integer rating, Boolean favorite,
                          XmpCodec.Data data,Result error) {
        static Packet failure(State state,String code,String detail) {
            return new Packet(null,null,0,null,null,null,new Result(state,code,detail));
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
        Packet packet;
        long start=BuildConfig.DEBUG ? System.nanoTime() : 0;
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
        } finally {
            if (BuildConfig.DEBUG) debugReadNanos+=System.nanoTime()-start;
        }
        // Exhausting the reuse cache reduces reuse, never coverage.
        if (file.shared() && !details && shared.size()<8192)
            shared.put(file,new Shared(stamp,packet,file.owners-1));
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
                bytes+=n;
            }
            if (in.read()!=-1) {
                bytes++;
                throw new IntegrityDirectory.Changed();
            }
            return data;
        }
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        byte[] buffer=new byte[16384];
        int n;
        while ((n=in.read(buffer,0,Math.min(buffer.length,MAX_XML+1-out.size())))!=-1) {
            if (n==0) throw new IOException();
            bytes+=n;
            control.check();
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
                return Packet.failure(State.BLOCKED,"XMP 超出结构上限","内容超出本次解析预算。");
        }
        try {
            XmpCodec.Data data=XmpCodec.read(raw);
            if (data.hasUnreadableTags())
                return Packet.failure(State.REVIEW,"XMP 标签无法完整读取",XmpCodec.IncompleteTags.MESSAGE);
            control.check();
            return new Packet(StorageAccess.hash(raw),data.updatesTags()?tagDigest(data.tags):null,
                    data.tags.size(),data.rating,data.favorite,details?data:null,null);
        } catch (OperationCanceledException | IntegrityScan.Invalid e) {
            throw e;
        } catch (XmpCodec.DepthLimit e) {
            return Packet.failure(State.BLOCKED,"XMP 超出嵌套上限","XMP 嵌套超过 128 层。");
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
        boolean different=tagDiff || ratingDiff || favoriteDiff;
        boolean known=trusted(row);
        boolean changed=known && !p.hash().equalsIgnoreCase(row.hash());
        int flags=(different?Flag.DIFFERENT:0) | (partial?Flag.PARTIAL:0) | (changed?Flag.CHANGED:0);
        Result result;
        if (!known) result=new Result(State.REVIEW,"外部 XMP 未确认",detail+"。没有可信的保存基线。");
        else if ("PENDING".equals(row.status())) {
            result=changed?new Result(State.REVIEW,"两边均有变化",detail+"。外部摘要改变，本地尚未保存。")
                    :new Result(State.PENDING,"待保存",detail+"。文件摘要未变，本地有待保存标注。");
        } else if ("CONFLICT".equals(row.status()) || "FAILED".equals(row.status()))
            result=new Result(State.REVIEW,"元数据任务待核实",detail);
        else if (different) result=new Result(State.REVIEW,shared?"共享 XMP 差异":"标注不一致",detail);
        else if (partial) result=new Result(State.UNKNOWN,"外部字段不全",detail+(changed?"。文件摘要已变化。":""));
        else result=new Result(State.VERIFIED,changed?"仅文件内容变化":legacy?"旧命名 XMP":"",detail);
        return result.withFlags(flags);
    }
}
