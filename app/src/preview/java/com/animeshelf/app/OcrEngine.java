package com.animeshelf.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.graphics.RectF;
import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.common.MlKit;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.TextRecognizer;
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions;
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Confined to the OCR worker. Each recognition uses one bundled script. */
final class OcrEngine implements OcrSession.Reader {
    private static boolean initialized;
    private final Context context;
    private TextRecognizer reader;
    private boolean japanese;

    OcrEngine(Context context) { this.context = context; }

    @Override public List<OcrSession.Line> read(Bitmap image, boolean useJapanese) throws IOException {
        if (image.getWidth() < 32 || image.getHeight() < 32)
            throw new IOException("图片过长或区域太小，请重新框选");
        try {
            if (!initialized) {
                MlKit.initialize(context);
                initialized = true;
            }
            if (reader != null && japanese != useJapanese) close();
            if (reader == null) {
                japanese = useJapanese;
                reader = japanese
                        ? TextRecognition.getClient(new JapaneseTextRecognizerOptions.Builder().build())
                        : TextRecognition.getClient(new ChineseTextRecognizerOptions.Builder().build());
            }
        } catch (RuntimeException | LinkageError unavailable) {
            throw new IOException("文字识别器不可用，请检查预览版安装包");
        }

        try {
            var task = reader.process(InputImage.fromBitmap(image, 0));
            // A cancelled dialog cannot cancel native code. Never release the input early.
            while (!task.isComplete()) {
                try { Tasks.await(task); }
                catch (InterruptedException ignored) { /* wait for ownership to return */ }
            }
            if (!task.isSuccessful()) throw new IOException();
            var result = new ArrayList<OcrSession.Line>();
            int group = 0;
            for (var block : task.getResult().getTextBlocks()) {
                for (var line : block.getLines()) {
                    if (line.getText().trim().isEmpty()) continue;
                    Rect rect = line.getBoundingBox();
                    RectF box = null;
                    if (rect != null) {
                        float w = image.getWidth(), h = image.getHeight();
                        box = new RectF(rect.left/w, rect.top/h, rect.right/w, rect.bottom/h);
                    }
                    result.add(new OcrSession.Line(group, line.getText(), box));
                }
                group++;
            }
            return java.util.Collections.unmodifiableList(result);
        } catch (Exception | LinkageError failed) {
            throw new IOException("识别失败，请重新尝试或缩小范围");
        }
    }

    @Override public void close() {
        if (reader != null) {
            reader.close();
            reader = null;
        }
    }
}
