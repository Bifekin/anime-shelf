package com.animeshelf.app;

import android.content.Context;
import android.os.Build;
import android.system.Os;
import android.system.OsConstants;
import com.animeshelf.app.imagesearch.ImageSearchModel;
import com.animeshelf.app.security.AppLockManager;
import java.io.*;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.security.*;
import java.util.*;

/** Private, streaming, same-device handoff. The ready file is the crash recovery boundary. */
final class HandoffStore {
    private static final int MAGIC = 0x41534831; // ASH1
    private static final int BUFFER = 128 * 1024;
    private static final String STAGE = "library-incoming-v1";
    private static final String READY = "ready";
    private static final String PREFS = "preferences";
    private static final String TRASH = "files/.animeshelf-trash";
    private static final List<String> DIRECTORIES = List.of(TRASH,"files/model-selections",
            "files/assist-review-drafts","files/migration-backups",HandoffMedia.UNIT);
    private static final List<String> FILES = files();
    interface Progress { void update(long bytes) throws IOException; }

    private static List<String> files() {
        List<String> names = new ArrayList<>();
        names.add("files/"+AutoTagStore.MODEL+".onnx");
        for (var engine : AssistEngine.values()) names.add("files/"+engine.id+".onnx");
        for (var model : ImageSearchModel.Kind.values()) names.add("models/"+model.filename);
        names.add(HandoffDatabase.TASKS);
        names.add(HandoffDatabase.LIBRARY);
        return Collections.unmodifiableList(names);
    }

    static File stage(Context c) { return new File(c.getNoBackupFilesDir(),STAGE); }
    static boolean pending(Context c) { return new File(stage(c),READY).isFile(); }

