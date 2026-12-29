package com.animeshelf.app;

import java.util.Arrays;
import java.util.Random;
import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.Map;

/**
 * One in-memory round. Each position has a stable draw and a separately remembered
 * version. Member slices are shared by all positions in a stack, even in flat mode.
 * The caller owns the cursor. Only the owning viewer mutates a published round.
 */
final class ShuffleOrder {
    private final boolean independent;
    private final long[] stacks, members;
    private final int[] start, byId;
    private int[] group;
    private long[] drawn, shown;
    private int focus;
    private volatile int[] positionByMember;
    private int reachable;

    // A burst of single-card edits shares the immutable membership and ID index.
    // The writer can keep the original draw plus at most 64 checked slot removals.
    private ShuffleOrder base;
    private int[] dropped=new int[0];
    ShuffleOrder base(){return base==null?this:base;}
    int droppedCount(){return dropped.length;}
    int droppedSlot(int n){return dropped[n];}
    // Only reconciliation/cold decoding can create a non-empty initial overlay.
    // A viewer may still change shown[] before the frame actually reaches the screen.
    private Map<Integer,Long> initial=Map.of();

    Map<Integer,Long> initialVersions() { return initial; }

    private void initialVersion(int at,long id) {
        if (id==drawn[at]) return;
        if (initial.isEmpty()) initial=new HashMap<>();
        initial.put(at,id);
    }

    ShuffleOrder(long[] ids,long[] stacks,boolean independent,Random random,
                 long[] recentIds,long[] recentStacks,Runnable check) {
        this(ids,stacks,independent,random,null,0,check);
        shuffle(random,recentIds,recentStacks,check);
        shown=drawn.clone();
    }

    private ShuffleOrder(long[] ids,long[] stackIds,boolean independent,Random random,
                         ShuffleOrder old,int oldFocus,Runnable check) {
        check.run();
        this.independent=independent;
        if (ids.length!=stackIds.length) throw new IllegalArgumentException("媒体与堆叠范围不一致");
        int n=ids.length;
        // Neither source array is owned by this class. Pack the distinct eligible
        // members in input order and build one lookup table shared by all slices.
        int capacity=4;
        while (capacity<n+n/2) capacity<<=1;
        byId=new int[capacity];
        int[] byStack=new int[capacity];
        int[] owner=new int[n];
        long[] stackKeys=new long[n];
        int[] counts=new int[n+1];
        long[] picks=old==null && !independent ? new long[n] : null;
        boolean[] eligible=old==null ? null : old.liveMembers(check);
        int groups=0,total=0;
        for (int i=0;i<n;i++) {
            if ((i&255)==0) check.run();
            long id=ids[i],stack=stackIds[i];
            if (id<=0) continue;
            if (old!=null) {
                int slot=old.slot(id);
                if (slot<0 || !eligible[slot]) continue;
            }
            int at=probe(byId,ids,id);
            if (byId[at]!=0) continue;
            byId[at]=i+1;
            int g;
            if (stack>0) {
                int p=probe(byStack,stackKeys,stack);
                if (byStack[p]==0) {
                    stackKeys[groups]=stack;
                    byStack[p]=++groups;
                }
                g=byStack[p]-1;
            } else g=groups++;
            owner[i]=g+1;
            total++;
            int k=++counts[g];
            if (picks!=null && (k==1 || random!=null && random.nextInt(k)==0)) picks[g]=id;
        }
        stacks=groups==n ? stackKeys : Arrays.copyOf(stackKeys,groups);
        start=groups==n ? counts : Arrays.copyOf(counts,groups+1);
        int offset=0;
        for (int g=0;g<groups;g++) {
            int count=start[g];
            start[g]=offset;
            offset+=count;
        }
        members=new long[total];
        Arrays.fill(byId,0);
        for (int i=0;i<n;i++) {
            if ((i&255)==0) check.run();
            int g=owner[i]-1;
            if (g<0) continue;
            int at=start[g]++;
            members[at]=ids[i];
            byId[probe(byId,members,ids[i])]=at+1;
        }
        System.arraycopy(start,0,start,1,groups);
        start[0]=0;
        reachable=total;
        int positions=independent ? total : groups;
        group=new int[positions];
        if (old==null) {
            drawn=independent ? members.clone() : Arrays.copyOf(picks,positions);
            for (int g=0;g<groups;g++) {
                if ((g&255)==0) check.run();
                if (independent) Arrays.fill(group,start[g],start[g+1],g);
                else group[g]=g;
            }
            focus=positions>0 ? 0 : -1;
        } else {
            // Reuse the now-dead per-input workspace for member-to-stack lookups.
            for (int g=0;g<groups;g++) Arrays.fill(owner,start[g],start[g+1],g);
            retain(old,oldFocus,owner,check);
            reachable=0;
            for(int i=0;i<size();i++)reachable+=independent?1:memberCount(i);
        }
        check.run();
    }

