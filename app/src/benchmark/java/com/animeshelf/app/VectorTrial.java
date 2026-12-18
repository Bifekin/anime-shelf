package com.animeshelf.app;

import android.content.Context;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.util.Arrays;
import java.util.Random;
import java.util.function.Consumer;

/**
 * Deterministic Android comparison. No image file, query history, database or
 * installed model is accessed. Inputs remain in the private benchmark cache.
 */
final class VectorTrial {
    private static final int RUNS=9;
    private static final int ROWS=4096;
    private static final int D=VectorSimd.DINO_DIMS,S=VectorSimd.SSCD_DIMS;
    private static final int HEADER=VectorSimd.ASV3_HEADER_BYTES;
    private static final int SUMMARY=VectorSimd.ASV3_MIN_SUMMARY_BYTES;
    private static final int STRIDE=VectorSimd.ASV3_RECORD_PREFIX_BYTES+SUMMARY;
    private static final int MAX=VectorSimd.MAX_BATCH_RESULTS;
    private static final String[] ENGINES={"java","c","rust"};
    private final Consumer<String> log;
    private final Random random=new Random(0x5348454c46L);
    private final byte[] qDino=bytes(D),qCopy=bytes(S),pixels=bytes(32),palette=bytes(64);
    private final float invD=norm(qDino);
    private final float[] invS={norm(qCopy)};
    private final long[] hashes={0x1457663349834113L,-123456789,53247081231L,13,7241901L,817100L};
    private final byte[] bands=new byte[4*65536];
    private final long[] skip={3,17,49,173,2190};

    private VectorTrial(Consumer<String> log) { this.log=log; }

    static void run(Context context,int count,Consumer<String> log) throws IOException {
        if (!SyntheticLibrary.EXPECTED.equals(context.getPackageName()) || !VectorSimd.isNativeReady())
            throw new IllegalStateException("Use the native benchmark package");
        try { System.loadLibrary("vector_trial"); }
        catch (UnsatisfiedLinkError e) { throw new IllegalStateException("Build with -PvectorTrial=true",e); }
        var trial=new VectorTrial(log);
        trial.block(64);
        trial.block(D);
        trial.block(S);
        trial.scan(context,count);
    }

    private byte[] bytes(int count) {
        byte[] v=new byte[count];
        random.nextBytes(v);
        return v;
    }

    private static float norm(byte[] v) { return VectorSimd.inverseL2Norm(v,0,v.length); }

    private void block(int width) {
        byte[] data=bytes(ROWS*width);
        // Include the signed extrema in both operands.
        data[1]=data[width]=Byte.MIN_VALUE;
        data[0]=data[width+1]=Byte.MAX_VALUE;
        ByteBuffer direct=ByteBuffer.allocateDirect(data.length);
        direct.put(data).rewind();
        long expected=0;
        long[][] timings=new long[3][RUNS];
        for(int pass=-3;pass<RUNS;pass++) {
            for(int turn=0;turn<3;turn++) {
                int engine=(pass+turn+3)%3;
                long start=System.nanoTime();
                long sum=0;
                if(engine==0) {
                    for(int row=0;row<ROWS;row++)
                        sum+=(long)VectorSimd.dotInt8Java(data,0,data,row*width,width)*(row+1);
                } else {
                    sum=nativeBlock(direct,ROWS,width,engine==2);
                }
                long elapsed=System.nanoTime()-start;
                if (pass==-3 && turn==0) expected=sum;
                if (sum!=expected) throw new AssertionError("Dot product mismatch "+width+" "+engine);
                if (pass>=0) timings[engine][pass]=elapsed;
            }
        }
        report("dot"+width,ROWS,timings,"hash="+Long.toHexString(expected));
    }

    private void scan(Context context,int count) throws IOException {
        File input=File.createTempFile("asv3-trial-",".tmp",context.getCacheDir());
        try (RandomAccessFile file=new RandomAccessFile(input,"rw")) {
            long table=HEADER+(long)count*STRIDE;
            long size=table+(long)count*8;
            file.setLength(size);
            ByteBuffer records=file.getChannel().map(FileChannel.MapMode.READ_WRITE,0,size).order(ByteOrder.LITTLE_ENDIAN);
            records.putInt(VectorSimd.ASV3_MAGIC).putInt(count).putLong(0L).putLong(table);
            byte[] d=new byte[D],s=new byte[S],summary=new byte[SUMMARY];
            for (int row=0;row<count;row++) {
                random.nextBytes(d);random.nextBytes(s);random.nextBytes(summary);
                if (row%211==0) System.arraycopy(qDino,0,d,0,D-row%73);
                if (row%179==0) System.arraycopy(qCopy,0,s,0,S-row%103);
                if (row%3319==0) System.arraycopy(pixels,0,summary,0,pixels.length);
                records.putLong((int)table+8*row,records.position());
                records.putLong(row+1L).putLong(row%3989==0?7L:0L).putLong(11L)
                        .putInt(SUMMARY).putFloat(norm(d)).putFloat(norm(s)).put(d).put(s).put(summary);
            }
            records.rewind();
            for(int n:new int[]{1000,10000,50000,100000}) {
                if (n>count) break;
                measure(records,n,null);
            }
            int[] selected=new int[count/10];
            for(int i=0;i<selected.length;i++) selected[i]=10*i;
            measure(records,selected.length,selected);
        } finally {
            java.nio.file.Files.deleteIfExists(input.toPath());
        }
    }

