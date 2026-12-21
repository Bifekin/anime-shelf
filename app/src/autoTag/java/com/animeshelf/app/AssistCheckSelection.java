package com.animeshelf.app;

import java.util.*;
import com.animeshelf.app.Models.MediaItem;

/** Temporary edits for one candidate. Filtering never creates a negative example. */
final class AssistCheckSelection {
    static final int ALL=0, SELECTED=1, UNSELECTED=2, UNTAGGED=3;
    static final int LOW_FIRST=0, HIGH_FIRST=1, LIBRARY=2;
    final Set<Long> selected=new LinkedHashSet<>();
    final Set<Long> included=new HashSet<>(),excluded=new HashSet<>();
    // A draft only records positives. Its complement is protected, never evidence of a negative.
    final Set<Long> manualRemovals=new HashSet<>();
    private final Set<Long> reselected=new HashSet<>();
    final Set<Long> extras=new LinkedHashSet<>();
    int filter,below,order,sample,offset;
    long anchor=-1;
    boolean initialized,joined,manual;
    private int lastSource;
    private Set<Long> sampleIds=Collections.emptySet();
    private Change undo;
    private record Change(Set<Long> selected,Set<Long> included,Set<Long> excluded,
                          Set<Long> manualRemovals,Set<Long> reselected,boolean manual){}
    boolean hasFilter(){return filter!=0||below!=0||sample!=0;}
    boolean canUndo(){return undo!=null;}
    static boolean meets(int score,int threshold){
        return score>=0&&score<=255&&100*score>=255*threshold;
    }

    void seed(List<MediaItem> images,AssistRank.Row row,AssistStore.Confirmation staged,Set<Long> prior){
        seed(images,row,staged,prior,0);
    }
    void seed(List<MediaItem> images,AssistRank.Row row,AssistStore.Confirmation staged,Set<Long> prior,int source){
        Set<Long> valid=new HashSet<>();
        for(MediaItem image:images)valid.add(image.id);
        if(!initialized||lastSource!=source){
            // A different source can expose a disjoint part of the same target. Keep
            // explicit picks and removals, but don't add staged, out-of-scope photos.
            boolean here=staged!=null&&(source==0||staged.images.stream().anyMatch(m->valid.contains(m.id)));
            if(here){
                for(MediaItem image:staged.images)if(valid.contains(image.id))selected.add(image.id);
                // Old drafts contain positive decisions only. Do not regenerate unselected defaults.
                for(MediaItem image:images)if(!selected.contains(image.id)&&row.scores.containsKey(image.id))
                    excluded.add(image.id);
                included.addAll(selected);
            }else for(MediaItem image:images)if(row.scores.containsKey(image.id))selected.add(image.id);
            if(manual)for(long id:included)if(valid.contains(id))selected.add(id);
            lastSource=source;
            initialized=true;
        }
        // An earlier confirmation can still exclude an image the user has just reselected.
        // Keep that local decision through a back step or recreation without changing the draft.
        if(!manual)reselected.clear();
        if(prior!=null)for(Long id:prior)if(!reselected.contains(id)||!selected.contains(id))excluded.add(id);
        selected.retainAll(valid);
        selected.removeAll(excluded);
        reselected.retainAll(selected);
        included.removeAll(excluded);
        manualRemovals.retainAll(valid);
        manualRemovals.retainAll(excluded);
        undo=null;
    }

    void toggle(long id,boolean pick){
        manual=true;
        if(pick){select(id);included.add(id);}
        else {selected.remove(id);included.remove(id);reselected.remove(id);excluded.add(id);manualRemovals.add(id);}
    }
    private void select(long id){
        selected.add(id);
        resetExclusion(id);
    }
    private void resetExclusion(long id){
        if(excluded.remove(id))reselected.add(id);
        manualRemovals.remove(id);
    }

    void viewer(Collection<Long> ids,List<MediaItem> valid){
        Set<Long> picks=new HashSet<>(ids);
        for(MediaItem image:valid)if(picks.contains(image.id)!=selected.contains(image.id))
            toggle(image.id,picks.contains(image.id));
    }

    private void remember(){
        undo=new Change(new LinkedHashSet<>(selected),new HashSet<>(included),new HashSet<>(excluded),
                new HashSet<>(manualRemovals),new HashSet<>(reselected),manual);
        manual=true;
    }
    void undo(){
        if(undo==null)return;
        selected.clear();selected.addAll(undo.selected);
        included.clear();included.addAll(undo.included);
        excluded.clear();excluded.addAll(undo.excluded);
        manualRemovals.clear();manualRemovals.addAll(undo.manualRemovals);
        reselected.clear();reselected.addAll(undo.reselected);
        manual=undo.manual;
        undo=null;
    }
    void reset(List<MediaItem> items,AssistRank.Row row){
        remember();
        selected.clear();included.clear();manualRemovals.clear();
        for(MediaItem image:items)if(row.scores.containsKey(image.id))select(image.id);
        excluded.clear();
        reselected.retainAll(selected);
    }
    void all(List<MediaItem> visible,boolean pick){
        remember();
        for(MediaItem image:visible){
            if(pick)select(image.id);
            else {selected.remove(image.id);resetExclusion(image.id);}
            included.remove(image.id);
        }
    }
    void supplement(List<MediaItem> items){
        remember();
        for(MediaItem image:items)if(!excluded.contains(image.id))toggle(image.id,true);
    }
    void high(List<MediaItem> visible,AssistRank.Row row,int percent){
        remember();
        for(MediaItem image:visible){
            long id=image.id;
            if(included.contains(id)||excluded.contains(id))continue;
            int raw=row.scores.rawScore(id);
            if(raw<0)continue;
            if(meets(raw,percent))selected.add(id);
            else {selected.remove(id);reselected.remove(id);}
        }
    }
    boolean matches(MediaItem image,AssistRank.Row row,Set<Long> existing){
        long id=image.id;
        if(filter==SELECTED&&!selected.contains(id)||filter==UNSELECTED&&selected.contains(id)
                ||filter==UNTAGGED&&existing.contains(id))return false;
        if(below==0&&sample==0)return true;
        int score=row.scores.rawScore(id);
        if(score<0)return false;
        if(below!=0&&meets(score,below))return false;
        return sample==0||!meets(score,80)||sampleIds.contains(id);
    }
    void sample(List<MediaItem> images,AssistRank.Row row){
        if(sample==0){sampleIds=Set.of();return;}
        // Deterministic spread over the current order. Prefer separate stacks when already known.
        List<Long> pool=new ArrayList<>();
        Set<Long> stacks=new HashSet<>();
        List<Long> repeated=new ArrayList<>();
        for(MediaItem image:images)if(meets(row.scores.rawScore(image.id),80)){
            if(image.stackId>0&&!stacks.add(image.stackId))repeated.add(image.id);
            else pool.add(image.id);
        }
        if(pool.size()<12)pool.addAll(repeated);
        sampleIds=new HashSet<>();
        int size=pool.size(),n=Math.min(12,size);
        for(int i=0;i<n;i++){
            int from=i*size/n,span=(i+1)*size/n-from;
            sampleIds.add(pool.get(from+Math.floorMod(row.key().hashCode()+sample-1,span)));
        }
    }
}
