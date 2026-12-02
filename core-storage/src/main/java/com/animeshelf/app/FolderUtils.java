package com.animeshelf.app;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class FolderUtils {

    private static final String[] ROOTS = {
            "DCIM", "Pictures", "Download", "Downloads", "Movies", "Music", "Documents",
            "Pictures/WeiXin", "Pictures/WeChat"
    };

    private FolderUtils() {}

    public static String normalize(String relativePath) {
        if (relativePath == null) return "未分类";
        String p = relativePath.replace('\\', '/').trim();
        while (p.startsWith("/")) p = p.substring(1);
        while (p.endsWith("/")) p = p.substring(0, p.length() - 1);
        if (p.isEmpty()) return "未分类";
        String[] parts = p.split("/");
        List<String> keep = new ArrayList<>();
        for (String part : parts) {
            if (part.isEmpty()) continue;
            keep.add(part);
        }
        if (keep.isEmpty()) return "未分类";
        return String.join("/", keep);
    }

    private static boolean isRoot(String s) {
        String x = s.toLowerCase(Locale.ROOT);
        return x.equals("dcim") || x.equals("pictures") || x.equals("download")
                || x.equals("downloads") || x.equals("movies") || x.equals("music")
                || x.equals("documents");
    }

    public static String name(String path) {
        if (path == null || path.isEmpty()) return "未分类";
        int i = path.lastIndexOf('/');
        return i >= 0 ? path.substring(i + 1) : path;
    }

    public static String parent(String path) {
        if (path == null) return null;
        int i = path.lastIndexOf('/');
        return i > 0 ? path.substring(0, i) : null;
    }
}
