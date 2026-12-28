package com.animeshelf.app;

import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.os.*;
import android.provider.MediaStore;
import android.provider.DocumentsContract;
import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Short-lived, bounded directory and MediaStore views for a single explicit check. */
final class OfflineProbe {
    private final Context context;
    private final ContentResolver resolver;
    private final Map<String,Boolean> media=new HashMap<>();
    private final Map<File,Set<String>> directories=new LinkedHashMap<>(8,.75f,true){
        @Override protected boolean removeEldestEntry(Map.Entry<File,Set<String>> e){return size()>8;}
    };
    OfflineProbe(Context c){context=c;resolver=c.getContentResolver();}

    static String location(Models.MediaItem item,Uri grant){
        if(grant!=null){
            String parent=ScanDirectories.documentId(DocumentsContract.getTreeDocumentId(grant),
                    new ScanFolder(item.volume,item.relativePath));
            if(parent!=null&&item.name!=null&&!item.name.contains("/")&&!item.name.equals("..")&&!item.name.equals(".")){
                String id=parent+(parent.endsWith(":")?"":"/")+item.name;
                return DocumentsContract.buildDocumentUriUsingTree(grant,id).toString();
            }
        }
        if(item.uri.startsWith("offline:")||item.uri.startsWith("restored://"))
            return Uri.fromFile(new File(item.path)).toString();
        return item.uri;
    }

