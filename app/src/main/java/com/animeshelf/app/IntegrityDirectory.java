package com.animeshelf.app;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;

import com.animeshelf.app.Integrity.Control;
import com.animeshelf.app.Integrity.Row;
import com.animeshelf.app.hidden.HiddenStorage;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.LongPredicate;

/** One read-only directory, including possible owners outside the chosen scope.
 * Never use the scanner's directory cache here. Its normal path removes stale part files. */
final class IntegrityDirectory {
    static final class Entry {
        final String name, document;
        final long size, modified;
        int owners, selectedOwners;
        boolean ambiguous, counted, restricted, includesVideo;

        Entry(String name, String document, long size, long modified) {
            this.name=name;
            this.document=document;
            this.size=size;
            this.modified=modified;
        }
        boolean shared() { return owners>1; }
        boolean inaccessible() { return restricted || shared() && owners!=selectedOwners; }
    }

    static final class Limit extends IOException {
        final boolean local;
        final int collected;
        final RestoreSidecars.Stamp stamp;
        Limit() { this(false,0,null); }
        Limit(boolean local,int collected,RestoreSidecars.Stamp stamp) {
            this.local=local;
            this.collected=collected;
            this.stamp=stamp;
        }
    }
    static final class Changed extends IOException {}

    private static final int MAX_NAMES=160_000, MAX_CHARS=8_000_000, WINDOW_TARGETS=32_768;
    /** Only allocated after the full local index overflows. A pathological owner family
     * must not turn a scan into one directory walk per image. No state crosses directories. */
    static final class Windows {
        private final RestoreSidecars.Stamp stamp;
        private final Set<String> excluded=new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        private int remaining=64, retries=20;
        int width=WINDOW_TARGETS;

        Windows(Limit first) { stamp=first.stamp; }
        boolean excluded(String name) {
            return !excluded.isEmpty() && (excluded.contains(name) || excluded.contains(SidecarManager.baseName(name)));
        }
        void begin() throws Limit {
            if (remaining--<=0) throw new Limit();
        }
        int smaller(Limit full,Row first) throws Limit {
            if (!full.local || full.collected<=0 || retries--<=0) throw full;
            if (full.collected==1) {
                excluded.add(first.name());
                excluded.add(SidecarManager.baseName(first.name()));
                return 0;
            }
            return full.collected/2;
        }
        void verify(RestoreSidecars.Stamp current) throws Changed {
            if (!stamp.equals(current)) throw new Changed();
        }
    }

    private static final String[] COLUMNS = {Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_MIME_TYPE};
    final StorageAccess.Ref location;
    private final Context context;
    private final Control control;
    private final Map<String,Entry> byName = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    private final Set<String> windowStems;
    private final Map<Entry,RestoreSidecars.Stamp> evidence;
    private int characters, collected;
    private RestoreSidecars.Stamp directoryStamp;
    private int fileCount, uniqueCount;

    IntegrityDirectory(Context context, Control control, Row row, LongPredicate selected) throws IOException {
        this(context,control,row,selected,0,null);
    }

    static IntegrityDirectory window(Context context, Control control, Row row, LongPredicate selected,
                                     boolean details) throws IOException {
        return window(context,control,row,selected,details ? 1 : WINDOW_TARGETS);
    }

    static IntegrityDirectory window(Context context, Control control, Row row, LongPredicate selected,
                                     int targetCount) throws IOException {
        if (targetCount<1 || targetCount>WINDOW_TARGETS) throw new IllegalArgumentException();
        return new IntegrityDirectory(context,control,row,selected,targetCount,null);
    }

