package com.animeshelf.app;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.Test;
import static org.junit.Assert.*;

public class VectorGuardTest {
    private static final int HEADER = VectorSimd.ASV3_HEADER_BYTES;
    private static final int SUMMARY = VectorSimd.ASV3_MIN_SUMMARY_BYTES;
    private static final int RECORD = VectorSimd.ASV3_RECORD_PREFIX_BYTES + SUMMARY;
    private static final int TABLE = HEADER + 2 * RECORD;
    private final long[] ids = new long[4];
    private final byte[] bands = new byte[4 << 16];

    private static ByteBuffer records() {
        ByteBuffer b = ByteBuffer.allocate(TABLE + 16).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(VectorSimd.ASV3_MAGIC).putInt(2).putLong(1).putLong(TABLE);
        for (int i=0;i<2;i++) {
            int at=HEADER + i*RECORD;
            b.putLong(TABLE + i*8,at);
            b.putLong(at,101+i).putLong(at+8,123L).putLong(at+16,456L).putInt(at+24,SUMMARY);
        }
        return b;
    }

    private int scan(ByteBuffer b,int[] selection,byte[] pixels,int max) {
        return VectorSimd.scanAsv2Batch(b,0,2,selection,0,null,123L,456L,null,0,null,null,
                pixels,new long[6],new byte[64],bands,0,ids,new float[4],new float[4],
                new float[4],new float[4],new float[max],new int[4]);
    }

    @Test public void boundsApplyBeforeCheckingTheDigestOrPublishingPartialResults() {
        for (long bad:new long[]{-1,0,HEADER,TABLE,Long.MAX_VALUE}) {
            var b=records();
            b.putLong(TABLE+8,bad);
            assertThrows(VectorSimd.InvalidCache.class,()->scan(b,null,new byte[32],4));
            assertEquals(0,ids[0]);
        }
        for (int length:new int[]{-1,0,145,SUMMARY+8,VectorSimd.ASV3_MAX_SUMMARY_BYTES+8,Integer.MAX_VALUE}) {
            var b=records().putInt(HEADER+RECORD+24,length);
            assertThrows(VectorSimd.InvalidCache.class,()->scan(b,null,new byte[32],4));
            assertEquals(0,ids[0]);
        }
        assertTrue(VectorSimd.validSummarySize(1296));
        assertFalse(VectorSimd.validSummarySize(1304));
    }

    @Test public void tableAndOutputBoundsAreCheckedAgainstTheLogicalView() {
        ByteBuffer buf=records();
        assertEquals(1,scan(buf,null,new byte[32],1));
        assertEquals(101L,ids[0]);
        assertEquals(1,scan(buf,new int[]{1},new byte[32],4));
        assertEquals(102L,ids[0]);
        assertEquals(HEADER,buf.position());
        assertEquals(0,scan(buf,new int[0],new byte[32],4));
        assertThrows(IllegalArgumentException.class,()->scan(buf,null,new byte[31],4));
        buf.limit(buf.capacity()-1);
        assertThrows(VectorSimd.InvalidCache.class,()->scan(buf,null,new byte[32],4));
        assertThrows(VectorSimd.InvalidCache.class,()->scan(records().putLong(16,Long.MAX_VALUE),null,new byte[32],4));
        assertThrows(VectorSimd.InvalidCache.class,()->scan(records().putInt(4,-1),null,new byte[32],4));
    }

    @Test public void normAndPairBoundsCannotWrap() {
        byte[] a=new byte[64];
        assertEquals(0f,VectorSimd.inverseL2Norm(a,Integer.MAX_VALUE,2),0);
        assertThrows(IllegalArgumentException.class,()->VectorSimd.dotInt8(a,1,a,0,64));
        assertThrows(IllegalArgumentException.class,()->VectorSimd.cosine(a,0,a,Integer.MAX_VALUE,2));
        assertEquals(0,VectorSimd.dotInt8(a,a.length,a,a.length,0));
    }
}
