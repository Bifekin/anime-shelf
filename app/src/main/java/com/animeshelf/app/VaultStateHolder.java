package com.animeshelf.app;

import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Bundle;
import android.util.LruCache;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.json.JSONObject;

/**
 * Lightweight retained state holder for VaultActivity.
 * Survives configuration changes via onRetainNonConfigurationInstance and process/activity
 * recreation ("Don't keep activities") via Bundle without holding any Activity or View reference.
 */
final class VaultStateHolder {
    private static final String KEY_SELECTION = "selection";
    private static final String KEY_PICKER = "picker";
    private static final String KEY_SHOWN_MOVE = "shownMove";
    private static final String KEY_ARCHIVE_URI = "archiveUri";
    private static final String KEY_FILENAME = "vaultFilename";
    private static final String KEY_SEARCH_EXPANDED = "vaultSearchExpanded";
    private static final String KEY_SELECTED_IDS = "vaultSelectedIds";

    VaultRepository retainedVault;
    String gallerySelection;
    ShuffleGrant shuffleGrant;
    int picker;
    String resumeMove;
    String shownMove;
    Uri archiveUri;
    String filename = "";
    boolean searchExpanded;
    List<JSONObject> restoringSelection = Collections.emptyList();
    List<VaultRepository.Source> cleanupSources = Collections.emptyList();
    List<JSONObject> exporting = Collections.emptyList();
    final Set<String> selected = new LinkedHashSet<>();
    final LruCache<String, Bitmap> thumbnails = new LruCache<String, Bitmap>(12 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap bitmap) {
            return bitmap.getAllocationByteCount();
        }
    };

    void restoreFrom(Bundle state, Intent intent) {
        if (state == null) {
            if (intent != null) {
                gallerySelection = intent.getStringExtra(KEY_SELECTION);
                resumeMove = intent.getStringExtra(VaultMoveJobs.EXTRA);
                shownMove = resumeMove;
            }
            return;
        }
        gallerySelection = state.getString(KEY_SELECTION);
        picker = state.getInt(KEY_PICKER, 0);
        resumeMove = state.getString(VaultMoveJobs.EXTRA);
        shownMove = state.getString(KEY_SHOWN_MOVE);
        String savedArchive = state.getString(KEY_ARCHIVE_URI);
        archiveUri = savedArchive == null ? null : Uri.parse(savedArchive);
        String savedQuery = state.getString(KEY_FILENAME);
        filename = savedQuery == null ? "" : savedQuery;
        searchExpanded = state.getBoolean(KEY_SEARCH_EXPANDED, false);
        ArrayList<String> savedIds = state.getStringArrayList(KEY_SELECTED_IDS);
        selected.clear();
        if (savedIds != null) selected.addAll(savedIds);
    }

    void saveTo(Bundle out) {
        out.putString(KEY_SELECTION, gallerySelection);
        out.putInt(KEY_PICKER, picker);
        out.putString(VaultMoveJobs.EXTRA, resumeMove);
        out.putString(KEY_SHOWN_MOVE, shownMove);
        if (archiveUri != null) out.putString(KEY_ARCHIVE_URI, archiveUri.toString());
        out.putString(KEY_FILENAME, filename);
        out.putBoolean(KEY_SEARCH_EXPANDED, searchExpanded);
        if (!selected.isEmpty()) {
            out.putStringArrayList(KEY_SELECTED_IDS, new ArrayList<>(selected));
        }
    }

    void clearUnlockedSession() {
        retainedVault = null;
        filename = "";
        searchExpanded = false;
        exporting = Collections.emptyList();
        selected.clear();
        restoringSelection = Collections.emptyList();
        cleanupSources = Collections.emptyList();
        thumbnails.evictAll();
    }
}
