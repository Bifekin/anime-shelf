package com.animeshelf.app;

import java.io.*;
import java.security.MessageDigest;
import java.util.*;
import org.json.JSONObject;

final class VaultExport {
    static String write(VaultRepository vault, JSONObject asset, VaultFiles.Saf root) throws Exception {
        if (vault.files instanceof VaultFiles.Saf) {
            String destination = android.provider.DocumentsContract.getDocumentId(root.root);
            String storage = android.provider.DocumentsContract.getDocumentId(((VaultFiles.Saf)vault.files).root);
            if (destination.equalsIgnoreCase(storage) || destination.regionMatches(true, 0, storage + "/", 0, storage.length() + 1))
                throw new IOException("请选择保险箱之外的导出目录");
        }
        if (root.names().contains(VaultRepository.HEADER)) throw new IOException("不能把明文导出到保险箱目录");
        String id = asset.getString("id");
        JSONObject primary = asset.getJSONObject("primary"), xmp = asset.optJSONObject("xmp");
        // Authenticate the complete pair before creating any public documents.
        vault.readObject(id, "primary", primary, null);
        if (xmp != null) vault.readObject(id, "xmp", xmp, null);
        VaultFiles.Saf target = root;
        String path = asset.getString("directory");
        if (!path.isEmpty()) for (String segment : path.split("/")) {
            target = target.directory(segment);
            if (target.names().contains(VaultRepository.HEADER)) throw new IOException("目标包含保险箱目录");
        }
        Set<String> names = target.names();
        String name = asset.getString("name");
        String base = SidecarManager.baseName(name), extension = name.substring(base.length());
        String xmpName = xmp == null ? "" : xmp.getString("name");
        String xmpExtension = xmp == null ? "" : xmpName.substring(xmpName.lastIndexOf('.'));
        String stem = base;
        for (int suffix = 1; occupied(names, stem, extension, xmpExtension); suffix++) {
            if (suffix > 10000) throw new IOException("目标目录存在过多重名文件");
            stem = base + " (" + suffix + ")";
        }
        String imageName = stem + extension, sidecarName = stem + xmpExtension;
        VaultRepository.validateName(imageName);
        if (xmp != null) VaultRepository.validateName(sidecarName);
        try {
            writeComponent(vault, target, id, "primary", primary, imageName);
            if (xmp != null) writeComponent(vault, target, id, "xmp", xmp, sidecarName);
        } catch (Exception error) {
            throw new IOException("导出未全部完成，请核对目标目录中的 " + imageName
                    + (xmp == null ? "" : " 和 " + sidecarName) + "。保险箱正本已保留。", error);
        }
        return (path.isEmpty() ? "" : path + "/") + imageName;
    }

    private static boolean occupied(Set<String> names, String stem, String extension, String xmpExtension) {
        for (String name : names) if (name.equalsIgnoreCase(stem + extension)
                || name.equalsIgnoreCase(stem + ".xmp")
                || !xmpExtension.isEmpty() && SidecarManager.baseName(name).equalsIgnoreCase(stem)) return true;
        return false;
    }

    private static void writeComponent(VaultRepository vault, VaultFiles target, String id, String role,
                                       JSONObject ref, String name) throws Exception {
        try (OutputStream out = target.create(name)) { vault.readObject(id, role, ref, out); }
        try (InputStream in = target.read(name)) {
            if (!MessageDigest.isEqual(VaultArchive.digest(in), VaultCrypto.decode(ref.getString("sha"), 32)))
                throw new IOException("导出文件读回校验失败");
        }
    }

    private VaultExport() {}
}
