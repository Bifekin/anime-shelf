package com.animeshelf.app;

import android.content.Context;
import android.os.Bundle;

/** Persist display preferences, but never carry a review scope into a new selection. */
final class AssistHomeState {
    static final int ALL=0, PENDING=1, STAGED=2;
    int mode=PENDING, minimum;
    boolean existingOnly,shortcuts,newCharacters,newArtists,descending,sortChosen,includeNewInSearch;

    void load(Context context){
        var prefs=context.getSharedPreferences("assist",0);
        existingOnly=prefs.getBoolean("existingOnly",false);
        shortcuts=prefs.getBoolean("recommendationShortcuts",false);
        sortChosen=prefs.contains("recommendationSort");
        descending=prefs.getBoolean("recommendationDescending",
                prefs.getInt("recommendationSort",AssistRank.SORT_CONFIDENCE)!=AssistRank.SORT_NAME);
    }

    void restore(Bundle b){
        if(b==null)return;
        mode=b.getInt("reviewFilter",PENDING);
        minimum=b.getInt("minimumMatches",0);
        newCharacters=b.getBoolean("newCharacters");
        newArtists=b.getBoolean("newArtists");
        includeNewInSearch=b.getBoolean("includeNewInSearch");
    }

    void save(Bundle b){
        b.putInt("reviewFilter",mode);
        b.putInt("minimumMatches",minimum);
        b.putBoolean("newCharacters",newCharacters);
        b.putBoolean("newArtists",newArtists);
        b.putBoolean("includeNewInSearch",includeNewInSearch);
    }

    static boolean matches(int mode,boolean staged){
        return mode==ALL||mode==(staged?STAGED:PENDING);
    }
}
