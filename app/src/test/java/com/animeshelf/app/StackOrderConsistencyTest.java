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