    IntegrityDirectory(Context context,Control control,Row row,LongPredicate selected,
                       int targetCount,Windows windows) throws IOException {
        this.context=context;
        this.control=control;
        long start=BuildConfig.DEBUG ? System.nanoTime() : 0;
        location=resolve(context,row);
        windowStems=targetCount==0 ? null : new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        evidence=windowed() ? new java.util.IdentityHashMap<>() : null;
        if (location.file!=null) {
            File dir=location.file;
            directoryStamp=RestoreSidecars.stamp(dir,true);
            if (windows!=null) windows.verify(directoryStamp);
            if (windowed()) collectTargets(row,selected,targetCount,windows);
            try (var paths=Files.newDirectoryStream(dir.toPath())) {
                for (var path:paths) add(path.getFileName().toString(),null,-1,-1);
            }
            checkDirectory();
        } else {
            if (windowed()) throw new Changed();
            documents(false);
        }
        long indexed=BuildConfig.DEBUG ? System.nanoTime() : 0;
        indexOwners(row,selected);
        if (BuildConfig.DEBUG && (windowed() || fileCount>=1000))
            android.util.Log.d("Integrity", "entries="+fileCount+" window="+windowed()
                    +" listMs="+(indexed-start)/1_000_000+" ownersMs="+(System.nanoTime()-indexed)/1_000_000);
    }

    boolean windowed() { return windowStems!=null; }

    boolean covers(Row row) {
        return !windowed() || windowStems.contains(row.name())
                && windowStems.contains(SidecarManager.baseName(row.name()));
    }

    // The frozen scan is ordered by directory and media ID. Only selected names spend
    // this budget, so a sparse selection can share one pass across many media pages.
    private void collectTargets(Row first,LongPredicate selected,int count,Windows windows) throws IOException {
        control.check();
        if (!addTarget(first.name())) throw new Limit();
        if (--count==0) return;
        String sql="SELECT m.id,m.name FROM media m WHERE m.volume=? AND m.folder_key=? AND m.id>?"
                +" AND m.offline=0 AND "+IntegrityLibrary.VISIBLE+" ORDER BY m.id";
        String[] args={first.volume(),FolderUtils.normalize(first.folder()),Long.toString(first.id())};
        try (Cursor c=AppDatabase.get(context).getReadableDatabase().rawQuery(sql,args,control.signal())) {
            while (c.moveToNext()) {
                if ((c.getPosition()&127)==0) control.check();
                if (!selected.test(c.getLong(0))) continue;
                String name=c.getString(1);
                if (valid(name) && (windows==null || !windows.excluded(name))
                        && (!addTarget(name) || --count==0)) break;
            }
        }
    }

    private boolean addTarget(String name) {
        String stem=SidecarManager.baseName(name);
        // Reserve most of the original budget for actual entries and outside owners.
        if (characters+name.length()+stem.length()>MAX_CHARS*2/5) return false;
        if (windowStems.add(name)) characters+=name.length();
        if (windowStems.add(stem)) characters+=stem.length();
        collected++;
        return true;
    }

    static StorageAccess.Ref resolve(Context context, Row row) throws IOException {
        var folder=new ScanFolder(row.volume(),row.folder());
        if (!folder.volume.matches("[a-z0-9_-]+") || ScanDirectories.hidden(context,folder.path)
                || HiddenStorage.isHiddenRelativePath(folder.path) || folder.path.contains("\\")
                || ("/"+folder.path+"/").contains("/../")) throw new IOException();
        StorageAccess access=new StorageAccess(context);
        String parent=row.parent();
        boolean all=StorageAccess.allFilesAccess();
        if (parent!=null && !parent.isEmpty()) {
            Uri doc=Uri.parse(parent);
            if (DocumentsContract.isTreeUri(doc)) {
                String treeId=DocumentsContract.getTreeDocumentId(doc);
                Uri tree=DocumentsContract.buildTreeDocumentUri(doc.getAuthority(),treeId);
                if (access.roots().contains(tree)
                        && StorageAccess.containsDocument(treeId,DocumentsContract.getDocumentId(doc))) return safeDocument(doc);
            }
            if (!all || !"com.android.externalstorage.documents".equals(doc.getAuthority())) throw new IOException();
        }
        File root=StoragePaths.root(folder.volume);
        File expected=new File(root,folder.path);
        File local=row.path()==null || row.path().isEmpty() ? expected : new File(row.path()).getParentFile();
        if (local==null || !local.isAbsolute()) throw new IOException();
        File privateRoot=new File(context.getApplicationInfo().dataDir);
        boolean own=local.toPath().startsWith(privateRoot.toPath());
        if (own || all || Build.VERSION.SDK_INT<30 && Environment.isExternalStorageLegacy()) {
            if ((!own && !expected.equals(local)) || !local.equals(local.getCanonicalFile())
                    || HiddenStorage.isHiddenPath(local) || TrashPurger.trashPath(local.getPath())) throw new IOException();
            for (File p=local.getParentFile(); p!=null && !p.equals(root.getParentFile()); p=p.getParentFile()) {
                if (p.equals(privateRoot)) break;
                if (new File(p,".nomedia").exists() || new File(p,VaultRepository.HEADER).exists()) throw new IOException();
                if (p.equals(root)) break;
            }
            return new StorageAccess.Ref(null,local);
        }
        // A partial MediaStore grant cannot establish the absence of a non-media file.
        for (Uri tree:access.roots()) {
            if (!DocumentsContract.isTreeUri(tree)
                    || !"com.android.externalstorage.documents".equals(tree.getAuthority())) continue;
            String id=ScanDirectories.documentId(DocumentsContract.getTreeDocumentId(tree),folder);
            if (id!=null) return safeDocument(DocumentsContract.buildDocumentUriUsingTree(tree,id));
        }
        throw new IOException();
    }

