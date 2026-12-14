package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.database.*;
import android.database.sqlite.*;
import java.util.*;

/** View-scoped order references never rename or touch image files. */
final class CustomOrder {
    static final int SAVE_BATCH_SIZE = 500;
    static final int LOAD_BATCH_SIZE = 240;

    static String scope(LibraryQuery source){LibraryQuery q=LibraryQuery.parse(source.json());q.categoryCover=true;q.nestedFolderView=false;q.foldStacks=false;q.sort="";q.grouping="";q.ascending=null;q.namePrefixChars=1;return q.json();}
    private static final ScopePattern STACK_SCOPE=scopePattern("stack");

    private record ScopePattern(String prefix,String suffix) {
        String forId(long id){return prefix+id+suffix;}
        String forColumn(String column){
            return "("+DatabaseUtils.sqlEscapeString(prefix)+"||"+column+"||"+DatabaseUtils.sqlEscapeString(suffix)+")";
        }
    }

    private static ScopePattern scopePattern(String mode){
        LibraryQuery target=new LibraryQuery();
        target.mode=mode;
        target.id=Long.MAX_VALUE;
        String canonical=scope(target),placeholder=Long.toString(target.id);
        int at=canonical.indexOf(placeholder);
        return new ScopePattern(canonical.substring(0,at),canonical.substring(at+placeholder.length()));
    }

    static String scopeForTagColumn(String column){return scopePattern("tag").forColumn(column);}
    static String stackScope(long id){return STACK_SCOPE.forId(id);}
    static String scopeForStackColumn(String column){return STACK_SCOPE.forColumn(column);}

    static Set<String> existingScopes(AppDatabase db,Collection<String> scopes){
        if(scopes.isEmpty())return Set.of();
        List<String> keys=new ArrayList<>(scopes);
        Set<String> found=new HashSet<>();
        for(int start=0;start<keys.size();start+=SAVE_BATCH_SIZE){
            List<String> batch=keys.subList(start,Math.min(keys.size(),start+SAVE_BATCH_SIZE));
            try(Cursor rows=db.getReadableDatabase().rawQuery("SELECT DISTINCT scope FROM custom_media_order"
                    +" WHERE scope IN ("+BulkMetadataEdit.marks(batch.size())+")",batch.toArray(new String[0]))){
                while(rows.moveToNext())found.add(rows.getString(0));
            }
        }
        return found;
    }
    static boolean exists(AppDatabase db,LibraryQuery q){try(Cursor c=db.getReadableDatabase().rawQuery("SELECT 1 FROM custom_media_order WHERE scope=? LIMIT 1",new String[]{scope(q)})){return c.moveToFirst();}}

    static Map<Long,Models.MediaItem> loadMediaByIds(AppDatabase db,List<Long> ids){
        Map<Long,Models.MediaItem> out=new HashMap<>();
        if(ids==null||ids.isEmpty())return out;
        int total=ids.size();
        for(int start=0;start<total;start+=LOAD_BATCH_SIZE){
            int end=Math.min(start+LOAD_BATCH_SIZE,total);
            int count=end-start;
            StringBuilder marks=new StringBuilder(count*2);
            String[] args=new String[count];
            for(int i=0;i<count;i++){
                if(i>0)marks.append(',');
                marks.append('?');
                args[i]=Long.toString(ids.get(start+i));
            }
            for(Models.MediaItem item:db.rawMedia("SELECT m.* FROM media m WHERE m.id IN("+marks+")",args)){
                out.put(item.id,item);
            }
        }
        return out;
    }

    static void save(AppDatabase db,LibraryQuery q,List<Long> ids){
        SQLiteDatabase sql=db.getWritableDatabase();
        String key=scope(q);
        List<Long> unique=ids==null||ids.isEmpty()?Collections.emptyList():new ArrayList<>(new LinkedHashSet<>(ids));
        sql.beginTransactionNonExclusive();
        try{
            sql.delete("custom_media_order","scope=?",new String[]{key});
            if(!unique.isEmpty()){
                try(SQLiteStatement st=sql.compileStatement("INSERT INTO custom_media_order(scope,media_id,position) SELECT ?,id,? FROM media WHERE id=? AND deleted=0")){
                    int total=unique.size();
                    for(int pos=0;pos<total;pos++){
                        st.bindString(1,key);
                        st.bindLong(2,pos);
                        st.bindLong(3,unique.get(pos));
                        st.executeInsert();
                    }
                }
            }
            if (!"stack".equals(q.mode)&&!"globalSearch".equals(q.mode)) LibrarySchema.bumpLibraryRevision(sql);
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
    }

    static void show(Activity a,LibraryQuery source,List<Long> ids,Runnable done){a.startActivityForResult(new Intent(a,CustomOrderActivity.class).putExtra("query",source.json()),93);}
}
