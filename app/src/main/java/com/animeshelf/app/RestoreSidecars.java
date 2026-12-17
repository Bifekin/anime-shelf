package com.animeshelf.app;

import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.*;
import java.util.function.LongSupplier;

/** Only directory names are reused. No parsed XMP, absence decision or file body is cached. */
final class RestoreSidecars {
    private static final int LIMIT=8;
    private static final long TTL_MS=3000;
    private final SidecarManager owner;
    private final StorageAccess access;
    private final LongSupplier clock;
    private final Map<String,Directory> recent=new LinkedHashMap<>(LIMIT,0.75f,true){
        @Override protected boolean removeEldestEntry(Map.Entry<String,Directory> e){return size()>LIMIT;}
    };

    record Stamp(FileTime modified,long size,String key) {}
    private record Directory(Stamp stamp,long time,SidecarManager.IndexedSidecars files,Map<String,String> owners) {}
    record Match(StorageAccess.Ref dir,StorageAccess.Ref ref,Stamp directory,Stamp file,boolean dual,
                 StorageAccess.Ref original,Stamp source,boolean exclusive) {}

    RestoreSidecars(SidecarManager manager){this(manager,()->System.nanoTime()/1_000_000L);}
    RestoreSidecars(SidecarManager manager,LongSupplier clock){
        this.owner=manager;
        this.access=manager.access;
        this.clock=clock;
    }
    void clear(){recent.clear();}
    void forget(StorageAccess.Ref dir){recent.remove(dir.token());}

