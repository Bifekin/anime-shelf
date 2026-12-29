package com.animeshelf.app;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.util.*;
import org.json.JSONObject;

/** Guards pre-existing shared metadata and the first sidecar in an empty destination. Never infer consent from a file stamp. */
final class SharedTransfer {
    private static final int MAX=16*1024*1024;
    private record Member(long id,String uri,String name,int rating,boolean favorite,String state,
                          int revision,long saved,String hash,int offline,int hidden,Set<String> tags){}
    private final long sourceId;
    private final String key;
    private final Map<Long,Member> members;
    private final StorageAccess.Ref target;
    private final JSONObject originalProof,sourceProof;
    private final byte[] original,output;
    final XmpMerger.MergedResult merged;

    private static FileOperations.TargetConflict conflict(){
        return new FileOperations.TargetConflict("目标共享 XMP 的文件或标注无法安全合并，已保留原件。请核对或使用编号重试");
    }

    private Map<Long,Member> snapshot(SQLiteDatabase sql){
        Map<Long,Member> rows=new LinkedHashMap<>();
        try(Cursor c=sql.rawQuery("SELECT m.id,m.uri,m.name,m.rating,m.favorite,j.status,j.revision,"
                +"j.saved_at,j.baseline_hash,m.offline,m.hidden,t.name FROM media m"
                +" LEFT JOIN sidecar_jobs j ON j.media_id=m.id LEFT JOIN media_tags mt ON mt.media_id=m.id"
                +" LEFT JOIN tags t ON t.id=mt.tag_id WHERE m.id=? OR (m.sidecar_key=? AND m.deleted=0)",
                new String[]{Long.toString(sourceId),key})){
            while(c.moveToNext()){
                long id=c.getLong(0);
                Member row=rows.computeIfAbsent(id,k->new Member(k,c.getString(1),c.getString(2),c.getInt(3),
                        c.getInt(4)!=0,c.getString(5),c.getInt(6),c.getLong(7),c.getString(8),
                        c.getInt(9),c.getInt(10),new LinkedHashSet<>()));
                if(!c.isNull(11))row.tags.add(c.getString(11));
            }
        }
        return rows;
    }

    SharedTransfer(FileOperations files,Models.MediaItem source,Models.MediaItem dest,StorageAccess.Ref xmp,
                   StorageAccess.Ref target,TransferDirectories.Listing listing,boolean legacy)throws Exception{
        sourceId=source.id;
        this.target=target;
        key=LibrarySchema.key(dest.volume,dest.relativePath,dest.name);
        members=snapshot(files.db.getReadableDatabase());
        Member incoming=members.get(sourceId);
        if(incoming==null||!source.uri.equals(incoming.uri))throw conflict();
        if(target==null){
            // A first sidecar may accompany the incoming file only when every other format
            // is provably blank. Never rewrite a sibling's library record in this case.
            Set<String> blanks=listing.sharedNames(dest.name);
            var sidecars=new SidecarManager(files.context,files.db);
            for(Member peer:members.values()){
                if(peer.id==sourceId)continue;
                if(peer.hidden!=0||peer.offline!=0||!blanks.remove(peer.name)||listing.named(peer.name+".xmp")!=null
                        ||peer.rating!=0||peer.favorite||!peer.tags.isEmpty()||peer.hash!=null
                        ||peer.state!=null&&!"SAVED".equals(peer.state)||sidecars.fileTaskPending(peer.id))
                    throw conflict();
            }
            if(!blanks.isEmpty()||xmp==null)throw conflict();
            sourceProof=files.proof(xmp);
            originalProof=null;
            original=output=null;
            merged=null;
            return;
        }
        originalProof=files.proof(target);
        sourceProof=xmp==null?null:files.proof(xmp);
        original=files.storage.read(target,MAX);
        String digest=originalProof.getString("sha256");
        if(!StorageAccess.hash(original).equals(digest))throw conflict();
        XmpCodec.Data disk;
        try{disk=XmpCodec.readForSync(original);}catch(Exception invalid){throw conflict();}
        Set<String> names=listing.sharedNames(dest.name);
        var sidecars=new SidecarManager(files.context,files.db);
        for(Member peer:members.values()){
            if(peer.id==sourceId){names.remove(peer.name);continue;}
            if(legacy||peer.hidden!=0||peer.offline!=0||!"SAVED".equals(peer.state)
                    ||!names.remove(peer.name)||listing.named(peer.name+".xmp")!=null
                    ||peer.hash!=null&&!peer.hash.equals(digest)
                    ||sidecars.fileTaskPending(peer.id)
                    ||XmpMerger.diff(XmpMerger.fromLibrary(peer.tags,peer.rating,peer.favorite),disk).hasAnyDiff())
                throw conflict();
        }
        if(!names.isEmpty())throw conflict();
        XmpCodec.Data local=XmpMerger.fromLibrary(incoming.tags,incoming.rating,incoming.favorite);
        try{
            if(xmp==null)merged=XmpMerger.merge(local,null,disk,original);
            else if(xmp.token().equals(target.token()))merged=null;
            else{
                byte[] bytes=files.storage.read(xmp,MAX);
                if(!StorageAccess.hash(bytes).equals(sourceProof.getString("sha256")))throw conflict();
                var combined=XmpMerger.merge(XmpCodec.readForSync(bytes),bytes,disk,original);
                var union=XmpMerger.merge(XmpMerger.fromLibrary(combined.tags,combined.rating,combined.favorite),local);
                merged=new XmpMerger.MergedResult(union.tags,union.rating,union.favorite,
                        combined.templateBytes,combined.templateParsed);
            }
            output=merged==null || merged.matchesData(disk) &&
                    (xmp==null||!merged.templateParsed.hasUnknownFields||merged.templateBytes==original)
                    ?original:merged.toBytes();
        }catch(Exception invalid){throw conflict();}
    }

    void verify(SQLiteDatabase sql)throws FileOperations.TargetConflict{
        if(!members.equals(snapshot(sql)))throw conflict();
    }

    long size(){return output.length;}

    StorageAccess.Ref publish(FileOperations files,StorageAccess.Ref dir,String name,
                              long job,JSONObject payload)throws Exception{
        verify(files.db.getReadableDatabase());
        FileOperations.compareProof(originalProof,files.proof(target));
        payload.put("xmpAbsent",false).put("sharedDestXmp",target.token());
        if(sourceProof!=null)payload.put("sourceXmpProof",sourceProof)
                .put("sourceXmpHash",sourceProof.getString("sha256"));
        if(merged==null)payload.put("retainSourceXmp",true);
        if(!Arrays.equals(original,output)){
            String nonce=job+"-"+UUID.randomUUID();
            payload.put("sharedWrite",nonce).put("sharedDirectory",dir.token()).put("sharedName",name);
            files.updatePayload(job,payload);
            files.storage.saveForTransfer(dir,name,target,output,original,nonce,job,files.checkpoint);
            files.directories.changed(dir,name,target);
        }
        var proof=files.proof(target);
        if(!StorageAccess.hash(output).equals(proof.getString("sha256")))throw conflict();
        payload.put("sharedDestXmpProof",proof).put("xmpHash",proof.getString("sha256"));
        files.updatePayload(job,payload);
        return target;
    }
}
