package com.animeshelf.app;

import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.file.Files;
import java.util.List;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

/** The source is a throwaway app sandbox, with external URIs that must never be opened. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public final class HandoffScaleTest {
    @Test public void fullTablesSurviveStreamingAndReplayRefusesToOverwrite() throws Exception {
        int rows="true".equalsIgnoreCase(System.getenv("ANIMESHELF_SCALE_HANDOFF"))?100_000:1_000;
        var f=new LibraryHandoffTest();
        f.setup();
        var source=f.f.db.getWritableDatabase();
        long generation=System.nanoTime();
        populate(source,rows);
        long setupMs=ms(System.nanoTime()-generation);
        long journalBytes=new File(source.getPath()+"-wal").length();
        var old=f.f.c;
        var target=f.target;
        old.getSharedPreferences("display",0).edit().putString("performanceMode","browse").commit();
        old.getSharedPreferences("vault",0).edit().putString("password","unused-vault").commit();
        File pipe=File.createTempFile("handoff-scale-",".bin",old.getCacheDir());
        try {
            long start=System.nanoTime();
            try(var out=new FileOutputStream(pipe)) { HandoffStore.send(old,out); }
            long sent=System.nanoTime();
            long[] progress={0,0};
            try(var input=new FileInputStream(pipe)) {
                HandoffStore.prepare(target,input,old.getFilesDir(),n->{
                    if(n>=0) {
                        assertTrue(n>progress[0]);
                        progress[0]=n;
                    } else if(n==-1) progress[1]=System.nanoTime();
                });
            }
            long ready=System.nanoTime();
            assertTrue(progress[1]>=sent);
            assertTrue(progress[0]>=old.getDatabasePath(AppDatabase.DB_NAME).length());
            assertTrue(HandoffStore.pending(target));
            assertFalse(target.getDatabasePath(AppDatabase.DB_NAME).exists());
            String report=HandoffStore.finish(target);
            long installed=System.nanoTime();
            assertTrue(report,report.contains("媒体记录 "+rows+" 条"));
            assertFalse(HandoffStore.pending(target));
            assertTrue(target.getSharedPreferences("vault",0).getAll().isEmpty());
            assertEquals("browse",target.getSharedPreferences("display",0).getString("performanceMode",""));
            try(var input=new FileInputStream(pipe)){
                assertThrows(java.io.IOException.class,()->HandoffStore.prepare(target,input,old.getFilesDir(),n->{}));
            }
            try(var db=f.open(AppDatabase.DB_NAME)){
                assertEquals(rows,DatabaseUtils.queryNumEntries(db,"media"));
                assertEquals(rows*30L,DatabaseUtils.queryNumEntries(db,"media_tags"));
                assertEquals(rows/10,DatabaseUtils.queryNumEntries(db,"media_stacks"));
                assertEquals(rows/2,DatabaseUtils.queryNumEntries(db,"media_stack_items"));
                assertEquals(rows/10,DatabaseUtils.queryNumEntries(db,"image_search_features"));
                assertEquals(rows,DatabaseUtils.queryNumEntries(db,"media","tag_count=30"));
                db.execSQL("ATTACH DATABASE ? AS origin",new Object[]{source.getPath()});
                try {
                    for(String table:List.of("media","tags","media_tags","albums","album_items","media_stacks",
                            "media_stack_items","sidecar_jobs","image_search_features",AssistEngine.HARUKA.table,AssistEngine.PIXAI.table)){
                        assertEquals(table,query(db,"SELECT count(*) FROM origin."+table),query(db,"SELECT count(*) FROM main."+table));
                        // Primary keys are unique, so equal counts and empty set difference imply exact equality.
                        assertEquals(table,0,query(db,"SELECT EXISTS(SELECT * FROM main."+table+" EXCEPT SELECT * FROM origin."+table+")"));
                    }
                } finally {
                    db.execSQL("DETACH DATABASE origin");
                }
                try(var fk=db.rawQuery("PRAGMA foreign_key_check",null)){assertFalse(fk.moveToFirst());}
            }
            System.out.println("HANDOFF_SCALE rows="+rows+" generatedMs="+setupMs+" walBytes="+journalBytes+" payload="+progress[0]+" transfer="+pipe.length()
                    +" sendMs="+ms(sent-start)+" stageMs="+ms(progress[1]-sent)+" verifyMs="+ms(ready-progress[1])
                    +" installMs="+ms(installed-ready)+" compareMs="+ms(System.nanoTime()-installed));
        } finally { Files.deleteIfExists(pipe.toPath()); }
    }

    private static long ms(long nanos) {return nanos/1_000_000L;}
    private static long query(SQLiteDatabase db,String sql){return DatabaseUtils.longForQuery(db,sql,null);}

    private static void populate(SQLiteDatabase db,int count) {
        db.beginTransaction();
        try {
            db.execSQL("UPDATE library_settings SET value='1' WHERE [key]='sync_import'");
            db.execSQL("WITH RECURSIVE t(i) AS (VALUES(1) UNION ALL SELECT i+1 FROM t WHERE i<4096)"
                    +" INSERT INTO tags(id,name) SELECT i,'标签'||i FROM t");
            db.execSQL("INSERT INTO albums(id,name) VALUES(1,'收藏夹')");
            db.execSQL("WITH RECURSIVE t(i) AS (VALUES(1) UNION ALL SELECT i+1 FROM t WHERE i<"+count+")"
                    +" INSERT INTO media(id,uri,name,date_modified,folder_key,relative_path,size,width,height,mime,rating,favorite)"
                    +" SELECT i,'content://fixture/'||i,'插画-'||i||'.jpg',1700000000000+i,'Art','Art/',"
                    +" i,1920,1080,'image/jpeg',i%6,i%2 FROM t");
            db.execSQL("INSERT INTO album_items(album_id,media_id) SELECT 1,id FROM media WHERE id%3<>0");
            db.execSQL("UPDATE library_settings SET value='0' WHERE [key]='sync_import'");
            db.execSQL("INSERT INTO media_stacks(id,cover_media_id,created_at,updated_at)"
                    +" SELECT (id+5)/10,id,0,0 FROM media WHERE id%10=5");
            db.execSQL("INSERT INTO media_stack_items(media_id,stack_id,sort_order)"
                    +" SELECT id,1+(id-1)/10,(id-1)%5 FROM media WHERE id%10 BETWEEN 1 AND 5");
            db.execSQL("INSERT OR REPLACE INTO sidecar_jobs(media_id,status) SELECT id,'PENDING' FROM media WHERE id%5=0");
            for(var engine:AssistEngine.values()){
                db.execSQL("INSERT INTO "+engine.table+" SELECT id,?,uri,size,date_modified,width,height,NULL,zeroblob(128)"
                        +" FROM media WHERE id%2=0",new Object[]{engine.id});
            }
            db.execSQL("INSERT INTO image_search_features(media_id,version,uri,bytes,modified,width,height,dino_global,sscd)"
                    +" SELECT id,?,uri,size,date_modified,width,height,zeroblob(384),zeroblob(512) FROM media WHERE id%10=0",
                    new Object[]{ImageSearchIndex.VERSION});
            db.setTransactionSuccessful();
        } finally {db.endTransaction();}
        // Keep the synthetic generator's write set bounded. Each group touches a local pool
        // of 512 tags, with overlap between groups, instead of spilling every B-tree leaf
        // to the journal repeatedly. Each media row still has exactly 30 distinct links.
        for(int base=0;base<count;base+=1000){
            db.beginTransaction();
            try {
                db.execSQL("UPDATE library_settings SET value='1' WHERE [key]='sync_import'");
                db.execSQL("WITH RECURSIVE slots(k) AS (VALUES(1) UNION ALL SELECT k+1 FROM slots WHERE k<30)"
                        +" INSERT INTO media_tags(media_id,tag_id)"
                        +" SELECT id,1+(((id-1)/1000)*37+(id*37+k*131)%512)%4096 FROM media CROSS JOIN slots"
                        +" WHERE id>? AND id<=?",new Object[]{base,base+1000});
                db.execSQL("UPDATE library_settings SET value='0' WHERE [key]='sync_import'");
                db.setTransactionSuccessful();
            } finally {db.endTransaction();}
        }
    }
}
