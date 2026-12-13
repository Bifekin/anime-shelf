package com.animeshelf.app;

import android.content.Context;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/** Entries stay in model order, so each relevance bucket is already sorted. */
final class HarukaDictionaryIndex {
    enum QueryMode { AUTO, ZH_TO_EN, EN_TO_ZH }
    record Entry(int index,String english,String englishLower,String chinese,String chineseLower,int category) {}
    record Result(int total,List<Entry> entries) {}
    static final int LIMIT=200;
    private static HarukaDictionaryIndex cached;
    private final List<Entry> entries;

    static synchronized HarukaDictionaryIndex load(Context context) throws IOException {
        if(cached==null){
            String[] translations=HarukaTranslations.load(context);
            cached=new HarukaDictionaryIndex(AssistRank.load(context,AssistEngine.HARUKA),translations);
        }
        return cached;
    }

    private HarukaDictionaryIndex(List<AssistRank.Feature> vocabulary,String[] translations){
        List<Entry> rows=new ArrayList<>(vocabulary.size());
        for(var feature:vocabulary){
            String zh=translations[feature.id];
            if(zh==null)zh="";
            rows.add(new Entry(feature.id,feature.key,feature.label.toLowerCase(Locale.ROOT),
                    zh,zh.toLowerCase(Locale.ROOT),feature.category));
        }
        entries=Collections.unmodifiableList(rows);
    }

    private static int rank(String value,String term){
        int at=value.indexOf(term);
        if(at<0)return 3;
        if(at>0)return 2;
        return value.length()==term.length()?0:1;
    }

    Result search(String input,QueryMode mode){
        String term=input.trim().toLowerCase(Locale.ROOT);
        if(term.isEmpty())return new Result(entries.size(),List.of());
        String english=term.replace('_',' ');
        List<List<Entry>> buckets=List.of(new ArrayList<>(),new ArrayList<>(),new ArrayList<>());
        int count=0;
        for(Entry row:entries){
            int best=mode==QueryMode.ZH_TO_EN?3:rank(row.englishLower,english);
            if(mode!=QueryMode.EN_TO_ZH&&best!=0&&!row.chineseLower.isEmpty())
                best=Math.min(best,rank(row.chineseLower,term));
            if(best==3)continue;
            count++;
            var bucket=buckets.get(best);
            if(bucket.size()<LIMIT)bucket.add(row);
        }
        List<Entry> result=new ArrayList<>(Math.min(count,LIMIT));
        for(var bucket:buckets)result.addAll(bucket.subList(0,Math.min(bucket.size(),LIMIT-result.size())));
        return new Result(count,Collections.unmodifiableList(result));
    }
}
