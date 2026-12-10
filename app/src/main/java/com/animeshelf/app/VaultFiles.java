package com.animeshelf.app;

import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import java.io.*;
import java.util.*;

/** Immutable named documents. SAF access never substitutes an inferred filesystem path. */
interface VaultFiles {
    Set<String> names() throws Exception;
    InputStream read(String name) throws Exception;
    OutputStream create(String name) throws Exception;

    default VaultFiles thumbnailFolder(boolean create) throws Exception { return null; }
    default void discardThumbnail(String name) throws Exception {}

    static VaultFiles tree(Context context, Uri tree) throws IOException {
        if (tree == null || !DocumentsContract.isTreeUri(tree)
                || !"com.android.externalstorage.documents".equals(tree.getAuthority()))
            throw new IOException("请选择本机共享存储中的目录");
        String id = DocumentsContract.getTreeDocumentId(tree);
        int separator = id.indexOf(':');
        if (separator <= 0) throw new IOException("无法识别所选目录");
        String path = id.substring(separator + 1);
        for (String part : path.split("/", -1))
            if (part.isEmpty() || part.equals(".") || part.equals("..") || part.indexOf('\\') >= 0)
                throw new IOException("请选择共享存储中的子目录");
        if (path.equalsIgnoreCase("Android") || path.regionMatches(true, 0, "Android/", 0, 8))
            throw new IOException("保险箱必须位于应用专属目录之外");
        return new Saf(context.getContentResolver(), tree, id);
    }

    static void grant(Context context, Intent result, boolean writable) throws IOException {
        int mask = Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
        int flags = result.getFlags() & mask;
        if ((flags & Intent.FLAG_GRANT_READ_URI_PERMISSION) == 0 || writable && flags != mask)
            throw new IOException("所选位置没有授予所需的访问权限");
        context.getContentResolver().takePersistableUriPermission(result.getData(), flags);
    }

    final class Saf implements VaultFiles {
        final ContentResolver resolver;
        final Uri tree, root;
        private Map<String,Uri> entries;

        Saf(ContentResolver resolver, Uri tree, String id) {
            this.resolver = resolver;
            this.tree = tree;
            this.root = DocumentsContract.buildDocumentUriUsingTree(tree, id);
        }

        static final class Entry {
            final String name, mime;
            final Uri uri;
            final long modified;
            Entry(String name, String mime, Uri uri, long modified) {
                this.name = name; this.mime = mime; this.uri = uri; this.modified = modified;
            }
        }

        List<Entry> documents() throws Exception {
            List<Entry> result = new ArrayList<>();
            Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(root));
            try (Cursor cursor = resolver.query(children, new String[]{
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_LAST_MODIFIED},
                    null, null, null)) {
                if (cursor == null) throw new IOException("目录无法访问，请重新授权");
                while (cursor.moveToNext()) result.add(new Entry(cursor.getString(0), cursor.getString(2),
                        DocumentsContract.buildDocumentUriUsingTree(tree, cursor.getString(1)), cursor.getLong(3)));
            }
            return result;
        }

        Saf child(Entry entry) { return new Saf(resolver, tree, DocumentsContract.getDocumentId(entry.uri)); }

        synchronized Saf directory(String name) throws Exception {
            Saf child=findDirectory(name);
            if(child!=null)return child;
            return createDirectory(name);
        }

        private Saf findDirectory(String name) throws Exception {
            VaultRepository.validateName(name);
            for (Entry entry : documents()) if (name.equalsIgnoreCase(entry.name)) {
                if (!name.equals(entry.name) || !DocumentsContract.Document.MIME_TYPE_DIR.equals(entry.mime))
                    throw new IOException("目标目录名称冲突");
                return child(entry);
            }
            return null;
        }

        private Saf createDirectory(String name) throws Exception {
            Uri uri = DocumentsContract.createDocument(resolver, root, DocumentsContract.Document.MIME_TYPE_DIR, name);
            if (uri == null) throw new IOException("无法创建目标目录");
            requireName(uri, name);
            entries = null;
            return new Saf(resolver, tree, DocumentsContract.getDocumentId(uri));
        }

