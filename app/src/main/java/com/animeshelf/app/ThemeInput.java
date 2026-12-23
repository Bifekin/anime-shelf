package com.animeshelf.app;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.MediaStore;

import com.animeshelf.app.hidden.HiddenStorage;

import java.io.File;
import java.io.IOException;

/** Check identities known at import time only. Never persist a URI or request another grant. */
final class ThemeInput {
    private ThemeInput() {}

    static void check(Context context, Uri uri) throws IOException {
        if (uri == null) throw new IOException("请选择图片");
        if (!ThemeSpec.allowed(context)) throw restricted();
        File actual = null;
        String document = null;
        Uri media = uri;
        if ("file".equals(uri.getScheme()) && uri.getPath() != null) {
            actual = new File(uri.getPath()).getCanonicalFile();
            // Only app-owned temporary files. The external picker must return a content URI.
            if (!actual.toPath().startsWith(context.getCacheDir().getCanonicalFile().toPath())
                    && !actual.toPath().startsWith(context.getFilesDir().getCanonicalFile().toPath()))
                throw restricted();
        } else if ("content".equals(uri.getScheme()) && uri.getAuthority() != null) {
            if (uri.getAuthority().equals(context.getPackageName() + ".share")
                    || uri.getAuthority().equals(context.getPackageName() + ".vault")
                    || HiddenStorage.isHiddenLocation(new StorageAccess.Ref(uri, null))) throw restricted();
            try {
                document = DocumentsContract.getDocumentId(uri);
                if (document.startsWith("raw:")) actual = new File(document.substring(4));
                if ("com.android.externalstorage.documents".equals(uri.getAuthority())) actual = local(document);
                if ("com.android.providers.media.documents".equals(uri.getAuthority()) && document.startsWith("image:"))
                    media = Uri.withAppendedPath(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, document.substring(6));
            } catch (IllegalArgumentException notDocument) {
                // Ordinary content URIs don't have document IDs.
            }
            if (MediaStore.AUTHORITY.equals(media.getAuthority())) {
                File resolved = mediaPath(context, media);
                if (resolved != null) actual = resolved;
            }
        } else {
            throw new IOException("请从系统选图器选择图片");
        }

        if (HiddenStorage.isHiddenRelativePath(uri.getPath())
                || (actual != null && HiddenStorage.isHiddenPath(actual))) throw restricted();
        String tree = context.getSharedPreferences("vault", 0).getString("tree", "");
        if (!tree.isEmpty()) {
            Uri vault = Uri.parse(tree);
            if (DocumentsContract.isTreeUri(vault)) {
                String root = DocumentsContract.getTreeDocumentId(vault);
                if (vault.getAuthority().equals(uri.getAuthority())
                        && ((document != null && StorageAccess.containsDocument(root, document))
                        || (DocumentsContract.isTreeUri(uri)
                        && StorageAccess.containsDocument(root, DocumentsContract.getTreeDocumentId(uri)))))
                    throw restricted();
                if (actual != null && "com.android.externalstorage.documents".equals(vault.getAuthority())) {
                    File dir = local(root);
                    if (dir != null && actual.getCanonicalFile().toPath().startsWith(dir.getCanonicalFile().toPath()))
                        throw restricted();
                }
            }
        }

        SQLiteDatabase db = AppDatabase.get(context).getReadableDatabase();
        String[] uris = {uri.toString(), media.toString()};
        if (blocked(db, "uri IN (?,?)", uris)
                || (actual != null && blocked(db, "deleted IN(0,1) AND path=?",
                new String[]{actual.getCanonicalPath()}))) throw restricted();
        try (Cursor cursor = db.rawQuery("SELECT 1 FROM hidden_records WHERE orig_uri IN (?,?) LIMIT 1", uris)) {
            if (cursor.moveToFirst()) throw restricted();
        }
    }

    private static boolean blocked(SQLiteDatabase db, String where, String[] args) {
        try (Cursor cursor = db.rawQuery("SELECT 1 FROM media m WHERE " + where
                + " AND (hidden<>0 OR EXISTS(SELECT 1 FROM hidden_records WHERE media_id=m.id)) LIMIT 1", args)) {
            return cursor.moveToFirst();
        }
    }

    private static File local(String document) {
        int colon = document.indexOf(':');
        if (colon <= 0 || !document.substring(0, colon).matches("[A-Za-z0-9-]+")) return null;
        return new File(StoragePaths.root(document.substring(0, colon)), document.substring(colon + 1));
    }

    @SuppressWarnings("deprecation")
    private static File mediaPath(Context context, Uri uri) throws IOException {
        // This optional identity lookup never substitutes a file path for the granted stream.
        String[] columns = {MediaStore.MediaColumns.DATA, MediaStore.MediaColumns.RELATIVE_PATH};
        try (Cursor cursor = context.getContentResolver().query(uri, columns, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int path = cursor.getColumnIndex(columns[0]), parent = cursor.getColumnIndex(columns[1]);
                if (parent >= 0 && HiddenStorage.isHiddenRelativePath(cursor.getString(parent))) throw restricted();
                if (path >= 0 && !cursor.isNull(path)) return new File(cursor.getString(path));
            }
        } catch (IllegalArgumentException | SecurityException unsupported) {
            // A system picker can grant a readable stream without exposing a local path.
        }
        return null;
    }

    private static IOException restricted() {
        return new IOException("无法使用隐藏或保险箱内的图片，请选择普通图片");
    }
}
