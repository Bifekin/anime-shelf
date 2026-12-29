package com.animeshelf.app.imagesearch;

import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.RectF;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.system.Os;
import android.system.StructStat;
import com.animeshelf.app.AppDatabase;
import com.animeshelf.app.ImageSearchIndex;
import com.animeshelf.app.LibraryQuery;
import com.animeshelf.app.Models;
import com.animeshelf.app.StorageAccess;
import com.animeshelf.app.ThumbnailLoader;
import com.animeshelf.app.VectorSimd;
import com.animeshelf.app.VisualAlignment;
import com.animeshelf.app.VisualFingerprint;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.BooleanSupplier;

public final class ImageSearchEngine {
    private static final int LIMIT=60, ALIGN_LIMIT=24, EXACT_SIZE_SCAN_LIMIT=256, CROP_COARSE_LIMIT=300;
    private static final int INLINE_HASH_DECODE_MAX_BYTES=20*1024*1024;
    private static final int ALIGN_THUMB_MIN_EDGE=320;
    private static final long RACY_MTIME_WINDOW_MS=2_000L;
    static final float WHOLE_MIN_SEMANTIC=.61f, WHOLE_MIN_COPY=.38f;
    private static final VisualAlignment.Box WHOLE=new VisualAlignment.Box(0,0,1,1);
    private static final int BATCH_SIZE=512;
    private static final int SEARCH_THREADS=Math.max(2,Math.min(4,Runtime.getRuntime().availableProcessors()));
    static final ExecutorService SEARCH_POOL=Executors.newFixedThreadPool(SEARCH_THREADS,r->{
        Thread t=new Thread(r,"ImageSearch-Score");
        t.setDaemon(true);
        return t;
    });
    private static final ExecutorService HASH_BACKFILL_POOL=Executors.newSingleThreadExecutor(r->{
        Thread t=new Thread(r,"ImageSearch-HashBackfill");
        t.setDaemon(true);
        return t;
    });
    private record RawRow(long id,String digest,byte[] summary,byte[] dino,byte[] sscd) {}
    private record ExtractedQuery(ImageSearchIndex.Features features,VisualFingerprint.Frame frame) {}
    private final Context context;
    public final ImageSearchIndex index;
    // Only the query descriptors for the current screen. No path, pixels or gallery-sized cache.
    private ImageSearchIndex.Features previewFeatures;
    public enum Depth { QUICK, DEEP }

    public record Hit(Models.MediaItem media, boolean same, String evidence, VisualAlignment.Box queryBox,
                      VisualAlignment.Box matchBox, float rank, SimilarityLevel strictestLevel, int matchPercent) {
        public Hit(Models.MediaItem media, boolean same, String evidence, VisualAlignment.Box queryBox,
                   VisualAlignment.Box matchBox, float rank, SimilarityLevel strictestLevel) {
            this(media,same,evidence,queryBox,matchBox,rank,strictestLevel,
                    same?100:Math.max(1,Math.min(99,Math.round(rank*75f))));
        }

        public String badgeLabel() {
            if ("文件内容一致".equals(evidence)) return "相同";
            if (same) return "疑似";
            int pct=matchPercent>0?matchPercent:Math.max(1,Math.min(99,Math.round(rank*75f)));
            return pct+"%";
        }
    }
    public record Candidate(long id, VisualFingerprint.Similarity fingerprint, boolean exact, float semantic,
                            float copy, float rank) {}
    public enum SimilarityLevel { HIGH, MEDIUM, LOW }

    private record Entry(Candidate candidate, float score) {}
    private record Stamp(long dev,long inode,long bytes,long seconds,long nanos) {}

    public ImageSearchEngine(Context context) {
        this.context=context.getApplicationContext();
        index=new ImageSearchIndex(AppDatabase.get(context));
    }