    // Primitive open addressing. Entries are array offsets + 1. Media and stacks
    // use separate tables, so equal identifiers cannot alias one another.
    private static int probe(int[] table,long[] values,long key) {
        long mixed=(key^(key>>>32))*0x9e3779b97f4a7c15L;
        int mask=table.length-1;
        int p=(int)(mixed^(mixed>>>32))&mask;
        while (table[p]!=0 && values[table[p]-1]!=key) p=(p+1)&mask;
        return p;
    }

    private int slot(long id) { return byId[probe(byId,members,id)]-1; }

    private void shuffle(Random random,long[] recentIds,long[] recentStacks,Runnable check) {
        int length=Math.min(64,Math.min(recentIds.length,recentStacks.length));
        long[] media=Arrays.copyOf(recentIds,length);
        long[] stack=Arrays.copyOf(recentStacks,length);
        Arrays.sort(media);
        Arrays.sort(stack);
        int fresh=0;
        for (int i=0;i<size();i++) {
            if ((i&255)==0) check.run();
            boolean seen=!independent && stack(i)>0 ? Arrays.binarySearch(stack,stack(i))>=0
                    : Arrays.binarySearch(media,drawn[i])>=0;
            if (!seen) swap(i,fresh++);
        }
        shuffleRange(0,fresh,random,check);
        shuffleRange(fresh,size(),random,check);
        if (length==0 || size()==0) return;
        long lastId=recentIds[0],lastStack=recentStacks[0];
        if (lastStack>0 && stacks.length>1 && (stack(0)==lastStack || drawn[0]==lastId)) {
            // Pick uniformly within the first eligible tier. Flat rounds can have
            // fresh versions of only the last stack, so promote one recent draw.
            int pick=0,count=0;
            for (int i=1;i<size();i++) {
                if (i==fresh && pick!=0) break;
                if ((i&255)==0) check.run();
                if (stack(i)==lastStack || drawn[i]==lastId) continue;
                if (random.nextInt(++count)==0) pick=i;
            }
            if (pick!=0) {
                if (fresh>0 && pick>fresh) swap(0,fresh);
                swap(0,pick);
                return;
            }
        }
        if (drawn[0]!=lastId) return;
        if (size()>1) swap(0,1+random.nextInt((fresh>1?fresh:size())-1));
        else if (memberCount(0)>1) {
            int at=random.nextInt(memberCount(0)-1);
            if (at>=memberIndex(0,drawn[0])) at++;
            drawn[0]=member(0,at);
        }
    }

    private void shuffleRange(int from,int end,Random random,Runnable check) {
        for (int i=end-1;i>from;i--) {
            if ((i&255)==0) check.run();
            swap(i,from+random.nextInt(i-from+1));
        }
    }

    private void swap(int a,int b) {
        if (a==b) return;
        long id=drawn[a]; drawn[a]=drawn[b]; drawn[b]=id;
        int g=group[a]; group[a]=group[b]; group[b]=g;
    }