    private static StorageAccess.Ref safeDocument(Uri doc) throws IOException {
        var ref=new StorageAccess.Ref(doc,null);
        String id=DocumentsContract.getDocumentId(doc);
        if (HiddenStorage.isHiddenLocation(ref) || TrashPurger.trashPath(id) || id.contains("/../") || id.endsWith("/.."))
            throw new IOException();
        return ref;
    }

    private static void requireComplete(Bundle extras) throws IOException {
        if (extras!=null && (extras.getBoolean(DocumentsContract.EXTRA_LOADING)
                || extras.containsKey(DocumentsContract.EXTRA_ERROR))) throw new IOException();
    }

    // A document ID is an identity, not a clock. Compare against a fresh directory cursor
    // before committing a page, including both spellings, the original and possible owners.
    private void documents(boolean verify) throws IOException {
        Uri uri=location.uri;
        if (verify) {
            Uri tree=DocumentsContract.buildTreeDocumentUri(uri.getAuthority(),DocumentsContract.getTreeDocumentId(uri));
            if (!new StorageAccess(context).roots().contains(tree)) throw new Changed();
        }
        Uri children=DocumentsContract.buildChildDocumentsUriUsingTree(uri,DocumentsContract.getDocumentId(uri));
        try (Cursor c=context.getContentResolver().query(children,COLUMNS,null,null,null,control.signal())) {
            if (c==null) throw new IOException();
            requireComplete(c.getExtras());
            Set<String> ids=new HashSet<>();
            int count=0, unique=0;
            while (c.moveToNext()) {
                if ((ids.size()&127)==0) control.check();
                String id=c.getString(0), name=c.getString(1);
                if (ids.size()>=MAX_NAMES) throw new Limit();
                if (id==null || id.isEmpty() || !ids.add(id) || !valid(name)) throw new IOException();
                if (Document.MIME_TYPE_DIR.equals(c.getString(4))
                        || StorageAccess.isPartFileName(name) || ends(name,".asxmp")) continue;
                long size=c.isNull(2)?-1:c.getLong(2), modified=c.isNull(3)?-1:c.getLong(3);
                count++;
                if (!verify) add(name,id,size,modified);
                else {
                    Entry old=byName.get(name);
                    if (old==null || !old.ambiguous && (!name.equals(old.name) || !id.equals(old.document)
                            || size!=old.size || modified!=old.modified)) throw new Changed();
                    if (!old.ambiguous) unique++;
                }
            }
            requireComplete(c.getExtras());
            if (verify && (count!=fileCount || unique!=uniqueCount)) throw new Changed();
            fileCount=count;
        }
    }

