package com.animeshelf.app;

import android.content.Context;
import android.media.MediaScannerConnection;
import java.io.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import com.animeshelf.app.security.VaultCrypto;
import org.json.JSONObject;

/** Publish an authenticated asset to its local original directory without overwriting files. */
final class VaultOriginal {
    static File directory(String document) throws IOException {
        return directory(document,false);
    }

    private static File directory(String document,boolean create) throws IOException {
        int separator=document.indexOf(':');
        if(separator<=0)throw new IOException("无法识别原目录");
        String volume=document.substring(0,separator), path=document.substring(separator+1);
        if(!volume.matches("[A-Za-z0-9_-]+"))throw new IOException("原存储卷无效");
        if("home".equalsIgnoreCase(volume)){volume="primary";path="Documents"+(path.isEmpty()?"":"/"+path);}
        File root=StoragePaths.root(volume).getCanonicalFile(), folder=root;
        if(!path.isEmpty())for(String segment:path.split("/",-1)){
            VaultRepository.validateName(segment);
            if(folder.equals(root)&&segment.equalsIgnoreCase("Android"))throw new IOException("不支持还原到应用专属目录");
            folder=new File(folder,segment);
            if(Files.isSymbolicLink(folder.toPath()))throw new IOException("原目录路径已变化");
        }
        if(!folder.getCanonicalFile().equals(folder))throw new IOException("无法核实原目录");
        if(create&&!exists(folder)){
            verifyOutsideVault(folder);
            if(!root.isDirectory())throw new IOException("原存储卷未连接，无法重建原目录");
            Files.createDirectories(folder.toPath());
            if(!directory(document).equals(folder))throw new IOException("原目录路径已变化");
        }
        return folder;
    }

    private static void verifyOutsideVault(File folder)throws IOException{
        for(File parent=folder;parent!=null;parent=parent.getParentFile()){
            if(exists(new File(parent,VaultRepository.HEADER)))throw new IOException("不能还原明文到保险箱目录");
        }
    }

    static final int RESTORE_BATCH_SIZE=VaultBatch.SIZE;

    static void restore(Context context,VaultRepository vault,JSONObject asset,String chosenDirectory)throws Exception{
        List<String> scans=new ArrayList<>(1);
        restore(vault,asset,chosenDirectory,scans);
        scan(context,scans);
    }

    static String restoreBatch(Context context,VaultRepository vault,List<JSONObject> assets,String directory)throws Exception{
        int restored=0;
        List<String> errors=new ArrayList<>();
        for(int start=0;start<assets.size();start+=RESTORE_BATCH_SIZE){
            List<JSONObject> batch=assets.subList(start,Math.min(start+RESTORE_BATCH_SIZE,assets.size()));
            Map<String,String> names=new LinkedHashMap<>();
            for(JSONObject asset:batch)names.put(asset.getString("id"),asset.optString("name"));
            List<String> scans=Collections.synchronizedList(new ArrayList<>(batch.size()));
            try{
                Map<String,Exception> failed=vault.restoreAndRemove(new ArrayList<>(names.keySet()),
                        asset->restoreLane(asset,directory),asset->restore(vault,asset,directory,scans));
                restored+=names.size()-failed.size();
                for(var result:failed.entrySet()){
                    if(errors.size()>=8)break;
                    errors.add(names.get(result.getKey())+" · "+SidecarManager.message(result.getValue()));
                }
            }catch(Exception commitFailure){
                errors.add("本批索引未能确认。已写回的文件可在原目录核对。"+SidecarManager.message(commitFailure));
                break;
            }finally{scan(context,scans);}
        }
        return "已移出并还原 "+restored+" / "+assets.size()+" 项"
                +(errors.isEmpty()?"":"\n\n"+String.join("\n",errors));
    }

    private static void restore(VaultRepository vault,JSONObject asset,String chosenDirectory,List<String> scans)throws Exception{
        String origin=chosenDirectory!=null?chosenDirectory:asset.optString("originalDirectory","");
        if(origin==null||origin.isEmpty())throw new IOException("缺少原目录，请手动选择");
        File folder=directory(origin,StorageAccess.allFilesAccess());
        if(!folder.isDirectory()||!folder.canRead())throw new IOException("原目录不可访问，请核对目录和统一文件授权");
        verifyOutsideVault(folder);
        File image=restorePair(vault,asset,folder);
        if(!"ORPHAN".equals(asset.optString("status")))scans.add(image.getAbsolutePath());
    }

    private static String restoreLane(JSONObject asset,String chosenDirectory){
        String origin=chosenDirectory!=null?chosenDirectory:asset.optString("originalDirectory","");
        String name=asset.optString("name");
        int dot=name.indexOf('.');
        String prefix=dot<0?name:name.substring(0,dot);
        try{return (directory(origin).getPath()+"/"+prefix).toLowerCase(Locale.ROOT);}
        catch(IOException invalid){return "";}
    }

