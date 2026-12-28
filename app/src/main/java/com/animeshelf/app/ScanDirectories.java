package com.animeshelf.app;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.webkit.MimeTypeMap;
import java.io.*;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;

/** Walks only direct affected folders for quick refresh, and roots for full scans. */
final class ScanDirectories {
    private final MediaScanner scanner;
    private final boolean localAccess;
    private final FolderRules.Matcher rules;
    private final List<Uri> trees=new ArrayList<>();
    private final Set<ScanFolder> visited=new HashSet<>();
    private final Set<ScanFolder> known=new HashSet<>();
    private final Map<String,File> canonicalRoots=new HashMap<>();
    long writeTransactions;
    long ancestorNomediaWalks;

    private static final class LocalEntry {
        final File file;
        final String name,path,mime;
        final long modified,size;
        LocalEntry(File file,String name,String path,String mime,long modified,long size){
            this.file=file;this.name=name;this.path=path;this.mime=mime;
            this.modified=modified;this.size=size;
        }
    }

    private static final class SlimRow {
        final long id,dateModified,size;
        final String name,uri,path;
        final boolean offline;
        SlimRow(long id,String name,String uri,String path,boolean offline,long dateModified,long size){
            this.id=id;this.name=name;this.uri=uri;this.path=path;
            this.offline=offline;this.dateModified=dateModified;this.size=size;
        }
    }

    private static final class UpdateTarget {
        final long id;
        final LocalEntry entry;
        UpdateTarget(long id,LocalEntry entry){this.id=id;this.entry=entry;}
    }

    ScanDirectories(MediaScanner scanner){
        this.scanner=scanner;
        this.localAccess=StorageAccess.allFilesAccess();
        this.rules=scanner.folderRules();
        for(Uri tree:new StorageAccess(scanner.context).roots())if(DocumentsContract.isTreeUri(tree)
                &&"com.android.externalstorage.documents".equals(tree.getAuthority()))trees.add(tree);
    }

    int full(Set<String> volumes,MediaScanner.Callback progress)throws Exception{
        int found=0;
        if(localAccess){
            try(Cursor rows=scanner.db.getReadableDatabase().rawQuery(
                    "SELECT DISTINCT volume,relative_path FROM media WHERE deleted=0 AND hidden=0 AND offline=0",null)){
                while(rows.moveToNext()){scanner.check();known.add(new ScanFolder(rows.getString(0),rows.getString(1)));}
            }
            Set<String> roots=new LinkedHashSet<>(volumes);
            roots.add("primary");
            if(android.os.Build.VERSION.SDK_INT>=30){
                android.os.storage.StorageManager manager=scanner.context.getSystemService(android.os.storage.StorageManager.class);
                if(manager!=null)for(android.os.storage.StorageVolume volume:manager.getStorageVolumes()){
                    if(volume.getUuid()!=null&&volume.getDirectory()!=null)roots.add(volume.getUuid().toLowerCase(Locale.ROOT));
                }
            }
            for(String volume:roots){
                ScanFolder scope=new ScanFolder(volume,"");
                found+=local(scope,true,0,false);
            }
        }
        for(Uri tree:trees){
            scanner.check();
            String id=DocumentsContract.getTreeDocumentId(tree);
            if(visited.contains(ScanFolder.fromDocument(id)))continue;
            found+=scanner.scanTree(tree,id,progress,new HashSet<>(),0);
        }
        scanner.directoryWriteTransactions+=writeTransactions;
        scanner.directoryAncestorChecks+=ancestorNomediaWalks;
        return found;
    }

    int quick(Set<ScanFolder> affected,MediaScanner.Callback progress)throws Exception{
        int found=0;
        for(ScanFolder folder:affected){
            scanner.check();
            if(localAccess)found+=local(folder,false,0,false);
            if(visited.contains(folder)||hiddenPath(folder.path,rules.excludeDotDirectories))continue;
            for(Uri tree:trees){
                String document=documentId(DocumentsContract.getTreeDocumentId(tree),folder);
                if(document==null)continue;
                found+=scanner.scanTree(tree,document,progress,new HashSet<>(),0,false);
                break;
            }
        }
        scanner.directoryWriteTransactions+=writeTransactions;
        scanner.directoryAncestorChecks+=ancestorNomediaWalks;
        return found;
    }

    static String documentId(String id,ScanFolder folder){
        ScanFolder granted=ScanFolder.fromDocument(id);
        if(granted==null||!granted.volume.equals(folder.volume))return null;
        if(granted.path.equals(folder.path))return id;
        String prefix=granted.path.isEmpty()?"":granted.path+"/";
        if(!folder.path.startsWith(prefix))return null;
        return id+(id.endsWith(":")?"":"/")+folder.path.substring(prefix.length());
    }

