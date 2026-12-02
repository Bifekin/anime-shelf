package com.animeshelf.app;
import android.database.Cursor;
import android.content.*;
import java.text.Collator;
import java.util.*;
import java.util.function.*;

public final class CategoryOrder {
    static <T> Comparator<T> comparator(Context a,String category,Function<T,String> name,ToIntFunction<T> count){
        SharedPreferences p=a.getSharedPreferences("display",0);boolean number="count".equals(p.getString(category+"Sort","name")),asc=p.getBoolean(category+"Ascending",true);Collator collator=Collator.getInstance(Locale.CHINA);
        return (x,y)->{int c=number?Integer.compare(count.applyAsInt(x),count.applyAsInt(y)):0;if(c==0)c=collator.compare(name.apply(x),name.apply(y));return asc?c:-c;};
    }
    static Comparator<Models.FolderNode> folderComparator(Context a,boolean nested){
        return pinnedFolders(AppDatabase.get(a)).thenComparing(folderBaseComparator(a,nested));
    }
    private static Comparator<Models.FolderNode> pinnedFolders(AppDatabase db){
        Set<String> pins=new HashSet<>();
        try(Cursor q=db.getReadableDatabase().rawQuery("SELECT key FROM library_settings WHERE key LIKE 'folderPin:%'",null)){
            while(q.moveToNext())pins.add(q.getString(0).substring(10));
        }
        return Comparator.comparing(folder->!pins.contains(folder.path));
    }
    static Comparator<Models.FolderNode> folderBaseComparator(Context a,boolean nested){
        SharedPreferences p=a.getSharedPreferences("display",0);if(!"modified".equals(p.getString("folderSort","name")))return comparator(a,"folder",x->x.name,x->nested?x.totalCount:x.directCount);
        boolean asc=p.getBoolean("folderAscending",true);Comparator<Models.FolderNode> names=comparator(a,"folder",x->x.name,x->0);return (x,y)->{int c=Long.compare(x.directModified,y.directModified);return c==0?names.compare(x,y):asc?c:-c;};
    }
    public static void folders(Context a,List<Models.FolderNode> rows){
        if(!rows.isEmpty())sortFolderTree(rows,folderComparator(a,true));
    }
    private static void sortFolderTree(List<Models.FolderNode> rows,Comparator<Models.FolderNode> comparator){
        if(rows.size()>1)rows.sort(comparator);
        for(Models.FolderNode row:rows)sortFolderTree(row.children,comparator);
    }
    public static void flatFolders(Context a,List<Models.FolderNode> rows){
        SharedPreferences prefs=a.getSharedPreferences("display",0);
        if(!"custom".equals(prefs.getString("folderSort","name"))){rows.sort(folderComparator(a,false));return;}
        AppDatabase db=AppDatabase.get(a);
        rows.sort(pinnedFolders(db).thenComparing(CategoryOrderEditor.ranked(db,CategoryOrderEditor.FOLDER_ORDER,
                folder->folder.path,prefs.getBoolean("folderAscending",true)))
                .thenComparing(Comparator.comparingLong((Models.FolderNode folder)->folder.directModified).reversed())
                .thenComparing(folder->folder.path));
    }
    static void storageRoots(Context context,AppDatabase db,List<Models.FolderNode> roots){
        if(roots.size()<2)return;
        LibraryQuery media=new LibraryQuery();
        DisplayOptions.apply(context,media);
        SmartRule.Sql filter=media.where(db);
        Set<String> remaining=new HashSet<>();
        for(Models.FolderNode root:roots)remaining.add(root.path);
        Map<String,Integer> rank=new HashMap<>();
        // Root media share a synthetic folder key with uncategorized media, so use the stored relative path.
        try(Cursor rows=db.getReadableDatabase().rawQuery(
                "SELECT m.volume FROM "+media.from()+" WHERE "+filter.where+" AND COALESCE(m.relative_path,'')='' ORDER BY "+media.order(),
                filter.args.toArray(new String[0]))){
            while(!remaining.isEmpty()&&rows.moveToNext()){
                String root=rows.getString(0)+"|";
                if(remaining.remove(root))rank.put(root,rank.size());
            }
        }
        roots.sort(pinnedFolders(db)
                .thenComparingInt(root->rank.getOrDefault(root.path,Integer.MAX_VALUE))
                .thenComparing(root->root.name,String.CASE_INSENSITIVE_ORDER));
    }
    public static void albums(Context a,List<Models.Album> rows){
        Comparator<Models.Album> names=comparator(a,"album",x->x.name,x->x.count);
        SharedPreferences p=a.getSharedPreferences("display",0);
        String sort=p.getString("albumSort","name");
        boolean created="created".equals(sort)||"modified".equals(sort),asc=p.getBoolean("albumAscending",true);
        rows.sort((x,y)->{
            if(x.sortOrder<0||y.sortOrder<0){int order=Long.compare(x.sortOrder,y.sortOrder);if(order!=0)return order;}
            if(created){int order=Long.compare(x.createdAt,y.createdAt);if(order!=0)return asc?order:-order;}
            return names.compare(x,y);
        });
    }
}
