package com.animeshelf.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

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

    /** Immutable in-memory snapshot of folder_rules + dot preferences with SQL-identical semantics. */
    static final class Matcher {
        private static final class VolumeRules {
            final List<String> exclude=new ArrayList<>();
            final List<String> excludeDirect=new ArrayList<>();
            final List<String> include=new ArrayList<>();
        }

        private final Map<String,VolumeRules> byVolume;
        final boolean excludeDotDirectories;
        final boolean excludeDotFiles;

        private Matcher(Map<String,VolumeRules> byVolume,boolean excludeDotDirectories,boolean excludeDotFiles){
            this.byVolume=byVolume;
            this.excludeDotDirectories=excludeDotDirectories;
            this.excludeDotFiles=excludeDotFiles;
        }

        static Matcher load(Context context,SQLiteDatabase db){
            SharedPreferences prefs=settings(context);
            boolean dotDirs=prefs.getBoolean(DOT_DIRECTORIES,true);
            boolean dotFiles=prefs.getBoolean(DOT_FILES,true);
            Map<String,VolumeRules> map=new HashMap<>();
            try(Cursor c=db.rawQuery("SELECT volume,path,mode FROM folder_rules",null)){
                while(c.moveToNext()){
                    String volume=c.getString(0);
                    String path=c.getString(1);
                    String mode=c.getString(2);
                    if(volume==null||path==null||mode==null)continue;
                    String key=volume.toLowerCase(Locale.ROOT);
                    VolumeRules rules=map.get(key);
                    if(rules==null){
                        rules=new VolumeRules();
                        map.put(key,rules);
                    }
                    switch(mode){
                        case "exclude":rules.exclude.add(path);break;
                        case "exclude_direct":rules.excludeDirect.add(path);break;
                        case "include":rules.include.add(path);break;
                    }
                }
            }
            return new Matcher(map,dotDirs,dotFiles);
        }

        boolean isExcluded(String volume,String relativePath,String folderKey,String name){
            String rel=relativePath==null?"":relativePath;
            String key=folderKey!=null?folderKey:FolderUtils.normalize(rel);
            if(excludeDotDirectories&&hasDotSegment(rel))return true;
            if(excludeDotFiles&&name!=null&&!name.isEmpty()&&name.charAt(0)=='.')return true;
            if(volume==null||byVolume.isEmpty())return false;
            VolumeRules rules=byVolume.get(volume.toLowerCase(Locale.ROOT));
            if(rules==null)return false;
            for(int i=0,n=rules.exclude.size();i<n;i++){
                if(matchesTree(rules.exclude.get(i),rel,key))return true;
            }
            for(int i=0,n=rules.excludeDirect.size();i<n;i++){
                if(matchesDirect(rules.excludeDirect.get(i),rel,key))return true;
            }
            if(!rules.include.isEmpty()){
                for(int i=0,n=rules.include.size();i<n;i++){
                    if(matchesTree(rules.include.get(i),rel,key))return false;
                }
                return true;
            }
            return false;
        }

        boolean isExcluded(Models.MediaItem item){
            return isExcluded(item.volume,item.relativePath,null,item.name);
        }

        private static boolean matchesTree(String rulePath,String rel,String folderKey){
            if(rulePath.isEmpty())return true;
            if(rel.isEmpty()||folderKey==null)return false;
            if(folderKey.equals(rulePath))return true;
            int len=rulePath.length();
            return folderKey.length()>len&&folderKey.startsWith(rulePath)&&folderKey.charAt(len)=='/';
        }

        private static boolean matchesDirect(String rulePath,String rel,String folderKey){
            if(rel.isEmpty())return rulePath.isEmpty();
            return rulePath.equals(folderKey);
        }

        private static boolean hasDotSegment(String rel){
            if(rel.isEmpty())return false;
            if(rel.charAt(0)=='.')return true;
            return rel.contains("/.");
        }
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
        // A no-op UPDATE OF excluded still fires the library revision trigger for every move.
        else db.execSQL(sql+" AND id=? AND excluded IS NOT "+hidden,new Object[]{id});
    }
}
