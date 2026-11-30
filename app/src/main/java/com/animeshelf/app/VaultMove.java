package com.animeshelf.app;

import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.media.MediaScannerConnection;
import android.net.Uri;
import java.io.*;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.security.MessageDigest;
import java.util.*;
import org.json.JSONObject;

/** Publish a durable encrypted copy before removing the verified source files. */
final class VaultMove {
    static boolean canMove(VaultRepository.Source source){
        return source.originalDirectory!=null&&source.modified>0
                &&(source.localOriginal!=null||source.original!=null&&source.original.image!=null)
                &&(source.xmp==null||source.xmpModified>0)
                &&("ABSENT".equals(source.status)||"LINKED".equals(source.status));
    }

    record Entry(String id,VaultRepository.Source source) {}

    static void move(Context context,VaultRepository vault,VaultRepository.Source source)throws Exception{
        Map<String,Exception> errors=batch(context,vault,Collections.singletonList(new Entry(UUID.randomUUID().toString(),source)),
                ()->false,ready->{},(id,failure)->{});
        if(!errors.isEmpty())throw errors.values().iterator().next();
    }

    static Map<String,Exception> batch(Context context,VaultRepository vault,List<Entry> entries,
            java.util.function.BooleanSupplier stopped,java.util.function.IntConsumer prepared,
            java.util.function.BiConsumer<String,Exception> completed)throws Exception{
        Map<String,Exception> failures=new LinkedHashMap<>();
        if(stopped.getAsBoolean())return failures;
        Map<String,String> committed=vault.commitMoves(context,entries,failures,stopped,prepared);
        failures.forEach(completed);
        if(committed.isEmpty()||stopped.getAsBoolean())return failures;
        Changes changes=new Changes(context);
        try(VaultRepository recovered=vault.reopenCopy(vault.files)){
            if(recovered.fallback())throw new IOException("保险箱索引发生回退，原文件未移除");
            Map<String,JSONObject> assets=new HashMap<>();
            for(JSONObject asset:recovered.assets())assets.put(asset.getString("id"),asset);
            for(Entry entry:entries){
                if(stopped.getAsBoolean())break;
                String id=committed.get(entry.id());
                if(id==null)continue;
                Exception failure=null;
                try{
                    JSONObject asset=assets.get(id);
                    if(asset==null)throw new IOException("保险箱读回校验失败，原文件未移除");
                    if(!clean(context,recovered,entry,asset,changes,stopped))break;
                }catch(Exception error){failures.put(entry.id(),error);failure=error;}
                completed.accept(entry.id(),failure);
            }
        }finally{changes.flush();}
        return failures;
    }

    static JSONObject prepare(Context context,VaultRepository.Source source,List<JSONObject> matches)throws Exception{
        if(!canMove(source))throw new IOException("无法核实原位置、修改时间或 XMP。请从普通图库或已授权的文件夹移入。");
        if(source.localOriginal!=null)new Local(source);
        String xmpHash=source.xmp==null?null:hash(source.xmp);
        checkSavedMetadata(context,source,xmpHash);
        if(matches!=null){
            String imageHash=hash(source.primary);
            for(JSONObject asset:matches)if(sameSource(asset,source,imageHash,xmpHash))return asset;
        }
        return null;
    }

    static String location(VaultRepository.Source source){
        return source.originalDirectory+"\n"+source.name+"\n"+source.modified;
    }

    static String location(JSONObject asset){
        return asset.optString("originalDirectory")+"\n"+asset.optString("name")+"\n"+asset.optLong("modified");
    }

    private static boolean clean(Context context,VaultRepository recovered,Entry entry,JSONObject asset,Changes changes,
                                 java.util.function.BooleanSupplier stopped)throws Exception{
        VaultRepository.Source source=entry.source();
        JSONObject linked=asset.optJSONObject("xmp");
        if(!canMove(source)||!sameSource(asset,source,asset.getJSONObject("primary").getString("sha"),
                linked==null?null:linked.getString("sha"))||(source.xmp!=null)!=(linked!=null))
            throw new IOException("加密副本与原文件来源不匹配");
        boolean recover=hasMove(asset,entry.id());
        synchronized(SidecarManager.LOCK){
            if(stopped.getAsBoolean())return false;
            if(source.localOriginal==null)VaultSources.cleanVerifiedOriginal(context,recovered,source,asset,changes,recover);
            else{
                checkSavedMetadata(context,source,linked==null?null:linked.getString("sha"));
                Local.remove(context,recovered,source,asset,changes,recover);
            }
        }
        return true;
    }

