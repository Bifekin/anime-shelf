package com.animeshelf.app;

import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.RectF;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.system.Os;
import android.system.StructStat;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.function.BooleanSupplier;

final class ImageSearchEngine {
    private static final int LIMIT=60, ALIGN_LIMIT=24;
    static final float WHOLE_MIN_SEMANTIC=.61f, WHOLE_MIN_COPY=.38f;
    private static final VisualAlignment.Box WHOLE=new VisualAlignment.Box(0,0,1,1);
    private final Context context;
    final ImageSearchIndex index;

    record Hit(Models.MediaItem media, boolean same, String evidence, VisualAlignment.Box queryBox,
               VisualAlignment.Box matchBox, float rank) {}
    private record Candidate(long id, VisualFingerprint.Similarity fingerprint, boolean exact, float semantic,
                             float copy, float rank) {}
    private record Entry(Candidate candidate, float score) {}
    private record Stamp(long dev,long inode,long bytes,long seconds,long nanos,long changed,long changedNanos) {}

    ImageSearchEngine(Context context) {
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
        return new Stamp(stat.st_dev,stat.st_ino,stat.st_size,stat.st_mtim.tv_sec,stat.st_mtim.tv_nsec,
                stat.st_ctim.tv_sec,stat.st_ctim.tv_nsec);
    }

    boolean build(Models.MediaItem item, ImageSearchModel model, String taskToken, byte[] buffer, BooleanSupplier stop) throws Exception {
        Uri uri=Uri.parse(item.uri);
        Stamp before=stamp(uri);
        if (before!=null && item.size>0 && item.size!=before.bytes)
            throw new IOException("文件已变化，请先刷新图库");
        String digest=StorageAccess.hash(context,uri,stop,buffer);
        check(stop);
        ImageSearchIndex.Features features=index.previous(item.id,digest);
        if (features==null) {
            try { features=extract(uri,null,digest,model,false); }
            catch (ImageSearchPixels.Animated ignore) {
                check(stop);
                return stable(uri,before) && index.save(item,null,taskToken);
            }
        }
        check(stop);
        return stable(uri,before) && index.save(item,features,taskToken);
    }

    private boolean stable(Uri uri, Stamp before) {
        return before==null || before.equals(stamp(uri));
    }

    private ImageSearchIndex.Features extract(Uri source, RectF region, String digest, ImageSearchModel model,
                                               boolean extraCopyRegions) throws Exception {
        Bitmap bitmap=ImageSearchPixels.decode(context,source,VisualFingerprint.EDGE,region);
        try {
            VisualFingerprint fingerprint=new VisualFingerprint(ImageSearchPixels.frame(bitmap));
            ImageSearchModel.Vectors vectors=model.encode(bitmap,extraCopyRegions);
            return new ImageSearchIndex.Features(digest,fingerprint.summary(),fingerprint.local(),vectors.dino(),vectors.sscd());
        } finally { bitmap.recycle(); }
    }

    List<Hit> search(Uri source, long sourceId, RectF region, LibraryQuery scope, BooleanSupplier stop) throws Exception {
        Models.MediaItem sourceItem=sourceId==0?null:index.media(sourceId);
        if (sourceId!=0 && sourceItem==null) throw new IOException("查询图已移出普通图库");
        ImageSearchIndex.Features query=sourceId>0&&region==null?index.cached(sourceId):null;
        if (query==null) {
            String digest=null;
            if (region==null) {
                if (sourceItem!=null) digest=index.duplicateDigest(sourceItem);
                if (digest==null) digest=StorageAccess.hash(context,source,stop,new byte[128*1024]);
            }
            check(stop);
            try (ImageSearchModel model=new ImageSearchModel(context)) {
                query=extract(source,region,digest,model,region==null);
            }
        }
        check(stop);
        VisualFingerprint fingerprint=new VisualFingerprint(query.summary(),query.local());
        List<Candidate> selected=shortlist(query,fingerprint,scope,sourceId,region!=null,stop);
        List<Long> ids=new ArrayList<>();
        for (Candidate candidate:selected) ids.add(candidate.id);
        Map<Long,Models.MediaItem> items=new HashMap<>();
        for (Models.MediaItem item:index.media(scope,ids)) items.put(item.id,item);
        List<Hit> hits=new ArrayList<>();
        VisualFingerprint.Frame qFrame=null;
        int aligned=0;
        for (Candidate candidate:selected) {
            check(stop);
            Models.MediaItem item=items.get(candidate.id);
            if (item==null) continue;
            if (candidate.exact) {
                hits.add(new Hit(item,true,"文件内容一致",WHOLE,WHOLE,5));
                continue;
            }
            VisualFingerprint.Similarity f=candidate.fingerprint;
            VisualAlignment.Evidence evidence=null;
            if (aligned<ALIGN_LIMIT && fingerprint.points.size()>=7 &&
                    (f.corners()>=.055f || candidate.copy>.56f || f.wholeDistance()<19)) {
                if (qFrame==null) qFrame=frame(source,region);
                ImageSearchIndex.Features saved=index.cached(item.id);
                if (saved==null) continue;
                aligned++;
                try {
                    VisualFingerprint.Frame target=frame(Uri.parse(item.uri),null);
                    evidence=VisualAlignment.verify(qFrame,fingerprint.points,target,VisualFingerprint.points(saved.local()));
                } catch (IOException | SecurityException ignored) { continue; }
            }
            boolean same=region==null && VisualAlignment.copyEvidence(f,evidence,candidate.copy);
            if (!same && !hasDisplayEvidence(region!=null,f,evidence,candidate.semantic,candidate.copy)) continue;
            VisualAlignment.Box queryBox=null, matchBox=null;
            String explanation="视觉相近";
            float rank=candidate.rank;
            if (evidence!=null) {
                queryBox=evidence.query();
                matchBox=evidence.match();
                explanation="局部可对齐";
                rank+=.55f+.65f*evidence.agreement()+.35f*evidence.coverage();
            } else if (candidate.copy>=.69f || same) explanation="画面高度相近";
            if (same) rank+=1.15f;
            hits.add(new Hit(item,same,explanation,queryBox,matchBox,rank));
        }
        hits.sort(Comparator.comparingDouble(Hit::rank).reversed().thenComparingLong(hit->hit.media.id));
        return new ArrayList<>(hits.subList(0,Math.min(LIMIT,hits.size())));
    }