    private static final class Result {
        final long[] ids=new long[MAX];
        final int[] meta=new int[MAX];
        final float[] visual=new float[MAX],copy=new float[MAX],rank=new float[MAX],
                colors=new float[MAX],corners=new float[MAX];
        int size;
        void verify(Result baseline,int engine) {
            if (size<=0 || size!=baseline.size) throw new AssertionError("Different output size "+engine+" "+size);
            for(int i=0;i<size;i++) {
                if (ids[i]!=baseline.ids[i] || meta[i]!=baseline.meta[i])
                    throw new AssertionError("Candidate order or flags differ "+engine+" at "+i);
                close(visual[i],baseline.visual[i]);close(copy[i],baseline.copy[i]);
                close(rank[i],baseline.rank[i]);close(colors[i],baseline.colors[i]);close(corners[i],baseline.corners[i]);
            }
        }
        private static void close(float actual,float expected) {
            if (!(Math.abs(actual-expected)<=0.00001f)) throw new AssertionError("Score mismatch");
        }
    }

    private void measure(ByteBuffer data,int count,int[] selection) {
        Result reference=null;
        long[][] timings=new long[3][RUNS];
        for (int pass=-3;pass<RUNS;pass++) {
            for (int turn=0;turn<3;turn++) {
                int engine=(pass+3+turn)%3;
                Result r=new Result();
                long start=System.nanoTime();
                r.size=switch(engine) {
                    case 0 -> VectorSimd.scanAsv2BatchJava(data,0,count,selection,2L,skip,7L,11L,
                        qDino,invD,qCopy,invS,pixels,hashes,palette,bands,0,
                        r.ids,r.visual,r.copy,r.rank,r.colors,r.corners,r.meta);
                    case 1 -> VectorSimd.scanAsv2Batch(data,0,count,selection,2L,skip,7L,11L,
                        qDino,invD,qCopy,invS,pixels,hashes,palette,bands,0,
                        r.ids,r.visual,r.copy,r.rank,r.colors,r.corners,r.meta);
                    default -> nativeRust(data,0,count,selection,2L,skip,7L,11L,
                        qDino,invD,qCopy,invS,pixels,hashes,palette,bands,0,
                        r.ids,r.visual,r.copy,r.rank,r.colors,r.corners,r.meta);
                };
                long elapsed=System.nanoTime()-start;
                if (reference==null) reference=r;
                r.verify(reference,engine);
                if (pass>=0) timings[engine][pass]=elapsed;
            }
        }
        report(selection==null?"full":"subset",count,timings,"candidates="+reference.size);
    }

    private void report(String scope,int count,long[][] times,String correctness) {
        StringBuilder result=new StringBuilder("vector scope="+scope+" count="+count+" "+correctness);
        for(int i=0;i<times.length;i++) {
            long[] ns=times[i];Arrays.sort(ns);
            result.append(' ').append(ENGINES[i]).append("Us=").append(ns[RUNS/2]/1000)
                    .append('[').append(ns[0]/1000).append(',').append(ns[RUNS-1]/1000).append(']');
        }
        log.accept(result.toString());
    }

    @androidx.annotation.Keep
    private static native long nativeBlock(ByteBuffer data,int rows,int width,boolean rust);
    @androidx.annotation.Keep
    private static native int nativeRust(
            ByteBuffer mapped, int fromIdx, int toIdx, int[] candidateIndices,
            long sourceId, long[] skipIds,
            long queryDigestHi, long queryDigestLo,
            byte[] qDino, float qDinoInvNorm,
            byte[] qSscd, float[] qSscdInvNorms,
            byte[] qPixels, long[] qHashes, byte[] qPalette, byte[] qBandsFlat, int qPointCount,
            long[] outIds, float[] outVisual, float[] outCopy, float[] outRank,
            float[] outColors, float[] outCorners, int[] outMeta);
}
