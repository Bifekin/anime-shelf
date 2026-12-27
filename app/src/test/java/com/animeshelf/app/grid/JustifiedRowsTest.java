package com.animeshelf.app.grid;

import static org.junit.Assert.*;

import com.animeshelf.app.Models;
import com.animeshelf.app.grid.MediaRecyclerAdapter.Entry;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.Test;

/** Pure layout invariants independent of animation timing and decoding. */
public class JustifiedRowsTest {
    private static Entry image(int id,int width,int height) {
        var item = new Models.MediaItem();
        item.id = id;
        item.width = width;
        item.height = height;
        return Entry.media(item,id-1);
    }

    private static List<Entry> window(int from,int count) {
        var data = new ArrayList<Entry>(count);
        for (int i=from;i<from+count;i++) {
            int width = switch (i%7) {
                case 0 -> 0;
                case 1 -> 200;
                case 2 -> 125;
                case 3 -> 1600;
                case 4 -> 10;
                default -> 65;
            };
            data.add(image(i+1,width,100));
        }
        return data;
    }

    private static void verify(JustifiedRows rows,List<Entry> items) {
        int offset=0,group=-1,previousHeight=0;
        for(int i=0;i<items.size();i++) {
            if(offset==0)group++;
            assertEquals(offset,rows.getSpanIndex(i,rows.width));
            assertEquals(group,rows.getSpanGroupIndex(i,rows.width));
            int span=rows.getSpanSize(i);
            assertTrue(span>0&&span<=rows.width);
            assertEquals(span,rows.itemWidth(i)+rows.endInset(i));
            assertTrue(rows.itemWidth(i)>0);
            assertEquals(items.get(i).isMedia(),rows.itemHeight(i)>0);
            if(!items.get(i).isMedia())assertEquals(rows.width,span);
            if(offset!=0)assertEquals(previousHeight,rows.itemHeight(i));
            previousHeight=rows.itemHeight(i);
            offset+=span;
            assertTrue(offset<=rows.width);
            if(offset==rows.width)offset=0;
            else assertEquals(rows.gap,rows.endInset(i));
        }
        assertEquals(0,offset);
    }

    @Test public void widthsUseOriginalAspectAndLastRowStaysNatural() {
        var rows = new JustifiedRows(452,2,150,44);
        var data=List.of(Entry.prefix(0,this),image(1,200,100),image(2,100,100),
                Entry.header("d","今天",1),image(3,0,0));
        rows.replace(List.of(),data);
        verify(rows,data);
        assertEquals(300,rows.itemWidth(1));
        assertEquals(150,rows.itemWidth(2));
        assertEquals(150,rows.itemHeight(2));
        assertEquals(150,rows.itemWidth(4));
        assertEquals(302,rows.endInset(4));
    }

    @Test public void appendReopensOnlyTailAndMatchesSinglePass() {
        var rows=new JustifiedRows(1080,6,444,132);
        var reference=new JustifiedRows(1080,6,444,132);
        var data=window(0,960);
        rows.replace(List.of(),data.subList(0,240));
        for(int i=240;i<960;i+=240) {
            int from=rows.start(i-1);
            var next=data.subList(0,i+240);
            assertEquals(from,rows.append(next));
            assertEquals(next.size()-from,rows.plannedItems());
            assertTrue(rows.plannedItems()<=272);
            reference.replace(List.of(),next);
            verify(rows,next);
            for(int j=0;j<next.size();j++) {
                assertEquals(reference.itemWidth(j),rows.itemWidth(j));
                assertEquals(reference.itemHeight(j),rows.itemHeight(j));
            }
            assertEquals(reference.estimate(2240),rows.estimate(2240));
        }
    }

    @Test public void movingWindowReusesRowsInBothDirections() {
        var rows=new JustifiedRows(393,2,148,44);
        var previous=window(0,960);
        rows.replace(List.of(),previous);
        for(int start:new int[]{239,483,241,0}) {
            var next=window(start,960);
            int oldPos=600-(int)previous.get(0).media.id+1;
            int width=rows.itemWidth(oldPos),height=rows.itemHeight(oldPos),x=rows.getSpanIndex(oldPos,393);
            int oldStart=(int)previous.get(0).media.id-1;
            var oldGeometry=new ArrayList<List<Integer>>();
            for(int p=0;p<previous.size();p++) {
                oldGeometry.add(List.of(rows.itemWidth(p),rows.itemHeight(p),rows.endInset(p)));
            }
            rows.replace(previous,next);
            assertTrue(rows.plannedItems()<280);
            verify(rows,next);
            for(int id=Math.max(start,oldStart);id<Math.min(start,oldStart)+960;id++) {
                int oldIndex=id-oldStart, newIndex=id-start;
                var geometry=List.of(rows.itemWidth(newIndex),rows.itemHeight(newIndex),rows.endInset(newIndex));
                assertEquals(!oldGeometry.get(oldIndex).equals(geometry),rows.changed(oldIndex,newIndex));
            }
            assertEquals(width,rows.itemWidth(600-start));
            assertEquals(height,rows.itemHeight(600-start));
            assertEquals(x,rows.getSpanIndex(600-start,393));
            previous=next;
        }
        var distant=window(99520,480);
        rows.replace(previous,distant);
        assertEquals(480,rows.plannedItems());
        verify(rows,distant);
    }

    @Test public void removingHeadersReopensShortRows() {
        var before=List.of(image(1,1,1),Entry.header("A","A",1),image(2,1,1),image(3,1,1));
        var next=List.of(before.get(0),before.get(2),before.get(3));
        var rows=new JustifiedRows(364,2,120,44);
        rows.replace(List.of(),before);
        rows.replace(before,next);
        verify(rows,next);
        assertEquals(0,rows.start(2));
        assertEquals(0,rows.endInset(2));
    }

    @Test public void everyLogicalRowHasPositiveSpansAndExactGaps() {
        var r=new Random(355);
        for(int width:new int[]{32,238,320,411,720,1080,2560}) {
            for(int target:new int[]{100,148,208,280}) {
                var rows=new JustifiedRows(width,r.nextInt(5),target,44);
                var data=new ArrayList<Entry>();
                for(int i=1;i<=960;i++) {
                    if(i%71==1)data.add(Entry.header("h"+i,"作品",70));
                    data.add(image(i,r.nextInt(8000),i%31==0?0:r.nextInt(8000)));
                }
                rows.replace(List.of(),data);
                verify(rows,data);
                assertTrue(rows.widestRow()<=32);
            }
        }
    }
}