    static boolean hasDisplayEvidence(boolean crop,VisualFingerprint.Similarity fingerprint,
                                      VisualAlignment.Evidence alignment,float semantic,float copy) {
        if (fingerprint.identical()) return true;
        if (alignment!=null && alignment.inliers()>=8 && alignment.agreement()>=.54f) return true;
        if (alignment!=null && alignment.inliers()>=12 && alignment.agreement()>=.42f && copy>=.42f) return true;
        // Local DINO matches compare several regions, so a DINO-only crop needs stronger evidence.
        if (crop) return semantic>=.85f || copy>=.67f
                || (semantic>=.58f && copy>=.235f && semantic+copy>=.92f);
        return semantic>=.82f || copy>=.69f || (semantic>=WHOLE_MIN_SEMANTIC && copy>=WHOLE_MIN_COPY)
                || (fingerprint.wholeDistance()<=6 && fingerprint.colors()>=.88f && (semantic>=.65f || copy>=.45f));
    }

    private VisualFingerprint.Frame frame(Uri uri, RectF region) throws IOException {
        Bitmap bitmap=ImageSearchPixels.decode(context,uri,VisualFingerprint.EDGE,region);
        try { return ImageSearchPixels.frame(bitmap); }
        finally { bitmap.recycle(); }
    }

    List<Candidate> shortlist(ImageSearchIndex.Features query,VisualFingerprint fingerprint,LibraryQuery scope,
                                       long sourceId,boolean crop,BooleanSupplier stop) throws InterruptedException {
        VisualFingerprint.Lookup lookup=fingerprint.new Lookup();
        List<Candidate> identical=new ArrayList<>();
        Queue semantic=new Queue(LIMIT), local=new Queue(18), copies=new Queue(14), hash=new Queue(12);
        try (Cursor rows=index.candidates(scope,sourceId,crop)) {
            while (rows.moveToNext()) {
                check(stop);
                long id=rows.getLong(0);
                boolean exact=query.digest()!=null && query.digest().equals(rows.getString(1));
                if (exact) {
                    if (identical.size()<LIMIT) identical.add(new Candidate(id,null,true,1,1,5));
                    continue;
                }
                VisualFingerprint.Similarity f=lookup.compare(rows.getBlob(2));
                float visual=dino(query.dino(),rows.getBlob(3),crop), copy=copies(query.sscd(),rows.getBlob(4));
                float shape=Math.max(1-f.wholeDistance()/32f,.85f-f.regionDistance()/32f);
                float rank=Math.max(0,visual)*(crop?.45f:.65f)+Math.max(0,copy)*(crop?.60f:.32f)+Math.max(0,shape)*.18f
                        +Math.min(.9f,f.corners())*.24f+f.colors()*.05f+(f.identical()?.3f:0);
                Candidate candidate=new Candidate(id,f,false,visual,copy,rank);
                semantic.add(candidate,visual);
                local.add(candidate,f.corners());
                copies.add(candidate,copy);
                hash.add(candidate,shape);
            }
        }
        Set<Long> seen=new HashSet<>();
        List<Candidate> ranked=new ArrayList<>();
        for (Queue queue:new Queue[]{local,copies,hash,semantic}) for (Entry entry:queue.heap)
            if (seen.add(entry.candidate.id)) ranked.add(entry.candidate);
        // Shared background can raise one channel. Prefer candidates supported by more than one.
        ranked.sort(Comparator.<Candidate>comparingDouble(c->Math.max(c.rank,
                Math.min(1.4f,c.fingerprint.corners())*.45f+c.rank*.72f)).reversed().thenComparingLong(Candidate::id));
        identical.addAll(ranked);
        return identical;
    }

    static float dino(byte[] query, byte[] target, boolean crop) {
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
        int sum=0,normA=0,normB=0;
        for (int i=0;i<count;i++) {
            int x=a[aOffset+i],y=b[bOffset+i];
            sum+=x*y;
            normA+=x*x;
            normB+=y*y;
        }
        return normA==0||normB==0?0:sum/(float)Math.sqrt((double)normA*normB);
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
