package com.animeshelf.app;

import android.net.Uri;
import android.provider.DocumentsContract;
import android.webkit.MimeTypeMap;
import java.io.*;
import java.nio.file.Files;
import java.util.*;

/** Walks only direct affected folders for quick refresh, and roots for full scans. */
final class ScanDirectories {
    private final MediaScanner scanner;
    private final boolean localAccess;
    private final List<Uri> trees=new ArrayList<>();
    private final Set<ScanFolder> visited=new HashSet<>();
    private final Set<ScanFolder> known=new HashSet<>();

    ScanDirectories(MediaScanner scanner){
        this.scanner=scanner;
        localAccess=StorageAccess.allFilesAccess();
        for(Uri tree:new StorageAccess(scanner.context).roots())if(DocumentsContract.isTreeUri(tree)
                &&"com.android.externalstorage.documents".equals(tree.getAuthority()))trees.add(tree);
    }

    int full(Set<String> volumes,MediaScanner.Callback progress)throws Exception{
        int found=0;
        if(localAccess){
            try(android.database.Cursor rows=scanner.db.getReadableDatabase().rawQuery(
                    "SELECT DISTINCT volume,relative_path FROM media WHERE deleted=0 AND offline=0",null)){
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
                found+=local(scope,true,0);
            }
        }
        for(Uri tree:trees){
            scanner.check();
            String id=DocumentsContract.getTreeDocumentId(tree);
            if(visited.contains(ScanFolder.fromDocument(id)))continue;
            found+=scanner.scanTree(tree,id,progress,new HashSet<>(),0);
        }
        return found;
    }

    int quick(Set<ScanFolder> affected,MediaScanner.Callback progress)throws Exception{
        int found=0;
        for(ScanFolder folder:affected){
            scanner.check();
            if(localAccess)found+=local(folder,false,0);
            if(visited.contains(folder)||hidden(scanner.context,folder.path))continue;
            for(Uri tree:trees){
                String document=documentId(DocumentsContract.getTreeDocumentId(tree),folder);
                if(document==null)continue;
                found+=scanner.scanTree(tree,document,progress,new HashSet<>(),0,false);
                break;
            }
        }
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

    private int local(ScanFolder folder,boolean recursive,int depth)throws Exception{
        scanner.check();
        if(depth>64||hidden(scanner.context,folder.path)||!folder.volume.matches("[a-z0-9_-]+")||visited.contains(folder))return 0;
        File root=scanner.storageRoot(folder.volume).getCanonicalFile();
        File directory=new File(root,folder.path).getAbsoluteFile();
        if(!directory.getCanonicalFile().equals(directory))return 0;
        for(File parent=directory;parent!=null;parent=parent.getParentFile()){
            if(new File(parent,".nomedia").exists()||new File(parent,VaultRepository.HEADER).exists()){
                visited.add(folder);
                return 0;
            }
            if(parent.equals(root))break;
        }
        File[] files=directory.listFiles();
        if(files==null)return 0;
        visited.add(folder);
        List<File> children=new ArrayList<>();
        Map<String,File> media=new LinkedHashMap<>();
        Map<String,String> mimes=new HashMap<>();
        for(File file:files){
            scanner.check();
            if(Files.isSymbolicLink(file.toPath()))continue;
            if(file.isDirectory()){
                if(recursive)children.add(file);
            }else if(file.isFile()&&(!file.getName().startsWith(".")||!FolderRules.excludeDot(scanner.context,FolderRules.DOT_FILES))){
                String mime=mime(file.getName());
                if(mime!=null){media.put(file.getName(),file);mimes.put(file.getName(),mime);}
            }
        }
        int found=0;
        if(!recursive||!media.isEmpty()||known.contains(folder)){
            synchronized(SidecarManager.LOCK){
                Map<String,Models.MediaItem> previous=new HashMap<>();
                android.database.sqlite.SQLiteDatabase sql=scanner.db.getWritableDatabase();
                sql.beginTransaction();
                try{
                    for(Models.MediaItem row:scanner.db.rawMedia("SELECT * FROM media WHERE deleted=0 AND "+folder.where()
                            +" ORDER BY offline DESC,id",folder.args())){
                        scanner.check();
                        if(row.uri.startsWith("offline:"))continue;
                        previous.put(row.name,row);
                        if(!row.offline&&!scanner.transfers.protects(row.id)&&!media.containsKey(row.name)&&row.path!=null&&!row.path.isEmpty()
                                &&!new File(row.path).isFile())
                            sql.execSQL("UPDATE media SET offline=1 WHERE id=?",new Object[]{row.id});
                    }
                    for(File file:media.values()){
                        scanner.check();
                        if(!scanner.transfers.hides(file.getAbsolutePath())&&indexLocal(folder,file,mimes.get(file.getName()),previous.get(file.getName())))found++;
                    }
                    sql.setTransactionSuccessful();
                }finally{sql.endTransaction();}
            }
        }
        for(File child:children){
            String path=folder.path.isEmpty()?child.getName():folder.path+"/"+child.getName();
            found+=local(new ScanFolder(folder.volume,path),true,depth+1);
        }
        return found;
    }

    private boolean indexLocal(ScanFolder folder,File file,String mime,Models.MediaItem previous){
        long modified=file.lastModified(),size=file.length();
        if(previous!=null&&!previous.offline&&previous.dateModified==modified&&previous.size==size)return false;
        if(previous!=null&&!previous.offline){
            previous.dateModified=modified;
            previous.size=size;
            previous.id=scanner.db.upsertMedia(previous);
            scanner.applyFolderRules(previous);
            return true;
        }
        Models.MediaItem media=new Models.MediaItem();
        media.name=file.getName();media.path=file.getAbsolutePath();media.uri=Uri.fromFile(file).toString();
        media.volume=folder.volume;media.relativePath=folder.path.isEmpty()?"":folder.path+"/";
        media.dateModified=modified;media.dateAdded=modified;media.size=size;media.mime=mime;
        media.video=mime.startsWith("video/");
        media.id=scanner.db.upsertMedia(media);
        scanner.applyFolderRules(media);
        return true;
    }

    static boolean hidden(android.content.Context context,String path){
        if(TrashPurger.trashPath(path))return true;
        if(FolderRules.excludeDot(context,FolderRules.DOT_DIRECTORIES))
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
