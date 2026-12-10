package com.animeshelf.app;

import android.content.Context;
import android.net.Uri;
import android.provider.DocumentsContract;
import java.io.*;
import java.text.Normalizer;
import java.util.*;
import com.animeshelf.app.security.VaultCrypto;
import org.json.JSONObject;

final class VaultSources {
    static final class Candidate {
        final String name;
        final VaultRepository.Input input;
        Uri document;
        long modified;
        Candidate(String name, VaultRepository.Input input) { this.name = name; this.input = input; }
    }

    static final class Row {
        final String name, directory;
        final VaultRepository.Input input;
        final long modified;
        final List<Candidate> choices = new ArrayList<>();
        Candidate selected;
        String status;
        boolean decisionRequired;
        Uri document;
        boolean safeToClean;
        VaultFiles.Saf parent;
        String originalDirectory;
        File localOriginal;
        String galleryUri;
        Row(String name, String directory, VaultRepository.Input input, long modified, String status) {
            this.name = name; this.directory = directory; this.input = input; this.modified = modified; this.status = status;
        }
        VaultRepository.Source source() {
            VaultRepository.Source source = new VaultRepository.Source(name, directory, input,
                    selected == null ? null : selected.name, selected == null ? null : selected.input,
                    selected == null ? status : "LINKED");
            source.modified = modified;
            source.originalDirectory=originalDirectory;
            source.xmpModified=selected==null?0:selected.modified;
            if(safeToClean)source.original=new Original(parent,document,selected==null?null:selected.document);
            source.localOriginal=localOriginal;
            source.galleryUri=galleryUri;
            return source;
        }
    }

    static final class Original {
        final VaultFiles.Saf parent;
        final Uri image,xmp;
        Original(VaultFiles.Saf parent,Uri image,Uri xmp){this.parent=parent;this.image=image;this.xmp=xmp;}
    }

    static final class Review {
        boolean offerMove;
        final List<Row> images = new ArrayList<>();
        final List<Row> orphan = new ArrayList<>();
        final Map<Candidate,Row> candidates = new LinkedHashMap<>();
        void add(Review other) {
            images.addAll(other.images);
            orphan.addAll(other.orphan);
            candidates.putAll(other.candidates);
        }
        List<VaultRepository.Source> sources() throws IOException {
            List<VaultRepository.Source> result = new ArrayList<>();
            Set<Candidate> linked = new HashSet<>();
            for (Row row : images) {
                if (row.decisionRequired) throw new IOException("请处理所有 XMP 配对歧义");
                if (row.selected != null && !linked.add(row.selected))
                    throw new IOException("同一个 XMP 只能关联一张图片");
                result.add(row.source());
            }
            for (Row row : orphan) result.add(row.source());
            for (Map.Entry<Candidate,Row> pair : candidates.entrySet())
                if (!linked.contains(pair.getKey())) result.add(pair.getValue().source());
            return result;
        }
    }

    static Review folder(VaultFiles.Saf folder) throws Exception {
        Review review = new Review();
        review.offerMove=true;
        scan(folder, "", 0, review);
        return review;
    }

    private static void scan(VaultFiles.Saf folder, String path, int depth, Review all) throws Exception {
        if (depth > 32) throw new IOException("源文件夹层级过深");
        List<VaultFiles.Saf.Entry> documents = folder.documents();
        if (documents.stream().anyMatch(entry -> VaultRepository.HEADER.equals(entry.name))) return;
        List<Row> images = new ArrayList<>();
        Map<Candidate,Row> xmps = new LinkedHashMap<>();
        for (VaultFiles.Saf.Entry document : documents) {
            VaultRepository.validateName(document.name);
            if (DocumentsContract.Document.MIME_TYPE_DIR.equals(document.mime)) {
                scan(folder.child(document), path.isEmpty() ? document.name : path + "/" + document.name, depth + 1, all);
                continue;
            }
            VaultRepository.Input input = () -> folder.resolver.openInputStream(document.uri);
            if (isXmp(document.name)) {
                Candidate candidate=new Candidate(document.name,input);
                candidate.document=document.uri;
                candidate.modified=document.modified;
                xmps.put(candidate,new Row(document.name,path,input,document.modified,"ORPHAN"));
            } else if (isImage(document.name, document.mime)) {
                Row row=new Row(document.name,path,input,document.modified,"ABSENT");
                row.document=document.uri;
                row.parent=folder;
                row.originalDirectory=DocumentsContract.getDocumentId(folder.root);
                images.add(row);
            }
        }
        pair(images, xmps, all);
        for(Row row:images)row.safeToClean=!row.decisionRequired;
        if (all.images.size() + all.orphan.size() + all.candidates.size() > 20000)
            throw new IOException("一次导入的文件过多，请按子目录分批导入");
    }

