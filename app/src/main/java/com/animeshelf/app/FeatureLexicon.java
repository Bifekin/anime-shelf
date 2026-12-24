package com.animeshelf.app;

import android.content.Context;
import android.os.CancellationSignal;
import java.io.IOException;
import java.util.*;
import java.util.regex.Pattern;
import java.util.zip.CRC32;

/** Process-local dictionary. Only the installed model and its assets own these IDs. */
final class FeatureLexicon {
    static final int LIMIT=256;
    static final AssistEngine ENGINE=AssistEngine.HARUKA;
    private static final Pattern SPACES=Pattern.compile("[_\\s\\p{Z}]+");
    private static volatile FeatureLexicon shared;
    final AssistRank.Feature[] words;
    final String fingerprint;
    private final String[] labels,translations,chinese;
    private final LinkedHashMap<String,Matches> cache=new LinkedHashMap<>(32,.75f,true);
    record Matches(int[] ids,boolean exact,String notice){}

    static String normalize(String term){
        return SPACES.matcher(term).replaceAll(" ").trim().toLowerCase(Locale.ROOT);
    }

    static FeatureLexicon get(Context context,CancellationSignal signal){
        FeatureLexicon value=shared;
        if(value!=null)return value;
        synchronized(FeatureLexicon.class){
            signal.throwIfCanceled();
            if(shared==null)try{shared=new FeatureLexicon(context,signal);}
            catch(IOException|NumberFormatException e){throw new IllegalStateException("模型词表不可用，请检查安装包",e);}
            return shared;
        }
    }

    private FeatureLexicon(Context context,CancellationSignal signal)throws IOException{
        words=AssistRank.load(context,ENGINE).toArray(new AssistRank.Feature[0]);
        signal.throwIfCanceled();
        String[] refs;
        try{refs=HarukaTranslations.load(context);}
        catch(IOException|NumberFormatException unavailable){refs=null;}
        chinese=refs;
        labels=new String[words.length];
        translations=new String[words.length];
        CRC32 crc=new CRC32();
        for(var f:words){
            if((f.id&511)==0)signal.throwIfCanceled();
            crc.update(f.category);
            for(int j=0;j<f.key.length();j++){
                int ch=f.key.charAt(j);
                crc.update(ch);crc.update(ch>>>8);
            }
            crc.update(0);
            if(!AssistRank.linkable(f))continue;
            labels[f.id]=normalizedLabel(f.label);
            if(refs!=null&&refs[f.id]!=null)translations[f.id]=normalizedLabel(refs[f.id]);
        }
        // Changing a reference translation never changes the postings.
        fingerprint=ENGINE.id+"/"+crc.getValue()+"/"+AssistStore.CANDIDATE_FORMAT+"/"+AssistRank.MAPPING_VERSION;
    }

    private static String normalizedLabel(String value){
        String lower=value.toLowerCase(Locale.ROOT);
        return lower.indexOf('_')<0&&!lower.contains("  ")?lower:normalize(lower);
    }

    Matches find(String text,CancellationSignal signal){
        signal.throwIfCanceled();
        String term=normalize(text);
        if(term.isEmpty())return new Matches(new int[0],false,"请输入模型特征原文或译名");
        synchronized(cache){
            Matches hit=cache.get(term);
            if(hit!=null)return hit;
        }
        Matches found=findNormalized(term,LIMIT,signal);
        signal.throwIfCanceled();
        // At most 32 keys of 300 UTF-16 units and 256 numeric IDs each.
        if(term.length()<=300&&found.ids.length<=LIMIT)synchronized(cache){
            cache.put(term,found);
            if(cache.size()>32)cache.remove(cache.keySet().iterator().next());
        }
        return found;
    }

    Matches findNormalized(String term,int limit,CancellationSignal signal){
        int[] subset=new int[limit];
        int n=0;
        List<Integer> exact=new ArrayList<>();
        for(int i=0;i<words.length;i++){
            if((i&511)==0)signal.throwIfCanceled();
            String label=labels[i],zh=translations[i];
            if(label==null)continue;
            if(term.equals(label)||term.equals(zh))exact.add(i);
            else if(exact.isEmpty()&&n<=limit&&(label.contains(term)||zh!=null&&zh.contains(term))){
                if(n<limit)subset[n]=i;
                n++;
            }
        }
        String notice=chinese==null?"中文译名不可用，仅查原文":"";
        if(!exact.isEmpty()){
            int[] ids=exact.stream().mapToInt(Integer::intValue).toArray();
            if(ids.length==1&&term.codePointCount(0,term.length())==1&&AssistRank.role(words[ids[0]]))
                notice="匹配角色 · "+words[ids[0]].label;
            else if(ids.length>1)notice="同名特征 "+ids.length+" 个";
            return new Matches(ids,true,notice);
        }
        if(n>limit)throw new IllegalArgumentException("匹配的模型特征太多，请补充关键词");
        return new Matches(Arrays.copyOf(subset,n),false,notice);
    }

    String describe(int id){
        var f=words[id];
        String type=AssistRank.artist(f)?"画师":AssistRank.role(f)?"角色":"普通";
        String zh=chinese==null?null:chinese[id];
        return type+" · "+f.key+(zh==null?"":"（"+zh+"）");
    }
}