    private static boolean hasMove(JSONObject asset,String item){
        org.json.JSONArray moves=asset.optJSONArray("moveItems");
        if(moves!=null)for(int i=0;i<moves.length();i++)if(item.equals(moves.optString(i)))return true;
        return false;
    }

    private static boolean sameSource(JSONObject asset,VaultRepository.Source source,String imageHash,String xmpHash)throws Exception{
        JSONObject xmp=asset.optJSONObject("xmp");
        return source.name.equals(asset.optString("name"))&&source.originalDirectory.equals(asset.optString("originalDirectory"))
                &&source.modified==asset.optLong("modified")&&imageHash.equals(asset.getJSONObject("primary").optString("sha"))
                &&(xmp==null?xmpHash==null:xmp.optString("sha").equals(xmpHash)
                &&xmp.optLong("modified",0)==source.xmpModified);
    }

    private static String hash(VaultRepository.Input source)throws Exception{
        try(InputStream in=source.open()){
            if(in==null)throw new IOException("无法读取源文件");
            return VaultCrypto.encode(VaultArchive.digest(in));
        }
    }

    static void checkSavedMetadata(Context context,VaultRepository.Source source,String xmpHash)throws Exception{
        String path=sourcePath(source);
        AppDatabase db=AppDatabase.get(context);
        StringBuilder hex=new StringBuilder();
        if(xmpHash!=null)for(byte b:VaultCrypto.decode(xmpHash,32)){
            hex.append(Character.forDigit((b&255)>>>4,16)).append(Character.forDigit(b&15,16));
        }
        try(Cursor rows=db.getReadableDatabase().rawQuery(
                "SELECT j.status,j.baseline_hash,EXISTS(SELECT 1 FROM file_journal f WHERE f.media_id=m.id"
                        +" AND f.status IN('STAGING','COMMITTED','PURGING')) FROM media m LEFT JOIN sidecar_jobs j"
                        +" ON j.media_id=m.id WHERE m.deleted=0 AND (m.path=? OR m.uri=?)",
                new String[]{path,source.galleryUri==null?"":source.galleryUri})){
            while(rows.moveToNext()){
                if(rows.getInt(2)!=0)throw new IOException("原图有未完成的文件操作，请先处理");
                if(!rows.isNull(0)&&!"SAVED".equals(rows.getString(0))
                        ||!rows.isNull(1)&&!rows.getString(1).contentEquals(hex))
                    throw new IOException("普通图库元数据尚未保存或 XMP 已变化，请先核对并保存");
            }
        }
    }

    static final class Changes {
        final Context context;
        final Set<String> cached=new LinkedHashSet<>(), paths=new LinkedHashSet<>();
        Changes(Context context){this.context=context;}
        void flush(){
            if(paths.isEmpty())return;
            try{if(!cached.isEmpty())ThumbnailLoader.invalidate(context,new ArrayList<>(cached));}
            catch(Exception unavailable){android.util.Log.w("VaultMove","Thumbnail cache refresh unavailable");}
            try{MediaScannerConnection.scanFile(context,paths.toArray(new String[0]),null,null);}
            catch(RuntimeException unavailable){android.util.Log.w("VaultMove","Media index refresh unavailable");}
            context.sendBroadcast(new Intent(context.getPackageName()+".FILES_CHANGED").setPackage(context.getPackageName()));
        }
    }

    static void forgetOriginal(Context context,VaultRepository.Source source,Uri uri,Changes changes)throws Exception{
        String path=sourcePath(source);
        String where="deleted=0 AND (path=? OR uri=? OR uri=?)";
        String[] args={path,source.galleryUri==null?"":source.galleryUri,uri==null?"":uri.toString()};
        AppDatabase db=AppDatabase.get(context);
        changes.paths.add(path);
        try(Cursor rows=db.getReadableDatabase().rawQuery("SELECT uri FROM media WHERE "+where,args)){
            while(rows.moveToNext())changes.cached.add(rows.getString(0));
        }
        db.getWritableDatabase().delete("media",where,args);
    }

    private static String sourcePath(VaultRepository.Source source)throws IOException{
        return source.localOriginal!=null?source.localOriginal.getAbsolutePath():
                new File(VaultOriginal.directory(source.originalDirectory),source.name).getAbsolutePath();
    }

