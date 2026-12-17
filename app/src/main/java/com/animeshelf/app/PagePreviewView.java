package com.animeshelf.app;

import android.content.Context;
import android.graphics.Matrix;
import android.graphics.drawable.Drawable;
import android.widget.ImageView;

/** A non-interactive incoming page. Resolve the photo's saved position before the slide. */
final class PagePreviewView extends ImageView {
    private final Matrix viewport = new Matrix();
    private String positionKey;

    PagePreviewView(Context context) {
        super(context);
        setScaleType(ScaleType.MATRIX);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    void bind(Drawable artwork, String key) {
        positionKey = artwork == null ? null : key;
        setImageDrawable(artwork);
        ZoomImageView.initialViewport(this, viewport, positionKey);
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        ZoomImageView.initialViewport(this, viewport, positionKey);
    }
}
