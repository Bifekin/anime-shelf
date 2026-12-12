package com.animeshelf.app;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class TiledDrawableTest {
    @Test public void zoomRequestsTheOriginalPixelsEvenBetweenSampleBoundaries() {
        for (int edge : new int[]{2049, 3000, 4095, 4096}) {
            int overview = TiledDrawable.overviewSample(edge, 1600);
            assertEquals(2, overview);
            assertEquals(1, TiledDrawable.regionSample(1.0, 900, 1200, overview));
        }
        int portrait = TiledDrawable.overviewSample(1800, 5600);
        assertEquals(4, portrait);
        assertEquals(2, TiledDrawable.regionSample(0.4, 1800, 3200, portrait));
    }

    @Test public void skipRegionsThatCannotImproveTheOverviewWithinThePixelBudget() {
        assertEquals(0, TiledDrawable.regionSample(1.0, 900, 1200, TiledDrawable.overviewSample(2048, 1000)));
        assertEquals(0, TiledDrawable.regionSample(0.25, 3000, 1400, 2));
        assertEquals(0, TiledDrawable.regionSample(1.0, 3000, 1600, 2));
        assertEquals(2, TiledDrawable.regionSample(1.0, 3000, 1600, 4));
    }
}
