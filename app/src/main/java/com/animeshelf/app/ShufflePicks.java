package com.animeshelf.app;

import com.animeshelf.app.Models.MediaItem;
import com.animeshelf.app.ShuffleGridWindow.Layout;
import com.animeshelf.app.ShuffleSelection.Identity;
import java.util.*;

/** Selections refer to immutable card positions of the original projection, never window offsets.
 * The projection stays pinned until deselection. A replacement cover cannot inherit a checkmark. */
final class ShufflePicks {
    private Layout basis;
    private CatalogRevision.Browse revision;
    private final BitSet selected=new BitSet();
    private final Map<Long,Identity> seen=new HashMap<>();
    private int count,extra;
    private int fullSize=-1;
    private boolean whole;
    private BitSet before;
    private int anchor,end;
    private boolean add;
    private long serial;

    int size(){return count;}
    boolean isEmpty(){return count==0;}
    int expandedSize(){return count+extra;}
    int total(){
        if(basis==null)return 0;
        if(!whole())return basis.size;
        return fullSize();
    }
    private int fullSize(){
        if(fullSize>=0)return fullSize;
        // memberTotal may include an unreachable branch after a split.
        fullSize=basis.size;
        if(!basis.order.independent()&&!basis.expansion.child())
            for(int i=0;i<basis.order.size();i++)
                if(i!=basis.expanded)fullSize+=basis.order.memberCount(i)-1;
        return fullSize;
    }
    boolean hasFolded(){return extra>0;}
    long expandedStack(){return basis==null?0:basis.expansion.stack();}
    boolean whole(){return whole&&hasFolded();}
    long serial(){return serial;}
    void whole(boolean value){
        if(value==whole())return;
        whole=value&&hasFolded();
        serial++;
    }
    void clear(){
        basis=null;
        revision=null;
        selected.clear();
        seen.clear();
        count=extra=0;
        fullSize=-1;
        whole=false;
        before=null;
        serial++;
    }
    private void start(Layout layout,CatalogRevision.Browse at){
        if(isEmpty()){
            clear();
            basis=layout;
            revision=at;
        }
    }
    private int slot(long id){
        if(basis==null)return -1;
        int pos=basis.locate(id);
        return pos>=0&&pos<basis.size&&basis.id(pos)==id?pos:-1;
    }
    boolean containsKey(long id){
        int pos=slot(id);
        return pos>=0&&selected.get(pos);
    }
    private static int extra(Layout layout,int pos){
        int outer=layout.outer(pos);
        return layout.order.independent()||outer==layout.expanded?0:layout.order.memberCount(outer)-1;
    }
    private void set(int pos,boolean value){
        if(pos<0||selected.get(pos)==value)return;
        selected.set(pos,value);
        int delta=value?1:-1;
        count+=delta;
        extra+=delta*extra(basis,pos);
        serial++;
    }
    void all(Layout layout,CatalogRevision.Browse at,List<MediaItem> visible){
        clear();
        basis=layout;
        revision=at;
        selected.set(0,layout.size);
        count=layout.size;
        extra=fullSize()-count;
        for(var item:visible)remember(item);
    }
    private void remember(MediaItem row){
        if(containsKey(row.id))seen.putIfAbsent(row.id,Identity.of(row));
    }
    boolean toggle(Layout layout,CatalogRevision.Browse at,MediaItem row){
        start(layout,at);
        int pos=slot(row.id);
        if(pos<0)return false;
        boolean select=!selected.get(pos);
        set(pos,select);
        if(select)seen.put(row.id,Identity.of(row));
        else seen.remove(row.id);
        if(!hasFolded())whole=false;
        if(isEmpty())clear();
        return true;
    }
    boolean begin(Layout layout,CatalogRevision.Browse at,long previous,MediaItem row){
        start(layout,at);
        int pos=slot(row.id);
        if(pos<0)return false;
        int prior=previous<=0?-1:slot(previous);
        anchor=prior<0?pos:prior;
        before=(BitSet)selected.clone();
        end=-1;
        add=!selected.get(pos);
        if(add)seen.put(row.id,Identity.of(row));
        return true;
    }
    // Update only the part of the moving interval that just changed, including direction reversals.
    boolean extend(long id){
        int pos=slot(id);
        if(pos<0||before==null)return false;
        int lo=Math.min(anchor,pos),hi=Math.max(anchor,pos);
        int oldLo=end<0?anchor:Math.min(anchor,end);
        int oldHi=end<0?anchor-1:Math.max(anchor,end);
        for(int i=oldLo;i<lo;i++)set(i,before.get(i));
        for(int i=hi+1;i<=oldHi;i++)set(i,before.get(i));
        for(int i=lo;i<oldLo;i++)set(i,add);
        for(int i=oldHi+1;i<=hi;i++)set(i,add);
        end=pos;
        return true;
    }
    void finish(List<MediaItem> visible){
        if(before==null)return;
        before=null;
        if(isEmpty()){clear();return;}
        if(!hasFolded())whole=false;
        if(end>=0)for(var row:visible)if(row.id==basis.id(end)){remember(row);break;}
    }
    boolean remove(long id){
        int pos=slot(id);
        if(pos<0||!selected.get(pos))return false;
        set(pos,false);
        seen.remove(id);
        if(!hasFolded())whole=false;
        if(isEmpty())clear();
        return true;
    }
    Snapshot explicit(){
        return new Snapshot(basis,revision,(BitSet)selected.clone(),false,size());
    }
    Snapshot snapshot(){
        return new Snapshot(basis,revision,(BitSet)selected.clone(),whole(),whole()?expandedSize():size());
    }
    Map<Long,Identity> identities(){return Map.copyOf(seen);}

    /** Capturing a large selection copies only its bits. A reader materializes a compact ID list
     * on first access, in card order, including only the eligible slice of any folded card. */
    static final class Snapshot extends AbstractList<Long> {
        private final Layout layout;
        final CatalogRevision.Browse revision;
        private final BitSet bits;
        private final boolean expand;
        private final int total;
        private volatile long[] values;
        Snapshot(Layout layout,CatalogRevision.Browse revision,BitSet bits,boolean expand,int count){
            this.layout=layout;
            this.revision=revision;
            this.bits=bits;
            this.expand=expand;
            total=count;
        }
        @Override public int size(){return total;}
        @Override public Long get(int index){
            if(index<0||index>=total)throw new IndexOutOfBoundsException();
            long[] ids=values;
            if(ids==null)values=ids=materialize();
            return ids[index];
        }
        long stack(long id){
            int at=layout.order.position(id);
            return at<0?-1:layout.order.stack(at);
        }
        private long[] materialize(){
            long[] ids=new long[total];
            int n=0;
            for(int pos=bits.nextSetBit(0);pos>=0;pos=bits.nextSetBit(pos+1)){
                int more=expand?extra(layout,pos):0;
                if(more==0)ids[n++]=layout.id(pos);
                else{
                    int outer=layout.outer(pos);
                    for(int j=0;j<=more;j++)ids[n++]=layout.order.member(outer,j);
                }
            }
            return ids;
        }
    }
}