    void verifyListing() throws IOException {
        if (location.file==null) documents(true);
        else {
            checkDirectory();
            if (!windowed()) return;
            for (var file:evidence.entrySet()) {
                control.check();
                if (!file.getValue().equals(RestoreSidecars.stamp(new File(location.file,file.getKey().name),false)))
                    throw new Changed();
            }
            evidence.clear();
            checkDirectory();
        }
    }

    private void add(String name, String document, long size, long modified) throws IOException {
        if ((fileCount++&127)==0) control.check();
        if (!valid(name) || ".nomedia".equalsIgnoreCase(name) || VaultRepository.HEADER.equals(name))
            throw new IOException();
        if (StorageAccess.isPartFileName(name) || ends(name,".asxmp")) return;
        // Keep both spellings and every possible owner, including unselected files
        // with unknown extensions. Protection markers above always apply globally.
        if (windowed() && !windowStems.contains(SidecarManager.baseName(name))
                && (ends(name,".xmp") || !windowStems.contains(name))) return;
        characters+=name.length()+(document==null?0:document.length());
        if (byName.size()+(windowed() ? windowStems.size() : 0)>=MAX_NAMES || characters>MAX_CHARS) {
            // A changed directory or revoked access must never be retried as a capacity failure.
            checkDirectory();
            throw new Limit(location.file!=null,collected,directoryStamp);
        }
        Entry item=new Entry(name,document,size,modified);
        Entry old=byName.putIfAbsent(name,item);
        if (old==null) uniqueCount++;
        else if (!old.ambiguous) { old.ambiguous=true; uniqueCount--; }
    }

    static boolean valid(String name) {
        return name!=null && !name.isEmpty() && !".".equals(name) && !"..".equals(name)
                && name.indexOf('/')<0 && name.indexOf('\\')<0 && name.indexOf(0)<0;
    }

    private static boolean ends(String s,String suffix) {
        return s.regionMatches(true,s.length()-suffix.length(),suffix,0,suffix.length());
    }

    // A.jpg.xmp may belong both to A.jpg and to A.jpg.png. Unknown extensions are
    // possible owners too. Resolve all shared spellings in one directory query.
    private void indexOwners(Row row, LongPredicate selected) {
        int scanned=0;
        boolean hasSidecars=false;
        for (Entry e:byName.values()) {
            if ((scanned++&127)==0) control.check();
            if (ends(e.name,".xmp")) { hasSidecars=true; continue; }
            int weight=e.ambiguous?2:1;
            Entry a=canonical(e.name), b=legacy(e.name);
            if (a!=null) a.owners+=weight;
            if (b!=null && b!=a) b.owners+=weight;
        }
        if (!hasSidecars) return;
        // A temporarily missing or protected owner may exist only in the database.
        // Never infer exclusivity from one remaining image in the directory.
        String sql="SELECT m.id,m.name,m.path,m.uri,m.is_video,(m.offline=0 AND ("+IntegrityLibrary.VISIBLE
                +") AND NOT ("+IntegrityLibrary.BUSY+")) FROM media m"+(windowed()?" NOT INDEXED":"")+" WHERE m.volume=? AND m.folder_key=?";
        String[] args={row.volume(),FolderUtils.normalize(row.folder())};
        if (!windowed()) {
            try (Cursor c=AppDatabase.get(context).getReadableDatabase().rawQuery(sql,args,control.signal())) {
                readOwners(c,selected);
            }
            return;
        }
        // A single cursor over the wide path/URI rows can rerun the entire busy/hidden
        // predicate on each CursorWindow refill. Seek by the primary key for the fallback.
        String page=sql+" AND m.id>? ORDER BY m.id LIMIT 1024";
        long after=Long.MIN_VALUE;
        while (true) {
            control.check();
            String[] bind={args[0],args[1],Long.toString(after)};
            try (Cursor c=AppDatabase.get(context).getReadableDatabase().rawQuery(page,bind,control.signal())) {
                readOwners(c,selected);
                if (c.getCount()<1024) break;
                if (!c.moveToLast() || c.getLong(0)<=after) throw new IllegalStateException();
                after=c.getLong(0);
            }
        }
    }

