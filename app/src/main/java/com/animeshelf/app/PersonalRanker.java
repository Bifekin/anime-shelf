package com.animeshelf.app;

import java.util.*;
import java.util.function.BooleanSupplier;
import com.animeshelf.app.AssistRank.Row;
import com.animeshelf.app.AssistRank.Profile;

/** Immutable per-pass matching plan. Workers keep only four extra results for each image. */
final class PersonalRanker {
    private record Target(Long tag,String key,String name,PersonalSamples pool,float threshold,int offset){}
    private final Target[] targets;
    private final PersonalSamples.Products index;

    PersonalRanker(TagDraft tags,Map<Long,PersonalSettings.Config> prefs,
                   Map<Long,PersonalSamples> pools,int vocabularySize,AssistRank.Result result){
        List<Target> active=new ArrayList<>();
        int offset=0;
        for(var e:pools.entrySet()){
            Long id=e.getKey();
            PersonalSamples pool=e.getValue();
            if(pool.denied)result.accessMiss=true;
            AssistRank.References references=pool.references();
            result.referenceIds.addAll(references.positive());
            result.referenceIds.addAll(references.negative());
            if(pool.positive.size()<2)continue;
            active.add(new Target(id,AssistRank.rowKey(id,null),tags.label(id),pool,prefs.get(id).threshold(),offset));
            offset+=pool.positive.size();
        }
        targets=active.toArray(new Target[0]);
        index=PersonalSamples.Products.create(active.stream().map(Target::pool).toArray(PersonalSamples[]::new),vocabularySize);
    }

    boolean active(){return targets.length!=0;}

    final class Worker {
        private final float[] products=index==null?null:new float[index.size];
        private final Target[] winners=new Target[AssistRank.PERSONAL_LIMIT];
        private final float[] scores=new float[AssistRank.PERSONAL_LIMIT];

        void add(Map<String,Row> rows,Profile query,long image,Set<Long> have,Set<Long> excluded,BooleanSupplier stopped){
            if(query.norm==0)return;
            if(index!=null)index.fill(query,products);
            int count=0;
            for(int i=0;i<targets.length;i++){
                if((i&127)==127&&stopped.getAsBoolean())return;
                Target t=targets[i];
                if(have.contains(t.tag)||excluded.contains(t.tag))continue;
                float fit=t.pool.match(query,t.threshold,products,t.offset);
                if(fit<0)continue;
                Row row=rows.get(t.key);
                // A model hit in this image is already retained. It consumes no extra slot.
                if(row!=null&&row.scores.idAt(row.scores.size()-1)==image){
                    row.add(image,Math.round(fit*205),-1,null,fit);
                    continue;
                }
                // Targets are visited by ID, so exact ties keep the lower tag ID.
                int pos=count;
                while(pos>0&&fit>scores[pos-1])pos--;
                if(pos>=scores.length)continue;
                int end=Math.min(count,scores.length-1);
                if(pos<end){
                    System.arraycopy(scores,pos,scores,pos+1,end-pos);
                    System.arraycopy(winners,pos,winners,pos+1,end-pos);
                }
                scores[pos]=fit;
                winners[pos]=t;
                if(count<scores.length)count++;
            }
            for(int p=0;p<count;p++){
                Target t=winners[p];
                Row row=rows.get(t.key);
                if(row==null){row=new Row(t.tag,null,t.name);rows.put(t.key,row);}
                row.add(image,Math.round(scores[p]*205),-1,null,scores[p]);
            }
        }
    }
}
