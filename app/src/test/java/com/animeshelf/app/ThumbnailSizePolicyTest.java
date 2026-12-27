package com.animeshelf.app;

import org.junit.Test;

import static com.animeshelf.app.ThumbnailSizePolicy.*;
import static org.junit.Assert.*;

public class ThumbnailSizePolicyTest {
    private static final int FULL = 2048 * 2048;

    @Test public void fitAndCropUseBothDimensionsOfTheImageArea() {
        assertEquals(1920, target(2160, 3840, 1080, 1080, false, FULL));
        assertEquals(1080, target(2160, 3840, 1080, 1080, true, FULL));
        assertEquals(768, target(2160, 3840, 360, 360, false, FULL));
        assertEquals(512, target(2160, 3840, 360, 360, true, FULL));
        assertEquals(768, target(3840, 2160, 720, 360, false, FULL));
        assertEquals(1440, target(2160, 3840, 720, 360, false, FULL));
        assertEquals(512, target(2160, 3840, 720, 360, true, FULL));
        assertArrayEquals(new int[]{1080, 1920}, decodedSize(2160, 3840, 1920, FULL));
        assertArrayEquals(new int[]{1920, 1080}, decodedSize(3840, 2160, 1920, FULL));
    }

    @Test public void exactEdgesStayInTheirBucketAndSourcesAreNeverEnlarged() {
        int previous = 0;
        for (int edge : new int[]{200, 320, 512, 768, 1080, 1440, 1920, 2048}) {
            assertEquals(edge, target(3000, 3000, previous + 1, previous + 1, true, FULL));
            assertEquals(edge, target(3000, 3000, edge, edge, false, FULL));
            previous = edge;
        }
        assertEquals(173, target(173, 107, 900, 1200, false, FULL));
        assertArrayEquals(new int[]{173, 107}, decodedSize(173, 107, 1080, FULL));
        assertEquals(653, target(500, 653, 500, 653, true, FULL));
    }

    @Test public void missingDimensionsUseConservativeBudgetAndInvalidViewportDefersWork() {
        assertEquals(512, target(0, 0, 360, 360, false, FULL));
        assertEquals(800, target(0, 2800, 1080, 720, true, 640_000));
        assertEquals(0, target(800, 1200, 0, 360, true, FULL));
        assertEquals(0, target(800, 1200, 360, -1, false, FULL));
        assertEquals(0, target(800, 1200, 360, 360, false, 0));
    }

    @Test public void staleAspectAndRoundedEdgesCannotExceedPixelBudget() {
        int request = target(2160, 3840, 1080, 1080, false, 2_073_600);
        assertEquals(1920, request);
        assertArrayEquals(new int[]{1440, 1440}, decodedSize(3000, 3000, request, 2_073_600));
        assertEquals(1000, target(4000, 2000, 1080, 1080, false, 500_000));
        assertArrayEquals(new int[]{1000, 500}, decodedSize(4000, 2000, 2048, 500_000));
        assertArrayEquals(new int[]{1154, 866}, decodedSize(4032, 3024, 1440, 1_000_000));
    }

    @Test public void extremePanoramasStayPositiveAndArithmeticDoesNotOverflow() {
        int max = Integer.MAX_VALUE;
        assertEquals(2048, target(1, max, max, 100, false, FULL));
        assertEquals(200, target(1, max, max, 100, true, FULL));
        assertArrayEquals(new int[]{1, 2048}, decodedSize(1, max, max, FULL));
        assertArrayEquals(new int[]{17, 1}, decodedSize(max, 1, max, 17));
        assertArrayEquals(new int[]{2048, 2048}, decodedSize(max, max, max, max));
        assertArrayEquals(new int[]{1, 1}, decodedSize(2048, 2048, 2048, 1));
    }

    @Test public void acceptSmallRoundingDifferencesButRejectLowResolutionPreviews() {
        assertTrue(sufficient(570, 1026, 1080));
        assertFalse(sufficient(1025, 570, 1080));
        assertFalse(sufficient(288, 512, 1920));
        assertFalse(sufficient(1080, 0, 1080));
        assertFalse(sufficient(1080, 1920, 0));
    }
}
