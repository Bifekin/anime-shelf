package com.animeshelf.app;

import android.graphics.Matrix;
import android.graphics.RectF;

/** The eight EXIF transforms, expressed as signed permutations of the two axes. */
enum ImageOrientation {
    NORMAL(1, 0, 0, 1), HORIZONTAL(-1, 0, 0, 1), HALF(-1, 0, 0, -1),
    VERTICAL(1, 0, 0, -1), TRANSPOSE(0, 1, 1, 0), RIGHT(0, -1, 1, 0),
    TRANSVERSE(0, -1, -1, 0), LEFT(0, 1, -1, 0);

    private final int a, b, c, d;
    ImageOrientation(int a, int b, int c, int d) {
        this.a = a;
        this.b = b;
        this.c = c;
        this.d = d;
    }

    static ImageOrientation fromExif(int value) {
        return value >= 1 && value <= 8 ? values()[value - 1] : NORMAL;
    }

    int exif() { return ordinal() + 1; }
    boolean swapsAxes() { return a == 0; }
    boolean mirrored() { return a * d - b * c < 0; }
    int degrees() {
        int angle = c == 1 ? 90 : c == -1 ? 270 : a == -1 ? 180 : 0;
        return (angle + (mirrored() ? 180 : 0)) % 360;
    }

    ImageOrientation then(ImageOrientation next) {
        return of(next.a * a + next.b * c, next.a * b + next.b * d,
                next.c * a + next.d * c, next.c * b + next.d * d);
    }

    ImageOrientation inverse() { return of(a, c, b, d); }

    private static ImageOrientation of(int a, int b, int c, int d) {
        for (ImageOrientation orientation : values()) {
            if (orientation.a == a && orientation.b == b && orientation.c == c && orientation.d == d)
                return orientation;
        }
        throw new AssertionError("Invalid image orientation");
    }

    Matrix matrix(float width, float height) {
        Matrix matrix = new Matrix();
        matrix.setValues(new float[]{
                a, b, Math.max(0, -a) * width + Math.max(0, -b) * height,
                c, d, Math.max(0, -c) * width + Math.max(0, -d) * height,
                0, 0, 1
        });
        return matrix;
    }

    RectF mapUnit(RectF rectangle) {
        RectF mapped = new RectF(rectangle);
        matrix(1, 1).mapRect(mapped);
        return mapped;
    }
}
