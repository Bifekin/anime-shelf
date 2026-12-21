package com.animeshelf.app;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;

/** Prepare a read-only, fully validated proposal. The caller decides whether to merge it into the draft. */
final class AssistAcceptance {
    record Result(Map<String,AssistStore.Confirmation> choices,int tags,int images,int links,int skipped,
                  int conflicts,String summary,AssistRecommendationCache.ReviewRevision revision){
        boolean current(AssistStore store){return revision.equals(AssistRecommendationCache.reviewRevision(store));}
    }

    private AssistAcceptance(){}

    static boolean passes(int raw,int percent){
        return AssistCheckSelection.meets(raw,percent);
    }

    static Result prepare(AssistStore store,AssistSelectionIndex index,List<AssistRank.Row> rows,int percent,
                          Map<String,AssistStore.Confirmation> staged,Map<String,Set<Long>> excluded,
                          BooleanSupplier cancelled,IntConsumer progress){
        return prepare(store,index,rows,percent,staged,excluded,cancelled,progress,false,0);
    }

    static Result prepare(AssistStore store,AssistSelectionIndex index,List<AssistRank.Row> rows,int percent,
                          Map<String,AssistStore.Confirmation> staged,Map<String,Set<Long>> excluded,
                          BooleanSupplier cancelled,IntConsumer progress,boolean shortcut,int sourceFilter){
        if(shortcut&&rows.size()>1)throw new IllegalArgumentException("快捷加入仅限当前标签");
        if(percent<0||percent>100)throw new IllegalArgumentException("置信度应在 0 到 100 之间");
        check(cancelled);
        var before=AssistRecommendationCache.reviewRevision(store);
        Set<Long> protectedTags=new HashSet<>(),artistImages=new HashSet<>();
        for(var decision:staged.values()){
            protectedTags.add(decision.tag);
            if(decision.feature!=null&&decision.feature.startsWith("artist:"))
                for(var image:decision.images)artistImages.add(image.id);
        }
        Set<Long> ignoredTags=new HashSet<>();
        Set<String> ignoredFeatures=new HashSet<>();
        for(var ignore:store.ignores()){
            if(ignore.tag()>0)ignoredTags.add(ignore.tag());
            else ignoredFeatures.add(ignore.feature());
        }
        int total=0,unsupported=0,insufficient=0,protectedCount=0,conflicts=0,done=0;
        var candidates=new ArrayList<AssistStore.Confirmation>();
        Set<String> seen=new HashSet<>();
        for(var row:rows){
            check(cancelled);
            int size=row.scores.size();
            total+=size;
            boolean personal=shortcut&&row.scores.hasPersonal();
            if(row.tag<=0||!personal&&(row.feature==null||!AssistRank.linkable(row.feature))
                    ||AssistRank.reservedRating(row.title)||ignoredTags.contains(row.tag)||!seen.add(row.key())){
                unsupported+=size;
            }else if(protectedTags.contains(row.tag)||staged.containsKey(row.key())){
                protectedCount+=size;
            }else{
                boolean artist=row.feature!=null&&AssistRank.artist(row.feature);
                var blocked=excluded.getOrDefault(row.key(),Set.of());
                var blockedTarget=excluded.getOrDefault("t"+row.tag,Set.of());
                List<Models.MediaItem> images=new ArrayList<>();
                Map<Long,String> sources=new HashMap<>();
                for(int i=0;i<size;i++){
                    if(i%AssistStore.READ_PAGE==0)check(cancelled);
                    int raw=row.scores.rawAt(i);
                    String source=row.scores.sourceAt(i);
                    boolean example=personal&&(source==null||sourceFilter==AssistHomeState.PERSONAL)&&row.scores.fitAt(i)>=0;
                    if(example)source=null;
                    if(!example&&(source==null||!passes(raw,shortcut?0:percent))){insufficient++;continue;}
                    long id=row.scores.idAt(i);
                    if(blocked.contains(id)||blockedTarget.contains(id)||source!=null&&ignoredFeatures.contains(source)){
                        protectedCount++;
                        continue;
                    }
                    Models.MediaItem image=index.get(id);
                    if(image==null||image.hidden){unsupported++;continue;}
                    if(artist&&artistImages.contains(id)){conflicts++;continue;}
                    images.add(image);
                    if(source!=null)sources.put(id,source);
                }
                if(!images.isEmpty()){
                    byte[] marks=new byte[images.size()];
                    if(!shortcut)java.util.Arrays.fill(marks,AssistStore.Confirmation.HIGH);
                    else if(personal)for(int j=0;j<images.size();j++)
                        if(!sources.containsKey(images.get(j).id))marks[j]=AssistStore.Confirmation.PERSONAL;
                    candidates.add(new AssistStore.Confirmation(row.tag,
                            artist?row.feature.key():null,row.title,images,false,sources,marks));
                }
            }
            progress.accept(++done);
        }
        check(cancelled);
        // Use a single grouped validation, including cross-artist conflicts and fresh database identities.
        var approved=shortcut&&!candidates.isEmpty()&&rows.get(0).scores.hasPersonal()
                ?store.previewShortcut(candidates.get(0),cancelled)
                :store.previewBatch(candidates,Set.of(),cancelled);
        check(cancelled);
        var choices=new LinkedHashMap<String,AssistStore.Confirmation>();
        Set<Long> images=new HashSet<>(),tags=new HashSet<>();
        Map<String,Integer> counts=new LinkedHashMap<>();
        for(var choice:approved.decisions()){
            check(cancelled);
            String source=choice.sources.get(choice.images.get(0).id);
            boolean artist=choice.feature!=null&&choice.feature.startsWith("artist:");
            boolean role=source!=null&&source.startsWith("character:");
            String key=artist?choice.feature:(role?"ct":"t")+choice.tag;
            choices.put(key,choice);
            counts.merge(artist?"画师":role?"角色":"普通标签",choice.images.size(),Integer::sum);
            tags.add(choice.tag);
            for(var image:choice.images)images.add(image.id);
        }
        check(cancelled);
        if(!before.equals(AssistRecommendationCache.reviewRevision(store)))
            throw new IllegalStateException("推荐或图库已变化，请重新预览");
        int links=approved.total(),skipped=total-links;
        conflicts+=approved.conflicts();
        StringBuilder summary=new StringBuilder(shortcut?"快捷加入 · ":"高置信 ≥"+percent+"% · ")
                .append(tags.size()).append(" 个标签 · ").append(images.size()).append(" 张图片")
                .append("\n预计新增 ").append(links).append(" 条关联");
        for(var entry:counts.entrySet())summary.append("\n").append(entry.getKey()).append(" · ").append(entry.getValue()).append(" 条");
        if(skipped>0){
            summary.append("\n\n跳过 ").append(skipped).append(" 条");
            if(insufficient>0)summary.append("\n未达阈值或缺分 · ").append(insufficient);
            if(protectedCount>0)summary.append("\n已有草稿、人工排除或忽略 · ").append(protectedCount);
            if(conflicts>0)summary.append("\n画师冲突 · ").append(conflicts);
            int invalid=unsupported+approved.skipped()-approved.conflicts();
            if(invalid>0)summary.append("\n不适用、已有、重复或失效 · ").append(invalid);
        }
        return new Result(Collections.unmodifiableMap(choices),tags.size(),images.size(),links,skipped,
                conflicts,summary.toString(),before);
    }

    private static void check(BooleanSupplier cancelled){
        if(cancelled.getAsBoolean())throw new CancellationException("已取消准备");
    }
}