    private static void scan(Context context,List<String> paths){
        if(paths.isEmpty())return;
        try{MediaScannerConnection.scanFile(context,paths.toArray(new String[0]),null,null);}
        catch(RuntimeException unavailable){android.util.Log.w("VaultOriginal","Media index refresh unavailable");}
    }

    static File restorePair(VaultRepository vault,JSONObject asset,File folder)throws Exception{
        String id=asset.getString("id"), name=asset.getString("name"), stem=SidecarManager.baseName(name);
        JSONObject primary=asset.getJSONObject("primary"), xmp=asset.optJSONObject("xmp");
        List<Part> parts=new ArrayList<>();
        parts.add(new Part("primary",primary,new File(folder,name),asset.optLong("modified",0)));
        if(xmp!=null){
            String oldXmp=xmp.getString("name");
            String sidecar=stem+".xmp";
            if(name.equals(primary.getString("name"))&&(oldXmp.equalsIgnoreCase(sidecar)||oldXmp.equalsIgnoreCase(name+".xmp")))
                sidecar=oldXmp;
            else if(VaultSources.isXmp(oldXmp))sidecar=stem+oldXmp.substring(oldXmp.lastIndexOf('.'));
            parts.add(new Part("xmp",xmp,new File(folder,sidecar),xmp.optLong("modified",0)));
        }
        for(Part part:parts)VaultRepository.validateName(part.target.getName());
        String[] existing=folder.list();
        if(existing==null)throw new IOException("原目录不可读取");
        String sidecar=xmp==null?null:parts.get(1).target.getName();
        for(String filename:existing){
            for(Part part:parts){
                String expected=part.target.getName();
                if(filename.equalsIgnoreCase(expected)&&!filename.equals(expected))
                    throw new IOException("原目录存在同名文件，未覆盖："+filename);
            }
            if(!filename.equals(sidecar)&&VaultSources.isXmp(filename)&&(sidecar!=null||!"ORPHAN".equals(asset.optString("status")))){
                String base=SidecarManager.baseName(filename);
                if(base.equalsIgnoreCase(stem)||base.equalsIgnoreCase(name))
                    throw new IOException(sidecar==null?"原目录已有同名 XMP，无法确认配对":"原目录存在同名 XMP，未覆盖");
            }
        }
        for(Part part:parts){
            if(exists(part.target))verify(part,part.target);
            else if(part.modified<=0)throw new IOException("缺少原始修改时间，未写入："+part.target.getName());
        }
        try{
            for(Part part:parts){
                if(exists(part.target)){vault.readObject(id,part.role,part.reference,null);continue;}
                if(!folder.canWrite())throw new IOException("无法写入原目录，请检查统一文件授权");
                part.temp=File.createTempFile(".animeshelf-restore-",".tmp",folder);
                try(FileOutputStream out=new FileOutputStream(part.temp)){
                    vault.readObject(id,part.role,part.reference,out);
                    out.getFD().sync();
                }
                if(!part.temp.setLastModified(part.modified)||part.temp.lastModified()!=part.modified)
                    throw new IOException("原存储无法保留修改时间，保险箱副本已保留");
                verify(part,part.temp);
            }
            for(Part part:parts){
                if(part.temp!=null)Files.move(part.temp.toPath(),part.target.toPath());
                verify(part,part.target);
            }
            return parts.get(0).target;
        }finally{
            for(Part part:parts)if(part.temp!=null)part.temp.delete();
        }
    }

    private static boolean exists(File file){return Files.exists(file.toPath(),LinkOption.NOFOLLOW_LINKS);}

    private static void verify(Part part,File file)throws Exception{
        if(Files.isSymbolicLink(file.toPath())||!file.isFile()||file.length()!=part.reference.getLong("length"))
            throw new IOException("原目录已有不同文件，未覆盖："+part.target.getName());
        try(InputStream in=new FileInputStream(file)){
            if(!MessageDigest.isEqual(VaultArchive.digest(in),VaultCrypto.decode(part.reference.getString("sha"),32)))
                throw new IOException("原目录已有不同文件，未覆盖："+part.target.getName());
        }
        if(part.modified>0&&file.lastModified()!=part.modified)
            throw new IOException("修改时间不一致，原文件与保险箱副本均已保留："+part.target.getName());
    }

    private static final class Part{
        final String role;
        final JSONObject reference;
        final File target;
        final long modified;
        File temp;
        Part(String role,JSONObject reference,File target,long modified){
            this.role=role;this.reference=reference;this.target=target;this.modified=modified;
        }
    }
    private VaultOriginal(){}
}