    // New matches wait for the next explicit draw. Existing legal members
    // retain their exact order, even if the catalog now contains extra rows.
    boolean survives(ShuffleSource.Rows live,Runnable check){
        int remaining=memberTotal();
        for(int i=0;i<live.ids().length&&remaining>0;i++){
            if((i&255)==0)check.run();
            int at=position(live.ids()[i]);
            if(at>=0){
                if(stack(at)!=live.stacks()[i])return false;
                remaining--;
            }
        }
        return remaining==0;
    }

    // A singleton is exactly one positive long. A negative draw introduces a
    // stack ID. Collapsed cards also carry their still-reachable siblings once.
    // The ordering arrays and member tables are immutable after publication.
    static final int MAX_MEMBERS=500_000;
    static final int MAX_BYTES=8+20*MAX_MEMBERS;

    byte[] encode(){
        long length=8;
        int live=0;
        for(int i=0;i<size();i++){
            int count=independent?1:memberCount(i);
            live+=count;
            length+=8L*count+(stack(i)==0?0:independent?8:12);
        }
        if(live>MAX_MEMBERS||length>MAX_BYTES)throw new IllegalStateException("顺序过大");
        ByteBuffer data=ByteBuffer.allocate((int)length);
        data.putInt(size()).putInt(live);
        for(int i=0;i<size();i++){
            long stack=stack(i),id=drawn[i];
            if(stack==0)data.putLong(id);
            else{
                data.putLong(-id).putLong(stack);
                if(independent)continue;
                data.putInt(memberCount(i));
                for(int k=0;k<memberCount(i);k++){
                    long sibling=member(i,k);
                    if(sibling!=id)data.putLong(sibling);
                }
            }
        }
        return data.array();
    }

    private static void require(boolean ok){
        if(!ok)throw new IllegalArgumentException("随机顺序记录不完整");
    }

    static ShuffleOrder decode(byte[] bytes,boolean independent,Runnable check){
        ByteBuffer data=ByteBuffer.wrap(bytes);
        require(bytes.length>=8&&bytes.length<=MAX_BYTES);
        int count=data.getInt(),n=data.getInt();
        require(n>=0&&n<=MAX_MEMBERS&&count>=0&&count<=n&&(!independent||count==n));
        require(data.remaining()>=n*8&&data.remaining()<=n*20);
        long[] ids=new long[n],stacks=new long[n];
        int next=0;
        for(int i=0;i<count;i++){
            if((i&255)==0)check.run();
            require(next<n&&data.remaining()>=8);
            long id=data.getLong();
            require(id!=0&&id!=Long.MIN_VALUE);
            if(id>0)ids[next++]=id;
            else{
                require(data.remaining()>=(independent?8:12));
                long stack=data.getLong();
                int size=independent?1:data.getInt();
                require(stack>0&&size>=1&&size<=n-next&&data.remaining()>=(size-1)*8);
                ids[next]=-id;
                stacks[next++]=stack;
                for(int k=1;k<size;k++){
                    if((k&255)==0)check.run();
                    long sibling=data.getLong();
                    require(sibling>0);
                    ids[next]=sibling;
                    stacks[next++]=stack;
                }
            }
        }
        require(next==n&&!data.hasRemaining());
        // No RNG. In collapsed mode the first input for a stack is its original
        // draw. Flat mode must undo grouping before restoring the card order.
        var result=new ShuffleOrder(ids,stacks,independent,null,null,0,check);
        require(result.memberTotal()==n&&result.size()==count);
        if(independent){
            int[] owners=new int[n];
            for(int g=0;g<result.stacks.length;g++)
                Arrays.fill(owners,result.start[g],result.start[g+1],g);
            for(int i=0;i<n;i++){
                if((i&255)==0)check.run();
                result.group[i]=owners[result.slot(ids[i])];
                result.drawn[i]=ids[i];
            }
        }
        // Membership order follows the ascending ID scan, independent of the
        // sampled representative or a shuffled set of flat positions.
        Arrays.fill(result.byId,0);
        for(int g=0;g<result.stacks.length;g++){
            if((g&255)==0)check.run();
            if(result.start[g+1]-result.start[g]>1)
                Arrays.sort(result.members,result.start[g],result.start[g+1]);
        }
        for(int i=0;i<n;i++){
            if((i&255)==0)check.run();
            result.byId[probe(result.byId,result.members,result.members[i])]=i+1;
        }
        result.shown=result.drawn.clone();
        result.indexPositions(check);
        return result;
    }

