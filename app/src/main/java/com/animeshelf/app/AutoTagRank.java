package com.animeshelf.app;

import android.database.Cursor;
import java.util.*;
import java.util.function.BooleanSupplier;

/** Positive-only retrieval. Scores measure resemblance, not probability or a negative label. */
public final class AutoTagRank {
    static final int MAX_EXAMPLES=16, SAMPLE=384, LIMIT=120;
    record Vector(long id,String digest,byte[] values) {}
    record Hit(long id,String digest,float score) {}
    record Result(List<Models.MediaItem> images,int examples,int matched) {}

    public static byte[] quantize(float[] source){
        if(source.length!=AutoTagStore.DIMS)throw new IllegalArgumentException("视觉模型输出尺寸不符");
        return quantizeUnit(source);
    }
    public static byte[] quantizeUnit(float[] source){
        double length=0;for(float f:source)length+=(double)f*f;
        if(!Double.isFinite(length)||length==0)throw new IllegalArgumentException("视觉模型没有生成有效特征");
        byte[] vector=new byte[source.length];double scale=127/Math.sqrt(length);
        for(int i=0;i<vector.length;i++)vector[i]=(byte)Math.round(source[i]*scale);
        return vector;
    }
    static float norm(byte[] values){
        int sum=0;for(byte v:values)sum+=v*v;
        return (float)Math.sqrt(sum);
    }
    static int dot(byte[] a,byte[] b){
        int sum=0;for(int i=0;i<a.length;i++)sum+=a[i]*b[i];return sum;
    }
    static List<Vector> diverse(List<Vector> candidates){
        if(candidates.isEmpty())return Collections.emptyList();
        List<Vector> examples=new ArrayList<>();int size=candidates.size();
        float[] norms=new float[size],nearest=new float[size];
        for(int i=0;i<size;i++)norms[i]=norm(candidates.get(i).values);
        int next=0;Arrays.fill(nearest,-1);
        while(next>=0&&examples.size()<MAX_EXAMPLES){
            Vector example=candidates.get(next);examples.add(example);
            float length=norms[next];nearest[next]=1;next=-1;float lowest=.94f;
            for(int i=0;i<size;i++){
                if(nearest[i]>=.94f)continue;
                nearest[i]=Math.max(nearest[i],dot(example.values,candidates.get(i).values)/(length*norms[i]));
                if(nearest[i]<lowest){lowest=nearest[i];next=i;}
            }
        }
        return examples;
    }
    private static Vector read(Cursor cursor){
        byte[] values=cursor.getBlob(2);return values==null||values.length!=AutoTagStore.DIMS||norm(values)==0?
                null:new Vector(cursor.getLong(0),cursor.getString(1),values);
    }
    static Result rank(AutoTagStore store,LibraryQuery query,long tag,List<Long> chosen,BooleanSupplier cancelled){
        return rank(store,query,tag,chosen,Collections.emptySet(),cancelled);
    }
    static Result rank(AutoTagStore store,LibraryQuery query,long tag,List<Long> chosen,Set<Long> sessionSkipped,BooleanSupplier cancelled){
        SmartRule.Sql library=store.scope(new LibraryQuery()),scope=store.scope(query);
        List<Vector> sampled=new ArrayList<>();Random random=new Random(tag);int seen=0;
        try(Cursor c=store.vectors(library,tag,true,chosen)){
            while(c.moveToNext()){
                if(cancelled.getAsBoolean())return new Result(List.of(),0,0);
                Vector vector=read(c);if(vector==null)continue;seen++;
                if(sampled.size()<SAMPLE)sampled.add(vector);else{int replace=random.nextInt(seen);if(replace<SAMPLE)sampled.set(replace,vector);}
            }
        }
        List<Vector> examples=diverse(sampled);
        if(examples.isEmpty())return new Result(List.of(),0,0);
        float[] inverse=new float[examples.size()];
        Set<String> exampleDigests=new HashSet<>();Set<Long> selected=new HashSet<>(chosen);
        for(int i=0;i<examples.size();i++){Vector v=examples.get(i);inverse[i]=1/norm(v.values);exampleDigests.add(v.digest);}
        Comparator<Hit> order=Comparator.comparingDouble(Hit::score).thenComparing(Comparator.comparingLong(Hit::id).reversed());
        PriorityQueue<Hit> best=new PriorityQueue<>(order);
        int matched=0;
        try(Cursor c=store.vectors(scope,tag,false,List.of())){
            while(c.moveToNext()){
                if(cancelled.getAsBoolean())return new Result(List.of(),0,0);
                Vector candidate=read(c);if(candidate==null||selected.contains(candidate.id)||sessionSkipped.contains(candidate.id))continue;
                float max=-1,second=-1,length=norm(candidate.values);
                for(int i=0;i<examples.size();i++){
                    float similarity=dot(candidate.values,examples.get(i).values)*inverse[i]/length;
                    if(similarity>max){second=max;max=similarity;}else second=Math.max(second,similarity);
                }
                // Keep single-mode matches while giving a small preference to agreement across diverse examples.
                float score=examples.size()==1?max:.86f*max+.14f*second;
                if(exampleDigests.contains(candidate.digest))score=1;
                matched++;
                Hit hit=new Hit(candidate.id,candidate.digest,score);
                if(best.size()<LIMIT)best.add(hit);
                else if(order.compare(hit,best.peek())>0){best.poll();best.add(hit);}
            }
        }
        List<Hit> hits=new ArrayList<>(best);hits.sort(order.reversed());
        List<Long> ids=new ArrayList<>();for(Hit hit:hits)ids.add(hit.id);
        Map<Long,Models.MediaItem> byId=new HashMap<>();for(Models.MediaItem item:store.media(ids))byId.put(item.id,item);
        List<Models.MediaItem> result=new ArrayList<>();
        for(long id:ids)if(byId.containsKey(id))result.add(byId.get(id));
        return new Result(result,examples.size(),matched);
    }
}
