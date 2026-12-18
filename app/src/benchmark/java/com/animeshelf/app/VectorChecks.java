package com.animeshelf.app;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

/** Exercise the packaged JNI and Java fallback on the same private, synthetic bytes. */
final class VectorChecks {
    private static final int H = VectorSimd.ASV3_HEADER_BYTES;
    private static final int P = VectorSimd.ASV3_RECORD_PREFIX_BYTES;
    private static final int L = VectorSimd.ASV3_MAX_SUMMARY_BYTES;
    private static final int TABLE = H + 2 * (P+L);
    private final byte[] bands = new byte[4<<16];
    private final long[] ids = new long[3];

    static String run() {
        if (!VectorSimd.isNativeReady()) throw new AssertionError("Missing packaged vector library");
        var checks=new VectorChecks();
        checks.pair();
        checks.batch(ByteBuffer.allocate(TABLE+16));
        checks.batch(ByteBuffer.allocateDirect(TABLE+16));
        return "checked Java + JNI, vector slices, full/selected, skip IDs, sizes and corrupt cache";
    }

    private void pair() {
        byte[] a=new byte[4608],b=new byte[5111];
        Arrays.fill(a,(byte)-128);
        Arrays.fill(b,(byte)127);
        for (int n : new int[]{64,65,384,512,4096,4097}) {
            int score=VectorSimd.dotInt8(a,7,b,11,n);
            if (score!=n*(-128)*127 || VectorSimd.cosine(a,7,b,11,n)!=-1.0f)
                throw new AssertionError("Pair at width "+n);
        }
    }

    private int scan(ByteBuffer b, int[] choices, int cap) {
        return VectorSimd.scanAsv2Batch(b,0,2,choices,-1,new long[]{2L},19L,5L,null,0,null,null,
                new byte[32],new long[6],new byte[64],bands,0,ids,new float[3],new float[3],
                new float[3],new float[cap],new float[3],new int[3]);
    }

    private void batch(ByteBuffer b) {
        b.order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(VectorSimd.ASV3_MAGIC).putInt(2).putLong(1L).putLong(TABLE);
        for(int i=0;i<2;i++) {
            int at=H+i*(P+L);
            b.putLong(TABLE+i*8,at);
            b.putLong(at,1+i).putLong(at+8,19L).putLong(at+16,5L).putInt(at+24,L);
        }
        if (scan(b,null,2)!=1 || ids[0]!=1L || scan(b,new int[]{1},2)!=0
                || scan(b,new int[]{1,0},1)!=1 || scan(b,null,0)!=0 || scan(b,new int[0],2)!=0)
            throw new AssertionError("Scope mismatch");
        Arrays.fill(ids,0L);
        b.putInt(H+P+L+24,0);
        try {
            scan(b,null,2);
            throw new AssertionError("Accepted invalid summary");
        } catch (VectorSimd.InvalidCache expected) {
            if (ids[0]!=0L) throw new AssertionError("Partial results published");
        }
        b.putInt(H+P+L+24,L);
        if (scan(b,null,2)!=1 || ids[0]!=1L) throw new AssertionError("Check did not recover");
    }
}
