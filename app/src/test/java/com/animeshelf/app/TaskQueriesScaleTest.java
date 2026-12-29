package com.animeshelf.app;

import android.database.sqlite.SQLiteDatabase;
import com.animeshelf.app.hidden.HiddenRules;
import com.animeshelf.app.hidden.HiddenSql;
import java.util.*;
import java.util.function.Supplier;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

/** Reproducible query probes on synthetic rows. No absolute timing assertions. */
@RunWith(RobolectricTestRunner.class) @Config(sdk=34)
public class TaskQueriesScaleTest {
    private final LibraryDatabaseTest f=new LibraryDatabaseTest();
    private SQLiteDatabase sql;
    private List<Long> list(String statement){
        List<Long> result=new ArrayList<>();
        try(var c=sql.rawQuery(statement,null)){
            while(c.moveToNext())result.add(c.getLong(0));
        }
        return result;
    }
    static <T> void compare(String name,Supplier<T> prior,Supplier<T> changed){
        List<Supplier<T>> actions=List.of(prior,changed);
        long[][] us=new long[2][6];
        for(int i=0;i<6;i++){
            T first=null;
            for(int n=0;n<2;n++){
                int a=(i+n)&1;
                long start=System.nanoTime();
                T result=actions.get(a).get();
                us[a][i]=(System.nanoTime()-start)/1000;
                if(n==0)first=result;else assertEquals(first,result);
            }
        }
        System.out.println(name+" us "+Arrays.deepToString(us));
    }

    @Test public void directoryAndTaskQueriesHaveTheSameScope()throws Exception{
        f.setup();
        try{
            sql=f.db.getWritableDatabase();
            sql.beginTransactionNonExclusive();
            try{
                sql.execSQL("UPDATE library_settings SET value='1' WHERE key='sync_import'");
                sql.execSQL("WITH RECURSIVE seq(n) AS (SELECT 1 UNION ALL SELECT n+1 FROM seq WHERE n<100000),"
                        +" f AS (SELECT n,CASE WHEN n<=200 THEN 'Art' WHEN n<=400 THEN 'Art/Sub' ELSE 'Art'||((n-1)/200) END d FROM seq)"
                        +" INSERT INTO media(id,uri,path,volume,relative_path,folder_key,name,mime,is_video)"
                        +" SELECT n,'file:///root/'||n,'/root/'||n,'primary',d||'/',d,n||'.jpg','image/jpeg',n%8=0 FROM f");
                sql.execSQL("INSERT INTO tags(id,name) VALUES(1,' R-18 ')");
                sql.execSQL("WITH RECURSIVE s(i) AS (SELECT 2 UNION ALL SELECT i+1 FROM s WHERE i<101)"
                        +" INSERT INTO tags(id,name) SELECT i,'T'||i FROM s");
                sql.execSQL("WITH RECURSIVE s(i) AS(SELECT 0 UNION ALL SELECT i+1 FROM s WHERE i<9)"
                        +" INSERT INTO media_tags(media_id,tag_id) SELECT m.id,1+(m.id*7+i)%101"
                        +" FROM media m CROSS JOIN s WHERE m.id<=50000");
                sql.execSQL("UPDATE library_settings SET value='0' WHERE key='sync_import'");
                sql.execSQL("INSERT INTO file_journal(media_id,operation,status,payload) SELECT id,'COPY','COMPLETE',"
                        +" '{\"copyTask\":\"'||CASE WHEN id<=98 THEN 'target' ELSE 'other' END||'\"}' FROM media WHERE id<=50000");
                sql.setTransactionSuccessful();
            }finally{sql.endTransaction();}
            sql.beginTransactionNonExclusive();
            try{
            for(boolean recursive:new boolean[]{false,true}){
                FolderRules.put(f.context,sql,"primary","Art",recursive?"exclude":"exclude_direct");
                int changed=f.scalar("SELECT changes()");
                List<Long> actual=list("SELECT id FROM media WHERE excluded=1 ORDER BY id");
                assertEquals(recursive?400:200,actual.size());
                assertEquals(actual.size(),changed);
                FolderRules.refresh(f.context,sql,null);
                assertEquals(actual,list("SELECT id FROM media WHERE excluded=1 ORDER BY id"));
                assertEquals(0,f.scalar("SELECT changes()"));
                FolderRules.remove(f.context,sql,f.scalar("SELECT id FROM folder_rules WHERE path='Art'"));
            }
            }finally{sql.endTransaction();}
            sql.execSQL("UPDATE media SET hidden=1 WHERE id IN(1,240,241,10000)");
            sql.execSQL("UPDATE media SET deleted=1 WHERE id=43");
            sql.execSQL("UPDATE media SET offline=1 WHERE id=14");
            compare("rating",()->list("SELECT m.id,m.is_video FROM media m WHERE m.deleted=0 AND m.excluded=0 AND m.offline=0"
                    +" AND m.hidden=0 AND m.path<>''"+HiddenSql.notPending("m")
                    +" AND m.uri LIKE 'file:%' AND EXISTS(SELECT 1 FROM media_tags mt JOIN tags t ON t.id=mt.tag_id"
                    +" WHERE mt.media_id=m.id AND mt.confirmed=1 AND REPLACE(REPLACE(UPPER(TRIM(t.name)),'-',''),' ','')"
                    +" IN('R16','R18')) ORDER BY m.id"),()->HiddenRules.matches(f.db,1));
            List<Long> ids=list("SELECT id FROM media WHERE id<=10000 ORDER BY id");
            compare("copyHidden",()->{
                Set<Long> result=new HashSet<>();
                try(var read=sql.compileStatement("SELECT hidden FROM media WHERE id=?")){
                    for(long id:ids){read.bindLong(1,id);if(read.simpleQueryForLong()==1)result.add(id);}
                }
                return result;
            },()->FileTaskMedia.hidden(f.db,ids));
            String query="SELECT media_id FROM file_journal WHERE operation='COPY' AND status='COMPLETE' AND ";
            String task="payload LIKE '%\"copyTask\":\"target\"%' ORDER BY media_id";
            compare("copyHistory",()->list(query+task),
                    ()->list(query+"media_id IN("+android.text.TextUtils.join(",",ids.subList(0,100))+") AND "+task));
        }finally{f.close();}
    }
}
