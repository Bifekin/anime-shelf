package com.animeshelf.app;

import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.DocumentsContract;
import com.animeshelf.app.hidden.HiddenStorage;
import java.io.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;

/** File and SAF access share the same recoverable write protocol. */
public final class StorageAccess {
    final Context context;
    public String recoveryError="";
    public StorageAccess(Context c){context=c.getApplicationContext();}
    public static String hash(byte[] data)throws Exception{
        return hex(MessageDigest.getInstance("SHA-256").digest(data));
    }
    public record HashedBytes(String digest,byte[] bytes) {}
    public static HashedBytes readAndHash(Context context,Uri uri,int maxBytes,
                                          java.util.function.BooleanSupplier stopped,byte[] buffer)throws Exception{
        MessageDigest sha=MessageDigest.getInstance("SHA-256");
        ByteArrayOutputStream out=maxBytes>0?new ByteArrayOutputStream(Math.min(maxBytes,262144)):null;
        boolean keep=out!=null;
        try(InputStream in="file".equals(uri.getScheme())?new FileInputStream(new File(Objects.requireNonNull(uri.getPath())))
                :context.getContentResolver().openInputStream(uri)){
            if(in==null)throw new IOException("无法读取图片");
            int total=0;
            for(int length;(length=in.read(buffer))!=-1;){
                if(stopped.getAsBoolean())return null;
                sha.update(buffer,0,length);
                if(keep){
                    total+=length;
                    if(total<=maxBytes){
                        out.write(buffer,0,length);
                    }else{
                        keep=false;
                        out=null;
                    }
                }
            }
        }
        return new HashedBytes(hex(sha.digest()),keep&&out!=null?out.toByteArray():null);
    }
    public static String hash(Context context,Uri uri,java.util.function.BooleanSupplier stopped,byte[] buffer)throws Exception{
        HashedBytes hashed=readAndHash(context,uri,0,stopped,buffer);
        return hashed==null?null:hashed.digest();
    }
    public static String hex(byte[] h){
        char[] hex=new char[h.length*2];final char[] digits="0123456789abcdef".toCharArray();for(int i=0;i<h.length;i++){hex[i*2]=digits[(h[i]&255)>>>4];hex[i*2+1]=digits[h[i]&15];}return new String(hex);
    }
    public static byte[] bytes(InputStream in,int max)throws IOException{
        try(InputStream input=in;ByteArrayOutputStream out=new ByteArrayOutputStream()){
            if(input==null)throw new IOException("无法打开文件");
            byte[] b=new byte[16384];int n;
            while((n=input.read(b))!=-1){if(out.size()+n>max)throw new IOException("数据文件过大");out.write(b,0,n);}
            return out.toByteArray();
        }
    }
    public void grant(Intent data){
        if((data.getFlags()&Intent.FLAG_GRANT_READ_URI_PERMISSION)==0)throw new IllegalArgumentException("没有授予目录读取权限");
        if((data.getFlags()&Intent.FLAG_GRANT_WRITE_URI_PERMISSION)!=0)
            context.getContentResolver().takePersistableUriPermission(data.getData(),Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        else context.getContentResolver().takePersistableUriPermission(data.getData(),Intent.FLAG_GRANT_READ_URI_PERMISSION);
        OfflineMedia.granted(context,data.getData());
    }
    public List<Uri> roots(){
        List<Uri> result=new ArrayList<>();
        for(UriPermission p:context.getContentResolver().getPersistedUriPermissions())
            if(p.isReadPermission())result.add(p.getUri());
        return result;
    }
    public static class Ref {
        public final Uri uri;
        public final File file;
        public long modified,size;
        public long modified(){return file==null?modified:file.lastModified();}
        public long size(){return file==null?size:file.length();}
        Ref(Uri u,File f){uri=u;file=f;}
        public String token(){return file==null?uri.toString():file.toURI().toASCIIString();}
    }
    public Ref fromToken(String token){Uri u=Uri.parse(token);return "file".equals(u.getScheme())?new Ref(null,new File(java.net.URI.create(token))):new Ref(u,null);}
    public static boolean allFilesAccess(){
        if(Build.VERSION.SDK_INT<30)return false;
        try{return Environment.isExternalStorageManager();}catch(RuntimeException unavailable){return false;}
    }
    static final class HiddenDestination extends IOException {
        HiddenDestination(String message) { super(message); }
    }

    Ref requireOrdinaryLocation(Ref ref, String message) throws Exception {
        if (HiddenStorage.isHiddenLocation(ref)) throw new HiddenDestination(message);
        Ref resolved = resolved(ref);
        if (resolved != ref && HiddenStorage.isHiddenLocation(resolved)) throw new HiddenDestination(message);
        return resolved;
    }

    Ref resolved(Ref ref)throws Exception{
        if(ref.file!=null||!allFilesAccess()||!"content".equals(ref.uri.getScheme())||!"com.android.externalstorage.documents".equals(ref.uri.getAuthority()))return ref;
        // The authority is fixed; parse the document path without depending on
        // package-visibility queries for a provider whose old grant was revoked.
        String id;try{id=DocumentsContract.getDocumentId(ref.uri);}catch(IllegalArgumentException notDocument){return ref;}
        int colon=id.indexOf(':');if(colon<=0)throw new IOException("无效的本机文件位置");
        String volume=id.substring(0,colon),relative=id.substring(colon+1);
        if(!volume.matches("[A-Za-z0-9-]+"))throw new IOException("无效的存储卷");
        File root="primary".equals(volume)?Environment.getExternalStorageDirectory():new File("/storage",volume);
        File target=new File(root,relative).getCanonicalFile(),base=root.getCanonicalFile();
        if(!target.equals(base)&&!target.getPath().startsWith(base.getPath()+File.separator))throw new IOException("文件位置越过授权存储卷");
        return new Ref(null,target);
    }
    public Ref directory(Models.MediaItem m)throws Exception{
        if(m.hidden)return new Ref(null,new File(m.path).getParentFile());
        // A SAF parent can outlive its grant. With unified access use the actual local
        // directory, rather than prompting once for every stale tree permission.
        if(allFilesAccess()&&m.uri!=null&&m.uri.startsWith("content://media/")&&m.relativePath!=null){
            File directory=new File(StoragePaths.root(m.volume==null||m.volume.isEmpty()?"primary":m.volume),m.relativePath);
            return new Ref(null,directory);
        }
        if(allFilesAccess()&&m.path!=null&&!m.path.isEmpty()){
            File parent=new File(m.path).getParentFile();
            if(parent!=null&&parent.isDirectory()&&parent.canRead()&&parent.canWrite())return new Ref(null,parent);
        }
        if(m.documentParent!=null&&!m.documentParent.isEmpty()&&treeAccess(Uri.parse(m.documentParent),true))return new Ref(Uri.parse(m.documentParent),null);
        String volume=m.volume==null||m.volume.isEmpty()?"primary":m.volume;
        String rel=m.relativePath==null?"":m.relativePath.replace('\\','/');
        while(rel.endsWith("/"))rel=rel.substring(0,rel.length()-1);
        String target=volume+":"+rel;
        List<Uri> granted=roots();granted.sort((a,b)->Boolean.compare(treeAccess(b,true),treeAccess(a,true)));
        for(Uri root:granted){
            if(!DocumentsContract.isTreeUri(root))continue;
            String id=DocumentsContract.getTreeDocumentId(root);
            if(containsDocument(id,target)){
                String actual=id+target.substring(id.length());
                return new Ref(DocumentsContract.buildDocumentUriUsingTree(root,actual),null);
            }
        }
        File f=m.path==null||m.path.isEmpty()?null:new File(m.path).getParentFile();
        if(f!=null&&f.isDirectory()&&f.canRead()&&f.canWrite()){
            if(requiresDirectoryGrant(f))throw new DirectoryAccessRequired();
            return new Ref(null,f);
        }
        throw new IOException("请先在工具中授权图片所在目录，标签修改已保留");
    }
    static boolean containsDocument(String root,String target){return root.equals(target)||target.startsWith(root+(root.endsWith(":")?"":"/"));}
    private static boolean insideRoot(String canonicalPath,File root)throws IOException{
        if(root==null)return false;
        String base=root.getCanonicalPath();
        return canonicalPath.equals(base)||canonicalPath.startsWith(base+File.separator);
    }
    boolean requiresDirectoryGrant(File directory)throws IOException{
        if(Build.VERSION.SDK_INT<30||allFilesAccess())return false;
        String path=directory.getCanonicalPath();
        // Resolving external roots can prepare directories on every mounted volume.
        if(insideRoot(path,context.getFilesDir())||insideRoot(path,context.getCacheDir()))return false;
        for(File root:context.getExternalFilesDirs(null))if(insideRoot(path,root))return false;
        for(File root:context.getExternalCacheDirs())if(insideRoot(path,root))return false;
        String primary=Environment.getExternalStorageDirectory().getCanonicalPath(),raw=directory.getAbsolutePath();
        return path.equals(primary)||path.startsWith(primary+File.separator)||raw.startsWith("/storage/")||raw.equals("/sdcard")||raw.startsWith("/sdcard/");
    }
    boolean treeAccess(Uri document,boolean writing){
        for(UriPermission permission:context.getContentResolver().getPersistedUriPermissions()){
            Uri root=permission.getUri();if(!permission.isReadPermission()||writing&&!permission.isWritePermission()||!Objects.equals(root.getAuthority(),document.getAuthority()))continue;
            if(root.equals(document))return true;
            if(DocumentsContract.isTreeUri(root)&&DocumentsContract.isDocumentUri(context,document)&&containsDocument(DocumentsContract.getTreeDocumentId(root),DocumentsContract.getDocumentId(document)))return true;
        }return false;
    }
    public static final class DirectoryAccessRequired extends IOException {DirectoryAccessRequired(){super("需要授权图片所在文件夹，才能移动图片及标注文件");}}
    public Ref writableDirectory(Models.MediaItem media)throws Exception{
        Ref ref;try{ref=directory(media);}catch(IOException|SecurityException error){throw new DirectoryAccessRequired();}
        if(ref.file==null&&!treeAccess(ref.uri,true))throw new DirectoryAccessRequired();
        try{list(ref);}catch(SecurityException error){throw new DirectoryAccessRequired();}return ref;
    }
    public LinkedHashMap<String,Ref> list(Ref directory)throws Exception{
        return list(directory,null);
    }
    LinkedHashMap<String,Ref> listForRestore(Ref directory,String mediaName)throws Exception{
        if(mediaName==null||mediaName.isEmpty())throw new IOException("无法核对原文件名");
        return list(directory,mediaName);
    }
    private LinkedHashMap<String,Ref> list(Ref directory,String expectedMedia)throws Exception{
        directory=resolved(directory);
        LinkedHashMap<String,Ref> out=new LinkedHashMap<>();
        if(directory.file!=null){
            File[] files=directory.file.listFiles();if(files==null)throw new IOException("目录不可读取");
            for(File f:files)out.put(f.getName(),new Ref(null,f));
        }else{
            Uri children=DocumentsContract.buildChildDocumentsUriUsingTree(directory.uri,DocumentsContract.getDocumentId(directory.uri));
            try(Cursor c=context.getContentResolver().query(children,new String[]{
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,DocumentsContract.Document.COLUMN_DISPLAY_NAME,DocumentsContract.Document.COLUMN_LAST_MODIFIED,DocumentsContract.Document.COLUMN_SIZE},null,null,null)){
                if(c==null)throw new IOException("目录不可读取");
                if(expectedMedia!=null){
                    android.os.Bundle extras=c.getExtras();
                    if(extras!=null&&(extras.getBoolean(DocumentsContract.EXTRA_LOADING)
                            ||extras.containsKey(DocumentsContract.EXTRA_ERROR)))
                        throw new IOException("目录尚未完整读取，请稍后重试");
                }
                while(c.moveToNext()){Ref ref=new Ref(DocumentsContract.buildDocumentUriUsingTree(directory.uri,c.getString(0)),null);ref.modified=c.getLong(2);ref.size=c.getLong(3);out.put(c.getString(1),ref);}
            }
        }
        if(expectedMedia!=null&&!out.containsKey(expectedMedia))
            throw new IOException("目录中未找到原文件，请检查目录授权或重新扫描");
        return out;
    }
    public Ref create(Ref dir,String name,String mime)throws Exception{
        dir=resolved(dir);
        if(name.contains("/")||name.contains("\\")||name.equals(".")||name.equals(".."))throw new IOException("无效文件名");
        if(dir.file!=null){
            File f=new File(dir.file,name);
            if(android.provider.DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)){if(!f.mkdir()&&!f.isDirectory())throw new IOException("无法创建目录");}
            else if(!f.createNewFile())throw new IOException("目标文件已存在，未覆盖："+name);
            return new Ref(null,f);
        }
        // Some providers append .rdf for RDF/XML even when the requested name ends in .xmp.
        // A generic document MIME preserves the explicit sidecar filename; bytes remain XMP.
        String documentMime=name.toLowerCase(Locale.ROOT).endsWith(".xmp")?"application/octet-stream":mime;
        Uri u=DocumentsContract.createDocument(context.getContentResolver(),dir.uri,documentMime,name);
        if(u==null)throw new IOException("无法创建 "+name);
        try(Cursor q=context.getContentResolver().query(u,new String[]{DocumentsContract.Document.COLUMN_DISPLAY_NAME},null,null,null)){
            if(q==null||!q.moveToFirst()||!name.equals(q.getString(0))){DocumentsContract.deleteDocument(context.getContentResolver(),u);throw new IOException("目标名称已占用，未覆盖原文件："+name);}
        }
        return new Ref(u,null);
    }
    public byte[] read(Ref ref,int max)throws Exception{
        ref=resolved(ref);
        return bytes(ref.file!=null?new FileInputStream(ref.file):context.getContentResolver().openInputStream(ref.uri),max);
    }
    void write(Ref ref,byte[] data)throws Exception{
        ref=resolved(ref);
        if(ref.file!=null){try(FileOutputStream out=new FileOutputStream(ref.file)){out.write(data);out.getFD().sync();}}
        else try(OutputStream out=context.getContentResolver().openOutputStream(ref.uri,"rwt")){
            if(out==null)throw new IOException("目录没有写入权限");out.write(data);out.flush();
        }
    }
    static final String PART_PREFIX=".animeshelf-";
    static final String PART_SUFFIX=".xmp.part";
    static boolean isPartFileName(String name){
        return name!=null&&name.startsWith(PART_PREFIX)&&name.endsWith(PART_SUFFIX);
    }
    interface AtomicMover {
        boolean available();
        boolean move(File source,File target)throws IOException;
    }
    AtomicMover atomicMover=new AtomicMover(){
        @Override public boolean available(){return LocalFileMove.available();}
        @Override public boolean move(File source,File target)throws IOException{return LocalFileMove.move(source,target);}
    };
    public File journalDir(){File d=new File(context.getFilesDir(),"sidecar-journal");d.mkdirs();return d;}
    void forgetSidecarHistory(Set<String> keys)throws Exception{
        synchronized(JOURNAL_LOCK){
            File dir=journalDir();
            // Inspect only the first entry, including orphan backups. Never cache emptiness
            // across images: a new journal may have appeared after the previous purge.
            try(DirectoryStream<Path> entries=Files.newDirectoryStream(dir.toPath())){
                if(!entries.iterator().hasNext())return;
            }catch(IOException|DirectoryIteratorException unavailable){
                // If enumeration fails, still check the exact paths below.
            }
            for(String key:keys){
                String id=hash(key.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                File meta=new File(dir,id+".json");
                if(meta.exists()){
                    try{
                        if(SidecarWriteJournal.open(meta).transferOwned())
                            throw new IOException("请先恢复共享 XMP 对应的文件任务");
                    }catch(org.json.JSONException oldJournal){
                        // Legacy garbage at a confirmed purge target cannot re-create its XMP.
                        // A damaged live transfer must still keep its only backup.
                        if(android.database.DatabaseUtils.longForQuery(AppDatabase.get(context).getReadableDatabase(),
                                "SELECT EXISTS(SELECT 1 FROM file_journal WHERE status IN ('STAGING','COMMITTED'))",null)!=0)
                            throw new IOException("共享 XMP 恢复记录不完整，请先核对文件任务",oldJournal);
                    }
                }
                for(String suffix:new String[]{".json",".bak",".payload"}){
                    File file=new File(dir,id+suffix);
                    if(file.exists()&&!file.delete())throw new IOException("无法移除这张图片的元数据恢复记录，请重试");
                }
            }
        }
    }
    private static final Object JOURNAL_LOCK = new Object();

    // The file journal persists this nonce and the target before the sidecar can be changed.
    void saveForTransfer(Ref dir,String name,Ref existing,byte[] data,byte[] prior,String nonce,
                         long job,FileOperations.Checkpoint checkpoint)throws Exception {
        synchronized(JOURNAL_LOCK) {
            File meta=new File(journalDir(),pendingJournalName(dir,name));
            SidecarWriteJournal intent=SidecarWriteJournal.prepare(meta,existing,prior,data,nonce);
            checkpoint.reached("BEFORE_SHARED_WRITE",job);
            intent.requireOriginal(this,existing,prior);
            write(existing,data);
            if(!hash(read(existing,16*1024*1024)).equals(intent.expected()))throw new IOException("共享 XMP 写入校验失败");
        }
    }

    void settleTransfer(org.json.JSONObject payload,boolean committed)throws Exception {
        if(!payload.has("sharedWrite"))return;
        synchronized(JOURNAL_LOCK) {
            var dir=fromToken(payload.getString("sharedDirectory"));
            File meta=new File(journalDir(),pendingJournalName(dir,payload.getString("sharedName")));
            if(meta.exists())SidecarWriteJournal.open(meta).settleTransfer(this,
                    payload.getString("sharedWrite"),payload.getString("sharedDestXmp"),committed);
        }
    }

    public Ref save(Ref dir,String name,Ref existing,byte[] data)throws Exception{
        synchronized (JOURNAL_LOCK) {
            return saveInternal(dir,name,existing,data,existing==null?null:read(existing,16*1024*1024));
        }
    }
    Ref saveChecked(Ref dir,String name,Ref existing,byte[] data,byte[] expectedOriginal)throws Exception{
        synchronized (JOURNAL_LOCK) {
            return saveInternal(dir,name,existing,data,expectedOriginal);
        }
    }
    private Ref saveInternal(Ref dir,String name,Ref existing,byte[] data,byte[] expectedOriginal)throws Exception{
        if ((existing == null) != (expectedOriginal == null)) throw new SidecarManager.Conflict("XMP 文件状态已变更，请重新核对");
        dir=resolved(dir);
        if(name.contains("/")||name.contains("\\")||name.equals(".")||name.equals(".."))throw new IOException("无效文件名");
        String id=hash((dir.token()+"/"+name).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        File meta=new File(journalDir(),id+".json");
        if(meta.exists())throw new IOException("上次保存尚未恢复，请先重试保存队列");
        if(dir.file!=null&&existing==null&&atomicMover!=null&&atomicMover.available()){
            File targetFile=new File(dir.file,name);
            File part=new File(dir.file,PART_PREFIX+UUID.randomUUID()+PART_SUFFIX);
            try{
                try(FileOutputStream out=new FileOutputStream(part)){out.write(data);}
                if(part.length()!=data.length)throw new IOException("写入校验失败");
                if(atomicMover.move(part,targetFile))return new Ref(null,targetFile);
                part.delete();
            }catch(FileOperations.TargetConflict conflict){
                part.delete();
                throw new SidecarManager.Conflict("保存前外部 XMP 又有改变，请比较后重试");
            }catch(Exception failure){
                part.delete();
                throw failure;
            }
        }
        Ref target=existing==null?create(dir,name,"application/rdf+xml"):existing;
        SidecarWriteJournal intent=SidecarWriteJournal.prepare(meta,target,expectedOriginal,data);
        try{
            // Even an unchanged timestamp and length cannot authorize overwriting a different version.
            intent.requireOriginal(this,target,expectedOriginal==null?new byte[0]:expectedOriginal);
        }catch(Exception changed){
            try{intent.finish();}catch(IOException cleanup){changed.addSuppressed(cleanup);}
            throw changed;
        }
        try{
            write(target,data);
            if(!hash(read(target,16*1024*1024)).equals(intent.expected()))throw new IOException("写入校验失败");
            intent.finish();
            return target;
        }catch(Exception failure){
            try{intent.recover(this);}catch(Exception restore){failure.addSuppressed(restore);}
            throw failure;
        }
    }
    public synchronized int recover(){
        return recoverOnly(null);
    }
    public synchronized int recoverFor(Ref directory,String name)throws Exception{if(name==null)return 0;return recoverOnly(hash((directory.token()+"/"+name).getBytes(java.nio.charset.StandardCharsets.UTF_8)));}
    Set<String> snapshotPendingJournals() throws IOException {
        String[] names = journalDir().list((directory, name) -> name.endsWith(".json"));
        if (names == null) throw new IOException("无法核对未完成的元数据写入");
        if (names.length == 0) return Set.of();
        return new HashSet<>(Arrays.asList(names));
    }

    boolean hasPendingWrite(Ref directory, String name, Set<String> snapshot) throws Exception {
        return name != null && !snapshot.isEmpty() && snapshot.contains(pendingJournalName(directory, name));
    }

    boolean hasPendingWrite(Ref directory,String name)throws Exception{
        return name != null && new File(journalDir(), pendingJournalName(directory, name)).exists();
    }

    private static String pendingJournalName(Ref directory, String name) throws Exception {
        return hash((directory.token()+"/"+name).getBytes(java.nio.charset.StandardCharsets.UTF_8))+".json";
    }
    private int recoverOnly(String id){
        synchronized (JOURNAL_LOCK) { return recoverLocked(id); }
    }
    private int recoverLocked(String id){
        int unresolved=0;File[] files;
        File dir=journalDir();
        if(id==null)files=dir.listFiles((d,n)->n.endsWith(".json"));
        else{File intent=new File(dir,id+".json");files=intent.isFile()?new File[]{intent}:new File[0];}
        if(files!=null){
            for(File f:files)try{
                SidecarWriteJournal.open(f).recover(this);
            }catch(Exception e){recoveryError=SidecarManager.message(e);unresolved++;}
        }
        if(id==null){
            File[] baks=dir.listFiles((d,n)->n.endsWith(".bak")||n.endsWith(".payload"));
            if(baks!=null){
                for(File bak:baks){
                    String name=bak.getName();
                    File pair=new File(dir,name.substring(0,name.lastIndexOf('.'))+".json");
                    if(!pair.exists())bak.delete();
                }
            }
        }
        return unresolved;
    }
    public void delete(Ref r)throws Exception{
        r=resolved(r);
        if(r.file!=null){if(r.file.exists()&&!r.file.delete())throw new IOException("无法删除文件");}
        else if(!DocumentsContract.deleteDocument(context.getContentResolver(),r.uri))throw new IOException("无法删除文件");
    }
    public static Ref named(Map<String,Ref> files,String name)throws IOException{
        Ref found=null;for(Map.Entry<String,Ref> e:files.entrySet())if(e.getKey().equalsIgnoreCase(name)){
            if(found!=null)throw new IOException("存在多个大小写不同的元数据文件");found=e.getValue();
        }return found;
    }
}
