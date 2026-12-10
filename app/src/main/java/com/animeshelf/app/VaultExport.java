package com.animeshelf.app;

import java.io.*;
import java.security.MessageDigest;
import java.security.DigestOutputStream;
import android.net.Uri;
import java.util.*;
import com.animeshelf.app.security.VaultCrypto;
import org.json.JSONObject;

final class VaultExport {
    static final class Session {
        private final VaultRepository vault;
        private final VaultFiles.Saf root;
        private final Map<String, VaultFiles.Saf> directories = new HashMap<>();
        private final Map<String, Set<String>> dirNames = new HashMap<>();

        Session(VaultRepository vault, VaultFiles.Saf root) throws Exception {
            this.vault = vault;
            this.root = root;
            if (vault.files instanceof VaultFiles.Saf) {
                String destination = android.provider.DocumentsContract.getDocumentId(root.root);
                String storage = android.provider.DocumentsContract.getDocumentId(((VaultFiles.Saf) vault.files).root);
                if (destination.equalsIgnoreCase(storage)
                        || destination.regionMatches(true, 0, storage + "/", 0, storage.length() + 1))
                    throw new IOException("请选择保险箱之外的导出目录");
            }
            Set<String> rootNames = new LinkedHashSet<>(root.names());
            if (rootNames.contains(VaultRepository.HEADER)) throw new IOException("不能把明文导出到保险箱目录");
            directories.put("", root);
            dirNames.put("", rootNames);
        }

        private VaultFiles.Saf resolveDirectory(String path) throws Exception {
            VaultFiles.Saf cached = directories.get(path);
            if (cached != null) return cached;
            VaultFiles.Saf current = root;
            StringBuilder prefix = new StringBuilder();
            for (String segment : path.split("/")) {
                if (prefix.length() > 0) prefix.append('/');
                prefix.append(segment);
                String key = prefix.toString();
                VaultFiles.Saf next = directories.get(key);
                if (next == null) {
                    next = current.directory(segment);
                    Set<String> nextNames = new LinkedHashSet<>(next.names());
                    if (nextNames.contains(VaultRepository.HEADER)) throw new IOException("目标包含保险箱目录");
                    directories.put(key, next);
                    dirNames.put(key, nextNames);
                }
                current = next;
            }
            return current;
        }

        private record Target(VaultFiles.Saf folder,String path,String imageName,String sidecarName){}

        private synchronized Target reserve(JSONObject asset)throws Exception{
            JSONObject xmp=asset.optJSONObject("xmp");
            String path=asset.getString("directory");
            VaultFiles.Saf folder=resolveDirectory(path);
            Set<String> names=dirNames.get(path);
            String name=asset.getString("name"),base=SidecarManager.baseName(name),extension=name.substring(base.length());
            String xmpName=xmp==null?"":xmp.getString("name");
            String xmpExtension=xmp==null?"":xmpName.substring(xmpName.lastIndexOf('.'));
            String stem=base;
            for(int suffix=1;occupied(names,stem,extension,xmpExtension);suffix++){
                if(suffix>10000)throw new IOException("目标目录存在过多重名文件");
                stem=base+" ("+suffix+")";
            }
            String media=stem+extension,sidecar=xmp==null?null:stem+xmpExtension;
            VaultRepository.validateName(media);
            if(sidecar!=null)VaultRepository.validateName(sidecar);
            names.add(media);
            if(sidecar!=null)names.add(sidecar);
            return new Target(folder,path,media,sidecar);
        }

        String write(JSONObject asset)throws Exception{
            String id=asset.getString("id");
            Target target=reserve(asset);
            List<Created> outputs=new ArrayList<>(2);
            try{
                writeComponent(vault,target.folder(),id,"primary",asset.getJSONObject("primary"),target.imageName(),outputs);
                if(target.sidecarName()!=null)
                    writeComponent(vault,target.folder(),id,"xmp",asset.getJSONObject("xmp"),target.sidecarName(),outputs);
            }catch(Exception failure){
                for(Created output:outputs){
                    try{target.folder().discardCreated(output.uri(),output.name());}
                    catch(Exception cleanup){failure.addSuppressed(cleanup);}
                }
                throw new IOException("另存副本未完成，请核对目标目录。保险箱正本已保留。",failure);
            }
            return (target.path().isEmpty()?"":target.path()+"/")+target.imageName();
        }
    }

    static Session session(VaultRepository vault, VaultFiles.Saf root) throws Exception {
        return new Session(vault, root);
    }

    private static boolean occupied(Set<String> names, String stem, String extension, String xmpExtension) {
        for (String name : names) if (name.equalsIgnoreCase(stem + extension)
                || name.equalsIgnoreCase(stem + ".xmp")
                || !xmpExtension.isEmpty() && SidecarManager.baseName(name).equalsIgnoreCase(stem)) return true;
        return false;
    }

    private record Created(Uri uri,String name){}

    private static void writeComponent(VaultRepository vault,VaultFiles.Saf folder,String id,String role,
                                       JSONObject ref,String name,List<Created> outputs)throws Exception{
        Uri document=folder.createDocument(name);
        outputs.add(new Created(document,name));
        MessageDigest digest=MessageDigest.getInstance("SHA-256");
        OutputStream target=folder.resolver.openOutputStream(document,"w");
        if(target==null)throw new IOException("无法写入导出文件");
        try(DigestOutputStream out=new DigestOutputStream(target,digest)){
            vault.readObject(id,role,ref,out);
        }
        if(!MessageDigest.isEqual(digest.digest(),VaultCrypto.decode(ref.getString("sha"),32)))
            throw new IOException("导出内容摘要不匹配");
    }

    private VaultExport() {}
}