    static Stamp stamp(File path,boolean directory)throws IOException{
        var attrs=Files.readAttributes(path.toPath(),BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
        if(directory?!attrs.isDirectory():!attrs.isRegularFile())throw new IOException("原文件或目录已变化");
        return new Stamp(attrs.lastModifiedTime(),attrs.size(),Objects.toString(attrs.fileKey(),attrs.creationTime().toString()));
    }

    Match find(StorageAccess.Ref dir,Models.MediaItem media,boolean reuse)throws Exception{
        return find(dir,media,reuse,false);
    }

    // Index both possible spellings. For "a.jpg.xmp", "a.jpg" is a legacy owner and
    // "a.jpg.png" a canonical owner. Even an unindexed sibling rules out a grouped restore.
    private static Map<String,String> owners(Map<String,StorageAccess.Ref> entries){
        Map<String,String> result=new HashMap<>();
        for(String name:entries.keySet()){
            String lower=name.toLowerCase(Locale.ROOT);
            if(lower.endsWith(".xmp")||lower.endsWith(".asxmp")||StorageAccess.isPartFileName(lower))continue;
            String stem=SidecarManager.baseName(lower);
            recordOwner(result,stem,name);
            if(!lower.equals(stem))recordOwner(result,lower,name);
        }
        return result;
    }

    private static void recordOwner(Map<String,String> owners,String stem,String name){
        if(owners.putIfAbsent(stem,name)!=null)owners.put(stem,"");
    }

    Match find(StorageAccess.Ref dir,Models.MediaItem media,boolean reuse,boolean checkOwner)throws Exception{
        String key=dir.token();
        try{
            Stamp current=dir.file==null?null:stamp(dir.file,true);
            Directory cached=reuse&&current!=null?recent.get(key):null;
            long now=clock.getAsLong();
            String canonical=SidecarManager.canonicalName(media),legacy=SidecarManager.legacyName(media);
            StorageAccess.Ref a=null,b=null,original=null;
            Map<String,String> owners=null;
            if(cached!=null&&(!checkOwner||cached.owners!=null)&&cached.stamp.equals(current)&&now>=cached.time&&now-cached.time<TTL_MS){
                owners=cached.owners;
                a=cached.files.named(canonical);
                b=SidecarManager.named(cached.files,legacy);
                // Detect disappearance and a freshly created alternative even on coarse directory clocks.
                if(!presentAsExpected(dir.file,canonical,a)||!presentAsExpected(dir.file,legacy,b))a=b=null;
            }
            // A negative cache hit can never authorize clearing the library. Re-enumerate both
            // spellings (including case variants) and require a complete SAF listing for each item.
            if(a==null&&b==null){
                recent.remove(key);
                String sourceName=media.hidden?new File(media.path).getName():media.name;
                var entries=access.listForRestore(dir,sourceName);
                owner.directoryListings++;
                var files=new SidecarManager.IndexedSidecars(entries,false);
                a=files.named(canonical);
                b=SidecarManager.named(files,legacy);
                if(a==null&&b==null)original=entries.get(sourceName);
                owners=checkOwner&&current!=null?owners(entries):null;
                if(reuse&&current!=null)recent.put(key,new Directory(current,now,files,owners));
            }
            var ref=SidecarManager.paired(access,a,b);
            Stamp file=ref!=null&&ref.file!=null?stamp(ref.file,false):null;
            Stamp source=original==null||original.file==null?null:stamp(original.file,false);
            boolean exclusive=owners!=null&&a!=null&&b==null&&a.file!=null&&a.file.getName().equals(canonical)
                    &&media.name.equals(owners.get(SidecarManager.baseName(media.name).toLowerCase(Locale.ROOT)));
            return new Match(dir,ref,current,file,a!=null&&b!=null,original,source,exclusive);
        }catch(Exception e){recent.remove(key);throw e;}
    }

    private static boolean presentAsExpected(File dir,String name,StorageAccess.Ref ref){
        if(name==null)return true;
        if(ref!=null)return ref.file!=null&&ref.file.isFile();
        return Files.notExists(new File(dir,name).toPath(),LinkOption.NOFOLLOW_LINKS);
    }

    private void verifyMissing(Match match,Models.MediaItem media)throws Exception{
        StorageAccess.Ref source=match.original;
        if(source==null)throw new IOException("未找到原文件");
        long observed=source.size();
        if(media.size>0&&(source.file!=null||observed>0)&&observed!=media.size)throw changed();
        if(media.hash!=null&&media.hash.length()==64){
            android.net.Uri uri=source.file==null?source.uri:android.net.Uri.fromFile(source.file);
            String digest=StorageAccess.hash(access.context,uri,()->Thread.currentThread().isInterrupted(),new byte[64*1024]);
            if(!media.hash.equalsIgnoreCase(digest))throw new IOException("原图已变化，请重新扫描后核对标注");
        }else try(InputStream in=source.file==null?access.context.getContentResolver().openInputStream(source.uri):
                new FileInputStream(source.file)){
            if(in==null||in.read()<0)throw new IOException("原文件不可读取，请检查文件位置或重新扫描");
        }
        if(source.file!=null){
            if(!match.source.equals(stamp(source.file,false)))throw changed();
        }else{
            // A document provider may still be loading or have lost its grant during the read.
            var current=access.listForRestore(match.dir,media.name);
            owner.directoryListings++;
            if(!source.token().equals(current.get(media.name).token())
                    ||SidecarManager.named(current,SidecarManager.canonicalName(media))!=null
                    ||SidecarManager.named(current,SidecarManager.legacyName(media))!=null)throw changed();
        }
    }

    void verify(Match match,Models.MediaItem media,long bytes)throws Exception{
        try{
            if(match.ref==null)verifyMissing(match,media);
            File dir=match.dir.file;
            if(dir!=null){
                if(!match.directory.equals(stamp(dir,true)))throw changed();
                if(match.ref==null){
                    File source=new File(dir,media.hidden?new File(media.path).getName():media.name);
                    if(!source.isFile()||!source.canRead()
                            ||!presentAsExpected(dir,SidecarManager.canonicalName(media),null)
                            ||!presentAsExpected(dir,SidecarManager.legacyName(media),null))throw changed();
                }
            }
            if(match.file!=null&&(bytes!=match.file.size||!match.file.equals(stamp(match.ref.file,false))))
                throw changed();
        }catch(Exception e){forget(match.dir);throw e;}
    }

    private static SidecarManager.Conflict changed(){
        return new SidecarManager.Conflict("读取期间目录或外部 XMP 发生变化，请重新核对");
    }
}
