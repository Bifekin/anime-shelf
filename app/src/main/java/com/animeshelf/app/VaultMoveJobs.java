package com.animeshelf.app;

import android.content.Context;
import android.net.Uri;
import android.provider.DocumentsContract;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.*;
import org.json.JSONObject;

/** Task records contain encrypted source details, and the unlocked key stays in memory. */
final class VaultMoveJobs {
    static final String OPERATION="VAULT_MOVE", EXTRA="vaultMoveTask";
    private static final Map<String,VaultRepository> sessions=new HashMap<>();

    static synchronized VaultRepository session(String task){return sessions.get(task);}
    static synchronized boolean active(String vault){
        return sessions.values().stream().anyMatch(session->vault.equals(session.id));
    }
    static synchronized String current(){
        return sessions.keySet().stream().findFirst().orElse(null);
    }

    static synchronized void launch(Context context,String task,VaultRepository vault){
        if(active(vault.id)||sessions.containsKey(task))throw new IllegalStateException("保险箱正在处理移入任务");
        sessions.put(task,vault);
        try{
            FileJobs.get(context).prepareStart(task);
            FileJobService.start(context,task,false,null);
        }catch(RuntimeException failure){
            sessions.remove(task);
            throw failure;
        }
    }

    static void release(String task){
        VaultRepository repository;
        synchronized(VaultMoveJobs.class){repository=sessions.remove(task);}
        if(repository!=null)repository.close();
    }

    static String encode(VaultRepository vault,String task,int position,VaultRepository.Source source)throws Exception{
        JSONObject saved=new JSONObject().put("name",source.name).put("directory",source.directory)
                .put("status",source.status).put("modified",source.modified).put("originalDirectory",source.originalDirectory)
                .put("galleryUri",source.galleryUri).put("xmpName",source.xmpName).put("xmpModified",source.xmpModified);
        if(source.localOriginal!=null)saved.put("local",source.localOriginal.getAbsolutePath());
        else if(source.original!=null){
            VaultSources.Original original=source.original;
            saved.put("tree",original.parent.tree.toString()).put("directoryId",DocumentsContract.getDocumentId(original.parent.root))
                    .put("image",original.image.toString()).put("xmp",original.xmp==null?null:original.xmp.toString());
        }
        return vault.sealMoveSource(scope(task,position),saved);
    }

    static VaultRepository.Source decode(Context context,VaultRepository vault,String task,FileJobs.Item item)throws Exception{
        if(!vault.id.equals(item.dir))throw new IOException("该任务需要解锁原保险箱");
        JSONObject saved=vault.openMoveSource(scope(task,item.position),item.sourceProof);
        String name=saved.getString("name"),xmpName=saved.optString("xmpName","");
        VaultRepository.validateName(name);
        if(!xmpName.isEmpty())VaultRepository.validateName(xmpName);
        String local=saved.optString("local","");
        File originalFile=local.isEmpty()?null:new File(local);
        VaultSources.Original original=null;
        VaultRepository.Input image=null,xmp=null;
        if(originalFile!=null){
            image=()->new FileInputStream(originalFile);
            if(!xmpName.isEmpty())xmp=()->new FileInputStream(new File(originalFile.getParentFile(),xmpName));
        }else if(saved.has("image")){
            Uri document=Uri.parse(saved.getString("image"));
            String savedXmp=saved.optString("xmp","");
            Uri sidecar=savedXmp.isEmpty()?null:Uri.parse(savedXmp);
            VaultFiles.Saf parent=new VaultFiles.Saf(context.getContentResolver(),Uri.parse(saved.getString("tree")),saved.getString("directoryId"));
            original=new VaultSources.Original(parent,document,sidecar);
            image=()->context.getContentResolver().openInputStream(document);
            if(sidecar!=null)xmp=()->context.getContentResolver().openInputStream(sidecar);
        }
        VaultRepository.Source source=new VaultRepository.Source(name,saved.getString("directory"),image,xmpName,xmp,saved.getString("status"));
        source.modified=saved.getLong("modified");
        source.xmpModified=saved.optLong("xmpModified");
        source.originalDirectory=saved.optString("originalDirectory",null);
        source.galleryUri=saved.optString("galleryUri",null);
        source.localOriginal=originalFile;
        source.original=original;
        return source;
    }

    private static String scope(String task,int position){return task+"/"+position;}
    private VaultMoveJobs(){}
}
