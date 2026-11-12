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

    static void move(Context context,VaultRepository vault,VaultRepository.Source source)throws Exception{
        if(!canMove(source))throw new IOException("无法核实原位置、修改时间或 XMP。请从普通图库或已授权的文件夹移入。");
        synchronized(SidecarManager.LOCK){
            Local local=source.localOriginal==null?null:new Local(source);
            String imageHash=hash(source.primary), xmpHash=source.xmp==null?null:hash(source.xmp);
            checkSavedMetadata(context,source,xmpHash);
            JSONObject match=null;
            for(JSONObject asset:vault.assets())if(sameSource(asset,source,imageHash,xmpHash)){match=asset;break;}
            if(match==null){
                vault.importSources(Collections.singletonList(source));
                for(JSONObject asset:vault.assets())if(asset.getString("id").equals(source.committedAsset)){match=asset;break;}
            }
            if(match==null)throw new IOException("保险箱提交记录不可用，原文件未移除");
            try(VaultRepository recovered=vault.reopenCopy(vault.files)){
                if(recovered.fallback())throw new IOException("保险箱索引发生回退，原文件未移除");
                JSONObject verified=null;
                String id=match.getString("id");
                for(JSONObject asset:recovered.assets())if(id.equals(asset.getString("id"))){verified=asset;break;}
                if(verified==null||!sameSource(verified,source,imageHash,xmpHash))
                    throw new IOException("保险箱读回校验失败，原文件未移除");
                if(local==null)VaultSources.cleanVerifiedOriginal(context,recovered,source,verified);
                else local.remove(context,recovered,source,verified);
            }
        }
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

    static void forgetOriginal(Context context,VaultRepository.Source source,Uri uri)throws Exception{
        String path=sourcePath(source);
        String where="deleted=0 AND (path=? OR uri=? OR uri=?)";
        String[] args={path,source.galleryUri==null?"":source.galleryUri,uri==null?"":uri.toString()};
        AppDatabase db=AppDatabase.get(context);
        List<String> cached=new ArrayList<>();
        try(Cursor rows=db.getReadableDatabase().rawQuery("SELECT uri FROM media WHERE "+where,args)){
            while(rows.moveToNext())cached.add(rows.getString(0));
        }
        db.getWritableDatabase().delete("media",where,args);
        try{if(!cached.isEmpty())ThumbnailLoader.invalidate(context,cached);}
        catch(Exception unavailable){android.util.Log.w("VaultMove","Thumbnail cache refresh unavailable");}
        try{MediaScannerConnection.scanFile(context,new String[]{path},null,null);}
        catch(RuntimeException unavailable){android.util.Log.w("VaultMove","Media index refresh unavailable");}
        context.sendBroadcast(new Intent(context.getPackageName()+".FILES_CHANGED").setPackage(context.getPackageName()));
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
            File[] entries=folder.listFiles();
            if(entries==null)throw new IOException("无法核对原目录");
            List<File> sidecars=new ArrayList<>();
            int siblings=0;
            String stem=SidecarManager.baseName(source.name);
            for(File file:entries){
                if(!file.isFile())continue;
                String base=SidecarManager.baseName(file.getName());
                if(VaultSources.isXmp(file.getName())){
                    if(base.equalsIgnoreCase(stem)||base.equalsIgnoreCase(source.name))sidecars.add(file);
                }else if(VaultSources.isImage(file.getName(),null)&&base.equalsIgnoreCase(stem))siblings++;
            }
            if(source.xmp==null&&!sidecars.isEmpty()||source.xmp!=null&&(siblings!=1||sidecars.size()!=1
                    ||!sidecars.get(0).getName().equals(source.xmpName)))
                throw new IOException("原目录的 XMP 关联不明确，原文件未移除");
            xmp=sidecars.isEmpty()?null:sidecars.get(0);
        }

        void remove(Context context,VaultRepository recovered,VaultRepository.Source source,JSONObject asset)throws Exception{
            Local current=new Local(source);
            String id=asset.getString("id");
            verify(recovered,id,"primary",asset.getJSONObject("primary"),current.image,source.modified);
            if(current.xmp!=null)verify(recovered,id,"xmp",asset.getJSONObject("xmp"),current.xmp,source.xmpModified);
            delete(current.image);
            forgetOriginal(context,source,Uri.fromFile(current.image));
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
