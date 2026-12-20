package com.animeshelf.app;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import java.io.File;
import java.util.*;

/** Image access for one mapping visit. The caller also verifies the library and score revisions. */
final class MappingReadAccess {
    private final Context context;
    private final Grants initial;

    MappingReadAccess(Context context){
        this.context=context.getApplicationContext();
        initial=grants();
    }

    private record Grants(boolean allFiles,boolean images,boolean selected,Set<Uri> roots) {}

    private Grants grants(){
        try{
            String permission=Build.VERSION.SDK_INT>=33?Manifest.permission.READ_MEDIA_IMAGES:
                    Manifest.permission.READ_EXTERNAL_STORAGE;
            return new Grants(StorageAccess.allFilesAccess(),
                    context.checkSelfPermission(permission)==PackageManager.PERMISSION_GRANTED,
                    Build.VERSION.SDK_INT>=34&&context.checkSelfPermission(
                            Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)==PackageManager.PERMISSION_GRANTED,
                    Set.copyOf(new StorageAccess(context).roots()));
        }catch(RuntimeException unavailable){
            return null;
        }
    }

    // A new subset can have identical flags. On resume discard old results and recheck each page.
    boolean current(){return initial!=null&&initial.equals(grants());}

    /** Worker thread only. Keys are local library IDs, not provider IDs. */
    Set<Long> readable(Map<Long,String> uris){
        if(uris.isEmpty()||!current())return Set.of();
        Set<Long> result=new HashSet<>();
        Map<Uri,Map<String,List<Long>>> limited=new HashMap<>();
        for(var entry:uris.entrySet()){
            String value=entry.getValue();
            if(value==null||value.isEmpty())continue;
            long id=entry.getKey();
            try{
                Uri uri=Uri.parse(value);
                if(uri.getQuery()!=null||uri.getFragment()!=null)continue;
                if("file".equals(uri.getScheme())){
                    if(uri.getAuthority()!=null&&!uri.getAuthority().isEmpty())continue;
                    String path=uri.getPath();
                    if(path==null)continue;
                    File file=new File(path);
                    if(file.isAbsolute()&&file.isFile()&&file.canRead())result.add(id);
                }else if("content".equals(uri.getScheme())){
                    if(MediaStore.AUTHORITY.equals(uri.getAuthority())){
                        List<String> p=uri.getPathSegments();
                        if(p.size()!=4||!"images".equals(p.get(1))||!"media".equals(p.get(2)))continue;
                        long providerId=Long.parseLong(p.get(3));
                        if(providerId<0||!Long.toString(providerId).equals(p.get(3)))continue;
                        if(initial.allFiles||initial.images)result.add(id);
                        else if(initial.selected){
                            Uri collection=MediaStore.Images.Media.getContentUri(p.get(0));
                            limited.computeIfAbsent(collection,k->new HashMap<>())
                                    .computeIfAbsent(p.get(3),k->new ArrayList<>()).add(id);
                        }
                    }else if(inGrantedTree(uri))result.add(id);
                }
            }catch(IllegalArgumentException|SecurityException invalid){
                // One malformed or revoked URI must not suppress unrelated images.
            }
        }
        limited.forEach((collection,ids)->readSelected(collection,ids,result));
        return result;
    }

    private boolean inGrantedTree(Uri uri){
        if(initial.roots.contains(uri))return true;
        if(initial.roots.isEmpty()||!DocumentsContract.isTreeUri(uri))return false;
        String root=DocumentsContract.getTreeDocumentId(uri);
        Uri tree=DocumentsContract.buildTreeDocumentUri(uri.getAuthority(),root);
        if(!initial.roots.contains(tree))return false;
        String document=DocumentsContract.getDocumentId(uri);
        return StorageAccess.containsDocument(root,document)
                &&!document.contains("/../")&&!document.endsWith("/..")
                &&uri.equals(DocumentsContract.buildDocumentUriUsingTree(tree,document));
    }

    private void readSelected(Uri collection,Map<String,List<Long>> requested,Set<Long> result){
        String[] args=requested.keySet().toArray(new String[0]);
        String where="_id IN ("+BulkMetadataEdit.marks(args.length)+")";
        Set<Long> accepted=new HashSet<>();
        try(var rows=context.getContentResolver().query(collection,new String[]{"_id"},where,args,null)){
            if(rows==null)return;
            while(rows.moveToNext()){
                List<Long> ids=requested.get(rows.getString(0));
                if(ids!=null)accepted.addAll(ids);
            }
        }catch(RuntimeException unavailable){
            // No partial or cached results from a provider that failed during the read.
            return;
        }
        result.addAll(accepted);
    }
}
