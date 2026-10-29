package com.animeshelf.app;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import java.util.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class LargeLibraryTest {
    @Test public void oneHundredThousandRecordIndexAndQueryBenchmark()throws Exception{
        Context c=RuntimeEnvironment.getApplication();java.lang.reflect.Field singleton=AppDatabase.class.getDeclaredField("INSTANCE");singleton.setAccessible(true);
        AppDatabase old=(AppDatabase)singleton.get(null);if(old!=null)old.close();singleton.set(null,null);c.deleteDatabase("anime_shelf.db");
        AppDatabase db=AppDatabase.get(c);SQLiteDatabase sql=db.getWritableDatabase();
        SQLiteStatement insert=sql.compileStatement("INSERT INTO media(uri,name,folder_key,relative_path,volume,date_added,width,height,size,rating,sort_name,extension,sidecar_key) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)");
        sql.beginTransaction();
        try{
            for(int i=0;i<100000;i++){
                String name="image"+i+".png",folder="Pictures/Set"+(i%100);
                insert.bindString(1,"content://benchmark/"+i);insert.bindString(2,name);insert.bindString(3,folder);insert.bindString(4,folder+"/");
                insert.bindString(5,"primary");insert.bindLong(6,i);insert.bindLong(7,1000);insert.bindLong(8,2000);insert.bindLong(9,100000+i);
                insert.bindLong(10,i%6);insert.bindString(11,NaturalNames.key(name));insert.bindString(12,"png");insert.bindString(13,LibrarySchema.key("primary",folder,name));insert.executeInsert();
            }sql.setTransactionSuccessful();
        }finally{sql.endTransaction();insert.close();}
        LibraryQuery all=new LibraryQuery();assertEquals(100000,all.count(db));assertEquals(100000,all.ids(db).size());
        List<Models.MediaItem> last=all.page(db,99960,240);assertEquals(40,last.size());assertEquals("image0.png",last.get(last.size()-1).name);
        assertEquals(100,db.getFolderTree().get(0).children.get(0).children.size());
        SmartRule r=new SmartRule();r.conditions.add(new SmartRule.Condition("rating","gte","4"));r.conditions.add(new SmartRule.Condition("width","gte","1000"));
        LibraryQuery smart=new LibraryQuery();smart.mode="smart";smart.rule=r.toJson();assertEquals(33332,smart.count(db));
        double[] simple=new double[15],complex=new double[15];
        for(int i=0;i<15;i++){
            long start=System.nanoTime();all.page(db,0,240);simple[i]=(System.nanoTime()-start)/1e6;
            start=System.nanoTime();smart.count(db);smart.page(db,0,240);complex[i]=(System.nanoTime()-start)/1e6;
        }
        Arrays.sort(simple);Arrays.sort(complex);
        System.out.println("DESKTOP_INDEX_BENCHMARK records=100000 simple_p95_ms="+simple[14]+" smart_count_and_page_p95_ms="+complex[14]);
        db.close();
    }
}
