package com.animeshelf.app;

import org.junit.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.*;

public class StackSelectionTest {
    @Test public void expandedRepresentativeAndMembersCountAsIndependentPhotos() {
        StackSelection selection = new StackSelection();
        selection.use(Map.of(10L,new StackSelection.Card(5,20),30L,new StackSelection.Card(8,4)));
        selection.add(10L);
        assertEquals(1,selection.stacks());
        assertEquals(20,selection.expandedSize());
        selection.setExpandedStacks(Set.of(5L));
        selection.addAll(List.of(11L,12L));
        assertEquals(0,selection.stacks());
        assertEquals(3,selection.expandedSize());
        selection.add(30L);
        assertEquals(1,selection.stacks());
        assertEquals(7,selection.expandedSize());
        assertEquals(List.of(8L),((StackSelection.Targets)selection.snapshot(List.copyOf(selection))).stacks);
        selection.removeAll(List.of(11L,12L));
        selection.setExpandedStacks(Set.of());
        assertEquals(2,selection.stacks());
        assertEquals(24,selection.expandedSize());
    }

    @Test public void separateInlineGroupsUseTheCompleteDisplayOrder() {
        List<Long> representatives=List.of(1L,10L,20L,30L,40L);
        PagedGrid.IdOrder base=new PagedGrid.IdOrder(){
            @Override public int position(long id){return representatives.indexOf(id);}
            @Override public long idAt(int index){return representatives.get(index);}
            @Override public int size(){return representatives.size();}
        };
        List<Models.MediaItem> large=new java.util.ArrayList<>();
        for(long id=100;id<120;id++)large.add(media(id));
        InlineStackOrder order=new InlineStackOrder(base,Map.of(5L,large,8L,List.of(media(31),media(30),media(32))),
                Map.of(5L,10L,8L,30L));
        assertEquals(27,order.size());
        assertEquals(10L,order.representative(119));
        assertEquals(30L,order.representative(31));
        assertEquals(119L,order.idAt(21));
        assertEquals(20L,order.idAt(22));
        assertEquals(31L,order.idAt(23));
        assertEquals(30L,order.idAt(24));
        for(int i=0;i<order.size();i++)assertEquals(i,order.position(order.idAt(i)));
        PagedGrid.IndexedRange drag=new PagedGrid.IndexedRange(order,21,Set.of(),true);
        Set<Long> ids=new java.util.HashSet<>();
        assertTrue(drag.move(ids,31L));
        assertEquals(Set.of(119L,20L,31L),ids);
        assertTrue(drag.move(ids,30L));
        assertEquals(Set.of(119L,20L,31L,30L),ids);
    }

    private static Models.MediaItem media(long id){
        Models.MediaItem item=new Models.MediaItem();
        item.id=id;
        return item;
    }
}
