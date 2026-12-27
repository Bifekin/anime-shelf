package com.animeshelf.app;

import android.os.CancellationSignal;
import com.animeshelf.app.Models.MediaItem;
import com.animeshelf.app.ShuffleSession.Round;
import java.util.*;

/** Maps a sliding thumbnail window onto the immutable outer positions of one draw.
 * One expanded stack is a slice of the original member array, never a second query. */
final class ShuffleGridWindow {
    static final int INLINE=480, LIMIT=384;

    record Expansion(long stack,long member,boolean child) {
        static final Expansion NONE=new Expansion(0,0,false);
    }
    static final class Layout {
        final ShuffleOrder order;
        final Expansion expansion;
        final int expanded, count, size;
        Layout(ShuffleOrder order,Expansion requested) {
            this.order=order;
            int at=requested.stack==0?-1:order.position(requested.member);
            if(at>=0 && (order.independent()&&!requested.child || order.stack(at)!=requested.stack || order.memberCount(at)<2))at=-1;
            expanded=at;
            count=at<0?1:order.memberCount(at);
            expansion=at<0?Expansion.NONE:requested;
            size=expansion.child?count:order.size()+count-1;
        }
        int outer(int pos) {
            if(expansion.child)return expanded;
            if(expanded<0||pos<expanded)return pos;
            return Math.max(expanded,pos-count+1);
        }
        int start(int at) {
            if(expansion.child)return 0;
            return expanded<0||at<=expanded?at:at+count-1;
        }
        long id(int pos) {
            int at=outer(pos);
            return at==expanded?order.member(at,pos-start(at)):order.gridId(at);
        }
        int locate(long member) {
            int at=order.position(member);
            if(at<0)return -1;
            if(expansion.child)return order.memberIndex(expanded,member);
            return start(at)+(at==expanded?order.memberIndex(at,member):0);
        }
        int total(){return expansion.child?size:order.size();}
        int progress(int pos){return expansion.child?pos:outer(pos);}
        int target(int at){return expansion.child?at:start(at);}
    }

    record Anchor(long member,int position,int offset) {
        static final Anchor TOP=new Anchor(0,0,0);
        int resolve(Layout layout) {
            int found=member==0?-1:layout.locate(member);
            return found>=0?found:Math.max(0,Math.min(position,layout.size-1));
        }
    }

    final Round round;
    final Layout layout;
    final int start,end;
    final List<MediaItem> rows;
    final boolean missing;
    final int focus;
    final CatalogRevision.Browse revision;

    private ShuffleGridWindow(Round round,Layout layout,int start,int end,List<MediaItem> rows,
                              boolean missing,int focus,CatalogRevision.Browse revision) {
        this.round=round;
        this.layout=layout;
        this.start=start;
        this.end=end;
        this.rows=rows;
        this.missing=missing;
        this.focus=focus;
        this.revision=revision;
    }

    static int start(int focus,int capacity,int size,int columns){
        int start=Math.max(0,Math.min(focus-capacity/3,size-capacity));
        return start-start%columns;
    }

    // The first request is just the visual viewport and a few rows. Subsequent
    // sliding requests keep overlap and only verify IDs not already in that window.
    static ShuffleGridWindow read(Round round,Expansion expansion,Anchor anchor,int columns,int capacity,
                                  ShuffleGridWindow overlap,Set<Long> dirty,CancellationSignal stop) {
        capacity=Math.max(columns,Math.min(LIMIT,capacity));
        var opts=round.options();
        for(int pass=0;pass<3;pass++) {
            stop.throwIfCanceled();
            var order=round.order();
            var layout=new Layout(order,expansion);
            int focus=anchor.resolve(layout);
            int start=start(focus,capacity,layout.size,columns);
            int end=Math.min(layout.size,start+capacity+columns-1);
            var reader=round.source().window();
            var revision=reader.revision(stop);
            var ready=new HashMap<Long,MediaItem>();
            if(overlap!=null && overlap.round==round && overlap.layout.expansion.equals(layout.expansion)
                    && overlap.revision.equals(revision) && !reader.partialAccess()) {
                for(var item:overlap.rows)ready.put(item.id,item);
            }
            Set<Long> wanted=new LinkedHashSet<>();
            for(int i=start;i<end;i++){
                long id=layout.id(i);
                if(!ready.containsKey(id))wanted.add(id);
            }
            for(long id:dirty)if(order.position(id)>=0)wanted.add(id);
            boolean topology=false;
            Set<Long> gone=new HashSet<>();
            if(!wanted.isEmpty()){
                long[] ids=new long[Math.min(IntegrityLibrary.BATCH,wanted.size())];
                var it=wanted.iterator();
                while(it.hasNext()){
                    int n=0;
                    while(n<ids.length&&it.hasNext())ids[n++]=it.next();
                    var found=reader.verify(n==ids.length?ids:Arrays.copyOf(ids,n),opts.favorites(),
                            opts.rating(),ShuffleEdit.NONE,stop);
                    for(int i=0;i<n;i++){
                        long id=ids[i];
                        var item=found.get(id);
                        if(item==null) {
                            ready.remove(id);
                            if(!reader.unavailable(id))gone.add(id);
                        } else {
                            if(item.stackId!=order.stack(order.position(id)))topology=true;
                            int position=layout.locate(id);
                            if(position>=start&&position<end&&layout.id(position)==id)ready.put(id,item);
                        }
                    }
                }
            }
            if(!revision.equals(reader.revision(stop)))throw new IllegalStateException("图库已变化，请重试");
            if(topology||!gone.isEmpty()){
                int requested=layout.outer(focus);
                if(topology||pass>0)round=round.intersect(requested,stop);
                else {
                    var compact=order.without(gone,requested,stop::throwIfCanceled);
                    compact.indexPositions(stop::throwIfCanceled);
                    round=new Round(round.source(),compact,opts);
                }
                if(expansion.stack()!=0 && round.order().position(expansion.member())<0){
                    // An edit can remove the cover while other selected versions survive.
                    var updated=round.order();
                    for(int i=0;i<updated.size();i++){
                        if((i&255)==0)stop.throwIfCanceled();
                        if(updated.stack(i)==expansion.stack()){
                            expansion=new Expansion(expansion.stack(),updated.gridId(i),expansion.child());
                            break;
                        }
                    }
                }
                if(round.size()>0 && round.order().position(anchor.member)<0){
                    int next=round.order().focus();
                    anchor=new Anchor(round.order().gridId(next),next,anchor.offset);
                }
                overlap=null;
                continue;
            }
            var rows=new ArrayList<MediaItem>(end-start);
            for(int pos=start;pos<end;pos++){
                var item=ready.get(layout.id(pos));
                if(item!=null)rows.add(item);
            }
            return new ShuffleGridWindow(round,layout,start,end,rows,rows.size()!=end-start,focus,revision);
        }
        throw new IllegalStateException("部分图片已变化，请重新核对");
    }

    int position(int index){
        return index<0||index>=rows.size()?start:layout.locate(rows.get(index).id);
    }
    int local(int pos){
        if(!missing)return Math.max(0,Math.min(rows.size()-1,pos-start));
        for(int i=0;i<rows.size();i++)if(position(i)>=pos)return i;
        return Math.max(0,rows.size()-1);
    }
}
