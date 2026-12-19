package com.animeshelf.app.imagesearch;

import com.animeshelf.app.VectorSimd;
import com.animeshelf.app.VisualAlignment;
import com.animeshelf.app.VisualFingerprint;
import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Random;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;

/**
 * A bounded shortlist of group representatives, verified against the original feature vectors
 * using NEON SIMD dot products with precomputed inverse L2 norms and zero-copy ASV3 mmap or
 * contiguous chunked RAM pools.
 */
public final class SimilarImageMatcher implements Closeable {
    public static final int HEADER=144;
    private static final int DINO=VectorSimd.DINO_DIMS, COPY=VectorSimd.SSCD_DIMS;
    private static final int DINO_OFF=0, COPY_OFF=DINO, HEADER_OFF=DINO+COPY;
    private static final int RECORD=DINO+COPY+HEADER; // 1040 bytes, matches ASV3 bytes [36..1076)
    private static final int BITS_PER_BAND=12, BANDS=5, BIN_COUNT=1<<BITS_PER_BAND, PROBES_PER_BIN=8;
    public static final int SHORTLIST=16;
    private static final int CHUNK_SLOTS=1024;
    private static final int MAX_POOL_CHUNKS=48; // ~48 MB soft RAM cap (49,152 representatives)
    private static final int MAX_POOL_SLOTS=CHUNK_SLOTS*MAX_POOL_CHUNKS;
    static final int[][] SEMANTIC_PROJECTIONS=projections(DINO,97013), COPY_PROJECTIONS=projections(COPY,19087);

    public record Image(long id,String digest,byte[] header,byte[] semantic,byte[] copy) {}
    public record Leader(long id,String digest) {}
    private record DigestKey(long hi,long lo) {}
    private record Raster(long a,long b,long c,long d) {
        static Raster of(byte[] header){
            return new Raster(readBeLong(header,0),readBeLong(header,8),readBeLong(header,16),readBeLong(header,24));
        }
    }
    private record Sketch(long semantic,long copy,long perceptual) {
        int key(int table){
            if(table<BANDS)return (int)(semantic>>>(table*BITS_PER_BAND))&(BIN_COUNT-1);
            if(table<2*BANDS)return (int)(copy>>>((table-BANDS)*BITS_PER_BAND))&(BIN_COUNT-1);
            return (int)(perceptual>>>((table-2*BANDS)*16))&65535;
        }
        int distance(Sketch other){
            int semanticDistance=semantic==0||other.semantic==0?61:Long.bitCount(semantic^other.semantic);
            int copyDistance=copy==0||other.copy==0?61:Long.bitCount(copy^other.copy);
            int model=Math.min(semanticDistance,copyDistance);
            if(perceptual==0||other.perceptual==0)return model;
            int hash=Long.bitCount(perceptual^other.perceptual);
            return Math.min(model,hash+5);
        }
    }

    /** Precomputed per-image inputs allowing parallel sketch/norm extraction before sequential clustering. */
    public static final class Prepared {
        public final long id;
        public final String digest;
        final long digestHi;
        final long digestLo;
        final byte[] header;
        final byte[] semantic;
        final byte[] copy;
        final float dinoInvNorm;
        final float sscdInvNorm;
        final Raster raster;
        final Sketch sketch;
        final int mmapRecordOffset;

        private Prepared(long id,String digest,long digestHi,long digestLo,
                         byte[] header,byte[] semantic,byte[] copy,
                         float dinoInvNorm,float sscdInvNorm,
                         Raster raster,Sketch sketch,int mmapRecordOffset){
            this.id=id;
            this.digest=digest;
            this.digestHi=digestHi;
            this.digestLo=digestLo;
            this.header=header;
            this.semantic=semantic;
            this.copy=copy;
            this.dinoInvNorm=dinoInvNorm;
            this.sscdInvNorm=sscdInvNorm;
            this.raster=raster;
            this.sketch=sketch;
            this.mmapRecordOffset=mmapRecordOffset;
        }
    }

