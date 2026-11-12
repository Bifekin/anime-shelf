package com.animeshelf.app;

import android.net.Uri;
import android.provider.DocumentsContract;
import java.io.*;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.*;
import java.util.zip.*;

/** ZIP framing around one fully authenticated vault snapshot. ZIP entries remain encrypted. */
final class VaultArchive implements AutoCloseable {
    private static final int ENTRY_LIMIT = 50000;
    private static final String FOOTER = "vaultpack.footer";
    private final File temporary;
    private final VaultFiles unpacked;
    final VaultRepository vault;

    private VaultArchive(File temporary, VaultFiles unpacked, VaultRepository vault) {
        this.temporary = temporary; this.unpacked = unpacked; this.vault = vault;
    }

    static String backupTo(File cache,VaultRepository vault,VaultFiles.Saf directory,String basename)throws Exception{
        if(vault.files instanceof VaultFiles.Saf){
            String source=DocumentsContract.getDocumentId(((VaultFiles.Saf)vault.files).root).toLowerCase(Locale.ROOT);
            String target=DocumentsContract.getDocumentId(directory.root).toLowerCase(Locale.ROOT);
            if(StorageAccess.containsDocument(source,target))
                throw new IOException("请选择保险箱之外的备份文件夹");
        }
        Set<String> occupied=new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        occupied.addAll(directory.names());
        if(occupied.contains(VaultRepository.HEADER))throw new IOException("请选择保险箱之外的备份文件夹");
        String name=basename+".vaultpack";
        for(int suffix=1;occupied.contains(name);suffix++)name=basename+" ("+suffix+").vaultpack";
        Uri target=directory.createDocument(name);
        try{
            try(OutputStream out=directory.resolver.openOutputStream(target,"w")){
                if(out==null)throw new IOException("备份文件无法写入");
                write(vault,out);
            }
            try(InputStream in=directory.resolver.openInputStream(target)){
                if(in==null)throw new IOException("备份无法读回");
                verify(cache,in,vault);
            }
            return name;
        }catch(Exception failure){
            try {
                if(!DocumentsContract.deleteDocument(directory.resolver,target))throw new IOException("无法清理未完成的备份");
            }catch(Exception cleanup){
                failure.addSuppressed(cleanup);
                throw new IOException("备份未完成，且无法清理 "+name+"。请在目标文件夹核对。",failure);
            }
            throw failure;
        }
    }

    static void write(VaultRepository vault, OutputStream target) throws Exception {
        synchronized (vault) {
            Set<String> names = vault.snapshotFiles();
            try (ZipOutputStream zip = new ZipOutputStream(target)) {
                zip.setLevel(Deflater.NO_COMPRESSION);
                for (String name : names) {
                    ZipEntry entry = new ZipEntry(name);
                    entry.setTime(315532800000L);
                    zip.putNextEntry(entry);
                    try (InputStream in = vault.files.read(name)) { transfer(in, zip, Long.MAX_VALUE); }
                    zip.closeEntry();
                }
                ZipEntry footer = new ZipEntry(FOOTER);
                footer.setTime(315532800000L);
                zip.putNextEntry(footer);
                zip.write(vault.archiveProof(names));
                zip.closeEntry();
            }
        }
    }

    static VaultArchive read(File cache, InputStream source, char[] credential, boolean code) throws Exception {
        return read(cache, source, files -> VaultRepository.open(files, credential, code));
    }

    static void verify(File cache, InputStream source, VaultRepository original) throws Exception {
        try (VaultArchive checked = read(cache, source, original::reopenCopy)) {
            if (!original.snapshotFiles().equals(checked.vault.snapshotFiles()))
                throw new IOException("备份与当前索引不一致");
        }
    }

    private interface Opener { VaultRepository open(VaultFiles files) throws Exception; }

    private static VaultArchive read(File cache, InputStream source, Opener opener) throws Exception {
        File stage = Files.createTempDirectory(cache.toPath(), "vaultpack-").toFile();
        VaultFiles files = new VaultFiles.Directory(stage);
        VaultRepository vault = null;
        try {
            Set<String> names = new LinkedHashSet<>();
            byte[] footer = null;
            // Only ciphertext enters the temporary directory. Bound expansion to available space.
            long remaining = stage.getUsableSpace();
            try (ZipInputStream zip = new ZipInputStream(source)) {
                for (ZipEntry entry; (entry = zip.getNextEntry()) != null; ) {
                    String name = entry.getName();
                    if (footer != null) throw new IOException("归档完成标记后存在额外内容");
                    if (FOOTER.equals(name) && !entry.isDirectory()) {
                        footer = new byte[32];
                        new DataInputStream(zip).readFully(footer);
                        if (zip.read() != -1) throw new IOException("归档完成标记无效");
                        zip.closeEntry();
                        continue;
                    }
                    if (!VaultRepository.archiveName(name) || entry.isDirectory() || !names.add(name) || names.size() > ENTRY_LIMIT)
                        throw new IOException("归档包含无效或重复的组件");
                    long limit = name.equals(VaultRepository.HEADER) ? 8192 : name.startsWith("m-")
                            ? VaultRepository.INDEX_LIMIT : name.startsWith("c-") ? 256 : remaining;
                    try (OutputStream out = files.create(name)) {
                        remaining -= transfer(zip, out, Math.min(remaining, limit));
                    }
                    zip.closeEntry();
                }
            }
            vault = opener.open(files);
            if (footer == null || vault.fallback() || !vault.snapshotFiles().equals(names)
                    || !MessageDigest.isEqual(footer, vault.archiveProof(names)))
                throw new IOException("归档与已认证的对象清单不匹配");
            return new VaultArchive(stage, files, vault);
        } catch (Exception failure) {
            if (vault != null) vault.close();
            clear(stage);
            throw failure;
        }
    }

    void restore(VaultFiles target, char[] credential, boolean code) throws Exception {
        if (!target.names().isEmpty()) throw new IOException("恢复只接受专用空目录");
        for (String name : vault.snapshotFiles()) {
            try (InputStream in = unpacked.read(name); OutputStream out = target.create(name)) {
                transfer(in, out, Long.MAX_VALUE);
            }
            try (InputStream source = unpacked.read(name); InputStream copied = target.read(name)) {
                if (!MessageDigest.isEqual(digest(source), digest(copied))) throw new IOException("恢复读回校验失败");
            }
        }
        try (VaultRepository recovered = VaultRepository.open(target, credential, code)) { recovered.snapshotFiles(); }
    }

    static long transfer(InputStream in, OutputStream out, long limit) throws IOException {
        byte[] buffer = new byte[64 * 1024];
        long count = 0;
        for (int size; (size = in.read(buffer)) != -1; ) {
            if (size > limit - count) throw new IOException("归档超出大小限制或剩余空间不足");
            out.write(buffer, 0, size);
            count += size;
        }
        return count;
    }

    static byte[] digest(InputStream in) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] buffer = new byte[64 * 1024];
        for (int count; (count = in.read(buffer)) != -1; ) digest.update(buffer, 0, count);
        return digest.digest();
    }

    private static void clear(File stage) {
        File[] files = stage.listFiles();
        if (files != null) for (File file : files) file.delete();
        stage.delete();
    }

    @Override public void close() { vault.close(); clear(temporary); }
}
