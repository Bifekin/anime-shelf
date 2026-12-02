package com.animeshelf.app.imagesearch;

import com.animeshelf.app.VectorSimd;
import com.animeshelf.app.VisualAlignment;
import com.animeshelf.app.VisualFingerprint;
import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Random;

/** A bounded shortlist of group representatives, verified against the original feature vectors. */
public final class SimilarImageMatcher implements Closeable {
    public static final int HEADER=144;
    private static final int DINO=VectorSimd.DINO_DIMS, COPY=VectorSimd.SSCD_DIMS;
    private static final int BITS_PER_BAND=12, BANDS=5, BIN_COUNT=1<<BITS_PER_BAND, PROBES_PER_BIN=8;
    public static final int SHORTLIST=16;
    private static final int RECORD=HEADER+DINO+COPY;
    private static final int[][] SEMANTIC_PROJECTIONS=projections(DINO,97013), COPY_PROJECTIONS=projections(COPY,19087);

    public record Image(long id,String digest,byte[] header,byte[] semantic,byte[] copy) {}
    public record Leader(long id,String digest) {}
    private record Raster(long a,long b,long c,long d) {
        static Raster of(ByteBuffer header){return new Raster(header.getLong(0),header.getLong(8),header.getLong(16),header.getLong(24));}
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
    private record Candidate(int slot,int distance) {}
    private static final class Center {
        final Leader leader;
        final Sketch sketch;
        int visited;
        Center(Leader leader,Sketch sketch){this.leader=leader;this.sketch=sketch;}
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

    private final RandomAccessFile descriptors;
    private final ArrayList<Center> centers=new ArrayList<>();
    private final Map<String,Leader> digests=new HashMap<>();
    private final Map<Raster,Leader> rasters=new HashMap<>();
    private final Bin[][] bins=new Bin[2*BANDS+4][];
    private final Map<Integer,Image> cache=new LinkedHashMap<>(128,.75f,true){
        @Override protected boolean removeEldestEntry(Map.Entry<Integer,Image> eldest){return size()>1536;}
    };
    private final byte[] buffer=new byte[RECORD];
    private final PriorityQueue<Candidate> candidates=new PriorityQueue<>(Comparator.comparingInt(Candidate::distance)
            .thenComparingInt(Candidate::slot).reversed());
    private int query;
    private long verified;

    public SimilarImageMatcher(File spool)throws IOException{
        descriptors=new RandomAccessFile(spool,"rw");
        for(int i=0;i<bins.length;i++)bins[i]=new Bin[i<2*BANDS?BIN_COUNT:65536];
    }

    public int representatives(){return centers.size();}
    public long verifiedCandidates(){return verified;}

    public Leader classify(Image image)throws IOException{
        ByteBuffer header=ByteBuffer.wrap(image.header);
        Raster raster=Raster.of(header);
        Leader result=digests.get(image.digest);
        if(result==null)result=rasters.get(raster);
        if(result==null){
            Sketch sketch=new Sketch(signs(image.semantic,SEMANTIC_PROJECTIONS),signs(image.copy,COPY_PROJECTIONS),header.getLong(32));
            result=closest(image,sketch);
            if(result==null)result=addCenter(image,sketch);
        }
        digests.putIfAbsent(image.digest,result);
        rasters.putIfAbsent(raster,result);
        return result;
    }

    private Leader closest(Image image,Sketch sketch)throws IOException{
        query++;
        candidates.clear();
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
            Image reference=read(candidate.slot);
            verified++;
            float score=score(image,reference);
            if(score>best||(score>0&&score==best&&reference.id<winner.id)){
                winner=centers.get(candidate.slot).leader;
                best=score;
            }
        }
        return winner;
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

    private Leader addCenter(Image image,Sketch sketch)throws IOException{
        int slot=centers.size();
        Leader leader=new Leader(image.id,image.digest);
        centers.add(new Center(leader,sketch));
        descriptors.seek((long)slot*RECORD);
        System.arraycopy(image.header,0,buffer,0,HEADER);
        System.arraycopy(image.semantic,0,buffer,HEADER,DINO);
        System.arraycopy(image.copy,0,buffer,HEADER+DINO,COPY);
        descriptors.write(buffer);
        cache.put(slot,image);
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

    private Image read(int slot)throws IOException{
        Image cached=cache.get(slot);
        if(cached!=null)return cached;
        descriptors.seek((long)slot*RECORD);
        descriptors.readFully(buffer);
        Leader leader=centers.get(slot).leader;
        Image image=new Image(leader.id,leader.digest,Arrays.copyOfRange(buffer,0,HEADER),
                Arrays.copyOfRange(buffer,HEADER,HEADER+DINO),Arrays.copyOfRange(buffer,HEADER+DINO,RECORD));
        cache.put(slot,image);
        return image;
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
        long value=0;
        for(int bit=0;bit<projections.length;bit++){
            int sum=0;
            for(int component:projections[bit])sum+=component>0?vector[component-1]:-vector[-component-1];
            if(sum>0)value|=1L<<bit;
        }
        return value;
    }

    private static float score(Image image,Image peer){
        float semantic=cosine(image.semantic,peer.semantic),copy=Math.max(0,cosine(image.copy,peer.copy));
        ByteBuffer a=ByteBuffer.wrap(image.header),b=ByteBuffer.wrap(peer.header);
        long ap=a.getLong(32),bp=b.getLong(32);
        int distance=ap==0||bp==0?64:Long.bitCount(ap^bp);
        int palette=0;
        if(distance<=8)for(int i=80;i<HEADER;i++)palette+=image.header[i]*peer.header[i];
        var fingerprint=new VisualFingerprint.Similarity(false,distance,64,palette/(127f*127),0);
        if(!VisualAlignment.hasDisplayEvidence(false,fingerprint,null,semantic,copy))return 0;
        return Math.max(semantic,copy)*.60f+Math.max(0,semantic)*.22f+copy*.12f+Math.max(0,1-distance/32f)*.06f;
    }

    private static float cosine(byte[] a,byte[] b){
        int dot=0,left=0,right=0;
        for(int i=0;i<a.length;i++){
            int x=a[i],y=b[i];
            dot+=x*y;left+=x*x;right+=y*y;
        }
        return left==0||right==0?0:dot/(float)Math.sqrt((double)left*right);
    }

    @Override public void close()throws IOException{descriptors.close();}
}
