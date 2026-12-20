package com.animeshelf.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Lightweight retained state holder for AssistActivity.
 * Preserves staged confirmations, ignores, review drafts, and filter flags across
 * configuration changes (onRetainNonConfigurationInstance) and "Don't keep activities"
 * recreation (Bundle) without retaining any Activity or View reference.
 */
final class AssistStateHolder {
    final AssistHomeState home = new AssistHomeState();
    final AssistReviewDraft.Queue draftQueue = new AssistReviewDraft.Queue();
    final AssistWorkflow.Memory flow = new AssistWorkflow.Memory();
    final Bundle reviewDrafts = new Bundle();
    final Map<String, AssistStore.Confirmation> staged = new LinkedHashMap<>();
    final Map<String, AssistRank.Row> ignored = new LinkedHashMap<>();
    final Set<Long> createdTags = new HashSet<>();

    List<AssistStore.Ignore> globalIgnores = Collections.emptyList();
    List<AssistStore.Rejection> rejected = Collections.emptyList();

    String reviewingKey;
    String pendingImport;
    String sessionTaskToken;
    String reviewSession = UUID.randomUUID().toString();
    boolean libraryChanged;

    boolean showRecommendations = true;
    boolean discovery;
    boolean showCharacters;
    boolean showArtists;
    boolean showRatings;

    int recommendationSort = AssistRank.SORT_CONFIDENCE;
    boolean translateModelTags;
    boolean showConfidence = true;
    boolean showDataLine = true;
    final AssistBrowseMemory browsing = new AssistBrowseMemory();
    String[] translations;

    static boolean translationEnabled(Context context) {
        return context.getSharedPreferences("assist", 0).getBoolean("translateModelTags", false);
    }

    static void setTranslationEnabled(Context context, boolean enabled) {
        context.getSharedPreferences("assist", 0).edit().putBoolean("translateModelTags", enabled).apply();
    }

    void loadPreferences(Context context) {
        home.load(context);
        SharedPreferences prefs = context.getSharedPreferences("assist", 0);
        recommendationSort = prefs.getInt("recommendationSort", AssistRank.SORT_CONFIDENCE);
        if(recommendationSort<AssistRank.SORT_CONFIDENCE||recommendationSort>AssistRank.SORT_COUNT){
            recommendationSort=AssistRank.SORT_CONFIDENCE;
            home.sortChosen=false;
        }
        translateModelTags = translationEnabled(context);
        showConfidence = prefs.getBoolean("showConfidence", true);
        showDataLine = prefs.getBoolean("showDataLine", true);
    }

    void restoreFrom(Bundle state) {
        home.restore(state);
        showRecommendations = state == null || state.getBoolean("recommendations", true);
        discovery = state != null && state.getBoolean("discovery");
        showCharacters = state != null && state.getBoolean("characters");
        showArtists = state != null && state.getBoolean("artists");
        showRatings = state != null && state.getBoolean("ratings");
        if (state == null) return;
        browsing.restore(state.getBundle("assistBrowsing"));
        pendingImport = state.getString("import");
        sessionTaskToken = state.getString("sessionTaskToken");
        reviewingKey = state.getString("reviewingKey");
        Bundle drafts = state.getBundle("reviewDrafts");
        if (drafts != null) {
            reviewDrafts.clear();
            reviewDrafts.putAll(drafts);
        }
        reviewSession = state.getString("reviewSession", reviewSession);
        long[] created = state.getLongArray("createdTags");
        createdTags.clear();
        if (created != null) {
            for (long id : created) createdTags.add(id);
        }
        libraryChanged = state.getBoolean("libraryChanged");
    }

    void saveTo(Bundle out) {
        home.save(out);
        out.putBundle("assistBrowsing",browsing.save());
        out.putBoolean("recommendations", showRecommendations);
        out.putBoolean("discovery", discovery);
        out.putBoolean("characters", showCharacters);
        out.putBoolean("artists", showArtists);
        out.putBoolean("ratings", showRatings);
        out.putBoolean("libraryChanged", libraryChanged);
        out.putString("import", pendingImport);
        out.putString("sessionTaskToken", sessionTaskToken);
        out.putString("reviewSession", reviewSession);
        out.putString("reviewingKey", reviewingKey);
        out.putBundle("reviewDrafts", new Bundle(reviewDrafts));
        out.putLongArray("createdTags", createdTags.stream().mapToLong(Long::longValue).toArray());
    }
}