    static void cleanVerifiedOriginal(Context context,VaultRepository recovered,VaultRepository.Source source,JSONObject asset)throws Exception{
        VaultMove.Changes changes=new VaultMove.Changes(context);
        try{cleanVerifiedOriginal(context,recovered,source,asset,changes,false);}
        finally{changes.flush();}
    }

    static void cleanVerifiedOriginal(Context context,VaultRepository recovered,VaultRepository.Source source,JSONObject asset,
                                      VaultMove.Changes changes,boolean allowMissing)throws Exception{
        synchronized(SidecarManager.LOCK){cleanOriginalLocked(context,recovered,source,asset,changes,allowMissing);}
    }

    private static void cleanOriginalLocked(Context context,VaultRepository recovered,VaultRepository.Source source,JSONObject asset,
                                            VaultMove.Changes changes,boolean allowMissing)throws Exception{
        Original original=source.original;
        if(original==null||original.image==null)throw new IOException("原文件没有可清理的目录授权");
        String stem=fold(SidecarManager.baseName(source.name));
        List<VaultFiles.Saf.Entry> children=original.parent.documents();
        List<VaultFiles.Saf.Entry> sidecars=new ArrayList<>();
        VaultFiles.Saf.Entry sourceImage=null;
        int matchingImages=0;
        for(VaultFiles.Saf.Entry child:children){
            if(original.image.equals(child.uri))sourceImage=child;
            String base=fold(SidecarManager.baseName(child.name));
            if(isXmp(child.name)&&(base.equals(stem)||base.equals(fold(source.name))))sidecars.add(child);
            else if(isImage(child.name,child.mime)&&base.equals(stem))matchingImages++;
        }
        if(sourceImage==null&&allowMissing&&children.stream().noneMatch(child->child.name.equalsIgnoreCase(source.name))){
            JSONObject linked=asset.optJSONObject("xmp");
            VaultMove.checkSavedMetadata(context,source,linked==null?null:linked.getString("sha"));
            recovered.readObject(asset.getString("id"),"primary",asset.getJSONObject("primary"),null);
            if(linked!=null)recovered.readObject(asset.getString("id"),"xmp",linked,null);
            if(original.xmp!=null&&!sidecars.isEmpty()){
                if(matchingImages!=0||sidecars.size()!=1||!original.xmp.equals(sidecars.get(0).uri)
                        ||sidecars.get(0).modified!=source.xmpModified)
                    throw new IOException("原图已清理，但原 XMP 关联已变化");
                verifyOriginal(recovered,asset.getString("id"),"xmp",linked,original.parent,original.xmp);
                if(!DocumentsContract.deleteDocument(original.parent.resolver,original.xmp))throw new IOException("原 XMP 删除失败");
            }
            VaultMove.forgetOriginal(context,source,original.image,changes);
            return;
        }
        if(original.xmp==null&&!sidecars.isEmpty()||original.xmp!=null&&(matchingImages!=1
                ||sidecars.size()!=1||!original.xmp.equals(sidecars.get(0).uri)))
            throw new IOException("原目录的 XMP 关联已变化，源文件未删除");
        JSONObject image=asset.getJSONObject("primary"), xmp=asset.optJSONObject("xmp");
        if(sourceImage==null||source.modified>0&&sourceImage.modified!=source.modified
                ||original.xmp!=null&&source.xmpModified>0&&sidecars.get(0).modified!=source.xmpModified)
            throw new IOException("原文件修改时间已变化，未删除");
        if((original.xmp==null)!=(xmp==null))throw new IOException("保险箱内的 XMP 关联已变化");
        VaultMove.checkSavedMetadata(context,source,xmp==null?null:xmp.getString("sha"));
        verifyOriginal(recovered,asset.getString("id"),"primary",image,original.parent,original.image);
        if(xmp!=null)verifyOriginal(recovered,asset.getString("id"),"xmp",xmp,original.parent,original.xmp);
        if(!DocumentsContract.deleteDocument(original.parent.resolver,original.image))throw new IOException("原图删除失败");
        VaultMove.forgetOriginal(context,source,original.image,changes);
        if(original.xmp!=null){
            try{
                if(!DocumentsContract.deleteDocument(original.parent.resolver,original.xmp))throw new IOException("XMP 删除失败");
            }catch(Exception error){throw new IOException("原图已清理，原 XMP 仍在源目录",error);}
        }
    }

