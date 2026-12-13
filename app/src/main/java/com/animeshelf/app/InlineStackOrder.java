package com.animeshelf.app;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Maps display positions to the paged representative order without copying its full index. */
final class InlineStackOrder implements PagedGrid.IdOrder {
    private record Span(int start, int extraBefore, long[] members) {}

    private final PagedGrid.IdOrder base;
    private final TreeMap<Integer, Span> byBase = new TreeMap<>();
    private final TreeMap<Integer, Span> byDisplay = new TreeMap<>();
    private final Map<Long, Integer> extraPositions = new HashMap<>();
    private final Map<Long, Long> representatives = new HashMap<>();
    private final int extraCount;

    InlineStackOrder(PagedGrid.IdOrder base, Map<Long, List<Models.MediaItem>> members,
                     Map<Long, Long> covers) {
        this.base = base;
        TreeMap<Integer, Long> positions = new TreeMap<>();
        covers.forEach((stack,cover)->{
            int index=base.position(cover);
            if(index>=0)positions.put(index,stack);
        });
        int offset=0;
        for(var entry:positions.entrySet()){
            long cover=base.idAt(entry.getKey());
            // One base card is replaced by the entire ordered span, including the representative.
            List<Models.MediaItem> ordered=members.getOrDefault(entry.getValue(),List.of());
            if(ordered.isEmpty())continue;
            // Older callers can supply only the extra rows. Preserve the base card in that case.
            boolean hasCover=false;
            for(var row:ordered)if(row.id==cover){hasCover=true;break;}
            long[] ids=new long[ordered.size()+(hasCover?0:1)];
            if(ids.length<2)continue;
            int next=0;
            if(!hasCover)ids[next++]=cover;
            for(var row:ordered)ids[next++]=row.id;
            Span span=new Span(entry.getKey(),offset,ids);
            int display=span.start+offset;
            byBase.put(span.start,span);
            byDisplay.put(display,span);
            for(int k=0;k<ids.length;k++){
                long member=ids[k];
                extraPositions.put(member,display+k);
                if(member!=cover)representatives.put(member,cover);
            }
            offset+=ids.length-1;
        }
        extraCount=offset;
    }

    long representative(long id) { return representatives.getOrDefault(id,id); }

    @Override public int size() { return base.size()+extraCount; }

    @Override public int position(long id) {
        Integer expanded=extraPositions.get(id);
        if(expanded!=null)return expanded;
        int position=base.position(id);
        if(position<0)return -1;
        var before=byBase.lowerEntry(position);
        if(before==null)return position;
        Span span=before.getValue();
        return position+span.extraBefore+span.members.length-1;
    }

    @Override public long idAt(int position) {
        var before=byDisplay.floorEntry(position);
        if(before==null)return base.idAt(position);
        Span span=before.getValue();
        int relative=position-before.getKey();
        if(relative<span.members.length)return span.members[relative];
        return base.idAt(position-span.extraBefore-span.members.length+1);
    }
}
