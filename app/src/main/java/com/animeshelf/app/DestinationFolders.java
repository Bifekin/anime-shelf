package com.animeshelf.app;
import android.content.*;
import android.database.Cursor;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.net.Uri;
import java.io.*;
import java.nio.file.Files;
import java.util.*;

/** One grouped library read; filesystem browsing lists only the open directory. */
final class DestinationFolders {
 static final class Entry {String token,key,name,path,cover,libraryPath;int direct,total,images;StorageAccess.Ref ref;}
 static final class Summary {int direct,total,images;String cover;}
 final StorageAccess storage;final AppDatabase db;final Map<String,Summary> counts=new HashMap<>();final List<Entry> flat=new ArrayList<>(),roots=new ArrayList<>();
 final Map<String,Models.FolderNode> galleryFolders=new LinkedHashMap<>();
 private boolean coversLoaded;
 DestinationFolders(Context c)throws Exception{storage=new StorageAccess(c);db=AppDatabase.get(c);Map<String,Entry> known=new HashMap<>();
  try(Cursor q=db.getReadableDatabase().rawQuery("SELECT volume,CASE WHEN COALESCE(relative_path,'')='' THEN '' ELSE folder_key END AS folder,COUNT(*),MIN(path),MIN(document_parent),MIN(CASE WHEN is_video=0 THEN uri END),SUM(CASE WHEN is_video=0 THEN 1 ELSE 0 END) FROM media WHERE deleted=0 AND excluded=0 AND offline=0 GROUP BY volume,folder",null)){
   while(q.moveToNext()){Models.MediaItem m=new Models.MediaItem();m.volume=q.getString(0);m.relativePath=q.getString(1);m.path=q.getString(3);m.documentParent=q.getString(4);try{Entry e=entry(storage.directory(m));e.direct=q.getInt(2);e.total=e.direct;e.cover=q.getString(5);e.libraryPath=m.volume+"|"+m.relativePath;known.put(e.libraryPath,e);int images=q.getInt(6);Summary own=counts.computeIfAbsent(e.key,k->new Summary());own.direct+=e.direct;for(StorageAccess.Ref parent=e.ref;parent!=null;parent=parent(parent)){String key=key(parent);Summary s=counts.computeIfAbsent(key,k->new Summary());s.total+=e.direct;s.images+=images;if(s.cover==null)s.cover=e.cover;}}catch(Exception inaccessible){/* Other directories remain available. */}}
  }
  for(Models.FolderNode folder:FolderBrowser.orderedFlat(c,db.getFolderTree(false))){Entry entry=known.get(folder.path);if(entry!=null){entry.name=folder.name;flat.add(entry);galleryFolders.put(folder.path,folder);}}
  addRoot(new StorageAccess.Ref(null,Environment.getExternalStorageDirectory()),"内部存储");
  for(File f:c.getExternalFilesDirs(null))if(f!=null){String path=f.getAbsolutePath();int at=path.indexOf(File.separator+"Android"+File.separator);if(at>0)addRoot(new StorageAccess.Ref(null,new File(path.substring(0,at))),"存储设备");}
  for(Uri grant:storage.roots())try{if(DocumentsContract.isTreeUri(grant))addRoot(new StorageAccess.Ref(DocumentsContract.buildDocumentUriUsingTree(grant,DocumentsContract.getTreeDocumentId(grant)),null),"已授权存储");}catch(Exception ignored){}
  for(Entry e:flat){boolean covered=false;for(Entry root:roots)if(e.key.equals(root.key)||e.key.startsWith(root.key+"/"))covered=true;if(!covered)addRoot(e.ref,e.name);}
 }
 void addRoot(StorageAccess.Ref ref,String label){try{Entry e=entry(ref);if(e.ref.file!=null&&(!e.ref.file.isDirectory()||!e.ref.file.canRead()))return;for(Entry old:roots)if(old.key.equals(e.key))return;e.name=label;roots.add(e);}catch(Exception ignored){}}
 String key(StorageAccess.Ref ref)throws Exception{ref=storage.resolved(ref);if(ref.file!=null)return ref.file.getCanonicalFile().toURI().toASCIIString().replaceAll("/+$","");return ref.uri.getAuthority()+"|"+DocumentsContract.getDocumentId(ref.uri);}
 Entry entry(StorageAccess.Ref ref)throws Exception{ref=storage.resolved(ref);Entry e=new Entry();e.ref=ref;e.token=ref.token();e.key=key(ref);if(ref.file!=null){e.name=ref.file.getName();e.path=ref.file.getAbsolutePath();}else{String id=DocumentsContract.getDocumentId(ref.uri);e.path=id;e.name=id.substring(Math.max(id.lastIndexOf('/'),id.indexOf(':'))+1);if(e.name.isEmpty())e.name=id;}Summary s=counts.get(e.key);if(s!=null){e.direct=s.direct;e.total=s.total;e.images=s.images;e.cover=s.cover;}return e;}
 StorageAccess.Ref parent(StorageAccess.Ref ref)throws Exception{if(ref.file!=null){File f=ref.file.getParentFile();return f==null?null:new StorageAccess.Ref(null,f);}String id=DocumentsContract.getDocumentId(ref.uri);int slash=id.lastIndexOf('/');if(slash<0){int colon=id.indexOf(':');return colon>=0&&colon+1<id.length()?new StorageAccess.Ref(DocumentsContract.buildDocumentUriUsingTree(ref.uri,id.substring(0,colon+1)),null):null;}return new StorageAccess.Ref(DocumentsContract.buildDocumentUriUsingTree(ref.uri,id.substring(0,slash)),null);}
 List<String> ancestors(String token)throws Exception{List<String> chain=new ArrayList<>();StorageAccess.Ref ref=storage.fromToken(token);for(int n=0;ref!=null&&n<256;n++,ref=parent(ref)){Entry e=entry(ref);chain.add(e.token);boolean root=false;for(Entry r:roots)if(r.key.equals(e.key))root=true;if(root)break;}Collections.reverse(chain);return chain;}
 boolean containsFlat(String token,Collection<String> temporary){return temporary.contains(token)||flat.stream().anyMatch(row->row.token.equals(token));}
 List<Entry> flat(Collection<String> temporary)throws Exception{
  if(!coversLoaded){db.resolveFolderCovers(galleryFolders);for(Entry row:flat)row.cover=galleryFolders.get(row.libraryPath).coverUri;coversLoaded=true;}
  LinkedHashMap<String,Entry> rows=new LinkedHashMap<>();for(Entry e:flat)rows.putIfAbsent(e.key,e);
  List<Entry> result=new ArrayList<>();for(String token:temporary){Entry e=entry(storage.fromToken(token));if(!rows.containsKey(e.key))result.add(e);}result.addAll(rows.values());return result;
 }
 List<Entry> children(Entry directory,boolean imagesOnly,Collection<String> temporary)throws Exception{List<Entry> out=new ArrayList<>();Map<String,StorageAccess.Ref> files=new LinkedHashMap<>();StorageAccess.Ref parent=storage.resolved(directory.ref);
 if(parent.file!=null){java.io.File[] children=parent.file.listFiles();if(children==null)throw new IOException("目录不可读取");for(java.io.File f:children)if(f.isDirectory()&&!Files.isSymbolicLink(f.toPath()))files.put(f.getName(),new StorageAccess.Ref(null,f));}
 else{Uri uri=DocumentsContract.buildChildDocumentsUriUsingTree(parent.uri,DocumentsContract.getDocumentId(parent.uri));try(Cursor q=storage.context.getContentResolver().query(uri,new String[]{DocumentsContract.Document.COLUMN_DOCUMENT_ID,DocumentsContract.Document.COLUMN_DISPLAY_NAME,DocumentsContract.Document.COLUMN_MIME_TYPE},null,null,null)){if(q==null)throw new IOException("目录不可读取");while(q.moveToNext())if(DocumentsContract.Document.MIME_TYPE_DIR.equals(q.getString(2)))files.put(q.getString(1),new StorageAccess.Ref(DocumentsContract.buildDocumentUriUsingTree(parent.uri,q.getString(0)),null));}}
 for(StorageAccess.Ref ref:files.values()){
Entry e=entry(ref);if(!imagesOnly||e.images>0||temporary.contains(e.token))out.add(e);
 }sort(out);return out;}
 static void sort(List<Entry> rows){rows.sort((a,b)->NaturalNames.key(a.name).compareTo(NaturalNames.key(b.name)));}
 void validateAccess(Entry e)throws Exception{StorageAccess.Ref ref=storage.resolved(e.ref);if(ref.file!=null){if(!ref.file.isDirectory()||!ref.file.canWrite()||!ref.file.canRead()||storage.requiresDirectoryGrant(ref.file))throw new IOException("目录不可写，请在设置中检查统一文件授权");}else if(!storage.treeAccess(ref.uri,true))throw new IOException("目录没有写入授权");}
 void validate(Entry e)throws Exception{validateAccess(e);storage.list(e.ref);}
 Entry create(Entry parent,String name)throws Exception{name=name.trim();if(name.isEmpty()||name.equals(".")||name.equals("..")||name.contains("/")||name.contains("\\")||name.indexOf(0)>=0)throw new IOException("请输入有效的文件夹名称");validate(parent);if(StorageAccess.named(storage.list(parent.ref),name)!=null)throw new IOException("同名文件或文件夹已存在");return entry(storage.create(parent.ref,name,DocumentsContract.Document.MIME_TYPE_DIR));}
}
