package com.animeshelf.app;

import android.app.Activity;
import android.content.*;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.provider.DocumentsContract;
import java.io.*;
import java.util.*;

/** Bounded checks against the indexed identities. No EXIF, thumbnail state or model lookups. */
final class OfflineMedia {
    static final int PAGE=256;
    record Version(long id,String uri,String path,long size,long modified){
        static Version of(Models.MediaItem m){return new Version(m.id,m.uri,m.path,m.size,m.dateModified);}
        static Version read(Cursor c){return new Version(c.getLong(0),c.getString(1),c.getString(2),c.getLong(3),c.getLong(4));}
    }

    // Called under the same write transaction as the batch update and pairing bookkeeping.
    static List<Long> unchanged(SQLiteDatabase db,List<Version> rows,TransferVisibility transfers){
        List<Long> ids=new ArrayList<>(rows.size());
        if(rows.isEmpty())return ids;
        Map<Long,Version> expected=new HashMap<>();
        String[] args=new String[rows.size()];
        int n=0;
        for(Version row:rows){expected.put(row.id,row);args[n++]=Long.toString(row.id);}
        try(Cursor c=db.rawQuery("SELECT id,uri,path,size,date_modified FROM media WHERE id IN("
                +BulkMetadataEdit.marks(n)+") AND offline=0 AND "+OfflineIdentity.ELIGIBLE,args)){
            while(c.moveToNext()){
                Version now=Version.read(c);
                if(now.equals(expected.get(now.id))&&!transfers.protects(now.id))ids.add(now.id);
            }
        }
        return ids;
    }

    static int markMissing(SQLiteDatabase db,List<Long> ids){
        if(ids.isEmpty())return 0;
        var values=new ContentValues();values.put("offline",1);
        return db.update("media",values,"offline=0 AND id IN("+BulkMetadataEdit.marks(ids.size())+") AND "
                +OfflineIdentity.ELIGIBLE,ids.stream().map(String::valueOf).toArray(String[]::new));
    }

    interface Probe {boolean available(Models.MediaItem image)throws Exception;}
    static boolean available(Context c,Models.MediaItem m)throws Exception{return new OfflineProbe(c).available(m);}
    static int reconcile(Context c,Probe probe)throws Exception{
        return run(c,false,null,new TaskUi.Progress(null,null),probe).missing;
    }

    static final class Result {
        int checked,missing,restored,skipped,failed;
        boolean cancelled;
        String summary(){
            return (cancelled?"已停止 · ":"")+"已检查 "+checked+" 项，恢复 "+restored+" 项，新增离线 "+missing+" 项"
                    +(skipped>0?"，跳过 "+skipped+" 项":"")+(failed>0?"，检查失败 "+failed+" 项":"");
        }
    }

    static void granted(Context context,Uri root){
        if(root==null||!"com.android.externalstorage.documents".equals(root.getAuthority())
                ||!DocumentsContract.isTreeUri(root))return;
        if(ScanFolder.fromDocument(DocumentsContract.getTreeDocumentId(root))==null)return;
        Context app=context.getApplicationContext();
        TaskUi.worker.execute(()->{
            try{
                run(app,false,null,new TaskUi.Progress(null,null),null,root);
            }catch(Exception error){android.util.Log.w("OfflineMedia","目录复查未完成",error);}
        });
    }

    static void start(Activity a,boolean full,List<Long> selection,boolean pull){
        List<Long> ids=selection==null?null:new ArrayList<>(new LinkedHashSet<>(selection));
        TaskUi.run(a,full?"完整检查媒体":ids==null?"重新检查离线媒体":"重新检查所选媒体",p->{
            Result result=run(a.getApplicationContext(),full,ids,p,null);
            if(pull&&!result.cancelled&&(MediaScanner.canRead(a,false)||MediaScanner.canRead(a,true)
                    ||!new StorageAccess(a).roots().isEmpty())&&!ScanService.request(a))
                return result.summary()+"。快速扫描未启动，请重试。";
            return result.summary();
        },ids==null?null:()->BaseGalleryActivity.clearSubmittedSelection(a,ids));
    }

    static void changed(Context c){
        c.sendBroadcast(new Intent(c.getPackageName()+".FILES_CHANGED").setPackage(c.getPackageName()));
    }

    // Only sparse rechecks use the partial index. Full and selected checks seek the rowid.
    static String pageSql(String scope,boolean offlineOnly){
        String access=offlineOnly?"INDEXED BY idx_media_offline_id":"NOT INDEXED";
        return "SELECT id,uri,path,size,date_modified,offline,name,volume,relative_path,is_video,hash,width,height,date_taken"
                +" FROM media "+access+" WHERE "+scope+" AND "+OfflineIdentity.ELIGIBLE+" ORDER BY id LIMIT "+PAGE;
    }

    private static List<Models.MediaItem> page(SQLiteDatabase sql,String scope,String[] args,boolean offlineOnly){
        var list=new ArrayList<Models.MediaItem>();
        try(Cursor c=sql.rawQuery(pageSql(scope,offlineOnly),args)){
            while(c.moveToNext()){
                var m=new Models.MediaItem();
                m.id=c.getLong(0);m.uri=c.getString(1);m.path=c.getString(2);m.size=c.getLong(3);
                m.dateModified=c.getLong(4);m.offline=c.getInt(5)!=0;m.name=c.getString(6);
                m.volume=c.getString(7);m.relativePath=c.getString(8);m.video=c.getInt(9)!=0;m.hash=c.getString(10);
                m.width=c.getInt(11);m.height=c.getInt(12);
                m.dateTaken=c.getLong(13);list.add(m);
            }
        }
        return list;
    }