    void restoreVersion(int at,long id){
        require(at>=0&&at<size()&&id>0&&memberIndex(at,id)>=0);
        initialVersion(at,id);
        shown[at]=id;
    }

    int size() { return drawn.length; }
    int focus() { return focus; }
    long[] ids() { return shown; }
    long stack(int index) { return stacks[group[index]]; }
    long representative(int index) { return drawn[index]; }
    int memberCount(int index) { int g=group[index]; return start[g+1]-start[g]; }

    long member(int index,int sub) {
        if (sub<0 || sub>=memberCount(index)) throw new IndexOutOfBoundsException();
        return members[start[group[index]]+sub];
    }

    int memberIndex(int index,long id) {
        int at=slot(id),g=group[index];
        return at>=start[g] && at<start[g+1] ? at-start[g] : -1;
    }

    /** The viewer can remember a temporary version. The grid never duplicates a flat slot. */
    long gridId(int at) { return independent ? drawn[at] : shown[at]; }
    int memberTotal() { return reachable; }
    boolean independent() { return independent; }

    // One int per member, allocated only when publishing to the grid. The existing
    // byId table already finds the member slot, including non-representative versions.
    void indexPositions(Runnable check) {
        if(positionByMember!=null)return;
        int[] positions=new int[members.length];
        for(int at=0;at<size();at++) {
            if((at&255)==0)check.run();
            if(independent) positions[slot(drawn[at])]=at+1;
            else if(memberCount(at)==1)positions[start[group[at]]]=at+1;
            else Arrays.fill(positions,start[group[at]],start[group[at]+1],at+1);
        }
        positionByMember=positions;
    }

    int position(long member) {
        int slot=slot(member);
        if(slot<0)return -1;
        if(positionByMember==null)indexPositions(()->{});
        return positionByMember[slot]-1;
    }

    int indexOf(long id) {
        int at=position(id);
        return at>=0 && drawn[at]==id ? at : -1;
    }

    ShuffleOrder depart(long id,int requested,Runnable check){
        int at=position(id);
        if(at<0||memberCount(at)!=1||dropped.length>=64)
            return without(java.util.Collections.singleton(id),requested,check);
        return new ShuffleOrder(this,at,requested,check);
    }

    private ShuffleOrder(ShuffleOrder old,int at,int requested,Runnable check){
        check.run();
        base=old.base();
        independent=old.independent;
        stacks=old.stacks;members=old.members;start=old.start;byId=old.byId;
        reachable=old.reachable-1;
        dropped=Arrays.copyOf(old.dropped,old.dropped.length+1);
        dropped[old.dropped.length]=base.position(old.representative(at));
        int n=old.size()-1;
        group=new int[n];
        drawn=new long[n];
        shown=new long[n];
        System.arraycopy(old.group,0,group,0,at);
        System.arraycopy(old.group,at+1,group,at,n-at);
        System.arraycopy(old.drawn,0,drawn,0,at);
        System.arraycopy(old.drawn,at+1,drawn,at,n-at);
        System.arraycopy(old.shown,0,shown,0,at);
        System.arraycopy(old.shown,at+1,shown,at,n-at);
        focus=Math.min(n-1,requested>at?requested-1:requested);
        indexPositions(check);
    }

