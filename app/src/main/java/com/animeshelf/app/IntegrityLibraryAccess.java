package com.animeshelf.app;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.OperationCanceledException;
import android.provider.DocumentsContract;
import android.provider.MediaStore;

import java.io.File;
import java.util.*;

/**
 * Permission filter for a bounded page. No media file, stream or directory is opened here.
 * In particular a selected-photos grant is a set, not just a permission bit. Each request
 * checks that set again, including for already displayed results and file picker rows.
 */
final class IntegrityLibraryAccess {
    private final Context context;
    private final boolean all, images, videos, selected;
    private final String privateRoot;
    private Set<Uri> roots;
    private Map<Uri, Map<String, List<Long>>> limited;

    IntegrityLibraryAccess(Context context) {
        this.context = context;
        String path = context.getApplicationInfo().dataDir.replace(File.separatorChar, '/');
        privateRoot = (path.startsWith("/") ? "" : "/") + path + "/";
        all = StorageAccess.allFilesAccess();
        images = all || allowed(Build.VERSION.SDK_INT >= 33
                ? Manifest.permission.READ_MEDIA_IMAGES : Manifest.permission.READ_EXTERNAL_STORAGE);
        videos = all || (Build.VERSION.SDK_INT < 33 ? images : allowed(Manifest.permission.READ_MEDIA_VIDEO));
        selected = (!images || !videos) && Build.VERSION.SDK_INT >= 34
                && allowed(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED);
    }

    private boolean allowed(String permission) {
        return context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    // True includes deferred candidates. filter() must run before exposing anything.
    boolean accept(long id, String value, boolean video) {
        if (value == null || value.isEmpty()) return false;
        boolean full = video ? videos : images;
        if (full && canonical(value, video)) return true;
        try {
            Uri uri = Uri.parse(value);
            if (uri.getQuery() != null || uri.getFragment() != null) return false;
            if ("file".equals(uri.getScheme())) {
                String path = uri.getPath();
                if (uri.getAuthority() != null && !uri.getAuthority().isEmpty()
                        || path == null || !path.startsWith("/") || path.contains("/../") || path.endsWith("/.."))
                    return false;
                return path.startsWith(privateRoot) || all || Build.VERSION.SDK_INT < 30 && full;
            }
            if (!"content".equals(uri.getScheme())) return false;
            if (!MediaStore.AUTHORITY.equals(uri.getAuthority())) return tree(uri);
            var parts = uri.getPathSegments();
            if (parts.size() != 4 || !(video ? "video" : "images").equals(parts.get(1))
                    || !"media".equals(parts.get(2))) return false;
            long provider = Long.parseLong(parts.get(3));
            if (provider <= 0 || !Long.toString(provider).equals(parts.get(3))) return false;
            if (full) return true;
            if (!selected) return false;
            Uri collection = video ? MediaStore.Video.Media.getContentUri(parts.get(0))
                    : MediaStore.Images.Media.getContentUri(parts.get(0));
            if (limited == null) limited = new HashMap<>();
            limited.computeIfAbsent(collection, key -> new HashMap<>())
                    .computeIfAbsent(parts.get(3), key -> new ArrayList<>()).add(id);
            return true;
        } catch (IllegalArgumentException | SecurityException unavailable) {
            return false;
        }
    }

    private static boolean canonical(String value, boolean video) {
        String primary = video ? "content://media/external_primary/video/media/"
                : "content://media/external_primary/images/media/";
        String external = video ? "content://media/external/video/media/"
                : "content://media/external/images/media/";
        int at = value.startsWith(primary) ? primary.length() : value.startsWith(external) ? external.length() : -1;
        if (at < 0 || at == value.length() || value.length() - at > 18 || value.charAt(at) == '0') return false;
        for (int i = at; i < value.length(); i++)
            if (value.charAt(i) < '0' || value.charAt(i) > '9') return false;
        return true;
    }

    private boolean tree(Uri uri) {
        if (roots == null) roots = new HashSet<>(new StorageAccess(context).roots());
        if (roots.contains(uri)) return true;
        if (!DocumentsContract.isTreeUri(uri)) return false;
        String root = DocumentsContract.getTreeDocumentId(uri);
        Uri tree = DocumentsContract.buildTreeDocumentUri(uri.getAuthority(), root);
        String document = DocumentsContract.getDocumentId(uri);
        return (roots.contains(tree) || all && "com.android.externalstorage.documents".equals(uri.getAuthority()))
                && StorageAccess.containsDocument(root, document)
                && !document.contains("/../") && !document.endsWith("/..")
                && uri.equals(DocumentsContract.buildDocumentUriUsingTree(tree, document));
    }

    boolean hasDeferredChecks() { return limited != null && !limited.isEmpty(); }

    void filter(Map<Long, ?> rows, CancellationSignal signal) {
        if (limited == null) return;
        limited.forEach((collection, requested) -> {
            String[] ids = requested.keySet().toArray(new String[0]);
            Set<Long> verified = new HashSet<>();
            boolean complete = false;
            try (var cursor = context.getContentResolver().query(collection, new String[]{"_id"},
                    "_id IN (" + BulkMetadataEdit.marks(ids.length) + ")", ids, null, signal)) {
                if (cursor != null) {
                    while (cursor.moveToNext()) {
                        signal.throwIfCanceled();
                        List<Long> local = requested.get(cursor.getString(0));
                        if (local != null) verified.addAll(local);
                    }
                    complete = true;
                }
            } catch (OperationCanceledException cancelled) {
                throw cancelled;
            } catch (RuntimeException failure) {
                complete = false;
            }
            for (var group : requested.values()) for (long local : group) {
                if (!complete || !verified.contains(local)) rows.remove(local);
            }
        });
        limited.clear();
    }
}
