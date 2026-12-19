package com.animeshelf.app;

import android.database.Cursor;
import com.animeshelf.app.hidden.HiddenPrefs;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Read-only suggestions. Never expand the authorization scope or feed manual additions back as votes. */
final class AssistStackSuggestions {
    record Result(List<Models.MediaItem> eligible,List<Models.MediaItem> majority,
                  int stacks,int majorityStacks,int conflicts){}
    private static final Result EMPTY=new Result(List.of(),List.of(),0,0,0);
    private AssistStackSuggestions(){}

    static Result load(AssistStore store,AssistSelectionIndex index,AssistRank.Row row,long tag,
                       Set<Long> manualExclusions){
        if(tag<=0||AssistRank.ratingCandidate(row.feature)||row.tag>0&&row.tag!=tag)return EMPTY;
        long visibility=HiddenPrefs.visibilityRevision(),epoch=store.library.fileEpoch();
        Models.Tag target=store.library.getTag(tag);
        if(target==null||AssistRank.reservedRating(target.name))return EMPTY;
        boolean artist=row.feature!=null&&AssistRank.artist(row.feature);
        boolean character=row.feature!=null&&AssistRank.role(row.feature);
        String feature=row.feature==null?"":row.feature.key();
        var mappings=store.mappings();
        Long mapped=mappings.get(feature);
        if(mapped!=null&&mapped!=tag)return EMPTY;
        for(var ignored:store.ignores())
            if(ignored.tag()==tag||feature.equals(ignored.feature()))return EMPTY;
        boolean allowMajority=(artist||character)&&mapped!=null;
        Set<Long> authors=artist?AssistRank.artistTags(store,TagDraft.load(store.library,List.of())):Set.of();
        List<Long> hits=new ArrayList<>();
        for(int i=0;i<row.scores.size();i++){
            long id=row.scores.idAt(i);
            var image=index.get(id);
            if(image!=null&&!image.hidden&&!manualExclusions.contains(id))hits.add(id);
        }
        // Membership can change after opening recommendations. Resolve it from the live index.
        Set<Long> stackIds=new LinkedHashSet<>();
        for(int start=0;start<hits.size();start+=StackRepository.PAGE){
            var part=hits.subList(start,Math.min(start+StackRepository.PAGE,hits.size()));
            try(Cursor cursor=store.db().rawQuery("SELECT DISTINCT stack_id FROM media_stack_items WHERE media_id IN("
                    +StackRepository.marks(part.size())+")",StackRepository.args(part))){
                while(cursor.moveToNext())stackIds.add(cursor.getLong(0));
            }
        }
        if(stackIds.isEmpty())return EMPTY;
        List<Long> stacks=new ArrayList<>(stackIds);
        List<Models.MediaItem> manual=new ArrayList<>(),batch=new ArrayList<>();
        int count=0,majorityCount=0,conflicts=0;
        for(int start=0;start<stacks.size();start+=StackRepository.PAGE){
            var part=stacks.subList(start,Math.min(start+StackRepository.PAGE,stacks.size()));
            var members=members(store,index,tag,feature,part);
            var blocked=artist?artistConflicts(store,members,authors):Set.<Long>of();
            for(var group:members.values()){
                int available=0,original=0,matched=0;
                List<Models.MediaItem> extra=new ArrayList<>();
                for(var image:group){
                    long id=image.id;
                    if(blocked.contains(id)){
                        if(!row.scores.containsKey(id))conflicts++;
                        continue;
                    }
                    available++;
                    if(manualExclusions.contains(id))continue;
                    if(row.scores.containsKey(id)){
                        String source=row.scores.source(id);
                        // An old inference or an implicit match is not an explicit vote for propagation.
                        if(source!=null&&mappings.containsKey(source)&&mappings.get(source)!=tag)continue;
                        matched++;
                        if(allowMajority&&row.scores.rawScore(id)>=0&&source!=null&&
                                source.startsWith(artist?"artist:":"character:")&&mappings.getOrDefault(source,0L)==tag)
                            original++;
                    }else extra.add(image);
                }
                if(matched==0||extra.isEmpty())continue;
                count++;
                manual.addAll(extra);
                if(available>=3&&original>=2&&5L*original>=4L*available){
                    majorityCount++;
                    batch.addAll(extra);
                }
            }
        }
        if(visibility!=HiddenPrefs.visibilityRevision()||epoch!=store.library.fileEpoch())
            throw new IllegalStateException("图库或显示范围已变化，请重新查看同叠图片");
        return new Result(List.copyOf(manual),List.copyOf(batch),count,majorityCount,conflicts);
    }

    private static Map<Long,List<Models.MediaItem>> members(AssistStore store,AssistSelectionIndex index,
                                                           long tag,String feature,List<Long> part){
        Map<Long,List<Models.MediaItem>> groups=new LinkedHashMap<>();
        String sql="SELECT "+AutoTagStore.VERSION_COLUMNS+",si.stack_id FROM media_stack_items si"
                +" CROSS JOIN media m ON m.id=si.media_id AND m.stack_id=si.stack_id"
                +" WHERE si.stack_id IN("+StackRepository.marks(part.size())+") AND "+AutoTagStore.visible()
                +" AND m.hidden=0 AND NOT EXISTS(SELECT 1 FROM stack_reconcile r WHERE r.stack_id=si.stack_id)"
                +" AND NOT EXISTS(SELECT 1 FROM media_tags t WHERE t.media_id=m.id AND t.tag_id=?)"
                +" AND NOT EXISTS(SELECT 1 FROM autotag_excluded e WHERE e.media_id=m.id AND e.tag_id=?)"
                +" AND NOT EXISTS(SELECT 1 FROM assist_rejected r WHERE r.media_id=m.id AND"
                +" (r.feature=? OR r.feature IN(SELECT feature FROM assist_mapping WHERE tag_id=?)))"
                +" ORDER BY si.stack_id,si.sort_order,m.id";
        String destination=Long.toString(tag);
        List<String> args=new ArrayList<>(List.of(StackRepository.args(part)));
        args.addAll(List.of(destination,destination,feature,destination));
        try(Cursor cursor=store.db().rawQuery(sql,args.toArray(new String[0]))){
            while(cursor.moveToNext()){
                var image=index.get(cursor.getLong(0));
                if(image==null||image.hidden||!AutoTagStore.Version.read(cursor).matches(image))continue;
                groups.computeIfAbsent(cursor.getLong(7),ignored->new ArrayList<>()).add(image);
            }
        }
        return groups;
    }

    private static Set<Long> artistConflicts(AssistStore store,Map<Long,List<Models.MediaItem>> groups,
                                             Set<Long> authors){
        List<Long> ids=new ArrayList<>();
        for(var members:groups.values())for(var image:members)ids.add(image.id);
        Set<Long> conflicts=new HashSet<>();
        for(int start=0;start<ids.size();start+=AssistStore.READ_PAGE){
            var part=ids.subList(start,Math.min(start+AssistStore.READ_PAGE,ids.size()));
            try(Cursor rows=store.db().rawQuery("SELECT media_id,tag_id FROM media_tags WHERE media_id IN("
                    +StackRepository.marks(part.size())+")",StackRepository.args(part))){
                while(rows.moveToNext())if(authors.contains(rows.getLong(1)))conflicts.add(rows.getLong(0));
            }
        }
        return conflicts;
    }
}