    private record Candidate(int slot,int distance) {}
    private static final class Center {
        final Leader leader;
        final Sketch sketch;
        final float dinoInvNorm;
        final float sscdInvNorm;
        final int mmapRecordOffset; // >=0 when stored in ASV3 mmap; <0 when stored in RAM pool / spill
        final int poolSlot;         // >=0 when stored in RAM pool or spill file
        int visited;
        Center(Leader leader,Sketch sketch,float dinoInvNorm,float sscdInvNorm,int mmapRecordOffset,int poolSlot){
            this.leader=leader;
            this.sketch=sketch;
            this.dinoInvNorm=dinoInvNorm;
            this.sscdInvNorm=sscdInvNorm;
            this.mmapRecordOffset=mmapRecordOffset;
            this.poolSlot=poolSlot;
        }
    }
    private static final class Bin {
        int[] slots=new int[2];
        int size,next;
        void add(int slot){
            if(size<PROBES_PER_BIN){
                if(size==slots.length)slots=Arrays.copyOf(slots,slots.length*2);
                slots[size++]=slot;
            }else{
                int retained=PROBES_PER_BIN/2;
                slots[retained+next]=slot;
                next=(next+1)%retained;
            }
        }
    }

    private final File spoolFile;
    private RandomAccessFile descriptors;
    private final ByteBuffer mappedSlice;
    private final ArrayList<byte[]> poolChunks=new ArrayList<>();
    private int poolSize;
    private final ArrayList<Center> centers=new ArrayList<>();
    private final Map<DigestKey,Leader> digests=new HashMap<>();
    private final Map<Raster,Leader> rasters=new HashMap<>();
    private final Bin[][] bins=new Bin[2*BANDS+4][];
    private final byte[] peerScratch=new byte[RECORD];
    private final PriorityQueue<Candidate> candidates=new PriorityQueue<>(Comparator.comparingInt(Candidate::distance)
            .thenComparingInt(Candidate::slot).reversed());
    private int query;
    private long verified;

    public SimilarImageMatcher(File spool)throws IOException{
        this(spool,null);
    }

    public SimilarImageMatcher(File spool,ByteBuffer mapped)throws IOException{
        this.spoolFile=spool;
        this.mappedSlice=mapped==null?null:mapped.duplicate().order(ByteOrder.LITTLE_ENDIAN);
        for(int i=0;i<bins.length;i++)bins[i]=new Bin[i<2*BANDS?BIN_COUNT:65536];
    }

    public int representatives(){return centers.size();}
    public long verifiedCandidates(){return verified;}

    public static Prepared prepare(Image image){
        long hi=digestHash1(image.digest), lo=digestHash2(image.digest);
        float dinoInv=VectorSimd.inverseL2Norm(image.semantic,0,DINO);
        float sscdInv=VectorSimd.inverseL2Norm(image.copy,0,COPY);
        return prepare(image.id,image.digest,hi,lo,image.header,image.semantic,image.copy,dinoInv,sscdInv,-1);
    }

    public static Prepared prepare(long id,String digest,long digestHi,long digestLo,
                                   byte[] header,byte[] semantic,byte[] copy,
                                   float dinoInvNorm,float sscdInvNorm,int mmapRecordOffset){
        Raster raster=Raster.of(header);
        Sketch sketch=new Sketch(signs(semantic,SEMANTIC_PROJECTIONS),signs(copy,COPY_PROJECTIONS),readBeLong(header,32));
        return new Prepared(id,digest,digestHi,digestLo,header,semantic,copy,
                dinoInvNorm,sscdInvNorm,raster,sketch,mmapRecordOffset);
    }

    /** Computes Sketches and inverse norms in parallel while leaving clustering order strictly deterministic. */
    public static Prepared[] prepareBatch(List<Image> images,ExecutorService pool)throws InterruptedException{
        int n=images.size();
        Prepared[] out=new Prepared[n];
        if(pool==null||n<64){
            for(int i=0;i<n;i++)out[i]=prepare(images.get(i));
            return out;
        }
        int workers=Math.min(4,Math.max(2,(n+63)/64));
        int chunk=(n+workers-1)/workers;
        List<Future<?>> futures=new ArrayList<>(workers);
        try{
            for(int w=0;w<workers;w++){
                final int from=w*chunk, to=Math.min(n,from+chunk);
                if(from>=to)break;
                futures.add(pool.submit(()->{
                    for(int i=from;i<to;i++){
                        if(Thread.currentThread().isInterrupted())return;
                        out[i]=prepare(images.get(i));
                    }
                }));
            }
            for(Future<?> f:futures){
                try{f.get();}
                catch(ExecutionException e){throw new RuntimeException(e.getCause());}
            }
        }finally{
            for(Future<?> f:futures)f.cancel(true);
        }
        return out;
    }

    public Leader classify(Image image)throws IOException{
        return classifyPrepared(prepare(image));
    }

