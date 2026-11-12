package com.animeshelf.app;

import java.util.*;

/** A directly scanned directory, with an empty path for a storage root. */
final class ScanFolder {
    final String volume,path;
    ScanFolder(String volume,String path){
        this.volume=volume==null||volume.isEmpty()||"external_primary".equalsIgnoreCase(volume)
                ?"primary":volume.toLowerCase(Locale.ROOT);
        String relative=path==null?"":path.replace('\\','/');
        this.path=relative.replaceAll("^/+|/+$","");
    }
    static ScanFolder fromDocument(String document){
        int split=document.indexOf(':');
        if(split<1)return null;
        String volume=document.substring(0,split),path=document.substring(split+1);
        if("home".equalsIgnoreCase(volume))return new ScanFolder("primary","Documents/"+path);
        return new ScanFolder(volume,path);
    }
    static List<ScanFolder> fromGallery(String key){
        int split=key.indexOf('|');
        if(split<1)return Collections.emptyList();
        return Collections.singletonList(new ScanFolder(key.substring(0,split),key.substring(split+1)));
    }
    String where(){
        return "volume=? COLLATE NOCASE AND folder_key=?"
                +(path.isEmpty()?" AND COALESCE(relative_path,'')=''":
                "未分类".equals(path)?" AND COALESCE(relative_path,'')<>''":"");
    }
    String[] args(){return new String[]{volume,FolderUtils.normalize(path)};}
    String[] args(long after){return new String[]{volume,FolderUtils.normalize(path),Long.toString(after)};}
    @Override public boolean equals(Object other){
        if(!(other instanceof ScanFolder))return false;
        ScanFolder folder=(ScanFolder)other;
        return volume.equals(folder.volume)&&path.equals(folder.path);
    }
    @Override public int hashCode(){return Objects.hash(volume,path);}
}
