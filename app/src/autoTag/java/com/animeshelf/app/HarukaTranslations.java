package com.animeshelf.app;

import android.content.Context;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;

/** Offline Chinese references matched to Haruka Base 448's original label indices. */
final class HarukaTranslations {
    private static String[] cached;

    static synchronized String[] load(Context context)throws IOException{
        if(cached!=null)return cached;
        List<AssistRank.Feature> vocabulary=AssistRank.load(context,AssistEngine.HARUKA);
        String[] references=new String[vocabulary.size()];
        try(BufferedReader reader=new BufferedReader(new InputStreamReader(
                context.getAssets().open("haruka-zh-reference.tsv"),StandardCharsets.UTF_8))){
            int previous=-1;
            for(String line;(line=reader.readLine())!=null;){
                int first=line.indexOf('\t'),second=line.indexOf('\t',first+1);
                if(first<=0||second<=first+1||second>=line.length()-1)
                    throw new IOException("Haruka 中文参考词表格式无效");
                int index=Integer.parseInt(line.substring(0,first));
                if(index<=previous||index>=vocabulary.size())
                    throw new IOException("Haruka 中文参考词表索引无效");
                AssistRank.Feature feature=vocabulary.get(index);
                if((feature.category!=0&&!AssistRank.role(feature))||!feature.key.equals(line.substring(first+1,second)))
                    throw new IOException("Haruka 中文参考词表与模型不匹配");
                references[index]=line.substring(second+1);
                previous=index;
            }
        }
        cached=references;
        return references;
    }
}
