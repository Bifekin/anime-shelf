package com.animeshelf.app;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.webkit.MimeTypeMap;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.*;

/** Some old entries contain only a private file URI. Never copy the entire files directory. */
final class HandoffMedia {
    static final String UNIT="files/migrated-media";
    private static final Set<String> RESERVED=Set.of("crashes","sidecar-journal","migration-backups",
            "assist-review-drafts","model-selections","image-edit-staging","vault",".animeshelf-trash");
    private static final Set<String> EXTRA=Set.of("jpg","jpeg","png","gif","mp4","mov","3gp","bmp","webm","avif","heif","heic","webp","mkv","m4v","jxl","apng","dng","avifs");

    static final class Item {
        final long id;
        final String uri,relative;
        Item(long id,String uri,String relative) {this.id=id;this.uri=uri;this.relative=relative;}
    }

    interface FileConsumer { void accept(File file,String relative) throws IOException; }

    static boolean media(String name) {
        String ext=NaturalNames.extension(name);
        String type=MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
        return EXTRA.contains(ext) || type!=null && (type.startsWith("image/") || type.startsWith("video/"));
    }

    static List<Item> entries(SQLiteDatabase db, File files) throws IOException {
        List<Item> result=new ArrayList<>();
        String probe=Uri.fromFile(new File(files,"x")).toString();
        String prefix=probe.substring(0,probe.length()-1);
        try (Cursor rows=db.rawQuery("SELECT id,uri,name,path FROM media WHERE hidden=0 AND deleted=0 "
                +"AND substr(uri,1,?)=?",new String[]{String.valueOf(prefix.length()),prefix})) {
            while (rows.moveToNext()) {
                String uri=rows.getString(1),name=rows.getString(2),path=rows.getString(3);
                String relative=Uri.decode(uri.substring(prefix.length())).replace(File.separatorChar,'/');
                File old=new File(files,relative);
                if (!Uri.fromFile(old).toString().equals(uri) || !old.getName().equals(name)
                        || path!=null && !path.isEmpty() && !old.getAbsolutePath().equals(path)
                        || !media(name) || !HandoffStore.permitted(UNIT+"/"+relative)
                        || RESERVED.contains(relative.split("/",2)[0])) throw invalid();
                result.add(new Item(rows.getLong(0),uri,relative));
            }
        }
        return result;
    }

    static void send(SQLiteDatabase db, File files, FileConsumer copy) throws IOException {
        Map<File,Set<String>> sidecars=new HashMap<>();
        for (Item item : entries(db,files)) {
            File image=new File(files,item.relative);
            File dir=image.getParentFile();
            if (!image.getCanonicalFile().equals(new File(files.getCanonicalFile(),item.relative))
                    || Files.isSymbolicLink(image.toPath())) throw invalid();
            copy.accept(image,UNIT+"/"+item.relative);
            var names=sidecars.computeIfAbsent(dir,d -> new HashSet<>());
            names.add((SidecarManager.baseName(image.getName())+".xmp").toLowerCase(Locale.ROOT));
            names.add((image.getName()+".xmp").toLowerCase(Locale.ROOT));
        }
        for (var group : sidecars.entrySet()) {
            File[] filesInDir=group.getKey().listFiles((dir,name)->group.getValue().contains(name.toLowerCase(Locale.ROOT)));
            if (filesInDir==null) throw invalid();
            for (File xmp : filesInDir) {
                String relative=files.toPath().relativize(xmp.toPath()).toString().replace(File.separatorChar,'/');
                copy.accept(xmp,UNIT+"/"+relative);
            }
        }
    }

    static void relocate(SQLiteDatabase db,long id,String oldUri,File next) {
        String uri=Uri.fromFile(next).toString();
        String volume=LibrarySchema.volumeForPath(next.getPath());
        String rel=StoragePaths.relativeDirectory(volume,next.getParentFile());
        db.execSQL("UPDATE media SET uri=?,path=?,volume=?,relative_path=?,document_parent=NULL,"
                        +"folder_key=?,sidecar_key=? WHERE id=? AND uri=?",
                new Object[]{uri,next.getPath(),volume,rel,FolderUtils.normalize(rel),
                        LibrarySchema.key(volume,rel,next.getName()),id,oldUri});
        for (var engine:AssistEngine.values()) update(db,engine.table,id,oldUri,uri);
        update(db,"autotag_embedding",id,oldUri,uri);
        update(db,"image_search_features",id,oldUri,uri);
    }

    private static void update(SQLiteDatabase db,String table,long id,String oldUri,String uri) {
        db.execSQL("UPDATE "+table+" SET uri=? WHERE media_id=? AND uri=?",new Object[]{uri,id,oldUri});
    }

    private static IOException invalid() { return new IOException("请检查私有媒体和随行 XMP 的位置"); }
    private HandoffMedia() {}
}
