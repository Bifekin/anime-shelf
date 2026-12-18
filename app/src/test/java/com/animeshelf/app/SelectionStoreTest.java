package com.animeshelf.app;

import android.content.Context;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class SelectionStoreTest {
    private Context context;

    @Before
    public void setUp() {
        context = RuntimeEnvironment.getApplication();
    }

    @Test
    public void hundredThousandIdsRoundTripMatchesAndCompletesUnder30ms() throws Exception {
        int count = 100_000;
        long[] expected = new long[count];
        for (int i = 0; i < count; i++) {
            expected[i] = 1_000_000L + (long) i * 3L;
        }

        // Warm up JIT/classloading before measuring the hot path
        String warmupKey = SelectionStore.save(context, new long[]{1L, 2L, 3L});
        assertArrayEquals(new long[]{1L, 2L, 3L}, SelectionStore.readArray(context, warmupKey));

        long startNs = System.nanoTime();
        String key = SelectionStore.save(context, expected);
        long[] actual = SelectionStore.readArray(context, key);
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs);

        assertArrayEquals("100,000 ID round-trip must match exactly", expected, actual);
        System.out.println("SELECTION100K elapsedMs="+elapsedMs);
        assertTrue("100,000 ID round-trip exceeded 30ms SLA: " + elapsedMs + "ms", elapsedMs < 30L);
    }

    @Test
    public void onlyThePopulatedPrefixIsSaved() throws Exception {
        long[] ids={19L,12L,30L,88L,0L,0L,0L,0L};
        String key=SelectionStore.save(context,ids,3);
        assertArrayEquals(new long[]{19L,12L,30L},SelectionStore.readArray(context,key));
        assertArrayEquals(new long[0],SelectionStore.readArray(context,SelectionStore.save(context,ids,0)));
        assertThrows(IllegalArgumentException.class,()->SelectionStore.save(context,ids,ids.length+1));
    }

    @Test
    public void listAndPrimitiveArrayApisAreBinaryCompatible() throws Exception {
        List<Long> list = new ArrayList<>();
        for (long i = 10; i < 20_010; i++) list.add(i * 7L);

        String listKey = SelectionStore.save(context, list);
        long[] fromList = SelectionStore.readArray(context, listKey);
        assertEquals(list.size(), fromList.length);
        for (int i = 0; i < fromList.length; i++) {
            assertEquals(list.get(i).longValue(), fromList[i]);
        }

        String arrayKey = SelectionStore.save(context, fromList);
        assertEquals(list, SelectionStore.read(context, arrayKey));

        // Empty round-trip
        String emptyListKey = SelectionStore.save(context, new ArrayList<>());
        assertEquals(0, SelectionStore.readArray(context, emptyListKey).length);
        String emptyArrayKey = SelectionStore.save(context, new long[0]);
        assertTrue(SelectionStore.read(context, emptyArrayKey).isEmpty());

        // Invalid key rejection
        assertThrows(IOException.class, () -> SelectionStore.readArray(context, null));
        assertThrows(IOException.class, () -> SelectionStore.readArray(context, "../bad"));
    }
}
