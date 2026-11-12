package com.animeshelf.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.sqlite.SQLiteDatabase;

final class FolderRules {
    static final String DOT_DIRECTORIES="excludeDotDirectories";
    static final String DOT_FILES="excludeDotFiles";
    static final String STORAGE_PROVIDER="com.android.externalstorage.documents";

    static SharedPreferences settings(Context context){
        return context.getSharedPreferences("display",Context.MODE_PRIVATE);
    }

    static boolean excludeDot(Context context,String key){
        return settings(context).getBoolean(key,true);
    }

    static void refresh(Context context,SQLiteDatabase db,Long id){
        String match="(r.path='' OR (COALESCE(media.relative_path,'')<>'' AND (r.path=media.folder_key OR instr(media.folder_key,r.path||'/')=1)))";
        String volume="r.volume=media.volume COLLATE NOCASE";
        String direct="(CASE WHEN COALESCE(media.relative_path,'')='' THEN r.path='' ELSE r.path=media.folder_key END)";
        String excluded="EXISTS (SELECT 1 FROM folder_rules r WHERE "+volume+" AND "
                +"((r.mode='exclude' AND "+match+") OR (r.mode='exclude_direct' AND "+direct+")))";
        String includes="SELECT 1 FROM folder_rules r WHERE "+volume+" AND r.mode='include'";
        String hidden="("+excluded+" OR (EXISTS ("+includes+") AND NOT EXISTS ("+includes+" AND "+match+"))";
        if(excludeDot(context,DOT_DIRECTORIES))hidden+=" OR instr('/'||COALESCE(relative_path,''),'/.')>0";
        if(excludeDot(context,DOT_FILES))hidden+=" OR substr(name,1,1)='.'";
        hidden+=")";
        String sql="UPDATE media SET excluded="+hidden+" WHERE deleted=0";
        if(id==null)db.execSQL(sql);
        else db.execSQL(sql+" AND id=?",new Object[]{id});
    }
}