    private void readOwners(Cursor c,LongPredicate selected) {
        Map<Long,Entry> check=new HashMap<>();
        var grants=new IntegrityLibraryAccess(context);
        while (c.moveToNext()) {
            if ((c.getPosition()&127)==0) control.check();
            String name=c.getString(1);
            if (!valid(name)) continue;
            Entry a=canonical(name), b=legacy(name);
            if (a==null && b==null) continue;
            Entry original=byName.get(name);
            if (original==null || original.ambiguous || !original.name.equals(name) || c.getInt(5)==0
                    || !matches(original,c.getString(2),c.getString(3))) {
                if (a!=null) a.restricted=true;
                if (b!=null) b.restricted=true;
                continue;
            }
            if (!(a!=null && a.shared() || b!=null && b.shared())) continue;
            long id=c.getLong(0);
            boolean video=c.getInt(4)!=0;
            if (!selected.test(id) || !grants.accept(id,c.getString(3),video)) continue;
            if (video) {
                if (a!=null) a.includesVideo=true;
                if (b!=null) b.includesVideo=true;
            }
            check.put(id,original);
            if (check.size()>=256) {
                include(check,grants);
                grants=new IntegrityLibraryAccess(context);
            }
        }
        if (!check.isEmpty()) include(check,grants);
    }

    private void include(Map<Long,Entry> check,IntegrityLibraryAccess grants) {
        grants.filter(check,control.signal());
        for (Entry original:check.values()) {
            if (original.counted) continue;
            original.counted=true;
            Entry a=canonical(original.name), b=legacy(original.name);
            if (a!=null) a.selectedOwners++;
            if (b!=null && b!=a) b.selectedOwners++;
        }
        check.clear();
    }

    private boolean matches(Entry e,String path,String uri) {
        if (location.file!=null) {
            File file=new File(location.file,e.name);
            if (path!=null && !path.isEmpty() && !file.equals(new File(path))) return false;
            if (uri==null || !uri.startsWith("file:")) return true;
            String pathPart=Uri.parse(uri).getPath();
            return pathPart!=null && file.equals(new File(pathPart));
        }
        if (uri!=null && uri.startsWith("content://media/")) return true;
        return documentUri(e).toString().equals(uri);
    }

    Entry original(Row row) {
        Entry e=byName.get(row.name());
        return e!=null && !e.ambiguous && e.name.equals(row.name()) && matches(e,row.path(),row.uri()) ? e : null;
    }

    Entry canonical(String name) { return byName.get(SidecarManager.baseName(name)+".xmp"); }
    Entry legacy(String name) { return byName.get(name+".xmp"); }

    // Only called for a detail that passed both naming and ownership checks. A
    // canonical and a legacy file can share exactly one owner: this original.
    String sharedImpact(String name) {
        Entry first=canonical(name), second=legacy(name);
        if (first==null) first=second;
        if (first==second) second=null;
        if (first==null || first.ambiguous || first.inaccessible()
                || second!=null && (second.ambiguous || second.inaccessible())) return "";
        int owners=first.owners+(second==null ? 0 : second.owners-1);
        if (owners<2) return "";
        boolean video=first.includesVideo || second!=null && second.includesVideo;
        return "涉及 "+(second==null ? 1 : 2)+" 份 XMP · 影响 "+owners+(video ? " 项媒体" : " 张图片");
    }

    void checkDirectory() throws IOException {
        if (location.file!=null && !directoryStamp.equals(RestoreSidecars.stamp(location.file,true)))
            throw new Changed();
    }

    // Coarse directory clocks can stay unchanged across a file creation.
    void confirmAbsent(String name) throws IOException {
        if (location.file==null) return;
        if (!Files.notExists(new File(location.file,SidecarManager.baseName(name)+".xmp").toPath(),LinkOption.NOFOLLOW_LINKS)
                || !Files.notExists(new File(location.file,name+".xmp").toPath(),LinkOption.NOFOLLOW_LINKS))
            throw new Changed();
    }

    Iterable<Entry> entries() { return byName.values(); }