    private static void verifyOriginal(VaultRepository recovered,String id,String role,JSONObject ref,
                                       VaultFiles.Saf parent,Uri uri)throws Exception{
        recovered.readObject(id,role,ref,null);
        try(InputStream in=parent.resolver.openInputStream(uri)){
            if(in==null||!java.security.MessageDigest.isEqual(VaultArchive.digest(in),VaultCrypto.decode(ref.getString("sha"),32)))
                throw new IOException("原文件内容已变化，未删除");
        }
    }

    static void pair(List<Row> images, Map<Candidate,Row> xmps, Review review) {
        Map<String,Set<Row>> owners = new HashMap<>();
        for (Row row : images) {
            owners.computeIfAbsent(fold(SidecarManager.baseName(row.name)), ignored -> new LinkedHashSet<>()).add(row);
            owners.computeIfAbsent(fold(row.name), ignored -> new LinkedHashSet<>()).add(row);
        }
        for (Map.Entry<Candidate,Row> pair : xmps.entrySet()) {
            Candidate xmp = pair.getKey();
            Set<Row> group = owners.get(fold(SidecarManager.baseName(xmp.name)));
            if (group == null || group.isEmpty()) review.orphan.add(pair.getValue());
            else {
                review.candidates.put(xmp, pair.getValue());
                for (Row row : group) row.choices.add(xmp);
            }
        }
        for (Row row : images) {
            if (row.choices.isEmpty()) {
                review.images.add(row);
                continue;
            }
            Candidate only = row.choices.get(0);
            String sidecarStem = SidecarManager.baseName(only.name);
            if (row.choices.size() == 1 && owners.get(fold(sidecarStem)).size() == 1
                    && (row.name.equals(sidecarStem)||SidecarManager.baseName(row.name).equals(sidecarStem))) row.selected = only;
            else {
                row.status = "UNLINKED";
                row.decisionRequired = true;
            }
            review.images.add(row);
        }
    }