        @Override public synchronized VaultFiles thumbnailFolder(boolean create) throws Exception {
            return create?directory(".thumbs"):findDirectory(".thumbs");
        }

        @Override public synchronized void discardThumbnail(String name) throws Exception {
            if(entries==null)names();
            Uri uri=entries.get(name);
            if(uri!=null && DocumentsContract.deleteDocument(resolver,uri))entries.remove(name);
        }

        @Override public synchronized Set<String> names() throws Exception {
            Map<String,Uri> result = new LinkedHashMap<>();
            for (Entry entry : documents()) if (result.put(entry.name, entry.uri) != null)
                throw new IOException("存储提供者返回重复的文件名");
            entries = result;
            return new LinkedHashSet<>(result.keySet());
        }

        @Override public InputStream read(String name) throws Exception {
            Uri uri;
            synchronized(this) {
                if(entries==null)names();
                uri=entries.get(name);
            }
            if (uri == null) throw new FileNotFoundException("保险箱组件缺失");
            InputStream in = resolver.openInputStream(uri);
            if (in == null) throw new IOException("无法读取保险箱组件");
            return in;
        }

        @Override public OutputStream create(String name) throws Exception {
            Uri uri=createDocument(name);
            OutputStream out = resolver.openOutputStream(uri, "w");
            if (out == null) throw new IOException("无法写入保险箱文件");
            return out;
        }

        synchronized Uri createDocument(String name) throws Exception {
            if (entries == null) names();
            if (entries.containsKey(name)) throw new IOException("保险箱组件已存在，未覆盖");
            Uri uri = DocumentsContract.createDocument(resolver, root, "application/octet-stream", name);
            if (uri == null) throw new IOException("无法创建保险箱文件");
            try { requireName(uri,name); }
            catch(Exception failure){
                try { DocumentsContract.deleteDocument(resolver,uri); }
                catch(Exception cleanup){ failure.addSuppressed(cleanup); }
                throw failure;
            }
            entries.put(name, uri);
            return uri;
        }

            synchronized void discardCreated(Uri uri,String name) throws Exception {
            if(entries==null)names();
            if(uri.equals(entries.get(name))&&DocumentsContract.deleteDocument(resolver,uri))entries.remove(name);
        }

        private void requireName(Uri uri, String name) throws Exception {
            try (Cursor cursor = resolver.query(uri, new String[]{DocumentsContract.Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
                if (cursor == null || !cursor.moveToFirst() || !name.equals(cursor.getString(0)))
                    throw new IOException("存储提供者未保留请求的文件名");
            }
        }
    }

    final class Directory implements VaultFiles {
        private final File directory;
        Directory(File directory) { this.directory = directory; }
        @Override public VaultFiles thumbnailFolder(boolean create) throws IOException {
            java.nio.file.Path path=directory.toPath().resolve(".thumbs");
            if(create)java.nio.file.Files.createDirectories(path);
            if(java.nio.file.Files.isDirectory(path,java.nio.file.LinkOption.NOFOLLOW_LINKS))return new Directory(path.toFile());
            return null;
        }
        @Override public void discardThumbnail(String name) throws IOException {
            java.nio.file.Files.deleteIfExists(directory.toPath().resolve(name));
        }
        @Override public Set<String> names() throws IOException {
            String[] list = directory.list();
            if (list == null) throw new IOException("目录不可读取");
            return new LinkedHashSet<>(Arrays.asList(list));
        }
        @Override public InputStream read(String name) throws IOException {
            return new FileInputStream(new File(directory, name));
        }
        @Override public OutputStream create(String name) throws IOException {
            File file = new File(directory, name);
            if (!file.createNewFile()) throw new IOException("保险箱组件已存在");
            return new FileOutputStream(file) {
                @Override public void close() throws IOException {
                    try { getFD().sync(); } finally { super.close(); }
                }
            };
        }
    }
}