    static Result run(Context c,boolean full,List<Long> ids,TaskUi.Progress p,Probe custom)throws Exception{
        return run(c,full,ids,p,custom,null);
    }

    private static Result run(Context c,boolean full,List<Long> ids,TaskUi.Progress p,Probe custom,Uri grant)throws Exception{
        String tree=grant==null?null:DocumentsContract.getTreeDocumentId(grant);
        var library=AppDatabase.get(c);
        var sql=library.getWritableDatabase();
        var transfers=new TransferVisibility(library);
        var probe=new OfflineProbe(c);
        var result=new Result();
        var rules=FolderRules.Matcher.load(c,sql);
        long last=0;
        String filter=custom!=null?"offline=0 AND ":full?"":"offline=1 AND ";
        long end=android.database.DatabaseUtils.longForQuery(sql,"SELECT IFNULL(MAX(id),0) FROM media",null);
        try{
            for(int offset=0;ids==null||offset<ids.size();offset+=PAGE){
                if(p.cancelled||Thread.currentThread().isInterrupted()){result.cancelled=true;break;}
                List<Models.MediaItem> rows;
                if(ids!=null){
                    String[] args=ids.subList(offset,Math.min(offset+PAGE,ids.size())).stream().map(String::valueOf).toArray(String[]::new);
                    rows=page(sql,"offline=1 AND id IN("+BulkMetadataEdit.marks(args.length)+")",args,false);
                    result.skipped+=args.length-rows.size();
                }else{
                    rows=page(sql,filter+"id>? AND id<=?",new String[]{""+last,""+end},!full&&custom==null);
                    if(rows.isEmpty())break;
                    last=rows.get(rows.size()-1).id;
                }
                p.set("已检查 "+result.checked+" 项 · 已恢复 "+result.restored+" 项");
                if(custom==null)probe.prepare(rows,p);
                var missing=new ArrayList<Version>();
                var returning=new LinkedHashMap<Models.MediaItem,OfflineIdentity.Proof>();
                for(var m:rows){
                    if(p.cancelled||Thread.currentThread().isInterrupted()){result.cancelled=true;break;}
                    try{
                        if(tree!=null&&ScanDirectories.documentId(tree,new ScanFolder(m.volume,m.relativePath))==null)continue;
                        if(transfers.protects(m.id)||transfers.hides(m.path)||rules.isExcluded(m)){
                            result.skipped++;continue;
                        }
                        if(m.offline){
                            var proof=probe.returned(m,p,grant);
                            if(proof!=null)returning.put(m,proof);
                        }else if(!(custom!=null?custom.available(m):probe.available(m)))missing.add(Version.of(m));
                    }catch(Exception problem){
                        if(p.cancelled||Thread.currentThread().isInterrupted()){result.cancelled=true;break;}
                        result.failed++;
                    }
                    result.checked++;
                    if((result.checked&63)==0)p.set("已检查 "+result.checked+" 项 · 已恢复 "+result.restored+" 项");
                }
                if(result.cancelled||p.cancelled||Thread.currentThread().isInterrupted()){result.cancelled=true;break;}
                if(missing.isEmpty()&&returning.isEmpty())continue;
                synchronized(SidecarManager.LOCK){
                    sql.beginTransactionNonExclusive();
                    int lost=0,back=0;
                    try{
                        lost=markMissing(sql,unchanged(sql,missing,transfers));
                        for(var m:returning.keySet()){
                            if(transfers.protects(m.id)||transfers.hides(m.path))continue;
                            back+=restore(sql,m,grant,returning.get(m));
                        }
                        sql.setTransactionSuccessful();
                    }finally{sql.endTransaction();}
                    result.missing+=lost;result.restored+=back;
                    result.skipped+=missing.size()+returning.size()-lost-back;
                }
            }
        }finally{
            if(result.missing+result.restored>0)changed(c);
        }
        return result;
    }

    private static int restore(SQLiteDatabase sql,Models.MediaItem m,Uri grant,OfflineIdentity.Proof proof){
        var match=OfflineIdentity.candidate(sql,m);
        String location=OfflineProbe.location(m,grant);
        if(!proof.before().equals(match)||!proof.current(m,location))return 0;
        var values=new ContentValues();
        values.put("offline",0);
        if(m.dateModified>0&&m.dateModified!=match.modified()){
            values.put("date_modified",m.dateModified);
            values.put("effective_time",m.dateTaken>0?m.dateTaken:m.dateModified);
        }else if(m.dateModified<=0)m.dateModified=match.modified();
        if(grant!=null&&!location.equals(m.uri)){
            String parent=ScanDirectories.documentId(DocumentsContract.getTreeDocumentId(grant),
                    new ScanFolder(m.volume,m.relativePath));
            values.put("document_parent",DocumentsContract.buildDocumentUriUsingTree(grant,parent).toString());
        }
        values.put("uri",location);
        int updated=sql.update("media",values,"id=? AND path IS ? AND offline=1 AND "+OfflineIdentity.ELIGIBLE
                +" AND NOT EXISTS(SELECT 1 FROM media live WHERE live.id<>? AND live.uri=?)"
                +" AND NOT EXISTS(SELECT 1 FROM media live WHERE live.volume=? COLLATE NOCASE AND live.folder_key=?"
                +" AND live.name=? AND live.deleted=0 AND live.offline=0)",
                new String[]{""+m.id,m.path,""+m.id,location,m.volume,FolderUtils.normalize(m.relativePath),m.name});
        if(updated>0&&BackupMedia.validDigest(m.hash)){
            m.uri=location;
            BackupMedia.attachDerived(sql,m.id,m.hash,m);
        }
        return updated;
    }
}
