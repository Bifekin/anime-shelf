package com.animeshelf.app;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import java.util.Arrays;

final class StartupView {
    static final int LAST=-1;
    private static final int[] OPTIONS={NavigationMenu.FOLDERS,NavigationMenu.NESTED,NavigationMenu.ALBUMS,
            NavigationMenu.TAGS,NavigationMenu.RATINGS,NavigationMenu.FAVORITES,NavigationMenu.ALL,
            NavigationMenu.OFFLINE,NavigationMenu.VIDEOS,NavigationMenu.PENDING,NavigationMenu.TRASH,LAST};
    static final String[] LABELS=Arrays.stream(OPTIONS).mapToObj(
            value->value==LAST?"上次打开的界面":NavigationMenu.LABELS[value]).toArray(String[]::new);

    static int choice(Context c){
        int index=c.getSharedPreferences("display",0).getInt("startupView",0);
        return Math.max(0,Math.min(OPTIONS.length-1,index));
    }
    static void choose(Context c,int index){c.getSharedPreferences("display",0).edit().putInt("startupView",index).apply();}
    static int destination(Context c){return OPTIONS[choice(c)];}
    private static SharedPreferences state(Context c){return c.getSharedPreferences("browseState",0);}
    static int lastHome(Context c){return state(c).getInt("home",NavigationMenu.FOLDERS);}
    static long lastTagGroup(Context c){return state(c).getLong("tagGroup",TagGroups.ALL);}
    static void tagGroup(Context c,long id){state(c).edit().putLong("tagGroup",id).apply();}
    static void home(Context c,int destination){
        state(c).edit().putInt("home",destination).remove("gallery").remove("galleryTitle").remove("nested").apply();
    }

    static void gallery(Context c,LibraryQuery q,String title,boolean nested){
        boolean collection=q.ratingBucket>=0||Arrays.asList("folder","tag","tagGroup","album","modelRecommendations").contains(q.mode)
                ||("smart".equals(q.mode)&&q.id>0);
        if(!collection)return;
        q.filename="";
        state(c).edit().putString("gallery",q.json()).putString("galleryTitle",title).putBoolean("nested",nested).apply();
    }

    static Intent lastGallery(Context c){
        SharedPreferences state=state(c);
        String spec=state.getString("gallery",null);
        if(spec==null)return null;
        try{
            AppDatabase db=AppDatabase.get(c);
            LibraryQuery q=LibraryQuery.parse(spec);
            if(q.id>0&&("album".equals(q.mode)||"smart".equals(q.mode))&&AlbumRules.definition(db,q.id)==null)return null;
            if("tag".equals(q.mode)&&db.getTag(q.id)==null)return null;
            if("folder".equals(q.mode)){
                q.descendants=state.getBoolean("nested",false);
                SmartRule.Sql where=q.where(db);
                try(Cursor row=db.getReadableDatabase().rawQuery("SELECT 1 FROM media m WHERE "+where.where+" LIMIT 1",
                        where.args.toArray(new String[0]))){
                    if(!row.moveToFirst())return null;
                }
            }
            return new Intent(c,GalleryActivity.class).putExtra("query",spec)
                    .putExtra("title",state.getString("galleryTitle",""))
                    .putExtra(GalleryActivity.NESTED_FOLDER,state.getBoolean("nested",false));
        }catch(IllegalArgumentException invalid){return null;}
    }
}