    static Review gallery(Context context, List<Long> ids) throws Exception {
        AppDatabase db = AppDatabase.get(context);
        StorageAccess storage = new StorageAccess(context);
        Review review = new Review();
        review.offerMove=true;
        Map<String,List<Models.MediaItem>> folders = new LinkedHashMap<>();
        for (long id : ids) {
            Models.MediaItem item = db.getMedia(id);
            if (item == null || item.hidden || item.video || item.offline || db.mediaState(id) != 0
                    ||com.animeshelf.app.hidden.HiddenStore.protects(db.getReadableDatabase(),id))
                throw new IOException("只能导入当前可读取的普通图库图片");
            folders.computeIfAbsent(item.volume + "|" + item.relativePath, ignored -> new ArrayList<>()).add(item);
        }
        for (List<Models.MediaItem> group : folders.values()) {
            String path = relative(group.get(0).relativePath);
            Map<String,StorageAccess.Ref> entries = null;
            StorageAccess.Ref authorized=null;
            try { authorized=storage.directory(group.get(0)); entries = storage.list(authorized); }
            catch (Exception unavailable) { /* The media URI does not grant access to neighboring XMP. */ }
            List<Row> rows = new ArrayList<>();
            for (Models.MediaItem item : group){
                String volume=item.volume==null||item.volume.isEmpty()?"primary":item.volume;
                String original=volume+":"+path;
                long modified=item.dateModified;
                File local=null;
                try{
                    File expected=VaultOriginal.directory(original);
                    File file=new File(expected,item.name);
                    if(item.path!=null&&file.getCanonicalFile().equals(new File(item.path).getCanonicalFile())
                            &&!java.nio.file.Files.isSymbolicLink(file.toPath())&&file.isFile()&&file.lastModified()>0)
                    {
                        modified=file.lastModified();
                        if(expected.canWrite())local=file;
                    }
                }catch(IOException unavailable){}
                Row row=new Row(item.name,path,()->context.getContentResolver().openInputStream(Uri.parse(item.uri)),
                        modified,entries==null?"NOT_CHECKED":"ABSENT");
                row.originalDirectory=original;
                row.localOriginal=local;
                row.galleryUri=item.uri;
                rows.add(row);
            }
            Map<Candidate,Row> candidates = new LinkedHashMap<>();
            if (entries != null) for (Map.Entry<String,StorageAccess.Ref> file : entries.entrySet()) {
                String name = file.getKey();
                if (!isXmp(name)) continue;
                boolean match = rows.stream().anyMatch(row -> fold(SidecarManager.baseName(row.name)).equals(fold(SidecarManager.baseName(name)))
                        || fold(row.name).equals(fold(SidecarManager.baseName(name))));
                if (!match) continue;
                VaultRepository.Input source = () -> stream(context, file.getValue());
                Candidate candidate=new Candidate(name,source);candidate.modified=file.getValue().modified();
                candidate.document=file.getValue().uri;
                candidates.put(candidate, new Row(name, path, source, file.getValue().modified(), "ORPHAN"));
            }
            pair(rows, candidates, review);
            if (entries != null) for (Row row : rows) {
                long siblings = entries.keySet().stream().filter(name -> isImage(name, null)
                        && fold(SidecarManager.baseName(name)).equals(fold(SidecarManager.baseName(row.name)))).count();
                if (!row.choices.isEmpty() && siblings > 1) row.decisionRequired = true;
                if (row.decisionRequired) { row.selected = null; row.status = "UNLINKED"; }
                if(row.localOriginal==null&&authorized!=null&&authorized.uri!=null
                        &&"com.android.externalstorage.documents".equals(authorized.uri.getAuthority())
                        &&storage.treeAccess(authorized.uri,true)){
                    StorageAccess.Ref image=entries.get(row.name);
                    if(image!=null&&image.uri!=null){
                        row.parent=new VaultFiles.Saf(context.getContentResolver(),authorized.uri,DocumentsContract.getDocumentId(authorized.uri));
                        row.document=image.uri;
                        row.safeToClean=true;
                    }
                }
            }
        }
        return review;
    }

    private static InputStream stream(Context context, StorageAccess.Ref file) throws IOException {
        return file.file == null ? context.getContentResolver().openInputStream(file.uri) : new FileInputStream(file.file);
    }

    private static String relative(String path) { return path==null?"":path.replaceFirst("/+$",""); }
    private static String fold(String name) { return Normalizer.normalize(name, Normalizer.Form.NFC).toLowerCase(Locale.ROOT); }
    static boolean isXmp(String name) { return name != null && "xmp".equals(NaturalNames.extension(name)); }
    static boolean isImage(String name, String mime) {
        return mime != null && mime.startsWith("image/") || Arrays.asList("jpg","jpeg","png","heic","heif","avif","webp","tiff",
                "tif","gif","bmp","dng","cr2","cr3","nef","arw","raf","orf","rw2","pef","srw").contains(NaturalNames.extension(name));
    }

    private VaultSources() {}
}