    void prepare(List<Models.MediaItem> rows,TaskUi.Progress p){
        media.clear();
        Map<Uri,List<String>> collections=new HashMap<>();
        for(var row:rows){
            if(row.offline||row.uri==null||!row.uri.startsWith("content://media/"))continue;
            int split=row.uri.lastIndexOf('/');
            if(split<16)continue;
            Uri collection=Uri.parse(row.uri.substring(0,split));
            collections.computeIfAbsent(collection,k->new ArrayList<>()).add(row.uri.substring(split+1));
        }
        for(var entry:collections.entrySet()){
            if(p.cancelled)return;
            String[] args=entry.getValue().toArray(new String[0]);
            Bundle bundle=new Bundle();
            bundle.putString(ContentResolver.QUERY_ARG_SQL_SELECTION,"_id IN("+BulkMetadataEdit.marks(args.length)+")");
            bundle.putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS,args);
            boolean trash=Build.VERSION.SDK_INT>=30;
            if(trash)bundle.putInt(MediaStore.QUERY_ARG_MATCH_TRASHED,MediaStore.MATCH_INCLUDE);
            String[] cols=trash?new String[]{"_id","is_trashed"}:new String[]{"_id"};
            try(Cursor q=resolver.query(entry.getKey(),cols,bundle,null)){
                if(q!=null)while(q.moveToNext()){
                    media.put(ContentUris.withAppendedId(entry.getKey(),q.getLong(0)).toString(),!trash||q.getInt(1)==0);
                }
            }catch(RuntimeException unsupported){
                // A limited or older provider may require probing the original URI instead.
            }
        }
    }

    private Set<String> names(File parent)throws IOException{
        if(directories.containsKey(parent))return directories.get(parent);
        Set<String> names=new HashSet<>();
        try(DirectoryStream<Path> stream=Files.newDirectoryStream(parent.toPath())){
            for(Path path:stream){
                if(names.size()>=4096){names=null;break;}
                names.add(path.getFileName().toString());
            }
        }catch(NoSuchFileException absent){names=Collections.emptySet();}
        catch(AccessDeniedException|SecurityException denied){names=null;}
        directories.put(parent,names);
        return names;
    }

    boolean available(Models.MediaItem item)throws IOException{
        Uri uri=Uri.parse(item.uri);
        if("file".equals(uri.getScheme())){
            File file=item.path!=null&&Uri.fromFile(new File(item.path)).equals(uri)
                    ?new File(item.path):new File(Objects.requireNonNull(uri.getPath()));
            File parent=file.getParentFile();
            Set<String> listing=parent==null?null:names(parent);
            if(listing!=null&&!listing.contains(file.getName()))return false;
            return file.isFile()&&file.canRead();
        }else if("media".equals(uri.getAuthority())){
            Boolean indexed=media.get(item.uri);
            if(Boolean.FALSE.equals(indexed))return false;
            if(indexed!=null&&item.path!=null){
                File file=new File(item.path);
                if(file.isFile()&&file.canRead())return true;
            }
            if(indexed==null&&Build.VERSION.SDK_INT>=30){
                Bundle args=new Bundle();args.putInt(MediaStore.QUERY_ARG_MATCH_TRASHED,MediaStore.MATCH_INCLUDE);
                try(Cursor q=resolver.query(uri,new String[]{"is_trashed"},args,null)){
                    if(q!=null&&q.moveToFirst()&&q.getInt(0)!=0)return false;
                }catch(IllegalArgumentException|SecurityException unsupported){/* use descriptor */}
            }
        }
        return readable(uri);
    }

    private boolean readable(Uri uri)throws IOException{
        try(ParcelFileDescriptor fd=resolver.openFileDescriptor(uri,"r")){
            if(fd==null)throw new IOException("媒体服务未返回文件");
            return true;
        }
        catch(FileNotFoundException|SecurityException denied){return false;}
    }

    OfflineIdentity.Proof returned(Models.MediaItem item,TaskUi.Progress p,Uri grant)throws IOException{
        if(item.uri.startsWith("offline:migration-proof/")||item.size<=0
                ||ScanDirectories.hidden(context,item.relativePath)||TrashPurger.trashPath(item.relativePath))return null;
        Uri uri=Uri.parse(location(item,grant));
        File path=item.path==null||item.path.isEmpty()?null:new File(item.path);
        long saved=item.dateModified;
        boolean local="file".equals(uri.getScheme());
        if(local){
            if(path==null||!path.isAbsolute()||!Uri.fromFile(path).equals(uri)&&!path.equals(new File(uri.getPath()))
                    ||!path.getName().equals(item.name)||!path.isFile()||!path.canRead()
                    ||!path.getCanonicalFile().equals(path))return null;
            if(path.length()!=item.size)return null;
            item.dateModified=path.lastModified();
        }else if("content".equals(uri.getScheme())){
            boolean system="media".equals(uri.getAuthority());
            String[] cols=system?new String[]{"_display_name","_size","date_modified","relative_path"}
                    :new String[]{"_display_name","_size","last_modified"};
            try(Cursor q=resolver.query(uri,cols,null,null,null)){
                if(q==null)throw new IOException("媒体服务未返回数据");
                if(!q.moveToFirst()||!item.name.equals(q.getString(0))||item.size!=q.getLong(1))return null;
                long time=q.getLong(2);
                if(system){
                    if(!FolderUtils.normalize(item.relativePath).equals(FolderUtils.normalize(q.getString(3))))return null;
                    time*=1000;
                    if(path!=null&&path.isFile()&&path.length()==item.size)time=path.lastModified();
                }
                if(q.moveToNext())return null;
                item.dateModified=LibrarySchema.validTime(time);
            }catch(SecurityException revoked){return null;}
            if(!(system?available(item):readable(uri)))return null;
        }else return null;
        if(path!=null){
            for(File dir=path.getParentFile();dir!=null;dir=dir.getParentFile()){
                if(new File(dir,".nomedia").exists()||new File(dir,VaultRepository.HEADER).exists())return null;
            }
        }
        var before=new OfflineIdentity.Match(item.id,item.uri,item.hash,saved,item.path);
        var proof=OfflineIdentity.verify(context,item,before,uri.toString(),()->p.cancelled);
        if(proof.result()==OfflineIdentity.Result.RETRY)throw new IOException("暂时无法核实文件");
        return proof.result()==OfflineIdentity.Result.SAME?proof:null;
    }
}
