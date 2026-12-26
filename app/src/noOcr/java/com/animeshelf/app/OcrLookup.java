package com.animeshelf.app;

import android.content.Context;
import android.os.CancellationSignal;
import java.util.function.Consumer;

/** No cache creation, model or queries outside the pilot. */
final class OcrLookup {
    static void schedule(Context app) {}
    static void check(AppDatabase db, OcrMatches result) { throw SearchEvidence.changed(); }
    static long[] revokedIds(AppDatabase library,OcrMatches matches,CancellationSignal stop){ return matches.ids; }
    static OcrMatches search(AppDatabase db,String term,SmartRule.Sql scope,boolean bounded,
                             CancellationSignal stop, Consumer<String> notify){
        throw new IllegalStateException(SearchSpec.OCR_LIVE_ONLY);
    }
}
