package com.animeshelf.app;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Maps display positions to the paged representative order without copying its full index. */
final class InlineStackOrder implements PagedGrid.IdOrder {
    private record Span(int start, int extraBefore, List<Long> members) {}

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
            List<Long> extra=new ArrayList<>();
            for (Models.MediaItem member : members.getOrDefault(entry.getValue(),List.of()))
                if(member.id!=cover)extra.add(member.id);
            if(extra.isEmpty())continue;
            Span span=new Span(entry.getKey(),offset,extra);
            int display=span.start+offset;
            byBase.put(span.start,span);
            byDisplay.put(display,span);
            for(int k=0;k<extra.size();k++){
                long member=extra.get(k);
                extraPositions.put(member,display+1+k);
                representatives.put(member,cover);
            }
            offset+=extra.size();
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
        return position+span.extraBefore+span.members.size();
    }

    @Override public long idAt(int position) {
        var before=byDisplay.lowerEntry(position);
        if(before==null)return base.idAt(position);
        Span span=before.getValue();
        int relative=position-before.getKey()-1;
        if(relative<span.members.size())return span.members.get(relative);
        return base.idAt(position-span.extraBefore-span.members.size());
    }
}