    private File canonicalRoot(String volume)throws IOException{
        File cached=canonicalRoots.get(volume);
        if(cached!=null)return cached;
        File resolved=scanner.storageRoot(volume).getCanonicalFile();
        canonicalRoots.put(volume,resolved);
        return resolved;
    }

    private int local(ScanFolder folder,boolean recursive,int depth,boolean ancestorsChecked)throws Exception{
        scanner.check();
        if(depth>64||hiddenPath(folder.path,rules.excludeDotDirectories)||!folder.volume.matches("[a-z0-9_-]+")||visited.contains(folder))return 0;
        File root=canonicalRoot(folder.volume);
        File directory=folder.path.isEmpty()?root:new File(root,folder.path).getAbsoluteFile();
        if(!ancestorsChecked){
            if(!directory.getCanonicalFile().equals(directory))return 0;
            ancestorNomediaWalks++;
            for(File parent=directory;parent!=null;parent=parent.getParentFile()){
                if(new File(parent,".nomedia").exists()||new File(parent,VaultRepository.HEADER).exists()){
                    visited.add(folder);
                    return 0;
                }
                if(parent.equals(root))break;
            }
        }
        File[] files=directory.listFiles();
        if(files==null)return 0;
        visited.add(folder);
        // Check .nomedia / vault marker directly from the listed entries with 0 extra syscalls.
        if(ancestorsChecked){
            for(File file:files){
                String name=file.getName();
                if(".nomedia".equalsIgnoreCase(name)||VaultRepository.HEADER.equals(name))return 0;
            }
        }
        List<File> children=new ArrayList<>();
        Map<String,LocalEntry> media=new LinkedHashMap<>();
        boolean excludeDotFiles=rules.excludeDotFiles;
        for(File file:files){
            scanner.check();
            String name=file.getName();
            BasicFileAttributes attrs;
            try{
                attrs=Files.readAttributes(file.toPath(),BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
            }catch(IOException ignored){
                continue;
            }
            if(attrs.isSymbolicLink())continue;
            if(attrs.isDirectory()){
                if(recursive)children.add(file);
            }else if(attrs.isRegularFile()&&(!name.startsWith(".")||!excludeDotFiles)){
                String mime=mime(name);
                if(mime!=null){
                    media.put(name,new LocalEntry(file,name,file.getAbsolutePath(),mime,
                            attrs.lastModifiedTime().toMillis(),attrs.size()));
                }
            }
        }
        int found=0;
        if(!recursive||!media.isEmpty()||known.contains(folder)){
            found+=reconcileLocalFolder(folder,media);
        }
        for(File child:children){
            String path=folder.path.isEmpty()?child.getName():folder.path+"/"+child.getName();
            found+=local(new ScanFolder(folder.volume,path),true,depth+1,true);
        }
        return found;
    }

    private static Models.MediaItem localItem(LocalEntry entry,String volume,String relativePath){
        Models.MediaItem item=new Models.MediaItem();
        item.name=entry.name;
        item.path=entry.path;
        item.uri=Uri.fromFile(entry.file).toString();
        item.volume=volume;
        item.relativePath=relativePath;
        item.dateModified=entry.modified;
        item.dateAdded=entry.modified;
        item.size=entry.size;
        item.mime=entry.mime;
        item.video=entry.mime.startsWith("video/");
        return item;
    }

    private int reconcileLocalFolder(ScanFolder folder,Map<String,LocalEntry> media)throws Exception{
        // Phase 1: Slim read-only query outside LOCK & write transaction.
        Map<String,SlimRow> previous=new HashMap<>();
        Set<String> offlineNames=new HashSet<>();
        List<OfflineMedia.Version> toOffline=new ArrayList<>();
        try(Cursor c=scanner.db.getReadableDatabase().rawQuery(
                "SELECT id,name,uri,path,offline,date_modified,size FROM media WHERE deleted=0 AND hidden=0 AND "+folder.where()
                        +" ORDER BY offline DESC,id",folder.args())){
            while(c.moveToNext()){
                scanner.check();
                String uri=c.getString(2);
                if(c.getInt(4)!=0)offlineNames.add(c.getString(1));
                if(uri!=null&&uri.startsWith("offline:"))continue;
                SlimRow row=new SlimRow(c.getLong(0),c.getString(1),uri,c.getString(3),
                        c.getInt(4)!=0,c.getLong(5),c.getLong(6));
                previous.put(row.name,row);
                if(!row.offline&&!scanner.transfers.protects(row.id)&&!media.containsKey(row.name)
                        &&row.path!=null&&!row.path.isEmpty()&&!new File(row.path).isFile()){
                    toOffline.add(new OfflineMedia.Version(row.id,row.uri,row.path,row.size,row.dateModified));
                }
            }
        }
        List<UpdateTarget> toUpdate=new ArrayList<>();
        List<LocalEntry> toInsert=new ArrayList<>();
        for(LocalEntry entry:media.values()){
            scanner.check();
            if(scanner.transfers.hides(entry.path))continue;
            SlimRow prev=previous.get(entry.name);
            if(prev!=null&&scanner.transfers.protects(prev.id))continue;
            if(prev!=null&&!prev.offline){
                if(prev.dateModified!=entry.modified||prev.size!=entry.size){
                    toUpdate.add(new UpdateTarget(prev.id,entry));
                }
            }else{
                toInsert.add(entry);
            }
        }
        // Fast path: 0 changes in this folder -> skip LOCK and skip SQLite write transaction completely.
        if(toOffline.isEmpty()&&toUpdate.isEmpty()&&toInsert.isEmpty())return 0;

        String relativePath=folder.path.isEmpty()?"":folder.path+"/";
        String folderKey=FolderUtils.normalize(relativePath);
        Map<String,OfflineIdentity.Proof> proofs=new HashMap<>();
        if(!offlineNames.isEmpty())for(LocalEntry entry:toInsert){
            if(!offlineNames.contains(entry.name))continue;
            scanner.check();
            var item=localItem(entry,folder.volume,relativePath);
            var proof=OfflineIdentity.preflight(scanner.context,scanner.db.getReadableDatabase(),item,()->scanner.cancelled);
            if(proof!=null)proofs.put(entry.name,proof);
        }
        int found=0;
        synchronized(SidecarManager.LOCK){
            SQLiteDatabase sql=scanner.db.getWritableDatabase();
            sql.beginTransaction();
            writeTransactions++;
            try{
                if(!toOffline.isEmpty()){
                    scanner.batchUpdateOffline(sql,toOffline);
                }
                for(UpdateTarget target:toUpdate){
                    scanner.check();
                    if(scanner.transfers.hides(target.entry.path))continue;
                    Models.MediaItem item=scanner.db.getMedia(target.id);
                    SlimRow before=previous.get(target.entry.name);
                    if(item==null||item.offline||scanner.transfers.protects(item.id)
                            ||!Objects.equals(before.path,item.path)||!Objects.equals(before.uri,item.uri)
                            ||before.size!=item.size||before.dateModified!=item.dateModified
                            ||!target.entry.name.equals(item.name))continue;
                    int excluded=rules.isExcluded(item.volume,item.relativePath,null,item.name)?1:0;
                    item.dateTaken=MediaScanner.priorCaptureForScan(item,target.entry.modified,target.entry.size,item.video,excluded);
                    item.dateModified=target.entry.modified;
                    item.size=target.entry.size;
                    item.id=scanner.db.upsertMedia(item,excluded);
                    found++;
                }
                for(LocalEntry entry:toInsert){
                    scanner.check();
                    if(scanner.transfers.hides(entry.path))continue;
                    Models.MediaItem item=localItem(entry,folder.volume,relativePath);
                    int excluded=rules.isExcluded(item.volume,relativePath,folderKey,item.name)?1:0;
                    if(!scanner.writeScanned(sql,item,excluded,proofs.get(entry.name)))continue;
                    if(excluded==0&&scanner.pairing!=null)scanner.pairing.add(item);
                    found++;
                }
                sql.setTransactionSuccessful();
            }finally{sql.endTransaction();}
        }
        return found;
    }

    static boolean hidden(android.content.Context context,String path){
        return hiddenPath(path,FolderRules.excludeDot(context,FolderRules.DOT_DIRECTORIES));
    }

    private static boolean hiddenPath(String path,boolean excludeDotDirs){
        if(TrashPurger.trashPath(path))return true;
        if(excludeDotDirs)
            for(String part:path.split("/"))if(part.startsWith("."))return true;
        String lower=path.toLowerCase(Locale.ROOT);
        return lower.equals("android/data")||lower.startsWith("android/data/")
                ||lower.equals("android/obb")||lower.startsWith("android/obb/");
    }

    private static String mime(String name){
        String mime=MimeTypeMap.getSingleton().getMimeTypeFromExtension(NaturalNames.extension(name));
        if(mime!=null&&(mime.startsWith("image/")||mime.startsWith("video/")))return mime;
        return VaultSources.isImage(name,null)?"image/"+NaturalNames.extension(name):null;
    }
}
