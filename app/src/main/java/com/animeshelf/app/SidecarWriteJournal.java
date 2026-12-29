package com.animeshelf.app;

import org.json.JSONObject;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Arrays;
import java.util.Base64;

/** A single sidecar owns its evidence. An unfamiliar version is never a failed write by default. */
final class SidecarWriteJournal {
    private static final int MAX_BYTES = 16 * 1024 * 1024;
    private final File meta, backup, payload;
    private final JSONObject record;

    private SidecarWriteJournal(File meta, JSONObject record) {
        this.meta = meta;
        this.record = record;
        String stem = meta.getName().substring(0, meta.getName().length() - 5);
        backup = new File(meta.getParentFile(), stem + ".bak");
        payload = new File(meta.getParentFile(), stem + ".payload");
    }

    static SidecarWriteJournal open(File meta) throws Exception {
        byte[] json = StorageAccess.bytes(new FileInputStream(meta), 1024 * 1024);
        return new SidecarWriteJournal(meta, new JSONObject(new String(json, StandardCharsets.UTF_8)));
    }

    static SidecarWriteJournal prepare(File meta, StorageAccess.Ref target, byte[] prior, byte[] planned) throws Exception {
        return prepare(meta,target,prior,planned,null);
    }

    static SidecarWriteJournal prepare(File meta, StorageAccess.Ref target, byte[] prior, byte[] planned,
                                       String transfer) throws Exception {
        if (planned.length > MAX_BYTES) throw new IOException("XMP 数据文件过大");
        if (meta.exists()) throw new IOException("上次保存尚未恢复，请先重试保存队列");
        JSONObject j = new JSONObject().put("target", target.token()).put("identity", identity(target))
                .put("hadOriginal", prior != null).put("expected", StorageAccess.hash(planned));
        if (transfer != null) j.put("transfer",transfer);
        SidecarWriteJournal intent = new SidecarWriteJournal(meta, j);
        if (prior != null) {
            j.put("original", StorageAccess.hash(prior));
            persist(intent.backup, prior);
        }
        // Keep the ordinary journal small and avoid a second large base64 string on the heap.
        if (planned.length <= 64 * 1024) j.put("plan", Base64.getEncoder().encodeToString(planned));
        else persist(intent.payload, planned);
        persist(meta, j.toString().getBytes(StandardCharsets.UTF_8));
        return intent;
    }

    private static void persist(File file, byte[] bytes) throws IOException {
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(bytes);
            out.getFD().sync();
        }
    }

    private static String identity(StorageAccess.Ref ref) throws IOException {
        if (ref.file == null) return ref.token();
        BasicFileAttributes attrs = Files.readAttributes(ref.file.toPath(), BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!attrs.isRegularFile()) throw new IOException("XMP 目标不是普通文件");
        Object key = attrs.fileKey();
        if (key != null) return "key:" + key;
        // Some providers (including the Windows test host) expose only the birth time.
        return attrs.creationTime().toMillis() > 0 ? "created:" + attrs.creationTime() : "";
    }

    String expected() throws Exception { return record.getString("expected"); }

    void requireOriginal(StorageAccess access, StorageAccess.Ref target, byte[] original) throws Exception {
        if (!record.getString("identity").equals(identity(target)) ||
                !Arrays.equals(original, access.read(target, MAX_BYTES))) {
            throw new SidecarManager.Conflict("保存前外部 XMP 又有改变，请比较后重试");
        }
    }

    void finish() throws IOException {
        if (!meta.delete()) throw new IOException("无法提交保存记录");
        if (backup.exists()) backup.delete();
        if (!record.has("plan") && payload.exists()) payload.delete();
    }

    private static boolean prefix(byte[] fragment, byte[] full) {
        if (full == null || fragment.length >= full.length) return false;
        for (int i = 0; i < fragment.length; i++) if (fragment[i] != full[i]) return false;
        return true;
    }

    private static boolean completePacket(byte[] bytes) {
        try { XmpCodec.read(bytes); return true; }
        catch (Exception invalid) { return false; }
    }

    boolean transferOwned() { return record.has("transfer"); }

    void recover(StorageAccess access) throws Exception {
        if (transferOwned()) throw new IOException("此共享 XMP 由文件任务保护，请先恢复文件任务");
        recover(access,false);
    }

    // A verified write is provisional until the owning file transaction commits.
    void settleTransfer(StorageAccess access,String transfer,String token,boolean committed) throws Exception {
        if (!transfer.equals(record.optString("transfer")) || !token.equals(record.getString("target"))
                || !record.getBoolean("hadOriginal")) throw unknown();
        StorageAccess.Ref target=access.fromToken(token);
        String key=record.optString("identity","");
        if (key.isEmpty() || !key.equals(identity(target))) throw unknown();
        if (committed) {
            if (!expected().equals(StorageAccess.hash(access.read(target,MAX_BYTES)))) throw unknown();
            finish();
        } else recover(access,true);
    }

    private void recover(StorageAccess access, boolean rollback) throws Exception {
        StorageAccess.Ref target = access.fromToken(record.getString("target"));
        boolean hadOriginal = record.getBoolean("hadOriginal");
        if (!hadOriginal && target.file != null && Files.notExists(target.file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            finish();
            return;
        }
        byte[] actual = access.read(target, MAX_BYTES);
        String observed = StorageAccess.hash(actual);
        boolean plannedVersion=expected().equals(observed);
        if ((!rollback && plannedVersion) || (hadOriginal && observed.equals(record.optString("original")))) {
            finish(); // The write completed, or the original was never changed.
            return;
        }

        // Old/invalid evidence, a changed identity or a complete third-party packet cannot authorize mutation.
        String identity = record.optString("identity", "");
        if (identity.isEmpty() || !identity.equals(identity(target)))
            throw new IOException("无法确认写入目标仍是原文件。已保留 XMP 和恢复记录");
        if (!plannedVersion && completePacket(actual)) throw unknown();
        byte[] planned = record.has("plan") ? Base64.getDecoder().decode(record.getString("plan"))
                : StorageAccess.bytes(new FileInputStream(payload), MAX_BYTES);
        if (!expected().equals(StorageAccess.hash(planned))) throw unknown();
        byte[] prior = null;
        if (hadOriginal) {
            prior = StorageAccess.bytes(new FileInputStream(backup), MAX_BYTES);
            if (!StorageAccess.hash(prior).equals(record.optString("original"))) throw unknown();
        }
        if (!plannedVersion && !prefix(actual, planned) && !prefix(actual, prior)) throw unknown();

        // A provider can fail a second time during rollback. Retain both pieces of evidence until verified.
        requireOriginal(access, target, actual);
        if (hadOriginal) {
            access.write(target, prior);
            if (!Arrays.equals(prior, access.read(target, MAX_BYTES))) throw unknown();
        } else {
            access.delete(target);
        }
        finish();
    }

    private static IOException unknown() {
        return new IOException("无法确认 XMP 为本次未完成的写入。已保留现有文件与恢复记录，请核对后重试");
    }
}