    private static void check(BooleanSupplier stop) throws InterruptedException {
        if (stop.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new InterruptedException();
    }

    private Stamp stamp(Uri uri) {
        try {
            if ("file".equals(uri.getScheme())) return stamp(Os.stat(uri.getPath()));
            try (ParcelFileDescriptor file=context.getContentResolver().openFileDescriptor(uri,"r")) {
                return file==null?null:stamp(Os.fstat(file.getFileDescriptor()));
            }
        } catch (Exception ignored) { return null; }
    }

    private static Stamp stamp(StructStat stat) {
        if (!android.system.OsConstants.S_ISREG(stat.st_mode)) return null;
        return new Stamp(stat.st_dev,stat.st_ino,stat.st_size,stat.st_mtim.tv_sec,stat.st_mtim.tv_nsec);
    }

    enum BuildResult { INDEXED, SKIPPED, STALE }

    /** Pre-decoded item handed from producer threads to the single ONNX consumer thread. */
    static final class PreparedImage {
        final Models.MediaItem item;
        final Stamp before;
        final String digest;
        final ImageSearchIndex.Features reusedFeatures;
        final VisualFingerprint fingerprint;
        final Bitmap bitmap;
        final boolean animated;
        final Exception error;

        private PreparedImage(Models.MediaItem item, Stamp before, String digest,
                              ImageSearchIndex.Features reusedFeatures, VisualFingerprint fingerprint,
                              Bitmap bitmap, boolean animated, Exception error) {
            this.item=item;
            this.before=before;
            this.digest=digest;
            this.reusedFeatures=reusedFeatures;
            this.fingerprint=fingerprint;
            this.bitmap=bitmap;
            this.animated=animated;
            this.error=error;
        }

        void recycle() {
            if (bitmap!=null && !bitmap.isRecycled()) bitmap.recycle();
        }
    }

    static final class PendingSave {
        final Models.MediaItem item;
        final Stamp before;
        final ImageSearchIndex.Features features; // null => animated / skipped

        PendingSave(Models.MediaItem item, Stamp before, ImageSearchIndex.Features features) {
            this.item=item;
            this.before=before;
            this.features=features;
        }
    }

    static boolean isValidSha256(String hash) {
        if (hash==null || hash.length()!=64) return false;
        for (int i=0;i<64;i++) {
            char c=hash.charAt(i);
            if (!((c>='0' && c<='9') || (c>='a' && c<='f'))) return false;
        }
        return true;
    }

    private boolean canReuseStoredHash(Models.MediaItem item, Stamp before) {
        if (item==null || !isValidSha256(item.hash) || before==null) return false;
        if (item.size<=0 || item.size!=before.bytes || item.dateModified<=0) return false;
        long beforeMs=before.seconds*1000L + before.nanos/1_000_000L;
        boolean mtimeMatches=(beforeMs==item.dateModified)
                || (item.dateModified%1000L==0L && before.seconds*1000L==item.dateModified);
        if (!mtimeMatches) return false;
        return Math.abs(System.currentTimeMillis()-beforeMs) > RACY_MTIME_WINDOW_MS;
    }

    private String resolveBuildDigest(Models.MediaItem item, Uri uri, Stamp before, byte[] buffer, BooleanSupplier stop) throws Exception {
        if (canReuseStoredHash(item, before)) return item.hash;
        return StorageAccess.hash(context, uri, stop, buffer);
    }

    PreparedImage prepare(Models.MediaItem item, byte[] buffer, BooleanSupplier stop) {
        Bitmap bitmap=null;
        try {
            check(stop);
            Uri uri=Uri.parse(item.uri);
            Stamp before=stamp(uri);
            if (before!=null && item.size>0 && item.size!=before.bytes) {
                return new PreparedImage(item,before,null,null,null,null,false,new IOException("文件已变化，请先刷新图库"));
            }
            String digest;
            byte[] rawBytes=null;
            if (canReuseStoredHash(item, before)) {
                digest=item.hash;
            } else {
                int maxInline=(before!=null && before.bytes>INLINE_HASH_DECODE_MAX_BYTES)
                        ? 0 : INLINE_HASH_DECODE_MAX_BYTES;
                StorageAccess.HashedBytes hashed=StorageAccess.readAndHash(context,uri,maxInline,stop,buffer);
                check(stop);
                if (hashed==null) throw new InterruptedException();
                digest=hashed.digest();
                rawBytes=hashed.bytes();
            }
            check(stop);
            ImageSearchIndex.Features features=index.previous(item.id,digest);
            if (features==null) features=index.byDigest(digest);
            if (features!=null) {
                return new PreparedImage(item,before,digest,features,null,null,false,null);
            }
            try {
                bitmap=rawBytes!=null
                        ? ImageSearchPixels.decode(rawBytes,VisualFingerprint.EDGE,null)
                        : ImageSearchPixels.decode(context,uri,VisualFingerprint.EDGE,null);
                check(stop);
                VisualFingerprint fingerprint=new VisualFingerprint(ImageSearchPixels.frame(bitmap));
                Bitmap handoff=bitmap;
                bitmap=null;
                return new PreparedImage(item,before,digest,null,fingerprint,handoff,false,null);
            } catch (ImageSearchPixels.Animated ignored) {
                return new PreparedImage(item,before,digest,null,null,null,true,null);
            }
        } catch (Exception error) {
            return new PreparedImage(item,null,null,null,null,null,false,error);
        } finally {
            if (bitmap!=null && !bitmap.isRecycled()) bitmap.recycle();
        }
    }

    PendingSave finishPrepared(PreparedImage prepared, ImageSearchModel model, BooleanSupplier stop) throws Exception {
        try {
            if (prepared.error!=null) throw prepared.error;
            check(stop);
            if (prepared.animated) {
                return new PendingSave(prepared.item,prepared.before,null);
            }
            if (prepared.reusedFeatures!=null) {
                return new PendingSave(prepared.item,prepared.before,prepared.reusedFeatures);
            }
            ImageSearchModel.Vectors vectors=model.encode(prepared.bitmap,false);
            check(stop);
            ImageSearchIndex.Features features=new ImageSearchIndex.Features(
                    prepared.digest,prepared.fingerprint.summary(),prepared.fingerprint.local(),
                    vectors.dino(),vectors.sscd());
            return new PendingSave(prepared.item,prepared.before,features);
        } finally {
            prepared.recycle();
        }
    }

    /** Commits a batch of finished indexing items in one transaction, returning {indexedCount, staleCount}. */
    int[] saveBatch(List<PendingSave> pending, String taskToken, BooleanSupplier stop) throws InterruptedException {
        if (pending==null || pending.isEmpty()) return new int[]{0,0};
        List<ImageSearchIndex.BatchSaveEntry> entries=new ArrayList<>(pending.size());
        List<Boolean> isIndexedFlag=new ArrayList<>(pending.size());
        int stale=0;
        for (PendingSave p:pending) {
            check(stop);
            if (!stable(Uri.parse(p.item.uri),p.before)) {
                stale++;
                continue;
            }
            entries.add(new ImageSearchIndex.BatchSaveEntry(p.item,p.features));
            isIndexedFlag.add(p.features!=null);
        }
        if (entries.isEmpty()) return new int[]{0,stale};
        boolean[] saved=index.saveBatch(entries,taskToken);
        int indexed=0;
        for (int i=0;i<saved.length;i++) {
            if (saved[i]) {
                if (isIndexedFlag.get(i)) indexed++;
            } else {
                stale++;
            }
        }
        return new int[]{indexed,stale};
    }

    BuildResult build(Models.MediaItem item, ImageSearchModel model, String taskToken, byte[] buffer, BooleanSupplier stop) throws Exception {
        Uri uri=Uri.parse(item.uri);
        Stamp before=stamp(uri);
        if (before!=null && item.size>0 && item.size!=before.bytes)
            throw new IOException("文件已变化，请先刷新图库");
        String digest=resolveBuildDigest(item,uri,before,buffer,stop);
        check(stop);
        ImageSearchIndex.Features features=index.previous(item.id,digest);
        if (features==null) features=index.byDigest(digest);
        if (features==null) {
            try { features=extract(uri,null,digest,model,false).features(); }
            catch (ImageSearchPixels.Animated ignore) {
                check(stop);
                return stable(uri,before) && index.save(item,null,taskToken) ? BuildResult.SKIPPED : BuildResult.STALE;
            }
        }
        check(stop);
        return stable(uri,before) && index.save(item,features,taskToken) ? BuildResult.INDEXED : BuildResult.STALE;
    }

    private boolean stable(Uri uri, Stamp before) {
        return before==null || before.equals(stamp(uri));
    }

    private ExtractedQuery extract(Uri source, RectF region, String digest, ImageSearchModel model,
                                   boolean extraCopyRegions) throws Exception {
        return extract(source,region,digest,model,extraCopyRegions,null);
    }

    private ExtractedQuery extract(Uri source, RectF region, String digest, ImageSearchModel model,
                                   boolean extraCopyRegions, Bitmap decoded) throws Exception {
        Bitmap bitmap=decoded!=null?decoded:ImageSearchPixels.decode(context,source,VisualFingerprint.EDGE,region);
        try {
            VisualFingerprint.Frame decodedFrame=ImageSearchPixels.frame(bitmap);
            VisualFingerprint fingerprint=new VisualFingerprint(decodedFrame);
            ImageSearchModel.Vectors vectors=model.encode(bitmap,extraCopyRegions);
            return new ExtractedQuery(
                    new ImageSearchIndex.Features(digest,fingerprint.summary(),fingerprint.local(),vectors.dino(),vectors.sscd()),
                    decodedFrame);
        } finally { if (decoded==null) bitmap.recycle(); }
    }

    private ExtractedQuery extractFingerprintOnly(Uri source, RectF region, String digest, Bitmap decoded) throws Exception {
        Bitmap bitmap=decoded!=null?decoded:ImageSearchPixels.decode(context,source,VisualFingerprint.EDGE,region);
        try {
            VisualFingerprint.Frame decodedFrame=ImageSearchPixels.frame(bitmap);
            VisualFingerprint fingerprint=new VisualFingerprint(decodedFrame);
            return new ExtractedQuery(
                    new ImageSearchIndex.Features(digest,fingerprint.summary(),fingerprint.local(),null,null),
                    decodedFrame);
        } finally { if (decoded==null) bitmap.recycle(); }
    }

    private String hashItemOrUri(Models.MediaItem item, Uri uri, BooleanSupplier stop, byte[] buffer) {
        if (uri!=null) {
            try {
                String digest=StorageAccess.hash(context,uri,stop,buffer);
                if (digest!=null) return digest;
            } catch (Exception ignored) {}
        }
        if (item!=null && item.path!=null && !item.path.isEmpty()) {
            java.io.File local=new java.io.File(item.path);
            if (local.isFile() && local.canRead()) {
                try {
                    return StorageAccess.hash(context,Uri.fromFile(local),stop,buffer);
                } catch (Exception ignored) {}
            }
        }
        return null;
    }

    private long resolveBytes(Models.MediaItem item, Uri uri) {
        if (item!=null && item.size>0) return item.size;
        if (uri!=null) {
            Stamp s=stamp(uri);
            if (s!=null && s.bytes>0) return s.bytes;
        }
        if (item!=null && item.path!=null && !item.path.isEmpty()) {
            java.io.File local=new java.io.File(item.path);
            if (local.isFile()) return local.length();
        }
        return 0;
    }

    public static void awaitHashBackfillForTest() {
        try {
            HASH_BACKFILL_POOL.submit(() -> {}).get();
        } catch (Exception ignored) {}
    }

    // Quick searches bound direct file I/O. A user-requested second pass walks the
    // remaining equal-length files in key order, holding only one page at a time.
    private Map<Long,Hit> findExactByteMatches(Models.MediaItem sourceItem, Uri source, long sourceId,
                                               String sourceDigest, LibraryQuery scope, Depth depth,
                                               BooleanSupplier stop) throws InterruptedException {
        Map<Long,Hit> exactHits=new java.util.LinkedHashMap<>();
        if (sourceDigest==null || sourceDigest.isEmpty()) return exactHits;
        for (Models.MediaItem matched:index.exactDigestMatches(scope,sourceId,sourceDigest,LIMIT)) {
            check(stop);
            if (exactHits.size()>=LIMIT) break;
            exactHits.put(matched.id,new Hit(matched,true,"文件内容一致",WHOLE,WHOLE,5,SimilarityLevel.HIGH));
        }
        long sourceBytes=resolveBytes(sourceItem,source);
        long after=0;
        while (sourceBytes>0 && exactHits.size()<LIMIT) {
            check(stop);
            List<Models.MediaItem> rawCandidates=index.sameSizeCandidates(scope,sourceId,sourceBytes,after,EXACT_SIZE_SCAN_LIMIT);
            if (rawCandidates.isEmpty()) break;
            List<Models.MediaItem> pending=new ArrayList<>(rawCandidates.size());
            for (Models.MediaItem candidate:rawCandidates) {
                if (!exactHits.containsKey(candidate.id)) pending.add(candidate);
            }
            int count=pending.size();
            if (count>0) {
                String[] digests=new String[count];
                if (count<4) {
                    byte[] buffer=new byte[128*1024];
                    for (int i=0;i<count;i++) {
                        check(stop);
                        Models.MediaItem c=pending.get(i);
                        digests[i]=hashItemOrUri(c,Uri.parse(c.uri),stop,buffer);
                    }
                } else {
                    int workers=Math.min(SEARCH_THREADS,count);
                    int chunk=(count+workers-1)/workers;
                    List<Future<?>> futures=new ArrayList<>(workers);
                    try {
                        for (int w=0;w<workers;w++) {
                            final int from=w*chunk, to=Math.min(count,from+chunk);
                            if (from>=to) break;
                            futures.add(SEARCH_POOL.submit(()->{
                                byte[] buffer=new byte[128*1024];
                                for (int i=from;i<to;i++) {
                                    if (stop.getAsBoolean() || Thread.currentThread().isInterrupted()) return;
                                    Models.MediaItem c=pending.get(i);
                                    digests[i]=hashItemOrUri(c,Uri.parse(c.uri),stop,buffer);
                                }
                            }));
                        }
                        for (Future<?> f:futures) {
                            try { f.get(); }
                            catch (ExecutionException e) { throw new RuntimeException(e.getCause()); }
                        }
                    } finally {
                        for (Future<?> f:futures) f.cancel(true);
                    }
                }
                check(stop);
                List<ImageSearchIndex.HashUpdate> updates=new ArrayList<>();
                for (int i=0;i<count;i++) {
                    String candDigest=digests[i];
                    Models.MediaItem candidate=pending.get(i);
                    if (depth==Depth.QUICK && isValidSha256(candDigest) && !candDigest.equals(candidate.hash)) {
                        updates.add(new ImageSearchIndex.HashUpdate(
                                candidate.id,candidate.uri,candidate.size,candidate.dateModified,candDigest,candidate.hash));
                    }
                    if (sourceDigest.equals(candDigest) && exactHits.size()<LIMIT) {
                        exactHits.put(candidate.id,new Hit(candidate,true,"文件内容一致",WHOLE,WHOLE,5,SimilarityLevel.HIGH));
                    }
                }
                if (depth==Depth.QUICK && !updates.isEmpty()) {
                    HASH_BACKFILL_POOL.execute(()->{
                        try { index.backfillMediaHashes(updates); }
                        catch (Exception ignored) {}
                    });
                }
            }
            if (depth==Depth.QUICK || rawCandidates.size()<EXACT_SIZE_SCAN_LIMIT) break;
            after=rawCandidates.get(rawCandidates.size()-1).id;
        }
        return exactHits;
    }

    public List<Hit> search(Uri source, long sourceId, RectF region, LibraryQuery scope, BooleanSupplier stop) throws Exception {
        return search(source,sourceId,region,scope,SimilarityLevel.MEDIUM,stop);
    }

    public List<Hit> search(Uri source,long sourceId,RectF region,LibraryQuery scope,
                            SimilarityLevel level,BooleanSupplier stop) throws Exception {
        return forLevel(searchAll(source,sourceId,region,scope,index.coverage(scope),stop),level);
    }

    static List<Hit> forLevel(List<Hit> hits,SimilarityLevel level) {
        if (level==SimilarityLevel.LOW) return hits;
        List<Hit> shown=new ArrayList<>();
        for (Hit hit:hits) {
            if (hit.strictestLevel().ordinal()<=level.ordinal()) shown.add(hit);
            if (shown.size()==LIMIT) break;
        }
        return shown;
    }

    List<Hit> searchAll(Uri source,long sourceId,RectF region,LibraryQuery scope,
                        ImageSearchIndex.Coverage coverage,BooleanSupplier stop) throws Exception {
        return searchAll(source,sourceId,region,scope,coverage,null,stop);
    }

    List<Hit> searchAll(Uri source,long sourceId,RectF region,LibraryQuery scope,
                        ImageSearchIndex.Coverage coverage,Bitmap decoded,BooleanSupplier stop) throws Exception {
        return searchAll(source,sourceId,region,scope,coverage,decoded,Depth.QUICK,stop);
    }

    List<Hit> searchAll(Uri source,long sourceId,RectF region,LibraryQuery scope,
                        ImageSearchIndex.Coverage coverage,Bitmap decoded,Depth depth,BooleanSupplier stop) throws Exception {
        check(stop);
        if (depth==Depth.QUICK) previewFeatures=null;
        Models.MediaItem sourceItem=sourceId==0?null:index.media(sourceId);
        if (sourceId!=0 && sourceItem==null) throw new IOException("查询图已移出普通图库");
        ImageSearchIndex.Features query=sourceId>0&&region==null?index.cached(sourceId):null;
        String sourceDigest=query!=null?query.digest():null;
        if (region==null && sourceDigest==null) {
            if (sourceItem!=null) sourceDigest=index.duplicateDigest(sourceItem);
            if (sourceDigest==null) sourceDigest=hashItemOrUri(sourceItem,source,stop,new byte[128*1024]);
        }
        check(stop);

        // Phase 1: Exact digest matching in the same live scope, independent of model availability.
        Map<Long,Hit> exactHits=region==null
                ?findExactByteMatches(sourceItem,source,sourceId,sourceDigest,scope,depth,stop)
                :new java.util.LinkedHashMap<>();

        // Phase 2: Visual & semantic matching across indexed images in scope.
        boolean hasModels=true;
        VisualFingerprint.Frame cachedQueryFrame=null;
        if (coverage.ready()==0) {
            List<Hit> directOnly=new ArrayList<>(exactHits.values());
            directOnly.sort(Comparator.comparingDouble(Hit::rank).reversed().thenComparingLong(hit->hit.media.id));
            return new ArrayList<>(directOnly.subList(0,Math.min(LIMIT,directOnly.size())));
        }
        if (query==null && region==null && depth==Depth.DEEP && previewFeatures!=null
                && isValidSha256(sourceDigest) && sourceDigest.equals(previewFeatures.digest())) {
            query=previewFeatures;
        }
        if (query==null) {
            ImageSearchModel.Kind missing=ImageSearchModel.missing(context);
            if (missing==null) {
                try (ImageSearchModel model=new ImageSearchModel(context)) {
                    ExtractedQuery extracted=extract(source,region,sourceDigest,model,region==null,decoded);
                    query=extracted.features();
                    cachedQueryFrame=extracted.frame();
                    if (region==null && decoded!=null) previewFeatures=query;
                }
            } else {
                hasModels=false;
                try {
                    ExtractedQuery extracted=extractFingerprintOnly(source,region,sourceDigest,decoded);
                    query=extracted.features();
                    cachedQueryFrame=extracted.frame();
                } catch (Exception error) {
                    if (!exactHits.isEmpty()) {
                        return new ArrayList<>(exactHits.values());
                    }
                    throw new IOException("请先准备 "+missing.label+" 模型",error);
                }
            }
        }
        check(stop);
        VisualFingerprint fingerprint=new VisualFingerprint(query.summary(),query.local());
        List<Candidate> selected=shortlist(query,fingerprint,scope,sourceId,region!=null,depth,stop);
        List<Long> ids=new ArrayList<>();
        for (Candidate candidate:selected) if (!exactHits.containsKey(candidate.id)) ids.add(candidate.id);
        Map<Long,Models.MediaItem> items=new HashMap<>();
        for (Models.MediaItem item:index.media(scope,ids)) items.put(item.id,item);
        List<Hit> hits=new ArrayList<>(exactHits.values());

        // Pass 1: Identify up to ALIGN_LIMIT candidates needing local geometric alignment.
        List<Candidate> alignCandidates=new ArrayList<>(ALIGN_LIMIT);
        List<Models.MediaItem> alignItems=new ArrayList<>(ALIGN_LIMIT);
        List<Long> alignIds=new ArrayList<>(ALIGN_LIMIT);
        for (Candidate candidate:selected) {
            if (exactHits.containsKey(candidate.id)) continue;
            Models.MediaItem item=items.get(candidate.id);
            if (item==null || candidate.exact) continue;
            VisualFingerprint.Similarity f=candidate.fingerprint;
            if (region==null && f!=null && f.identical() && (!hasModels || candidate.copy>=.75f)) continue;
            if (alignCandidates.size()<ALIGN_LIMIT && fingerprint.points.size()>=7 && f!=null
                    && (f.corners()>=.055f || candidate.copy>.56f || f.wholeDistance()<19)) {
                alignCandidates.add(candidate);
                alignItems.add(item);
                alignIds.add(item.id);
            }
        }

        // Pass 2: Batch-fetch local descriptors and run local alignment across SEARCH_POOL (up to 4 threads).
        Map<Long,VisualAlignment.Evidence> alignedEvidence=new HashMap<>();
        if (!alignCandidates.isEmpty()) {
            check(stop);
            VisualFingerprint.Frame qFrame=cachedQueryFrame;
            if (qFrame==null) {
                try { qFrame=decoded==null?frame(source,region):ImageSearchPixels.frame(decoded); }
                catch (IOException | RuntimeException ignored) {}
            }
            if (qFrame!=null) {
                Map<Long,byte[]> locals=index.cachedLocals(alignIds);
                final VisualFingerprint.Frame queryFrame=qFrame;
                int alignCount=alignItems.size();
                VisualAlignment.Evidence[] results=new VisualAlignment.Evidence[alignCount];
                if (alignCount==1) {
                    byte[] localBytes=locals.get(alignItems.get(0).id);
                    if (localBytes!=null) {
                        try {
                            VisualFingerprint.Frame target=frameForAlignment(alignItems.get(0));
                            results[0]=VisualAlignment.verify(queryFrame,fingerprint.points,target,VisualFingerprint.points(localBytes));
                        } catch (IOException | RuntimeException ignored) {}
                    }
                } else {
                    int workers=Math.min(SEARCH_THREADS,alignCount);
                    List<Future<?>> futures=new ArrayList<>(workers);
                    java.util.concurrent.atomic.AtomicInteger next=new java.util.concurrent.atomic.AtomicInteger(0);
                    try {
                        for (int w=0;w<workers;w++) {
                            futures.add(SEARCH_POOL.submit(()->{
                                for (;;) {
                                    if (stop.getAsBoolean() || Thread.currentThread().isInterrupted()) return;
                                    int idx=next.getAndIncrement();
                                    if (idx>=alignCount) return;
                                    Models.MediaItem targetItem=alignItems.get(idx);
                                    byte[] localBytes=locals.get(targetItem.id);
                                    if (localBytes==null) continue;
                                    try {
                                        VisualFingerprint.Frame target=frameForAlignment(targetItem);
                                        results[idx]=VisualAlignment.verify(queryFrame,fingerprint.points,target,VisualFingerprint.points(localBytes));
                                    } catch (IOException | RuntimeException ignored) {
                                        // Never drop a candidate merely because alignment verification could not decode it.
                                        results[idx]=null;
                                    }
                                }
                            }));
                        }
                        for (Future<?> f:futures) {
                            try { f.get(); }
                            catch (ExecutionException e) { throw new RuntimeException(e.getCause()); }
                        }
                    } finally {
                        for (Future<?> f:futures) f.cancel(true);
                    }
                }
                check(stop);
                for (int i=0;i<alignCount;i++) {
                    if (results[i]!=null) alignedEvidence.put(alignItems.get(i).id,results[i]);
                }
            }
        }

        // Pass 3: Assemble final ranked hits in deterministic order.
        for (Candidate candidate:selected) {
            check(stop);
            if (exactHits.containsKey(candidate.id)) continue;
            Models.MediaItem item=items.get(candidate.id);
            if (item==null) continue;
            if (candidate.exact) {
                hits.add(new Hit(item,true,"文件内容一致",WHOLE,WHOLE,5,SimilarityLevel.HIGH,100));
                continue;
            }
            VisualFingerprint.Similarity f=candidate.fingerprint;
            if (region==null && f!=null && f.identical() && (!hasModels || candidate.copy>=.75f)) {
                hits.add(new Hit(item,true,"画面特征一致 · 疑似同图",WHOLE,WHOLE,4.5f,SimilarityLevel.HIGH,100));
                continue;
            }
            VisualAlignment.Evidence evidence=alignedEvidence.get(item.id);
            boolean same=region==null && VisualAlignment.copyEvidence(f,evidence,candidate.copy);
            SimilarityLevel strictest=same?SimilarityLevel.HIGH:strictestLevel(region!=null,f,evidence,candidate.semantic,candidate.copy);
            if (strictest==null) continue;
            VisualAlignment.Box queryBox=null, matchBox=null;
            String explanation="视觉相近";
            float rank=candidate.rank;
            if (evidence!=null) {
                queryBox=evidence.query();
                matchBox=evidence.match();
                explanation="局部可对齐";
                rank+=.55f+.65f*evidence.agreement()+.35f*evidence.coverage();
            } else if (candidate.copy>=.69f || same) explanation="画面高度相近";
            if (same) { rank+=1.15f;explanation+=" · 疑似同图"; }
            float sim=Math.max(candidate.semantic,candidate.copy);
            if (evidence!=null) sim=Math.max(sim,evidence.agreement());
            if (!hasModels && f!=null) sim=Math.max(sim,Math.max(0f,1f-f.wholeDistance()/32f));
            int matchPercent=same?100:Math.max(1,Math.min(99,Math.round(sim*100f)));
            hits.add(new Hit(item,same,explanation,queryBox,matchBox,rank,strictest,matchPercent));
        }
        hits.sort(Comparator.comparingDouble(Hit::rank).reversed().thenComparingLong(hit->hit.media.id));
        return hits;
    }

    public static boolean hasDisplayEvidence(boolean crop,VisualFingerprint.Similarity fingerprint,
                                             VisualAlignment.Evidence alignment,float semantic,float copy) {
        return VisualAlignment.hasDisplayEvidence(crop,fingerprint,alignment,semantic,copy);
    }

    public static boolean hasDisplayEvidence(SimilarityLevel level,boolean crop,VisualFingerprint.Similarity f,
                                             VisualAlignment.Evidence alignment,float semantic,float copy) {
        SimilarityLevel strictest=strictestLevel(crop,f,alignment,semantic,copy);
        return strictest!=null&&strictest.ordinal()<=level.ordinal();
    }

    private static SimilarityLevel strictestLevel(boolean crop,VisualFingerprint.Similarity f,
                                                 VisualAlignment.Evidence alignment,float semantic,float copy) {
        if (hasDisplayEvidence(crop,f,alignment,semantic,copy)) {
            boolean high=semantic>=(crop?.93f:.90f)||copy>=.82f||(semantic>=.76f&&copy>=.54f)
                    ||(alignment!=null&&alignment.inliers()>=12&&alignment.agreement()>=.72f);
            return high?SimilarityLevel.HIGH:SimilarityLevel.MEDIUM;
        }
        boolean low=semantic>=(crop?.69f:.67f)||copy>=(crop?.48f:.50f)||(semantic>=.50f&&copy>=.25f)
                ||(!crop&&f!=null&&f.wholeDistance()<=8&&f.colors()>=.90f);
        return low?SimilarityLevel.LOW:null;
    }

    private VisualFingerprint.Frame frame(Uri uri, RectF region) throws IOException {
        Bitmap bitmap=ImageSearchPixels.decode(context,uri,VisualFingerprint.EDGE,region);
        try { return ImageSearchPixels.frame(bitmap); }
        finally { bitmap.recycle(); }
    }

    /**
     * Prefers an existing >=320px version-matched WebP disk thumbnail (<2ms) before falling back
     * to decoding the full-resolution source image for local geometric alignment.
     */
    private VisualFingerprint.Frame frameForAlignment(Models.MediaItem item) throws IOException {
        File thumb=ThumbnailLoader.get(context).existingDiskThumbnail(item,ALIGN_THUMB_MIN_EDGE);
        if (thumb!=null) {
            try {
                Bitmap bitmap=ImageSearchPixels.decode(context,Uri.fromFile(thumb),VisualFingerprint.EDGE,null);
                try {
                    int bw=bitmap.getWidth(), bh=bitmap.getHeight();
                    if (bw>0 && bh>0) {
                        boolean aspectOk=item.width<=0 || item.height<=0
                                || Math.abs((float)bw/bh - (float)item.width/item.height) < 0.08f;
                        if (aspectOk) return ImageSearchPixels.frame(bitmap);
                    }
                } finally {
                    bitmap.recycle();
                }
            } catch (IOException | RuntimeException ignored) {
                // Fall back to original image if cached WebP cannot be decoded.
            }
        }
        return frame(Uri.parse(item.uri),null);
    }

    public List<Candidate> shortlist(ImageSearchIndex.Features query,VisualFingerprint fingerprint,LibraryQuery scope,
                                     long sourceId,boolean crop,BooleanSupplier stop) throws InterruptedException {
        return shortlist(query,fingerprint,scope,sourceId,crop,Depth.QUICK,stop);
    }

    public List<Candidate> shortlist(ImageSearchIndex.Features query,VisualFingerprint fingerprint,LibraryQuery scope,
                                     long sourceId,boolean crop,Depth depth,BooleanSupplier stop) throws InterruptedException {
        check(stop);
        if (ImageSearchVectorCache.isFullLibraryScope(scope)) {
            try {
                ImageSearchVectorCache.CacheSnapshot snap=ImageSearchVectorCache.openSnapshot(context,index,stop,depth==Depth.QUICK);
                if (snap!=null) return shortlistMapped(snap,query,fingerprint,sourceId,crop,index.hiddenSearchIds(),depth,stop);
            } catch (VectorSimd.InvalidCache invalid) {
                ImageSearchVectorCache.markDirty();
                check(stop);
            }
        }
        return shortlistDirect(query,fingerprint,scope,sourceId,crop,stop);
    }

    public List<Candidate> shortlistDirect(ImageSearchIndex.Features query,VisualFingerprint fingerprint,LibraryQuery scope,
                                           long sourceId,boolean crop,BooleanSupplier stop) throws InterruptedException {
        List<Candidate> identical=new ArrayList<>();
        List<Candidate> pixelIdentical=new ArrayList<>();
        Queue semantic=new Queue(LIMIT), local=new Queue(18), copies=new Queue(14), hash=new Queue(12);
        List<RawRow> batch=new ArrayList<>(BATCH_SIZE);
        try (Cursor rows=index.candidates(scope,sourceId,crop)) {
            while (rows.moveToNext()) {
                check(stop);
                long id=rows.getLong(0);
                String rowDigest=rows.getString(1);
                boolean exact=!crop && query.digest()!=null && query.digest().equals(rowDigest);
                if (exact) {
                    if (identical.size()<LIMIT) identical.add(new Candidate(id,null,true,1,1,5));
                    continue;
                }
                batch.add(new RawRow(id,rowDigest,rows.getBlob(2),rows.getBlob(3),rows.getBlob(4)));
                if (batch.size()==BATCH_SIZE) {
                    scoreBatch(batch,query,fingerprint,crop,stop,pixelIdentical,semantic,local,copies,hash);
                    batch.clear();
                }
            }
        }
        if (!batch.isEmpty()) {
            scoreBatch(batch,query,fingerprint,crop,stop,pixelIdentical,semantic,local,copies,hash);
            batch.clear();
        }
        Set<Long> seen=new HashSet<>();
        for (Candidate c:identical) seen.add(c.id);
        for (Candidate c:pixelIdentical) {
            if (seen.add(c.id) && identical.size()<LIMIT) identical.add(c);
        }
        List<Candidate> ranked=new ArrayList<>();
        for (Queue queue:new Queue[]{local,copies,hash,semantic}) for (Entry entry:queue.heap)
            if (seen.add(entry.candidate.id)) ranked.add(entry.candidate);
        ranked.sort(Comparator.<Candidate>comparingDouble(c->Math.max(c.rank,
                Math.min(1.4f,c.fingerprint.corners())*.45f+c.rank*.72f)).reversed().thenComparingLong(Candidate::id));
        identical.addAll(ranked);
        return identical;
    }

    private List<Candidate> shortlistMapped(ImageSearchVectorCache.CacheSnapshot snap,ImageSearchIndex.Features query,
                                            VisualFingerprint fingerprint,long sourceId,boolean crop,long[] hiddenIds,
                                            Depth depth,BooleanSupplier stop) throws InterruptedException {
        long[] skipMain=hiddenIds.length==0?snap.skipMainIds:java.util.stream.LongStream.concat(
                java.util.Arrays.stream(snap.skipMainIds),java.util.Arrays.stream(hiddenIds)).sorted().toArray();
        byte[] qDino=query.dino();
        float qDinoInv=qDino!=null&&qDino.length>=ImageSearchVectorCache.DINO_BYTES
                ?VectorSimd.inverseL2Norm(qDino,0,ImageSearchVectorCache.DINO_BYTES):0f;
        byte[] qSscd=query.sscd();
        int sscdRegions=qSscd==null?0:qSscd.length/ImageSearchVectorCache.SSCD_BYTES;
        float[] qSscdInv=new float[sscdRegions];
        for (int r=0;r<sscdRegions;r++) {
            qSscdInv[r]=VectorSimd.inverseL2Norm(qSscd,r*ImageSearchVectorCache.SSCD_BYTES,ImageSearchVectorCache.SSCD_BYTES);
        }

        // Crops and explicit deep searches score every eligible vector. Ranking,
        // local verification, delta overlay, hidden IDs and final limits stay identical.
        int[] candidateIndices=(depth==Depth.QUICK && !crop && snap.ivf!=null)
                ?snap.ivf.selectCandidates(qDino,qDinoInv,ImageSearchVectorCache.IVF_PROBE_BUCKETS)
                :null;
        int total=candidateIndices!=null?candidateIndices.length:snap.mainCount;
        long queryDigestHi=crop?0L:ImageSearchVectorCache.digestHash1(query.digest());
        long queryDigestLo=crop?0L:ImageSearchVectorCache.digestHash2(query.digest());
        VisualFingerprint.Lookup lookup=fingerprint.new Lookup();
        byte[] qPixels=fingerprint.queryPixels();
        long[] qHashes=fingerprint.queryHashes();
        byte[] qPalette=fingerprint.queryPalette();
        byte[] qBandsFlat=lookup.flatBands();
        int qPointCount=fingerprint.points.size();

        List<Candidate> identical=new ArrayList<>();
        List<Candidate> pixelIdentical=new ArrayList<>();
        Queue semantic=new Queue(LIMIT), local=new Queue(18), copies=new Queue(14), hash=new Queue(12);
        Map<Long,Candidate> coarsePool=crop?new HashMap<>():null;

        if (total>0) {
            int workers=total<128?1:Math.min(SEARCH_THREADS,4);
            int chunk=(total+workers-1)/workers;
            int[] counts=new int[workers];
            long[][] wIds=new long[workers][];
            float[][] wVisual=new float[workers][];
            float[][] wCopy=new float[workers][];
            float[][] wRank=new float[workers][];
            float[][] wColors=new float[workers][];
            float[][] wCorners=new float[workers][];
            int[][] wMeta=new int[workers][];
            List<Future<?>> futures=new ArrayList<>(workers);
            try {
                for (int w=0;w<workers;w++) {
                    final int wi=w, from=w*chunk, to=Math.min(total,from+chunk);
                    if (from>=to) continue;
                    wIds[wi]=new long[VectorSimd.MAX_BATCH_RESULTS];
                    wVisual[wi]=new float[VectorSimd.MAX_BATCH_RESULTS];
                    wCopy[wi]=new float[VectorSimd.MAX_BATCH_RESULTS];
                    wRank[wi]=new float[VectorSimd.MAX_BATCH_RESULTS];
                    wColors[wi]=new float[VectorSimd.MAX_BATCH_RESULTS];
                    wCorners[wi]=new float[VectorSimd.MAX_BATCH_RESULTS];
                    wMeta[wi]=new int[VectorSimd.MAX_BATCH_RESULTS];
                    if (workers==1) {
                        counts[wi]=VectorSimd.scanAsv2Batch(
                                snap.mapped,from,to,candidateIndices,
                                sourceId,skipMain,queryDigestHi,queryDigestLo,
                                qDino,qDinoInv,qSscd,qSscdInv,
                                qPixels,qHashes,qPalette,qBandsFlat,qPointCount,
                                wIds[wi],wVisual[wi],wCopy[wi],wRank[wi],wColors[wi],wCorners[wi],wMeta[wi]);
                    } else {
                        futures.add(SEARCH_POOL.submit(()->{
                            if (stop.getAsBoolean()||Thread.currentThread().isInterrupted()) return;
                            counts[wi]=VectorSimd.scanAsv2Batch(
                                    snap.mapped,from,to,candidateIndices,
                                    sourceId,skipMain,queryDigestHi,queryDigestLo,
                                    qDino,qDinoInv,qSscd,qSscdInv,
                                    qPixels,qHashes,qPalette,qBandsFlat,qPointCount,
                                    wIds[wi],wVisual[wi],wCopy[wi],wRank[wi],wColors[wi],wCorners[wi],wMeta[wi]);
                        }));
                    }
                }
                for (Future<?> f:futures) {
                    try { f.get(); }
                    catch (ExecutionException e) {
                        if (e.getCause() instanceof VectorSimd.InvalidCache invalid) throw invalid;
                        throw new RuntimeException(e.getCause());
                    }
                }
            } finally {
                for (Future<?> f:futures) f.cancel(true);
            }
            check(stop);
            for (int w=0;w<workers;w++) {
                int n=counts[w];
                for (int i=0;i<n;i++) {
                    long id=wIds[w][i];
                    int meta=wMeta[w][i];
                    if (!crop && (meta & VectorSimd.META_EXACT_DIGEST)!=0) {
                        if (identical.size()<LIMIT) identical.add(new Candidate(id,null,true,1,1,5));
                        continue;
                    }
                    boolean pixIdent=(meta & VectorSimd.META_PIXEL_IDENTICAL)!=0;
                    int wholeDist=meta & 0xff;
                    int regionDist=(meta >>> 8) & 0xff;
                    VisualFingerprint.Similarity f=new VisualFingerprint.Similarity(
                            pixIdent,wholeDist,regionDist,wColors[w][i],wCorners[w][i]);
                    float visual=wVisual[w][i];
                    float copy=wCopy[w][i];
                    float shape=Math.max(1f-wholeDist/32f,0.85f-regionDist/32f);
                    if (crop) {
                        float coarseRank=Math.max(0f,visual)*0.45f+Math.max(0f,copy)*0.60f+Math.max(0f,shape)*0.18f
                                +Math.min(0.9f,f.corners())*0.24f+f.colors()*0.05f+(pixIdent?0.3f:0f);
                        Candidate c=new Candidate(id,f,false,visual,copy,coarseRank);
                        Candidate prev=coarsePool.get(id);
                        if (prev==null || coarseRank>prev.rank) coarsePool.put(id,c);
                    } else {
                        float rank=wRank[w][i];
                        Candidate candidate=new Candidate(id,f,false,visual,copy,rank);
                        if (pixIdent && pixelIdentical.size()<LIMIT) pixelIdentical.add(candidate);
                        semantic.add(candidate,visual);
                        local.add(candidate,f.corners());
                        copies.add(candidate,copy);
                        hash.add(candidate,shape);
                    }
                }
            }
        }

        // Always scan incremental Delta Log records in full (zero staleness, guaranteed recall).
        for (ImageSearchVectorCache.DeltaRecord rec:snap.deltaUpserts) {
            check(stop);
            if (rec.id==sourceId || java.util.Arrays.binarySearch(hiddenIds,rec.id)>=0) continue;
            if (!crop && queryDigestHi!=0L && rec.digestHi==queryDigestHi && rec.digestLo==queryDigestLo) {
                if (identical.size()<LIMIT) identical.add(new Candidate(rec.id,null,true,1,1,5));
                continue;
            }
            VisualFingerprint.Similarity f=lookup.compare(rec.summary,rec.summary.length);
            float visual=0f;
            if (qDinoInv!=0f && rec.dinoInvNorm!=0f) {
                int dot=VectorSimd.dotInt8(qDino,0,rec.dino,0,ImageSearchVectorCache.DINO_BYTES);
                visual=(float)((double)dot*(double)qDinoInv*(double)rec.dinoInvNorm);
            }
            float copy=0f;
            if (sscdRegions>0 && rec.sscdInvNorm!=0f) {
                for (int r=0;r<sscdRegions;r++) {
                    if (qSscdInv[r]==0f) continue;
                    int dot=VectorSimd.dotInt8(qSscd,r*ImageSearchVectorCache.SSCD_BYTES,
                            rec.sscd,0,ImageSearchVectorCache.SSCD_BYTES);
                    float s=(float)((double)dot*(double)qSscdInv[r]*(double)rec.sscdInvNorm);
                    if (s>copy) copy=s;
                }
            }
            float shape=Math.max(1f-f.wholeDistance()/32f,0.85f-f.regionDistance()/32f);
            if (crop) {
                float coarseRank=Math.max(0f,visual)*0.45f+Math.max(0f,copy)*0.60f+Math.max(0f,shape)*0.18f
                        +Math.min(0.9f,f.corners())*0.24f+f.colors()*0.05f+(f.identical()?0.3f:0f);
                Candidate c=new Candidate(rec.id,f,false,visual,copy,coarseRank);
                Candidate prev=coarsePool.get(rec.id);
                if (prev==null || coarseRank>prev.rank) coarsePool.put(rec.id,c);
            } else {
                float rank=Math.max(0f,visual)*0.65f+Math.max(0f,copy)*0.32f+Math.max(0f,shape)*0.18f
                        +Math.min(0.9f,f.corners())*0.24f+f.colors()*0.05f+(f.identical()?0.3f:0f);
                Candidate candidate=new Candidate(rec.id,f,false,visual,copy,rank);
                if (f.identical() && pixelIdentical.size()<LIMIT) pixelIdentical.add(candidate);
                semantic.add(candidate,visual);
                local.add(candidate,f.corners());
                copies.add(candidate,copy);
                hash.add(candidate,shape);
            }
        }

        if (crop) {
            List<Candidate> coarseList=new ArrayList<>(coarsePool.values());
            if (coarseList.size()>CROP_COARSE_LIMIT) {
                coarseList.sort(Comparator.comparingDouble(Candidate::rank).reversed().thenComparingLong(Candidate::id));
                coarseList=new ArrayList<>(coarseList.subList(0,CROP_COARSE_LIMIT));
            }
            List<Long> coarseIds=new ArrayList<>(coarseList.size());
            for (Candidate c:coarseList) coarseIds.add(c.id);
            check(stop);
            Map<Long,byte[]> fullDinos=index.cachedDinoBlocks(coarseIds);
            check(stop);
            for (Candidate coarse:coarseList) {
                VisualFingerprint.Similarity f=coarse.fingerprint;
                byte[] fullDino=fullDinos.get(coarse.id);
                float visual=fullDino!=null?dino(qDino,fullDino,true):coarse.semantic;
                float copy=coarse.copy;
                float shape=Math.max(1f-f.wholeDistance()/32f,0.85f-f.regionDistance()/32f);
                float rank=Math.max(0f,visual)*0.45f+Math.max(0f,copy)*0.60f+Math.max(0f,shape)*0.18f
                        +Math.min(0.9f,f.corners())*0.24f+f.colors()*0.05f+(f.identical()?0.3f:0f);
                Candidate fine=new Candidate(coarse.id,f,false,visual,copy,rank);
                semantic.add(fine,visual);
                local.add(fine,f.corners());
                copies.add(fine,copy);
                hash.add(fine,shape);
            }
        }

        Set<Long> seen=new HashSet<>();
        for (Candidate c:identical) seen.add(c.id);
        for (Candidate c:pixelIdentical) {
            if (seen.add(c.id) && identical.size()<LIMIT) identical.add(c);
        }
        List<Candidate> ranked=new ArrayList<>();
        for (Queue queue:new Queue[]{local,copies,hash,semantic}) for (Entry entry:queue.heap)
            if (seen.add(entry.candidate.id)) ranked.add(entry.candidate);
        ranked.sort(Comparator.<Candidate>comparingDouble(c->Math.max(c.rank,
                Math.min(1.4f,c.fingerprint.corners())*.45f+c.rank*.72f)).reversed().thenComparingLong(Candidate::id));
        identical.addAll(ranked);
        return identical;
    }

    private static void scoreBatch(List<RawRow> batch,ImageSearchIndex.Features query,VisualFingerprint fingerprint,
                                   boolean crop,BooleanSupplier stop,List<Candidate> pixelIdentical,
                                   Queue semantic,Queue local,Queue copies,Queue hash)
            throws InterruptedException {
        int n=batch.size();
        Candidate[] scored=new Candidate[n];
        if (n<64) {
            VisualFingerprint.Lookup lookup=fingerprint.new Lookup();
            for (int i=0;i<n;i++) {
                check(stop);
                scored[i]=scoreRow(batch.get(i),query,lookup,crop);
            }
        } else {
            int workers=Math.min(SEARCH_THREADS,Math.max(2,(n+63)/64));
            int chunk=(n+workers-1)/workers;
            List<Future<?>> futures=new ArrayList<>(workers);
            try {
                for (int w=0;w<workers;w++) {
                    final int from=w*chunk;
                    final int to=Math.min(n,from+chunk);
                    if (from>=to) break;
                    futures.add(SEARCH_POOL.submit(()->{
                        VisualFingerprint.Lookup lookup=fingerprint.new Lookup();
                        for (int i=from;i<to;i++) {
                            if (stop.getAsBoolean() || Thread.currentThread().isInterrupted()) return;
                            scored[i]=scoreRow(batch.get(i),query,lookup,crop);
                        }
                    }));
                }
                for (Future<?> f:futures) {
                    try { f.get(); }
                    catch (ExecutionException e) { throw new RuntimeException(e.getCause()); }
                }
            } finally {
                for (Future<?> f:futures) f.cancel(true);
            }
            check(stop);
        }
        for (int i=0;i<n;i++) {
            Candidate c=scored[i];
            if (c==null) continue;
            if (!crop && c.fingerprint.identical() && pixelIdentical.size()<LIMIT) {
                pixelIdentical.add(c);
            }
            semantic.add(c,c.semantic);
            local.add(c,c.fingerprint.corners());
            copies.add(c,c.copy);
            float shape=Math.max(1-c.fingerprint.wholeDistance()/32f,.85f-c.fingerprint.regionDistance()/32f);
            hash.add(c,shape);
        }
    }

    private static Candidate scoreRow(RawRow row,ImageSearchIndex.Features query,VisualFingerprint.Lookup lookup,boolean crop) {
        VisualFingerprint.Similarity f=lookup.compare(row.summary);
        float visual=dino(query.dino(),row.dino,crop), copy=copies(query.sscd(),row.sscd);
        float shape=Math.max(1-f.wholeDistance()/32f,.85f-f.regionDistance()/32f);
        float rank=Math.max(0,visual)*(crop?.45f:.65f)+Math.max(0,copy)*(crop?.60f:.32f)+Math.max(0,shape)*.18f
                +Math.min(.9f,f.corners())*.24f+f.colors()*.05f+(f.identical()?.3f:0);
        return new Candidate(row.id,f,false,visual,copy,rank);
    }

    public static float dino(byte[] query, byte[] target, boolean crop) {
        int dim=ImageSearchModel.DIMS;
        if (query==null || target==null || query.length!=ImageSearchModel.DIMS*ImageSearchModel.BLOCKS
                || (crop?target.length!=query.length:target.length<dim)) return 0;
        float global=dot(query,0,target,0,dim);
        if (!crop) return global;
        float local=0;
        for (int i=1;i<ImageSearchModel.BLOCKS;i++) local=Math.max(local,dot(query,dim,target,i*dim,dim));
        return Math.max(global*.92f,local);
    }

    private static float copies(byte[] query,byte[] target) {
        if (query==null || target==null || target.length!=512) return 0;
        float score=0;
        for (int i=0;i<query.length;i+=512) score=Math.max(score,dot(query,i,target,0,512));
        return score;
    }

    private static float dot(byte[] a,int aOffset,byte[] b,int bOffset,int count) {
        return VectorSimd.cosine(a,aOffset,b,bOffset,count);
    }

    private static final class Queue {
        final int capacity;
        final PriorityQueue<Entry> heap=new PriorityQueue<>(
                Comparator.comparingDouble(Entry::score).thenComparingLong(entry->-entry.candidate.id));

        Queue(int capacity) { this.capacity=capacity; }

        void add(Candidate candidate,float score) {
            Entry first=heap.peek();
            if (heap.size()==capacity) {
                if (first.score>score || (first.score==score && first.candidate.id<candidate.id)) {
                    return;
                }
                heap.poll();
            }
            heap.add(new Entry(candidate,score));
        }
    }
}
