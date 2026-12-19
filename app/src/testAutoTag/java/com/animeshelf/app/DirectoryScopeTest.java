package com.animeshelf.app;

import com.animeshelf.app.imagesearch.ImageSearchVectorCache;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class DirectoryScopeTest {
    private AppDatabase db;
    private ImageSearchIndex index;
    @Before public void setup()throws Exception{
        new ActivitySmokeTest().setup();
        db=AppDatabase.get(RuntimeEnvironment.getApplication());
        index=new ImageSearchIndex(db);
    }

    @Test public void parentRootUnicodeLiteralAndCaseBoundariesMatchAcrossBothPaths(){
        var sql=db.getWritableDatabase();
        String key="图库/100%_ ' A";
        for(String path:List.of(key,key+"/孩子",key+"2",key+"-1","图库/100%_ ' a","图库/100XX ' A","")){
            sql.execSQL("INSERT INTO media(uri,name,volume,relative_path,folder_key) VALUES(?,'a.jpg','primary',?,?)",
                    new Object[]{"test://"+path,path,FolderUtils.normalize(path)});
        }
        sql.execSQL("INSERT INTO media(uri,name,volume,relative_path,folder_key) VALUES('card://a','a.jpg','sd',?,?)",new Object[]{key,key});
        var selected=new ArrayList<>(List.of("primary|"+key+"/孩子","primary|"+key,"primary|"+key));
        assertEquals(1,ImageScope.folders(ImageScope.stack(false,selected)).size());
        for(int i=0;i<2;i++){
            var q=ImageScope.stack(false,selected);
            assertFalse(ImageSearchVectorCache.isFullLibraryScope(q));
            assertEquals(2,index.coverage(q).total());
            assertEquals(6,index.coverage(ImageScope.stack(true,selected)).total());
            assertEquals(2,index.pending(q,0,index.ceiling()).size());
            for(int n=0;n<25;n++)selected.add("primary|Other/"+n);
        }
        selected.add("primary|");
        assertEquals(7,index.coverage(ImageScope.stack(false,selected)).total());
        assertThrows(IllegalArgumentException.class,()->ImageScope.stack(true,List.of()));
        assertThrows(IllegalArgumentException.class,()->ImageScope.stack(true,List.of("a|../x")));
        assertThrows(IllegalArgumentException.class,()->ImageScope.task(db,"{\"mode\":\"bad\",\"filter\":\"all\"}"));
        assertThrows(IllegalArgumentException.class,()->ImageScope.task(db,"{\"mode\":\"filter\",\"filter\":\"all\",\"stackScope\":\"\"}"));
    }

    @Test public void hundredThousandRowsAndThousandRootsReuseAllFeatures(){
        var sql=db.getWritableDatabase();
        sql.execSQL("WITH RECURSIVE ids(n) AS (SELECT 0 UNION ALL SELECT n+1 FROM ids WHERE n<99999) "
                +"INSERT INTO media(id,uri,name,volume,relative_path,folder_key)"
                +" SELECT n+1,'test://'||n,'a.jpg','primary','Art/'||(n%5000)||'/','Art/'||(n%5000) FROM ids");
        sql.execSQL("INSERT INTO image_search_features(media_id,version,uri,bytes,modified,width,height,summary,sscd)"
                +" SELECT id,"+ImageSearchIndex.VERSION+",uri,size,date_modified,width,height,X'00',zeroblob("
                +ImageSearchIndex.SSCD_DIMS+") FROM media");
        long revision=index.revisionNumber();
        var roots=new ArrayList<String>();
        for(int size:new int[]{10,50,100,1000}){
            for(int i=roots.size();i<size;i++)roots.add("primary|Art/"+i);
            for(boolean exclude:new boolean[]{false,true}){
                var q=ImageScope.stack(exclude,roots);
                int count=exclude?100000-size*20:size*20;
                var times=new long[3];
                var members=new long[3];
                for(int i=0;i<3;i++){
                    long start=System.nanoTime();
                    var predicate=index.countScope(q);
                    assertEquals(count,android.database.DatabaseUtils.longForQuery(sql,"SELECT COUNT(*) FROM media m WHERE "
                            +predicate.where,AutoTagStore.args(predicate)));
                    members[i]=(System.nanoTime()-start)/1000000;
                    start=System.nanoTime();
                    var coverage=index.coverage(q);
                    times[i]=(System.nanoTime()-start)/1000000;
                    assertEquals(count,coverage.total());
                    assertEquals(count,coverage.ready());
                }
                Arrays.sort(times);
                Arrays.sort(members);
                System.out.println("SCOPE_SQLITE count="+count+" folders="+size+" exclude="+exclude+" members_ms="
                        +Arrays.toString(members)+" coverage_ms="+Arrays.toString(times));
                assertTrue(index.pending(q,0,index.ceiling()).isEmpty());
            }
        }
        assertEquals(100000,index.coverage(new LibraryQuery()).ready());
        assertEquals(revision,index.revisionNumber());
        sql.execSQL("WITH RECURSIVE ids(n) AS (SELECT 1 UNION ALL SELECT n+1 FROM ids WHERE n<1000) "
                +"INSERT INTO media(uri,name,volume,folder_key,relative_path) SELECT 'new://'||n,'b.jpg','primary','Art/1','Art/1/' FROM ids");
        var scoped=index.coverage(ImageScope.stack(false,roots));
        assertEquals(1000,scoped.total()-scoped.ready());
    }
}
