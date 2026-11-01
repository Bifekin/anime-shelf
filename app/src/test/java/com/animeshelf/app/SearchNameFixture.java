package com.animeshelf.app;
import android.content.Context;
/** Search names can still exist after a rename or backup restore; no alias-editing API is needed. */
final class SearchNameFixture {
    static void put(Context context,long tag,String name){AppDatabase.get(context).getWritableDatabase().execSQL("INSERT INTO tag_aliases(alias,tag_id) VALUES(?,?)",new Object[]{name,tag});}
}
