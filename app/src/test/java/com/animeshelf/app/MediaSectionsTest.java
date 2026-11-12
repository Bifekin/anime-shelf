package com.animeshelf.app;
import org.junit.Test;
import java.util.*;
import java.time.*;
import static org.junit.Assert.*;

public class MediaSectionsTest {
    static Models.MediaItem media(long id,String name,String date){Models.MediaItem m=new Models.MediaItem();m.id=id;m.name=name;m.dateAdded=Instant.parse(date).toEpochMilli();m.dateModified=m.dateAdded;return m;}
    @Test public void fullWidthHeadingsDoNotFillBlankCellsWithTheNextDate(){
        List<Models.MediaItem> items=Arrays.asList(media(1,"a","2026-10-26T10:00:00Z"),media(2,"b","2026-10-26T09:00:00Z"),media(3,"c","2026-10-25T10:00:00Z"));
        List<MediaSections.Row> rows=MediaSections.rows(items,3,"day","date",1,Collections.singletonMap("2026-10-26",250),TimeZone.getTimeZone("UTC"));assertEquals(4,rows.size());assertTrue(rows.get(0).header);assertEquals(250,rows.get(0).count);assertEquals(2,rows.get(1).end);assertTrue(rows.get(2).header);assertEquals(2,rows.get(3).start);
        List<Long> ids=Arrays.asList(1L,2L,3L);assertEquals(new LinkedHashSet<>(ids),new RangeSelection(ids,Collections.emptySet(),0,true).at(2));
    }
    @Test public void daysAndMonthsUseTheUsersTimezoneAndUnknownDatesStayExplicit(){
        List<Models.MediaItem> items=Arrays.asList(media(1,"a","2026-10-01T00:00:00Z"),media(2,"b","2026-09-30T20:00:00Z"),new Models.MediaItem());
        List<MediaSections.Row> rows=MediaSections.rows(items,2,"day","date",1,Collections.emptyMap(),TimeZone.getTimeZone("Asia/Shanghai"));assertEquals("2026/10/01",rows.get(0).label);assertEquals(2,rows.get(0).count);assertEquals("日期未知",rows.get(2).label);
        rows=MediaSections.rows(items,2,"month","date",1,Collections.emptyMap(),TimeZone.getTimeZone("UTC"));assertEquals("2026/10",rows.get(0).label);assertEquals("2026/09",rows.get(2).label);
    }
    @Test public void namesRatingsAndDisabledGroupingPreserveEveryMediaIndex(){
        Models.MediaItem a=media(1,"IMG_02.jpg","2026-10-26T10:00:00Z"),b=media(2,"img_10.jpg","2026-10-25T10:00:00Z"),c=media(3,"mmexport.png","2026-10-24T10:00:00Z");a.rating=5;b.rating=4;c.rating=0;
        List<Models.MediaItem> items=Arrays.asList(a,b,c);List<MediaSections.Row> rows=MediaSections.rows(items,2,"day","name",1,Collections.emptyMap(),TimeZone.getTimeZone("UTC"));assertEquals("I",rows.get(0).label);assertEquals(2,rows.get(0).count);assertEquals("M",rows.get(2).label);assertEquals("img_",MediaSections.prefix(a.name,4));assertEquals("😀",MediaSections.prefix("😀photo",1));
        rows=MediaSections.rows(items,3,"day","rating",1,Collections.emptyMap(),TimeZone.getTimeZone("UTC"));assertEquals("5 星",rows.get(0).label);assertEquals("4 星",rows.get(2).label);assertEquals("未评分",rows.get(4).label);
        rows=MediaSections.rows(items,2,"none","date",1,Collections.emptyMap(),TimeZone.getTimeZone("UTC"));assertEquals(2,rows.size());assertFalse(rows.get(0).header);assertEquals(3,rows.get(1).end);
    }
    @Test public void weeksBeginOnMondayAcrossYearBoundaries(){
        List<Models.MediaItem> items=Arrays.asList(media(1,"sun","2027-01-03T12:00:00Z"),
                media(2,"mon","2026-12-28T12:00:00Z"),media(3,"prev","2026-12-27T12:00:00Z"));
        List<MediaSections.Row> rows=MediaSections.rows(items,3,"week","modified",1,Collections.emptyMap(),TimeZone.getTimeZone("UTC"));
        assertEquals("2026-12-28",rows.get(0).key);
        assertEquals(2,rows.get(0).count);
        assertEquals("2026-12-21",rows.get(2).key);
        assertEquals("2027",MediaSections.rows(items,3,"year","modified",1,Collections.emptyMap(),TimeZone.getTimeZone("UTC")).get(0).key);
    }
    @Test public void fallbackDatesAndAdditionalSortGroupsAreDeterministic(){
        Models.MediaItem item=new Models.MediaItem();item.dateModified=1700000000000L;assertEquals(item.dateModified,MediaSections.timestamp(item,"takenModified"));item.dateTaken=1600000000000L;assertEquals(item.dateTaken,MediaSections.timestamp(item,"takenModified"));assertFalse(MediaSections.supported("manual"));assertEquals("内部存储 / Pictures/Anime",MediaSections.label("primary|Pictures/Anime","path"));
    }
}