    public Leader classifyPrepared(Prepared item)throws IOException{
        DigestKey digestKey=(item.digestHi!=0L||item.digestLo!=0L)?new DigestKey(item.digestHi,item.digestLo):null;
        Leader result=digestKey!=null?digests.get(digestKey):null;
        if(result==null)result=rasters.get(item.raster);
        if(result==null){
            result=closest(item);
            if(result==null)result=addCenter(item);
        }
        if(digestKey!=null)digests.putIfAbsent(digestKey,result);
        rasters.putIfAbsent(item.raster,result);
        return result;
    }

    private Leader closest(Prepared item)throws IOException{
        query++;
        candidates.clear();
        Sketch sketch=item.sketch;
        if(centers.size()<=SHORTLIST){
            for(int i=0;i<centers.size();i++)candidates.add(new Candidate(i,0));
        }else{
            for(int table=0;table<bins.length;table++){
                if(!available(sketch,table))continue;
                int key=sketch.key(table);
                consider(bins[table][key],sketch);
                if(table<2*BANDS)for(int bit=0;bit<BITS_PER_BAND;bit++)consider(bins[table][key^(1<<bit)],sketch);
            }
        }
        float best=0;
        Leader winner=null;
        for(Candidate candidate:candidates){
            Center center=centers.get(candidate.slot);
            verified++;
            float score=scoreCenter(item,center);
            if(score>best||(score>0&&score==best&&center.leader.id<winner.id)){
                winner=center.leader;
                best=score;
            }
        }
        return winner;
    }

    private float scoreCenter(Prepared item,Center center)throws IOException{
        if(center.mmapRecordOffset>=0&&mappedSlice!=null){
            mappedSlice.position(center.mmapRecordOffset+36);
            mappedSlice.get(peerScratch,0,RECORD);
            return scoreBytes(item,peerScratch,0,center.dinoInvNorm,center.sscdInvNorm);
        }
        int poolSlot=center.poolSlot;
        if(poolSlot<MAX_POOL_SLOTS){
            byte[] chunk=poolChunks.get(poolSlot/CHUNK_SLOTS);
            int off=(poolSlot%CHUNK_SLOTS)*RECORD;
            return scoreBytes(item,chunk,off,center.dinoInvNorm,center.sscdInvNorm);
        }
        long diskSlot=poolSlot-MAX_POOL_SLOTS;
        descriptors.seek(diskSlot*RECORD);
        descriptors.readFully(peerScratch);
        return scoreBytes(item,peerScratch,0,center.dinoInvNorm,center.sscdInvNorm);
    }

    private void consider(Bin bin,Sketch sketch){
        if(bin==null)return;
        for(int i=0;i<bin.size;i++){
            int slot=bin.slots[i];
            Center center=centers.get(slot);
            if(center.visited==query)continue;
            center.visited=query;
            int distance=sketch.distance(center.sketch);
            if(candidates.size()==SHORTLIST){
                Candidate worst=candidates.peek();
                if(distance>worst.distance||(distance==worst.distance&&slot>=worst.slot))continue;
                candidates.poll();
            }
            candidates.add(new Candidate(slot,distance));
        }
    }

    private Leader addCenter(Prepared item)throws IOException{
        int slot=centers.size();
        Leader leader=new Leader(item.id,item.digest);
        int mmapOff=item.mmapRecordOffset;
        int assignedPoolSlot=-1;
        if(mmapOff<0||mappedSlice==null){
            mmapOff=-1;
            assignedPoolSlot=poolSize++;
            if(assignedPoolSlot<MAX_POOL_SLOTS){
                int chunkIdx=assignedPoolSlot/CHUNK_SLOTS;
                while(poolChunks.size()<=chunkIdx)poolChunks.add(new byte[CHUNK_SLOTS*RECORD]);
                byte[] chunk=poolChunks.get(chunkIdx);
                int off=(assignedPoolSlot%CHUNK_SLOTS)*RECORD;
                System.arraycopy(item.semantic,0,chunk,off+DINO_OFF,DINO);
                System.arraycopy(item.copy,0,chunk,off+COPY_OFF,COPY);
                System.arraycopy(item.header,0,chunk,off+HEADER_OFF,HEADER);
            }else{
                if(descriptors==null){
                    if(spoolFile==null)throw new IOException("No spill file configured for overflow centers");
                    descriptors=new RandomAccessFile(spoolFile,"rw");
                }
                long diskSlot=assignedPoolSlot-MAX_POOL_SLOTS;
                descriptors.seek(diskSlot*RECORD);
                System.arraycopy(item.semantic,0,peerScratch,DINO_OFF,DINO);
                System.arraycopy(item.copy,0,peerScratch,COPY_OFF,COPY);
                System.arraycopy(item.header,0,peerScratch,HEADER_OFF,HEADER);
                descriptors.write(peerScratch);
            }
        }
        centers.add(new Center(leader,item.sketch,item.dinoInvNorm,item.sscdInvNorm,mmapOff,assignedPoolSlot));
        Sketch sketch=item.sketch;
        for(int table=0;table<bins.length;table++){
            if(!available(sketch,table))continue;
            int key=sketch.key(table);
            Bin bin=bins[table][key];
            if(bin==null)bins[table][key]=bin=new Bin();
            bin.add(slot);
        }
        return leader;
    }