    /** Rebuild once from the compact member slices after an ID-only invalidation. */
    ShuffleOrder without(java.util.Set<Long> removed,int requested,Runnable check) {
        var excluded=new java.util.BitSet(members.length);
        for(long id:removed){
            int slot=slot(id);
            if(slot>=0)excluded.set(slot);
        }
        long[] live=new long[members.length],keys=new long[members.length];
        int n=0;
        for(int g=0;g<stacks.length;g++) {
            for(int j=start[g];j<start[g+1];j++) {
                if((j&255)==0)check.run();
                if(excluded.get(j))continue;
                live[n]=members[j];
                keys[n++]=stacks[g];
            }
        }
        return reconcile(live,keys,requested,check);
    }

    void choose(int index,long id) {
        if (memberIndex(index,id)<0) throw new IllegalArgumentException("不是当前范围的堆叠成员");
        shown[index]=id;
    }

    /** Drop only the outside position. The viewer still validates every requested version. */
    void remove(int index) {
        if (index<0 || index>=size()) throw new IndexOutOfBoundsException();
        reachable-=independent?1:memberCount(index);
        int tail=size()-index-1;
        System.arraycopy(group,index+1,group,index,tail);
        System.arraycopy(drawn,index+1,drawn,index,tail);
        System.arraycopy(shown,index+1,shown,index,tail);
        group=Arrays.copyOf(group,group.length-1);
        drawn=Arrays.copyOf(drawn,drawn.length-1);
        shown=Arrays.copyOf(shown,shown.length-1);
        focus=Math.min(focus,size()-1);
        positionByMember=null;
    }

    /**
     * Intersect with the new source. Never insert a new position during a round.
     * A merge keeps the requested position in preference to earlier positions.
     * A split follows the selected member. Additional parts wait for the next round.
     */
    ShuffleOrder reconcile(long[] ids,long[] stackIds,int requested,Runnable check) {
        return new ShuffleOrder(ids,stackIds,independent,null,this,requested,check);
    }

    private boolean[] liveMembers(Runnable check) {
        boolean[] eligible=new boolean[members.length];
        for (int i=0;i<size();i++) {
            if ((i&255)==0) check.run();
            if (independent) eligible[slot(drawn[i])]=true;
            else Arrays.fill(eligible,start[group[i]],start[group[i]+1],true);
        }
        return eligible;
    }

    private int survivor(ShuffleOrder old,int i,Runnable check) {
        if (independent) return slot(old.drawn[i]);
        int chosen=slot(old.shown[i]);
        if (chosen>=0) return chosen;
        int representative=slot(old.drawn[i]);
        if (representative>=0) return representative;
        for (int j=0;j<old.memberCount(i);j++) {
            if ((j&255)==0) check.run();
            int alt=slot(old.member(i,j));
            if (alt>=0) return alt;
        }
        return -1;
    }

    private void retain(ShuffleOrder old,int requested,int[] owner,Runnable check) {
        int chosen=Math.max(0,Math.min(requested,old.size()-1));
        int at=old.size()==0 ? -1 : survivor(old,chosen,check);
        int priority=at<0 ? -1 : owner[at];
        boolean[] taken=independent ? null : new boolean[stacks.length];
        drawn=new long[group.length];
        shown=new long[group.length];
        int count=0;
        focus=-1;
        for (int i=0;i<old.size();i++) {
            if ((i&255)==0) check.run();
            int next=i==chosen ? at : survivor(old,i,check);
            if (next<0) continue;
            int g=owner[next];
            if (!independent) {
                if (taken[g] || g==priority && i!=chosen) continue;
                taken[g]=true;
            }
            group[count]=g;
            if (i>=chosen && focus<0) focus=count;
            drawn[count]=memberIndex(count,old.drawn[i])>=0 ? old.drawn[i] : members[next];
            shown[count]=memberIndex(count,old.shown[i])>=0 ? old.shown[i] : drawn[count];
            initialVersion(count,shown[count]);
            count++;
        }
        if (focus<0) focus=count-1;
        if (count<group.length) {
            group=Arrays.copyOf(group,count);
            drawn=Arrays.copyOf(drawn,count);
            shown=Arrays.copyOf(shown,count);
        }
    }
}
