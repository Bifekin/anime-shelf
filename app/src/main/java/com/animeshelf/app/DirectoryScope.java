package com.animeshelf.app;

import android.database.sqlite.SQLiteDatabase;
import java.util.List;
import java.util.StringJoiner;
import java.util.UUID;

/** Small selections use index ranges. Large selections probe a sorted set of disjoint roots. */
final class DirectoryScope {
    private DirectoryScope(){}
    static void install(SQLiteDatabase db){
        // WAL readers may use different connections, so a connection-local TEMP table is unsuitable.
        db.execSQL("CREATE TABLE IF NOT EXISTS scope_roots(token TEXT,volume TEXT COLLATE NOCASE,"
                +"prefix TEXT,PRIMARY KEY(token,volume,prefix)) WITHOUT ROWID");
        db.execSQL("CREATE TABLE IF NOT EXISTS scope_definitions(id INTEGER PRIMARY KEY,token TEXT UNIQUE,definition TEXT)");
    }

    static String sql(AppDatabase db,String encoded,ImageScope.Definition scope,List<String> args){
        return condition(db==null?null:db.getWritableDatabase(),encoded,scope,args);
    }

    /** For one-shot counts, walk each selected subtree once through the covering index.
     * Paged extraction instead probes the sorted roots to avoid recreating an ID set per page. */
    static String countCondition(SQLiteDatabase db,String encoded,List<String> args){
        ImageScope.Definition scope=ImageScope.definition(encoded);
        String roots,guard="";
        if(scope.folders().size()<=12){
            var rows=new StringJoiner(",","VALUES ","");
            for(String key:scope.folders()){
                int split=key.indexOf('|');
                String path=key.substring(split+1);
                args.add(key.substring(0,split));
                args.add(path.isEmpty()?"":path+"/");
                rows.add("(?,?)");
            }
            roots=rows.toString();
        }else{
            String token=materialize(db,encoded,scope.folders());
            args.add(token);
            args.add(token);
            guard="EXISTS(SELECT 1 FROM scope_definitions WHERE token=?) AND ";
            roots="SELECT volume,prefix FROM scope_roots WHERE token=?";
        }
        String from=" FROM roots r CROSS JOIN media d INDEXED BY idx_media_folder_lookup"
                +" WHERE d.volume=r.volume COLLATE NOCASE";
        String base="substr(r.prefix,1,length(r.prefix)-1)";
        return guard+"m.id "+(scope.exclude()?"NOT ":"")+"IN (WITH roots(volume,prefix) AS ("+roots+")"
                +" SELECT d.id"+from+" AND r.prefix=''"
                +" UNION ALL SELECT d.id"+from+" AND r.prefix<>'' AND d.folder_key="+base
                +" AND (d.folder_key<>'未分类' OR COALESCE(d.relative_path,'')<>'')"
                +" UNION ALL SELECT d.id"+from+" AND r.prefix<>'' AND d.folder_key>=r.prefix"
                +" AND d.folder_key<("+base+"||'0'))";
    }

    static String condition(SQLiteDatabase db,String encoded,ImageScope.Definition scope,List<String> args){
        if(scope.folders().size()>12){
            if(db==null)throw new IllegalArgumentException("目录选择需要当前图库");
            String token=materialize(db,encoded,scope.folders());
            args.add(token);
            args.add(token);
            // The largest prefix <= the row is the only possible ancestor after normalization.
            String path="(CASE WHEN COALESCE(m.relative_path,'')='' AND m.folder_key='未分类' THEN '' "
                    +"ELSE COALESCE(m.folder_key,'')||'/' END)";
            String hit="COALESCE((SELECT substr("+path+",1,length(r.prefix))=r.prefix FROM scope_roots r"
                    +" WHERE r.token=? AND r.volume=m.volume AND r.prefix<="+path+" ORDER BY r.prefix DESC LIMIT 1),0)";
            return "(EXISTS(SELECT 1 FROM scope_definitions WHERE token=?) AND "+hit+(scope.exclude()?"=0)":"=1)");
        }
        StringJoiner clauses=new StringJoiner(" OR ",scope.exclude()?"NOT (":"(",")");
        for(String key:scope.folders()){
            int split=key.indexOf('|');
            String path=key.substring(split+1);
            args.add(key.substring(0,split));
            if(path.isEmpty())clauses.add("m.volume=? COLLATE NOCASE");
            else{
                clauses.add("(m.volume=? COLLATE NOCASE AND m.folder_key>=? AND m.folder_key<? "
                        +"AND (m.folder_key=? OR m.folder_key>=?)"
                        +("未分类".equals(path)?" AND COALESCE(m.relative_path,'')<>''":"")+")");
                args.add(path);
                args.add(path+"0");
                args.add(path);
                args.add(path+"/");
            }
        }
        return clauses.toString();
    }

    private static String existing(SQLiteDatabase sql,String encoded){
        try(var c=sql.rawQuery("SELECT token FROM scope_definitions WHERE definition=?",new String[]{encoded})){
            return c.moveToFirst()?c.getString(0):null;
        }
    }
    private static String materialize(SQLiteDatabase sql,String encoded,List<String> paths){
        String saved=existing(sql,encoded);
        if(saved!=null)return saved;
        sql.beginTransactionNonExclusive();
        try{
            saved=existing(sql,encoded);
            if(saved==null){
                saved=UUID.randomUUID().toString();
                sql.execSQL("INSERT INTO scope_definitions(token,definition) VALUES(?,?)",new Object[]{saved,encoded});
                try(var insert=sql.compileStatement("INSERT INTO scope_roots VALUES(?,?,?)")){
                    insert.bindString(1,saved);
                    for(String key:paths){
                        int split=key.indexOf('|');
                        insert.bindString(2,key.substring(0,split));
                        insert.bindString(3,split==key.length()-1?"":key.substring(split+1)+"/");
                        insert.execute();
                    }
                }
                sql.execSQL("DELETE FROM scope_definitions WHERE id NOT IN (SELECT id FROM scope_definitions ORDER BY id DESC LIMIT 8)");
                sql.execSQL("DELETE FROM scope_roots WHERE token NOT IN (SELECT token FROM scope_definitions)");
            }
            sql.setTransactionSuccessful();
            return saved;
        }finally{sql.endTransaction();}
    }
}