    private static boolean available(Sketch sketch,int table){
        return table<BANDS?sketch.semantic!=0:table<2*BANDS?sketch.copy!=0:sketch.perceptual!=0;
    }

    private static int[][] projections(int dimensions,long seed){
        Random random=new Random(seed);
        int[][] result=new int[BANDS*BITS_PER_BAND][24];
        for(int[] projection:result)for(int i=0;i<projection.length;i++){
            int component=random.nextInt(dimensions)+1;
            projection[i]=random.nextBoolean()?component:-component;
        }
        return result;
    }

    private static long signs(byte[] vector,int[][] projections){
        return signs(vector,0,projections);
    }

    static long signs(byte[] vector,int offset,int[][] projections){
        long value=0;
        for(int bit=0;bit<projections.length;bit++){
            int sum=0;
            for(int component:projections[bit])sum+=component>0?vector[offset+component-1]:-vector[offset-component-1];
            if(sum>0)value|=1L<<bit;
        }
        return value;
    }

    private static float scoreBytes(Prepared item,byte[] peer,int peerOff,float peerDinoInv,float peerSscdInv){
        float semantic=cosineWithNorms(item.semantic,0,item.dinoInvNorm,peer,peerOff+DINO_OFF,peerDinoInv,DINO);
        float copy=Math.max(0f,cosineWithNorms(item.copy,0,item.sscdInvNorm,peer,peerOff+COPY_OFF,peerSscdInv,COPY));
        long ap=item.sketch.perceptual;
        long bp=readBeLong(peer,peerOff+HEADER_OFF+32);
        int distance=ap==0||bp==0?64:Long.bitCount(ap^bp);
        int palette=0;
        if(distance<=8){
            int pBase=peerOff+HEADER_OFF+80;
            byte[] qHeader=item.header;
            for(int i=0;i<64;i++)palette+=qHeader[80+i]*peer[pBase+i];
        }
        var fingerprint=new VisualFingerprint.Similarity(false,distance,64,palette/(127f*127),0);
        if(!VisualAlignment.hasDisplayEvidence(false,fingerprint,null,semantic,copy))return 0;
        return Math.max(semantic,copy)*.60f+Math.max(0,semantic)*.22f+copy*.12f+Math.max(0,1-distance/32f)*.06f;
    }

    public static float cosineWithNorms(byte[] a,int aOff,float invA,byte[] b,int bOff,float invB,int count){
        if(invA==0f||invB==0f)return 0f;
        int dot=VectorSimd.dotInt8(a,aOff,b,bOff,count);
        return (float)((double)dot*(double)invA*(double)invB);
    }

    static long readBeLong(byte[] b,int off){
        return ((long)(b[off]&0xff)<<56)
                |((long)(b[off+1]&0xff)<<48)
                |((long)(b[off+2]&0xff)<<40)
                |((long)(b[off+3]&0xff)<<32)
                |((long)(b[off+4]&0xff)<<24)
                |((long)(b[off+5]&0xff)<<16)
                |((long)(b[off+6]&0xff)<<8)
                |(long)(b[off+7]&0xff);
    }

    static long digestHash1(String s){
        if(s==null||s.isEmpty())return 0L;
        long h=0xcbf29ce484222325L;
        for(int i=0;i<s.length();i++)h=(h^s.charAt(i))*0x100000001b3L;
        return h==0L?1L:h;
    }

    static long digestHash2(String s){
        if(s==null||s.isEmpty())return 0L;
        long h=0x84222325cbf29ce4L^((long)s.length()*0x9e3779b97f4a7c15L);
        for(int i=s.length()-1;i>=0;i--)h=(h^(s.charAt(i)+0x9e37))*0x100000001b3L;
        return h==0L?1L:h;
    }

    @Override public void close()throws IOException{
        if(descriptors!=null){
            descriptors.close();
            descriptors=null;
        }
    }
}