    // Orphan classification relies on absence of *any* owner, even an unsupported
    // extension. Check the complete name set again even if local clocks are coarse.
    void confirmOwners() throws IOException {
        if (windowed()) throw new Limit();
        verifyListing();
        if (location.file==null) return;
        int seen=0;
        try (var paths=Files.newDirectoryStream(location.file.toPath())) {
            for (var path:paths) {
                if ((seen&127)==0) control.check();
                String name=path.getFileName().toString();
                if (StorageAccess.isPartFileName(name) || ends(name,".asxmp")) continue;
                Entry e=byName.get(name);
                if (e==null || e.ambiguous || !name.equals(e.name)) throw new Changed();
                seen++;
            }
        }
        if (seen!=byName.size()) throw new Changed();
        checkDirectory();
    }

    /** The page can only offer processing for an unambiguous local canonical target.
     * Check even the not-yet-created name for database-only or unindexed siblings. */
    boolean exclusive(Row row, Entry canonical, Entry legacy) throws IOException {
        if (windowed() || location.file==null || legacy!=null || !location.file.canWrite()
                || row.mediaSize()<=0 || row.mediaModified()<=0 || !row.relation().isEmpty()) return false;
        String stem=SidecarManager.baseName(row.name());
        if (row.name().equals(stem)) return false;
        if (canonical!=null && (!canonical.name.equals(stem+".xmp") || canonical.ambiguous
                || canonical.restricted || canonical.owners!=1 || !new File(location.file,canonical.name).canWrite())) return false;
        if (canonical==null) confirmAbsent(row.name());
        int n=0;
        for (Entry e:byName.values()) {
            if ((n++&127)==0) control.check();
            if (!ends(e.name,".xmp") && !e.name.equals(row.name()) && owns(e.name,stem)) return false;
        }
        String[] args={row.volume(),FolderUtils.normalize(row.folder()),Long.toString(row.id())};
        try (Cursor c=AppDatabase.get(context).getReadableDatabase().rawQuery(
                "SELECT name FROM media WHERE volume=? AND folder_key=? AND id<>?",args,control.signal())) {
            while (c.moveToNext()) {
                if ((c.getPosition()&127)==0) control.check();
                if (owns(c.getString(0),stem)) return false;
            }
        }
        return true;
    }

    private static boolean owns(String name,String stem) {
        return stem.equalsIgnoreCase(name) || stem.equalsIgnoreCase(SidecarManager.baseName(name));
    }

    private String identity(Entry file) {
        return location.file!=null ? new File(location.file,file.name).getPath() : documentUri(file).toString();
    }

    String locationKey(Entry file) { return digest(identity(file)); }

    String token(Entry file,RestoreSidecars.Stamp stamp) {
        return digest(identity(file)+"\0"+stamp.key()+"\0"+stamp.size()+"\0"+stamp.modified());
    }

    static String digest(String value) {
        try { return StorageAccess.hash(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)); }
        catch (Exception unavailable) { throw new IllegalStateException(); }
    }

    private Uri documentUri(Entry e) {
        return DocumentsContract.buildDocumentUriUsingTree(location.uri,e.document);
    }

    RestoreSidecars.Stamp stamp(Entry e) throws IOException {
        if (location.file!=null) {
            var current=RestoreSidecars.stamp(new File(location.file,e.name),false);
            if (evidence!=null) {
                var first=evidence.putIfAbsent(e,current);
                if (first!=null && !first.equals(current)) throw new Changed();
            }
            return current;
        }
        return new RestoreSidecars.Stamp(java.nio.file.attribute.FileTime.fromMillis(e.modified),e.size,e.document);
    }

    InputStream open(Entry e) throws IOException {
        if (location.file!=null)
            return Files.newInputStream(new File(location.file,e.name).toPath(),LinkOption.NOFOLLOW_LINKS);
        Uri document=documentUri(e);
        safeDocument(document);
        InputStream stream=context.getContentResolver().openInputStream(document);
        if (stream==null) throw new IOException();
        return stream;
    }
}
