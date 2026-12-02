package com.animeshelf.app;

import java.io.*;
import java.security.MessageDigest;
import java.util.*;
import com.animeshelf.app.security.VaultCrypto;
import org.json.JSONObject;

final class VaultExport {
    static final class Session {
        private final VaultRepository vault;
        private final VaultFiles.Saf root;
        private final Map<String, VaultFiles.Saf> directories = new HashMap<>();
        private final Map<String, Set<String>> dirNames = new HashMap<>();

        Session(VaultRepository vault, VaultFiles.Saf root) throws Exception {
            this.vault = vault;
            this.root = root;
            if (vault.files instanceof VaultFiles.Saf) {
                String destination = android.provider.DocumentsContract.getDocumentId(root.root);
                String storage = android.provider.DocumentsContract.getDocumentId(((VaultFiles.Saf) vault.files).root);
                if (destination.equalsIgnoreCase(storage)
                        || destination.regionMatches(true, 0, storage + "/", 0, storage.length() + 1))
                    throw new IOException("请选择保险箱之外的导出目录");
            }
            Set<String> rootNames = new LinkedHashSet<>(root.names());
            if (rootNames.contains(VaultRepository.HEADER)) throw new IOException("不能把明文导出到保险箱目录");
            directories.put("", root);
            dirNames.put("", rootNames);
        }

        private VaultFiles.Saf resolveDirectory(String path) throws Exception {
            VaultFiles.Saf cached = directories.get(path);
            if (cached != null) return cached;
            VaultFiles.Saf current = root;
            StringBuilder prefix = new StringBuilder();
            for (String segment : path.split("/")) {
                if (prefix.length() > 0) prefix.append('/');
                prefix.append(segment);
                String key = prefix.toString();
                VaultFiles.Saf next = directories.get(key);
                if (next == null) {
                    next = current.directory(segment);
                    Set<String> nextNames = new LinkedHashSet<>(next.names());
                    if (nextNames.contains(VaultRepository.HEADER)) throw new IOException("目标包含保险箱目录");
                    directories.put(key, next);
                    dirNames.put(key, nextNames);
                }
                current = next;
            }
            return current;
        }

        String write(JSONObject asset) throws Exception {
            String id = asset.getString("id");
            JSONObject primary = asset.getJSONObject("primary"), xmp = asset.optJSONObject("xmp");
            // Authenticate the complete pair before creating any public documents.
            vault.readObject(id, "primary", primary, null);
            if (xmp != null) vault.readObject(id, "xmp", xmp, null);
            String path = asset.getString("directory");
            VaultFiles.Saf target = resolveDirectory(path);
            Set<String> names = dirNames.get(path);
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
                names.add(imageName);
                if (xmp != null) {
                    writeComponent(vault, target, id, "xmp", xmp, sidecarName);
                    names.add(sidecarName);
                }
            } catch (Exception error) {
                names.add(imageName);
                if (xmp != null) names.add(sidecarName);
                throw new IOException("导出未全部完成，请核对目标目录中的 " + imageName
                        + (xmp == null ? "" : " 和 " + sidecarName) + "。保险箱正本已保留。", error);
            }
            return (path.isEmpty() ? "" : path + "/") + imageName;
        }
    }

    static Session session(VaultRepository vault, VaultFiles.Saf root) throws Exception {
        return new Session(vault, root);
    }

    static String write(VaultRepository vault, JSONObject asset, VaultFiles.Saf root) throws Exception {
        return new Session(vault, root).write(asset);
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