    private static MessageDigest sha() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }

    private static File local(Context c,String unit) throws IOException {
        if (!DIRECTORIES.contains(unit) && !FILES.contains(unit)) throw invalid();
        String name = unit.substring(unit.indexOf('/')+1);
        if (unit.startsWith("db/")) return c.getDatabasePath(name);
        File parent = unit.startsWith("models/") ? c.getNoBackupFilesDir() : c.getFilesDir();
        return new File(parent,name);
    }

    static boolean permitted(String path) {
        if (FILES.contains(path)) return true;
        if (path.length()>4096 || path.indexOf('\\')>=0 || path.indexOf(0)>=0) return false;
        String[] parts = path.split("/",-1);
        for (String part : parts)
            if (part.isEmpty() || part.equals(".") || part.equals("..")) return false;
        if (path.startsWith(HandoffMedia.UNIT+"/")) return parts.length<=40
                && (HandoffMedia.media(parts[parts.length-1]) || "xmp".equals(NaturalNames.extension(path)));
        if (parts.length==4 && path.startsWith(TRASH+"/")) return parts[2].matches("[0-9]+-[0-9]+");
        return parts.length==3 && !path.startsWith(TRASH+"/") && DIRECTORIES.contains(parts[0]+"/"+parts[1]);
    }

    private static boolean exists(File f) {
        return Files.exists(f.toPath(),LinkOption.NOFOLLOW_LINKS);
    }

    static void requireEmpty(Context c) throws IOException {
        if (c.getSharedPreferences(LibraryHandoff.PREFS,0).getBoolean("imported",false)) throw occupied();
        for (String unit : FILES) {
            File dest=local(c,unit);
            if (exists(dest)) throw occupied();
            if (unit.startsWith("db/")) {
                for (String suffix:new String[]{"-journal","-wal","-shm"})
                    if (exists(new File(dest.getPath()+suffix))) throw occupied();
            }
        }
        for (String unit : DIRECTORIES) if (exists(local(c,unit))) throw occupied();
    }

    static void send(Context c, OutputStream pipe) throws IOException {
        synchronized (SidecarManager.LOCK) {
            HandoffDatabase.idle(c);
            var hash = new DigestOutputStream(new BufferedOutputStream(pipe,BUFFER),sha());
            var output = new DataOutputStream(hash);
            byte[] bytes = new byte[BUFFER];
            output.writeInt(MAGIC);
            output.writeUTF(c.getFilesDir().getAbsolutePath());
            HandoffPreferences.write(c,output);
            HandoffDatabase.snapshot(c,() -> {
                sendFile(local(c,HandoffDatabase.LIBRARY),HandoffDatabase.LIBRARY,bytes,output);
                sendFile(local(c,HandoffDatabase.TASKS),HandoffDatabase.TASKS,bytes,output);
            });
            HandoffMedia.send(AppDatabase.get(c).getReadableDatabase(),c.getFilesDir(),
                    (file,path) -> sendFile(file,path,bytes,output));
            for (String dir : DIRECTORIES) {
                if (dir.equals(HandoffMedia.UNIT)) continue;
                File root = local(c,dir);
                if (exists(root)) sendDirectory(root,dir,bytes,output);
            }
            for (String unit : FILES) {
                if (unit.startsWith("db/")) continue;
                File file=local(c,unit);
                if (exists(file)) sendFile(file,unit,bytes,output);
            }
            HandoffDatabase.idle(c);
            output.writeUTF("");
            hash.on(false);
            output.write(hash.getMessageDigest().digest());
            output.flush();
        }
    }

    private static void sendDirectory(File dir,String unit,byte[] buffer,DataOutputStream out) throws IOException {
        if (Files.isSymbolicLink(dir.toPath())) throw invalid();
        File[] files=dir.listFiles();
        if (files==null) throw invalid();
        for (File member : files) {
            String path=unit+"/"+member.getName();
            if (member.isDirectory() && TRASH.equals(unit)) sendDirectory(member,path,buffer,out);
            else sendFile(member,path,buffer,out);
        }
    }

    private static void sendFile(File file,String path,byte[] buffer,DataOutputStream out) throws IOException {
        if (!permitted(path) || !Files.isRegularFile(file.toPath(),LinkOption.NOFOLLOW_LINKS)) throw invalid();
        long size=file.length(), modified=file.lastModified();
        out.writeUTF(path);
        out.writeLong(size);
        out.writeLong(modified);
        try (var input=new FileInputStream(file)) {
            long count=0;
            int n;
            while ((n=input.read(buffer))!=-1) {
                out.write(buffer,0,n);
                count+=n;
            }
            if (count!=size || file.length()!=size || file.lastModified()!=modified) throw invalid();
        }
    }

    static void prepare(Context c, InputStream pipe, File sourceFiles, Progress progress) throws IOException {
        if (pending(c)) throw new IOException("上次已校验，请继续完成迁入");
        requireEmpty(c);
        File dir=stage(c);
        removeStage(dir);
        mkdir(dir);
        try {
            var hash=new DigestInputStream(new BufferedInputStream(pipe,BUFFER),sha());
            var in=new DataInputStream(hash);
            if (in.readInt()!=MAGIC || !sourceFiles.getAbsolutePath().equals(in.readUTF())) throw invalid();
            HandoffPreferences.stage(in,new File(dir,PREFS));
            byte[] buffer=new byte[BUFFER];
            long total=0;
            for (String path; !(path=in.readUTF()).isEmpty();) {
                if (!permitted(path)) throw invalid();
                long size=in.readLong(), modified=in.readLong();
                if (size<0 || modified<0 || size>dir.getUsableSpace()-8*1024*1024L)
                    throw new IOException("可用空间不足或文件长度无效");
                File file=new File(dir,path);
                mkdir(file.getParentFile());
                if (!file.createNewFile()) throw invalid();
                try (var output=new FileOutputStream(file)) {
                    for (long left=size;left>0;) {
                        int n=(int)Math.min(buffer.length,left);
                        in.readFully(buffer,0,n);
                        output.write(buffer,0,n);
                        total+=n;
                        left-=n;
                        progress.update(total);
                    }
                    output.getFD().sync();
                }
                if (file.length()!=size || !file.setLastModified(modified)) throw invalid();
            }
            hash.on(false);
            byte[] digest=new byte[32];
            in.readFully(digest);
            if (in.read()!=-1 || !MessageDigest.isEqual(hash.getMessageDigest().digest(),digest)) throw invalid();
            progress.update(-1);
            String report=HandoffDatabase.verify(c,dir,sourceFiles.getAbsolutePath());
            requireEmpty(c);
            File temp=new File(dir,"prepared");
            try (var f=new FileOutputStream(temp); var out=new DataOutputStream(f)) {
                out.writeUTF(report);
                for (String unit : units()) if (exists(new File(dir,unit))) out.writeUTF(unit);
                out.writeUTF("");
                out.flush();
                f.getFD().sync();
            }
            syncTree(dir);
            syncDir(dir.getParentFile());
            progress.update(-2);
            Files.move(temp.toPath(),new File(dir,READY).toPath());
            syncDir(dir);
        } finally {
            if (!pending(c)) removeStage(dir);
        }
    }

    private static List<String> units() {
        var units=new ArrayList<>(DIRECTORIES);
        units.addAll(FILES); // Publish the primary database last.
        return units;
    }

    /** Only a completed, digest-checked stage can be replayed. Existing unrelated files are never replaced. */
    static String finish(Context c) throws IOException {
        File root=stage(c), ready=new File(root,READY);
        String report;
        List<String> names=new ArrayList<>();
        try (var in=new DataInputStream(new FileInputStream(ready))) {
            report=in.readUTF();
            for (String name;!(name=in.readUTF()).isEmpty();) {
                if (!units().contains(name) || names.contains(name)) throw invalid();
                names.add(name);
            }
            if (in.read()!=-1 || !names.contains(HandoffDatabase.TASKS)
                    || !HandoffDatabase.LIBRARY.equals(names.get(names.size()-1))) throw invalid();
        }
        for (String name : names) {
            File source=new File(root,name),destination=local(c,name);
            if (exists(source)==exists(destination) || Files.isSymbolicLink(source.toPath())
                    || Files.isSymbolicLink(destination.toPath())) throw occupied();
        }
        HandoffPreferences.install(c,new File(root,PREFS));
        AppLockManager.lockNow();
        for (String name : names) {
            File source=new File(root,name);
            File destination=local(c,name);
            if (exists(source)) {
                if (exists(destination)) throw occupied();
                mkdir(destination.getParentFile());
                Files.move(source.toPath(),destination.toPath());
                syncDir(destination.getParentFile());
                syncDir(source.getParentFile());
            } else if (!exists(destination) || Files.isSymbolicLink(destination.toPath())) {
                throw invalid();
            }
        }
        if (!c.getSharedPreferences(LibraryHandoff.PREFS,0).edit().putBoolean("imported",true)
                .putBoolean("verified",LibraryMaintenanceWorker.trashRetentionDays(c)==0)
                .putString("report",report).commit()) throw new IOException("迁入记录保存失败");
        Files.delete(ready.toPath());
        syncDir(root);
        removeStage(root);
        return report;
    }

    private static void mkdir(File dir) throws IOException {
        if (!(dir.isDirectory() || dir.mkdirs()) || Files.isSymbolicLink(dir.toPath())) throw invalid();
    }

    private static void syncTree(File dir) throws IOException {
        File[] children=dir.listFiles();
        if (children==null) throw invalid();
        for (File f:children) if (f.isDirectory()) syncTree(f);
        syncDir(dir);
    }

    private static void syncDir(File dir) throws IOException {
        if ("robolectric".equalsIgnoreCase(Build.FINGERPRINT)) return;
        try {
            if (!Files.isDirectory(dir.toPath(),LinkOption.NOFOLLOW_LINKS)) throw invalid();
            var fd=Os.open(dir.getPath(),OsConstants.O_RDONLY | OsConstants.O_NOFOLLOW,0);
            try { Os.fsync(fd); } finally { Os.close(fd); }
        } catch (android.system.ErrnoException error) {
            throw new IOException("迁入目录写入失败",error);
        }
    }

    private static void removeStage(File f) throws IOException {
        if (!exists(f)) return;
        if (Files.isDirectory(f.toPath(),LinkOption.NOFOLLOW_LINKS)) {
            File[] files=f.listFiles();
            if (files==null) throw invalid();
            for (File file : files) removeStage(file);
        }
        Files.delete(f.toPath());
    }

    private static IOException occupied() { return new IOException("正式版已有图库或文件，已拒绝覆盖"); }
    private static IOException invalid() { return new IOException("数据不完整或路径不符合迁移规则"); }

    private HandoffStore() {}
}
