package com.animeshelf.app;

import android.content.Context;
import android.content.SharedPreferences;

/** Sort overrides follow the collection, regardless of the toolbar's filename filter. */
final class MediaSort {
    final SharedPreferences prefs;
    private final String prefix;
    private boolean local;
    private final boolean stack,album,similar,trash,bookmarks;

    MediaSort(Context context,LibraryQuery scope){
        this(context.getSharedPreferences("display",0),scope,true);
    }

    private MediaSort(SharedPreferences prefs,LibraryQuery scope,boolean useLocal){
        this.prefs=prefs;
        stack=scope!=null&&"stack".equals(scope.mode);
        album=scope!=null&&"album".equals(scope.mode);
        similar=scope!=null&&"similarClusters".equals(scope.mode);
        trash=scope!=null&&"trash".equals(scope.filter);
        bookmarks=PictureBookmarks.page(scope);
        prefix=scope==null?null:stack?"mediaSort:stack:"+scope.id+":":"mediaSort:"+scopeKey(scope)+":";
        local=trash||bookmarks||useLocal&&prefix!=null&&prefs.getBoolean(prefix+"enabled",false);
    }

    record StackOrders(LibraryQuery shared,java.util.Map<Long,LibraryQuery> overrides) {
        LibraryQuery forStack(long id){return overrides.getOrDefault(id,shared);}
    }

    static StackOrders stackOrders(Context context,java.util.Collection<Long> ids){
        SharedPreferences prefs=context.getSharedPreferences("display",0);
        LibraryQuery shared=new LibraryQuery();
        shared.mode="stack";
        new MediaSort(prefs,shared,false).read(shared);
        java.util.Map<Long,LibraryQuery> overrides=new java.util.HashMap<>();
        for(long id:ids){
            if(!prefs.getBoolean("mediaSort:stack:"+id+":enabled",false))continue;
            LibraryQuery local=new LibraryQuery();
            local.mode="stack";
            local.id=id;
            new MediaSort(prefs,local,true).read(local);
            overrides.put(id,local);
        }
        return new StackOrders(shared,overrides);
    }

    private static String scopeKey(LibraryQuery source){
        LibraryQuery q=LibraryQuery.parse(source.json());
        q.filename="";
        q.text="";
        if(("smart".equals(q.mode)&&q.id>0)||"globalSearch".equals(q.mode))q.rule="";
        return (q.nestedFolderView?"nested:":"")+CustomOrder.scope(q);
    }

    boolean local(){return local;}
    String key(String name){return local?prefix+name:shared(name);}
    private String shared(String name){return stack?"stackSort:"+name:similar?"similarSort:"+name:name;}
    String string(String name,String fallback){return prefs.getString(key(name),fallback);}
    int number(String name,int fallback){return prefs.getInt(key(name),fallback);}
    boolean bool(String name,boolean fallback){return prefs.getBoolean(key(name),fallback);}

    String sort(){
        String sort=DisplayOptions.normalizedSort(string("sort",bookmarks?PictureBookmarks.ORDER:trash?"trashed":stack?"stack":"modified"));
        if(!bookmarks&&PictureBookmarks.ORDER.equals(sort))return "modified";
        if(!trash&&"trashed".equals(sort))return "modified";
        if(similar&&!java.util.Set.of("modified","name","rating","size","path").contains(sort))return "modified";
        return "manual".equals(sort)&&!album?"modified":sort;
    }

    void setLocal(boolean enabled){
        if(trash||bookmarks||prefix==null||local==enabled)return;
        SharedPreferences.Editor edit=prefs.edit();
        String[] strings={"sort","dateGrouping","dateGroupUnit"};
        String[] defaults={stack?"stack":"modified","day","day"};
        if(enabled){
            edit.putBoolean(prefix+"enabled",true);
            for(int i=0;i<strings.length;i++)edit.putString(prefix+strings[i],prefs.getString(shared(strings[i]),defaults[i]));
            edit.putInt(prefix+"namePrefixChars",prefs.getInt(shared("namePrefixChars"),1));
            if(prefs.contains(shared("sortAscending")))edit.putBoolean(prefix+"sortAscending",prefs.getBoolean(shared("sortAscending"),false));
            else edit.remove(prefix+"sortAscending");
        }else{
            edit.remove(prefix+"enabled").remove(prefix+"namePrefixChars").remove(prefix+"sortAscending")
                    .remove(prefix+"showMediaGroupHeaders");
            for(String name:strings)edit.remove(prefix+name);
        }
        edit.apply();
        local=enabled;
    }

    void read(LibraryQuery q){
        q.namePrefixChars=MediaSections.prefixChars(number("namePrefixChars",1));
        boolean headers=trash||bookmarks?bool("showMediaGroupHeaders",true):DisplayOptions.showGroupHeaders(prefs)||local&&bool("showMediaGroupHeaders",false);
        q.grouping=headers?string("dateGrouping","day"):"none";
        q.sort=sort();
        if("stack".equals(q.sort)||PictureBookmarks.ORDER.equals(q.sort))q.grouping="none";
        q.ascending=prefs.contains(key("sortAscending"))?bool("sortAscending",false):null;
    }
}
