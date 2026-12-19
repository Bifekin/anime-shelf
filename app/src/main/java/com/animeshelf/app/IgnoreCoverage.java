package com.animeshelf.app;

import java.util.Arrays;
import java.util.BitSet;

/** One slot per member in the final, ID-ordered run. The leader's slot identifies its group.
 * No pairs, per-signature maps, or permanent receipts for derived children. */
final class IgnoreCoverage {
    final long[] ids;
    private final int count;
    private final int[] group, size, covered, touched;
    private int used;
    boolean outside;

    IgnoreCoverage(long[] ids,long[] leaders,int count){
        this.ids=ids;
        this.count=count;
        group=new int[count];
        size=new int[count];
        covered=new int[count];
        touched=new int[count];
        for(int i=0;i<count;i++){
            int slot=ids[i]==leaders[i]?i:Arrays.binarySearch(ids,0,count,leaders[i]);
            if(slot<0||leaders[slot]!=leaders[i]||ids[i]<=0||i>0&&ids[i]<=ids[i-1])
                throw new IllegalStateException("相似组成员已变化");
            group[i]=slot;
            size[slot]++;
        }
    }

    // The database format is a canonical, strictly ascending list of positive 64-bit IDs.
    // Fail the entire record on overflow, empty terms, duplicates or out-of-order members.
    private static long member(String value,int from,int end){
        if(from>=end||value.charAt(from)=='0')return -1;
        long id=0;
        for(int i=from;i<end;i++){
            int d=value.charAt(i)-'0';
            if(d<0||d>9||id>(Long.MAX_VALUE-d)/10)return -1;
            id=id*10+d;
        }
        return id;
    }

    /** May be called repeatedly with the same output bitset. Counts live for one signature only.
     * When cancelling, withhold all children of a matching source from the remaining sources. */
    boolean accumulate(String signature,BitSet targets,BitSet result){
        for(int i=0;i<used;i++)covered[touched[i]]=0;
        used=0;
        outside=false;
        if(signature==null)return false;
        long last=0;
        int lower=0;
        for(int from=0;;){
            int end=signature.indexOf(',',from);
            if(end<0)end=signature.length();
            long id=member(signature,from,end);
            if(id<=last)return false;
            last=id;
            int pos=lower<count&&ids[lower]==id?lower:Arrays.binarySearch(ids,lower,count,id);
            if(pos>=0){
                int slot=group[pos];
                if(covered[slot]++==0)touched[used++]=slot;
                lower=pos+1;
            }else{
                outside=true;
                lower=~pos;
            }
            if(end==signature.length())break;
            from=end+1;
        }
        if(targets!=null)for(int i=0;i<used;i++){
            int slot=touched[i];
            if(targets.get(slot)&&size[slot]>1&&covered[slot]==size[slot])return true;
        }
        for(int i=0;i<used;i++){
            int slot=touched[i];
            if(size[slot]>1&&covered[slot]==size[slot])result.set(slot);
        }
        return false;
    }

    /** Project only against the complete media identity table (including offline and hidden). */
    static String restrict(String signature,long[] all,BitSet related){
        if(signature==null)return null;
        StringBuilder kept=null;
        int total=0,lower=0;
        long last=0;
        for(int from=0;;){
            int end=signature.indexOf(',',from);
            if(end<0)end=signature.length();
            long id=member(signature,from,end);
            if(id<=last)return null;
            last=id;
            int slot=lower<all.length&&all[lower]==id?lower:Arrays.binarySearch(all,lower,all.length,id);
            if(slot>=0){
                if(related!=null)related.set(slot);
                if(kept!=null){
                    if(total!=0)kept.append(',');
                    kept.append(id);
                }
                total++;
                lower=slot+1;
            }else{
                lower=~slot;
                if(kept==null)kept=new StringBuilder(signature.substring(0,Math.max(0,from-1)));
            }
            if(end==signature.length())break;
            from=end+1;
        }
        return total<2?null:kept==null?signature:kept.toString();
    }
}
