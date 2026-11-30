package com.animeshelf.app;
import java.util.*;

/** A movable interval is always recomputed from the pre-gesture selection. */
public final class RangeSelection<T> {
    List<T> ids;final Set<T> before;final T anchor;final boolean select;
    public RangeSelection(List<T> items,Set<T> selected,int start,boolean add){ids=new ArrayList<>(items);before=new LinkedHashSet<>(selected);anchor=ids.get(start);select=add;}
    public void extend(List<T> items){ids=new ArrayList<>(items);}
    public Set<T> at(int end){
        Set<T> result=new LinkedHashSet<>(before);int start=ids.indexOf(anchor);if(start<0||end<0||end>=ids.size())return result;
        for(int i=Math.min(start,end);i<=Math.max(start,end);i++)if(select)result.add(ids.get(i));else result.remove(ids.get(i));return result;
    }
}
