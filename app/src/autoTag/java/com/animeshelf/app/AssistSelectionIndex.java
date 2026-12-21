package com.animeshelf.app;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.List;
import java.util.Set;

/** One immutable index per validated selection. Database IDs are sparse, never bit positions. */
final class AssistSelectionIndex {
    private final long[] ids;
    private final int[] positions;
    private final List<Models.MediaItem> ordered;

    AssistSelectionIndex(List<Long> selection,List<Models.MediaItem> images){
        ids=new long[images.size()];
        int next=0;
        for(var image:images)ids[next++]=image.id;
        Arrays.sort(ids);
        Models.MediaItem[] byId=new Models.MediaItem[ids.length];
        for(var image:images)byId[Arrays.binarySearch(ids,image.id)]=image;
        positions=new int[ids.length];
        Arrays.fill(positions,-1);
        List<Models.MediaItem> scope=new ArrayList<>(ids.length);
        for(long id:selection){
            int slot=Arrays.binarySearch(ids,id);
            if(slot<0||positions[slot]>=0)continue;
            var image=byId[slot];
            if(image.offline||image.video||image.hidden)continue;
            positions[slot]=scope.size();
            scope.add(image);
        }
        ordered=Collections.unmodifiableList(scope);
    }

    List<Models.MediaItem> ordered(){return ordered;}

    int position(long id){
        int slot=Arrays.binarySearch(ids,id);
        return slot<0?-1:positions[slot];
    }

    Models.MediaItem get(long id){
        int at=position(id);
        return at<0?null:ordered.get(at);
    }

    List<Models.MediaItem> candidates(AssistRank.Row row,Set<Long> extra){
        var scores=row.scores;
        // Only dense hits justify walking both sorted arrays. Sparse labels probe their own IDs.
        BitSet include=new BitSet();
        if((long)scores.size()*8<ids.length){
            for(int i=0;i<scores.size();i++){
                int p=position(scores.idAt(i));
                if(p>=0)include.set(p);
            }
        }else{
            int i=0;
            for(int j=0;j<ids.length&&i<scores.size();j++){
                while(i<scores.size()&&scores.idAt(i)<ids[j])i++;
                if(i<scores.size()&&scores.idAt(i)==ids[j]&&positions[j]>=0)include.set(positions[j]);
            }
        }
        for(long id:extra){
            int p=position(id);
            if(p>=0)include.set(p);
        }
        List<Models.MediaItem> result=new ArrayList<>(include.cardinality());
        for(int p=include.nextSetBit(0);p>=0;p=include.nextSetBit(p+1))result.add(ordered.get(p));
        return result;
    }

    /** Read each score once. Equal scores keep gallery order even in descending mode. */
    void sort(List<Models.MediaItem> images,AssistRank.Row row,boolean ascending){
        if(images.size()<2)return;
        long[] keys=new long[images.size()];
        int i=0;
        for(var image:images){
            int p=position(image.id);
            if(p<0)throw new IllegalArgumentException("图片不在本次选区");
            int raw=AssistRank.ratingCandidate(row.feature)?-1:row.scores.rawScore(image.id);
            int bucket;
            if(raw>=0&&raw<=255)bucket=ascending?raw:255-raw;
            else{
                float match=row.scores.fit(image.id);
                bucket=match<0?Integer.MAX_VALUE:256+Math.round((ascending?match:1f-match)*1000000);
            }
            keys[i++]=((long)bucket<<32)|p;
        }
        Arrays.sort(keys);
        for(i=0;i<keys.length;i++)images.set(i,ordered.get((int)keys[i]));
    }
}
