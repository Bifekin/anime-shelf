package com.animeshelf.app;
import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.os.*;
import android.provider.MediaStore;
import java.io.*;
import java.util.*;

/** Read-only availability checks. Missing records retain all library relationships. */
final class OfflineMedia {
 static final java.util.concurrent.ExecutorService executor=java.util.concurrent.Executors.newSingleThreadExecutor();
 private static boolean checking;
 private static long lastCompleted=-60_000;
 static void request(Context context){
  if(checking||SystemClock.elapsedRealtime()-lastCompleted<60_000)return;
  checking=true;
  Context app=context.getApplicationContext();
  executor.execute(()->{
   int changed=0;
   try{changed=reconcile(app);}
   catch(Exception error){android.util.Log.w("OfflineMedia","Availability check failed",error);}
   finally{
    int updated=changed;
    new Handler(Looper.getMainLooper()).post(()->{
     checking=false;
     lastCompleted=SystemClock.elapsedRealtime();
     if(updated>0)app.sendBroadcast(new Intent(app.getPackageName()+".FILES_CHANGED").setPackage(app.getPackageName()));
    });
   }
  });
 }
 static boolean available(Context c,Models.MediaItem m)throws Exception{
  Uri uri=Uri.parse(m.uri);
  if("content".equals(uri.getScheme())&&"media".equals(uri.getAuthority())&&Build.VERSION.SDK_INT>=30){
   Bundle args=new Bundle();args.putInt(MediaStore.QUERY_ARG_MATCH_TRASHED,MediaStore.MATCH_INCLUDE);
   try(Cursor q=c.getContentResolver().query(uri,new String[]{MediaStore.MediaColumns.IS_TRASHED},args,null)){if(q!=null&&q.moveToFirst()&&q.getInt(0)!=0)return false;}
   catch(IllegalArgumentException|SecurityException unsupported){}
  }
  // Probe the indexed URI, never a thumbnail or image decoder. A corrupt but
  // accessible image remains online; cached thumbnails are irrelevant.
  if("file".equals(uri.getScheme())&&m.path!=null&&!m.path.isEmpty()){
   File local=new File(m.path);
   if(uri.equals(Uri.fromFile(local)))try(InputStream in=new FileInputStream(local)){return true;}catch(FileNotFoundException|SecurityException missing){return false;}
  }
  try(ParcelFileDescriptor fd=c.getContentResolver().openFileDescriptor(uri,"r")){return fd!=null;}
  catch(FileNotFoundException|SecurityException missing){return false;}
 }
 interface Probe {boolean available(Models.MediaItem m)throws Exception;}
 static int reconcile(Context c)throws Exception{return reconcile(c,m->available(c,m));}
 static int reconcile(Context c,Probe probe)throws Exception{
  AppDatabase db=AppDatabase.get(c);long after=0;int changed=0;
  while(true){if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("已停止核对");List<Models.MediaItem> rows=db.rawMedia("SELECT * FROM media WHERE id>? AND deleted=0 AND excluded=0 AND hidden=0 AND offline=0 AND id NOT IN(SELECT media_id FROM hidden_records WHERE state<>1) ORDER BY id LIMIT 128",new String[]{""+after});if(rows.isEmpty())break;
   for(Models.MediaItem m:rows){after=m.id;if(probe.available(m))continue;
    synchronized(SidecarManager.LOCK){ContentValues v=new ContentValues();v.put("offline",1);changed+=db.getWritableDatabase().update("media",v,"id=? AND uri=? AND path=? AND date_modified=? AND deleted=0 AND hidden=0 AND offline=0 AND NOT EXISTS(SELECT 1 FROM hidden_records h WHERE h.media_id=media.id AND h.state<>1) AND NOT EXISTS(SELECT 1 FROM file_journal j WHERE j.media_id=media.id AND j.status IN('STAGING','COMMITTED','PURGING'))",new String[]{""+m.id,m.uri,m.path,""+m.dateModified});}
   }
  }return changed;
 }
}
