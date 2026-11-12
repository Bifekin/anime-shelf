package com.animeshelf.app;

import android.content.Context;
import android.media.MediaScannerConnection;
import java.io.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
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

    static void restore(Context context,VaultRepository vault,JSONObject asset,String chosenDirectory)throws Exception{
        String origin=asset.optString("originalDirectory","");
        if(origin.isEmpty())origin=chosenDirectory;
        if(origin==null||origin.isEmpty())throw new IOException("缺少原目录，请手动选择");
        File folder=directory(origin,StorageAccess.allFilesAccess());
        if(!folder.isDirectory()||!folder.canRead())throw new IOException("原目录不可访问，请核对目录和统一文件授权");
        verifyOutsideVault(folder);
        File image=restorePair(vault,asset,folder);
        if(!"ORPHAN".equals(asset.optString("status")))
            try{MediaScannerConnection.scanFile(context,new String[]{image.getAbsolutePath()},null,null);}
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
        File[] existing=folder.listFiles();
        if(existing==null)throw new IOException("原目录不可读取");
        if(xmp==null&&!"ORPHAN".equals(asset.optString("status")))for(File file:existing){
            String base=SidecarManager.baseName(file.getName());
            if(VaultSources.isXmp(file.getName())&&(base.equalsIgnoreCase(stem)||base.equalsIgnoreCase(name)))
                throw new IOException("原目录已有同名 XMP，无法确认配对");
        }
        for(Part part:parts){
            VaultRepository.validateName(part.target.getName());
            for(File file:existing){
                boolean otherCase=file.getName().equalsIgnoreCase(part.target.getName())&&!file.getName().equals(part.target.getName());
                if(otherCase)throw new IOException("原目录存在同名文件，未覆盖："+file.getName());
            }
            if(xmp!=null&&part.role.equals("xmp"))for(File file:existing){
                if(!file.equals(part.target)&&VaultSources.isXmp(file.getName())){
                    String base=SidecarManager.baseName(file.getName());
                    if(base.equalsIgnoreCase(stem)||base.equalsIgnoreCase(name))throw new IOException("原目录存在同名 XMP，未覆盖");
                }
            }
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
