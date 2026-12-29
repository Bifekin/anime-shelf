package com.animeshelf.app;

import java.util.List;
import java.util.Map;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class StackOrderConsistencyTest {
    private final StackRepositoryTest f=new StackRepositoryTest();
    private final LibraryQuery q=new LibraryQuery();

    private void check(List<Long> expected,long cover){
        new MediaSort(f.context,q).read(q);
        assertEquals(expected,q.ids(f.db));
        var ids=List.of(q.id);
        var expanded=f.stacks.expandedGroups(ids,new LibraryQuery()).get(q.id);
        assertEquals(expected,expanded.stream().map(m->m.id).toList());
        var strip=f.stacks.groups(ids,q).get(0);
        assertEquals(cover,strip.cover());
        assertEquals(expected,strip.images().stream().map(m->m.id).toList());
    }

    @Test public void ordinaryAppendKeepsManualOrderEvenWhenOnlyRepresentativeWasPicked()throws Exception{
        f.prepare();
        var ids=new java.util.ArrayList<Long>();
        for(int i=0;i<6;i++)ids.add(f.image("entry"+i+".jpg","Append/",10+i,80,80,20).id);
        long a=ids.get(0),b=ids.get(1),c=ids.get(2),d=ids.get(3),e=ids.get(4),g=ids.get(5);
        q.mode="stack";
        q.id=f.stacks.group(List.of(a,b,c,d),null);
        f.stacks.covers(Map.of(q.id,b),null);
        var sort=new MediaSort(f.context,q);
        sort.setLocal(true);
        sort.prefs.edit().putString(sort.key("sort"),"custom").apply();
        CustomOrder.save(f.db,q,List.of(d,c,b,a));
        var chosen=List.of(b,e);
        var confirmation=f.stacks.previewMerge(chosen,null);
        var sql=f.db.getWritableDatabase();
        assertEquals(q.id,f.stacks.groupConfirmed(chosen,null,confirmation));
        check(List.of(d,c,b,a,e),b);
        assertThrows(java.io.IOException.class,()->f.stacks.groupConfirmed(chosen,null,confirmation));
        assertEquals(q.id,f.stacks.group(chosen,null));
        check(List.of(d,c,b,a,e),b);
        sql.execSQL("CREATE TEMP TRIGGER stop_append AFTER INSERT ON media_stack_items BEGIN SELECT RAISE(ABORT,'stop'); END");
        try{
            assertThrows(android.database.SQLException.class,()->f.stacks.group(List.of(b,g),null));
        }finally{sql.execSQL("DROP TRIGGER stop_append");}
        check(List.of(d,c,b,a,e),b);
        assertEquals(0,f.db.getMedia(g).stackId);
    }

    @Test public void oneHundredMembersAreNotRewrittenWhenOneIsAdded()throws Exception{
        f.prepare();
        var ids=new java.util.ArrayList<Long>();
        for(int i=0;i<101;i++)ids.add(f.image(i+".jpg","Cost/",10+i,80,80,20).id);
        long stack=f.stacks.group(ids.subList(0,100),null);
        var sql=f.db.getWritableDatabase();
        sql.beginTransactionNonExclusive();
        try{
            long before=android.database.DatabaseUtils.longForQuery(sql,"SELECT total_changes()",null);
            assertEquals(stack,f.stacks.group(ids,null));
            long writes=android.database.DatabaseUtils.longForQuery(sql,"SELECT total_changes()",null)-before;
            assertEquals(101,StackRepository.memberCount(sql,stack));
            assertTrue("writes="+writes,writes>0&&writes<16);
            System.out.println("append rows=100 incoming=1 changes="+writes);
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
    }

    @Test public void reverseCreationCoverAndLocalCustomOrder() throws Exception {
        f.prepare();
        long a=f.image("a.jpg","Order/",10,8,8,10).id;
        long b=f.image("b.jpg","Order/",20,8,8,10).id;
        long c=f.image("c.jpg","Order/",30,8,8,10).id;
        long d=f.image("d.jpg","Order/",40,8,8,10).id;
        q.mode="stack";
        q.id=f.stacks.group(List.of(d,c,b,a),null);
        f.stacks.covers(Map.of(q.id,a),null);
        check(List.of(a,b,c,d),a);
        f.stacks.covers(Map.of(q.id,c),null);
        check(List.of(c,a,b,d),c);
        f.stacks.covers(Map.of(q.id,a),null);
        var sort=new MediaSort(f.context,q);
        sort.setLocal(true);
        sort.prefs.edit().putString(sort.key("sort"),"custom").apply();
        var order=List.of(c,a,d,b);
        CustomOrder.save(f.db,q,order);
        check(order,a);
        f.stacks.covers(Map.of(q.id,b),null);
        check(order,b);
    }
}
