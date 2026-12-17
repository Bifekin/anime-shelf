package com.animeshelf.app;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.util.*;

/** Keep the exact media version for each applied batch. Tags still own the relation via the existing FK. */
enum ModelUndo {
    RECOMMENDATION("assist"), EXAMPLE("autotag");

    private final String prefix;
    ModelUndo(String prefix){this.prefix=prefix;}

    void install(SQLiteDatabase db){
        db.execSQL("CREATE TABLE IF NOT EXISTS "+prefix+"_batch_media("
                +"batch_id INTEGER NOT NULL REFERENCES "+prefix+"_batch(id) ON DELETE CASCADE,"
                +"media_id INTEGER NOT NULL REFERENCES media(id) ON DELETE CASCADE,"
                +"uri TEXT,bytes INTEGER,modified INTEGER,width INTEGER,height INTEGER,digest TEXT,"
                +"PRIMARY KEY(batch_id,media_id))");
        db.execSQL("CREATE INDEX IF NOT EXISTS "+prefix+"_batch_media_id ON "+prefix+"_batch_media(media_id)");
        db.execSQL("CREATE TRIGGER IF NOT EXISTS "+prefix+"_reconfirmed AFTER UPDATE OF source,confidence,confirmed "
                +"ON media_tags BEGIN DELETE FROM "+prefix+"_added WHERE media_id=NEW.media_id AND tag_id=NEW.tag_id; END");
    }

    void capture(SQLiteDatabase db,long batch){
        db.execSQL("INSERT INTO "+prefix+"_batch_media(batch_id,media_id,uri,bytes,modified,width,height,digest) "
                +"SELECT ?,m.id,m.uri,m.size,m.date_modified,m.width,m.height,m.hash FROM media m "
                +"WHERE m.id IN(SELECT media_id FROM "+prefix+"_added WHERE batch_id=?)",
                new Object[]{batch,batch});
    }

    // Used by the latest-batch lookup, confirmation preview and write-time recheck alike.
    String eligible(){
        return " FROM "+prefix+"_added a JOIN "+prefix+"_batch_media v ON v.batch_id=a.batch_id AND v.media_id=a.media_id"
                +" JOIN media m ON m.id=a.media_id JOIN tags t ON t.id=a.tag_id WHERE "+AutoTagStore.visible()
                +" AND m.uri IS v.uri AND m.size IS v.bytes AND m.date_modified IS v.modified"
                +" AND m.width IS v.width AND m.height IS v.height AND m.hash IS v.digest";
    }

    record Group(long tag,String name,List<Long> ids){}
    List<Group> groups(SQLiteDatabase db,long batch){
        if(batch==0)return List.of();
        List<Group> result=new ArrayList<>();
        try(Cursor rows=db.rawQuery("SELECT a.tag_id,t.name,a.media_id"+eligible()
                +" AND a.batch_id=? ORDER BY t.name COLLATE NOCASE,a.tag_id,a.media_id",new String[]{""+batch})){
            long prior=-1;
            String name=null;
            ArrayList<Long> ids=new ArrayList<>();
            while(rows.moveToNext()){
                long tag=rows.getLong(0);
                if(tag!=prior){
                    if(!ids.isEmpty())result.add(new Group(prior,name,List.copyOf(ids)));
                    ids.clear();
                    prior=tag;
                    name=rows.getString(1);
                }
                ids.add(rows.getLong(2));
            }
            if(!ids.isEmpty())result.add(new Group(prior,name,List.copyOf(ids)));
        }
        return List.copyOf(result);
    }
}