    private static final class Local {
        final File image,xmp;
        Local(VaultRepository.Source source)throws Exception{
            image=source.localOriginal;
            File folder=image.getParentFile();
            if(folder==null||!folder.canWrite()||!image.getName().equals(source.name)
                    ||!image.getCanonicalFile().equals(image.getAbsoluteFile())
                    ||Files.isSymbolicLink(image.toPath())||!image.isFile()||image.lastModified()!=source.modified)
                throw new IOException("原文件位置、修改时间或写入权限已变化");
            String[] entries=folder.list();
            if(entries==null)throw new IOException("无法核对原目录");
            List<File> sidecars=new ArrayList<>();
            int siblings=0;
            String stem=SidecarManager.baseName(source.name);
            for(String name:entries){
                String base=SidecarManager.baseName(name);
                if(VaultSources.isXmp(name)){
                    if(base.equalsIgnoreCase(stem)||base.equalsIgnoreCase(source.name)){
                        File file=new File(folder,name);
                        if(file.isFile())sidecars.add(file);
                    }
                }else if(base.equalsIgnoreCase(stem)&&VaultSources.isImage(name,null)&&new File(folder,name).isFile())siblings++;
            }
            if(source.xmp==null&&!sidecars.isEmpty()||source.xmp!=null&&(siblings!=1||sidecars.size()!=1
                    ||!sidecars.get(0).getName().equals(source.xmpName)))
                throw new IOException("原目录的 XMP 关联不明确，原文件未移除");
            xmp=sidecars.isEmpty()?null:sidecars.get(0);
        }

        static void remove(Context context,VaultRepository recovered,VaultRepository.Source source,JSONObject asset,
                           Changes changes,boolean allowMissing)throws Exception{
            File image=source.localOriginal;
            String id=asset.getString("id");
            File folder=image.getParentFile();
            if(allowMissing&&folder!=null&&folder.isDirectory()&&folder.canRead()
                    &&folder.getCanonicalFile().equals(folder.getAbsoluteFile())
                    &&Files.notExists(image.toPath(),LinkOption.NOFOLLOW_LINKS)){
                recovered.readObject(id,"primary",asset.getJSONObject("primary"),null);
                if(source.xmp!=null){
                    recovered.readObject(id,"xmp",asset.getJSONObject("xmp"),null);
                    File sidecar=new File(folder,source.xmpName);
                    if(!Files.notExists(sidecar.toPath(),LinkOption.NOFOLLOW_LINKS)){
                        File[] others=folder.listFiles();
                        if(others==null)throw new IOException("无法核对原 XMP");
                        String stem=SidecarManager.baseName(source.name);
                        int related=0;
                        for(File file:others)if(file.isFile()&&(
                                SidecarManager.baseName(file.getName()).equalsIgnoreCase(stem)
                                ||VaultSources.isXmp(file.getName())&&SidecarManager.baseName(file.getName()).equalsIgnoreCase(source.name)))
                            related++;
                        if(related!=1)throw new IOException("原图已清理，但原 XMP 可能关联其他文件");
                        verify(recovered,id,"xmp",asset.getJSONObject("xmp"),sidecar,source.xmpModified);
                        delete(sidecar);
                    }
                }
                forgetOriginal(context,source,Uri.fromFile(image),changes);
                return;
            }
            Local current=new Local(source);
            verify(recovered,id,"primary",asset.getJSONObject("primary"),current.image,source.modified);
            if(current.xmp!=null)verify(recovered,id,"xmp",asset.getJSONObject("xmp"),current.xmp,source.xmpModified);
            delete(current.image);
            forgetOriginal(context,source,Uri.fromFile(current.image),changes);
            if(current.xmp!=null)try{
                verify(recovered,id,"xmp",asset.getJSONObject("xmp"),current.xmp,source.xmpModified);
                delete(current.xmp);
            }catch(Exception failure){throw new IOException("原图已隐藏，但原目录的 XMP 未能移除",failure);}
        }

        private static void verify(VaultRepository recovered,String id,String role,JSONObject ref,File file,long modified)throws Exception{
            recovered.readObject(id,role,ref,null);
            if(Files.isSymbolicLink(file.toPath())||!file.isFile()||modified>0&&file.lastModified()!=modified)
                throw new IOException("源文件已变化，未移除");
            try(InputStream in=new FileInputStream(file)){
                if(!MessageDigest.isEqual(VaultArchive.digest(in),VaultCrypto.decode(ref.getString("sha"),32)))
                    throw new IOException("源文件内容已变化，未移除");
            }
        }

        private static void delete(File file)throws IOException{
            Files.delete(file.toPath());
            if(Files.exists(file.toPath(),LinkOption.NOFOLLOW_LINKS))throw new IOException("源文件仍在原目录");
        }
    }
    private VaultMove(){}
}
