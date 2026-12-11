package com.animeshelf.app;

import android.graphics.Matrix;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class ExifOrientationMathTest {
    @Test public void previewRotatesAcrossZeroAlongTheShortArc() {
        assertEquals(90f, RotateSheet.shortestDelta(270, 0, ImageOrientation.RIGHT), 0f);
        assertEquals(-90f, RotateSheet.shortestDelta(0, 270, ImageOrientation.LEFT), 0f);
        assertEquals(-90f, RotateSheet.shortestDelta(-90, 180, ImageOrientation.LEFT), 0f);
        assertEquals(180f, RotateSheet.shortestDelta(270, 90, ImageOrientation.HALF), 0f);
        assertEquals(90f, RotateSheet.shortestDelta(270, 0, null), 0f);
        assertEquals(0f, RotateSheet.shortestDelta(-360, 0, null), 0f);
    }

    @Test public void everyExifStateComposesWithEveryEditorTransform() {
        ImageOrientation[] edits = {ImageOrientation.LEFT, ImageOrientation.RIGHT, ImageOrientation.HALF,
                ImageOrientation.HORIZONTAL, ImageOrientation.VERTICAL};
        for (int exif = 1; exif <= 8; exif++) {
            ImageOrientation original = ImageOrientation.fromExif(exif);
            assertEquals(ImageOrientation.NORMAL, original.then(original.inverse()));
            for (ImageOrientation edit : edits) {
                ImageOrientation combined = original.then(edit);
                float[] normalized = {.13f, .78f, 0, 0, 1, 1};
                float[] actual = normalized.clone();
                Matrix matrix = combined.matrix(1, 1);
                matrix.mapPoints(actual);
                for (int p = 0; p < normalized.length; p += 2) {
                    float[] first = applyExif(exif, normalized[p], normalized[p + 1]);
                    float[] expected = applyExif(edit.exif(), first[0], first[1]);
                    assertEquals("x for " + exif + " then " + edit, expected[0], actual[p], .00001f);
                    assertEquals("y for " + exif + " then " + edit, expected[1], actual[p + 1], .00001f);
                }
            }
        }
    }

    private static float[] applyExif(int value, float x, float y) {
        return switch (value) {
            case 2 -> new float[]{1 - x, y};
            case 3 -> new float[]{1 - x, 1 - y};
            case 4 -> new float[]{x, 1 - y};
            case 5 -> new float[]{y, x};
            case 6 -> new float[]{1 - y, x};
            case 7 -> new float[]{1 - y, 1 - x};
            case 8 -> new float[]{y, 1 - x};
            default -> new float[]{x, y};
        };
    }
}
