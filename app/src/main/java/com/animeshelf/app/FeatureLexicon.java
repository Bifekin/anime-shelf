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
    private static final int MAX_CACHE_ENTRIES=32, MAX_CACHE_ENTRY_IDS=2048, MAX_CACHE_TOTAL_IDS=8192;
    static final AssistEngine ENGINE=AssistEngine.HARUKA;
    private static final Pattern SPACES=Pattern.compile("[_\\s\\p{Z}]+");
    private static volatile FeatureLexicon shared;
    final AssistRank.Feature[] words;
    final String fingerprint;
    private final String[] labels,translations,chinese;
    private final LinkedHashMap<CacheKey,Matches> cache=new LinkedHashMap<>(32,.75f,true);
    private int cachedIds;
    private record CacheKey(String term,boolean containsOnly){}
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

    String baseNotice(){return chinese==null?"中文译名不可用，仅查原文":"";}

    Matches find(String text,CancellationSignal signal){
        signal.throwIfCanceled();
        String term=normalize(text);
        if(term.isEmpty())return new Matches(new int[0],false,"请输入模型特征原文或译名");
        CacheKey key=new CacheKey(term,false);
        Matches hit=getCached(key);
        if(hit!=null)return hit;
        Matches found=findNormalized(term,signal);
        signal.throwIfCanceled();
        putCached(key,found);
        return found;
    }

    /** Full exact-first dictionary scan. Never rejects broad fuzzy queries at a fixed count limit. */
    Matches findNormalized(String term,CancellationSignal signal){
        int[] subset=new int[32];
        int n=0;
        int[] exact=new int[4];
        int en=0;
        for(int i=0;i<words.length;i++){
            if((i&511)==0)signal.throwIfCanceled();
            String label=labels[i],zh=translations[i];
            if(label==null)continue;
            if(term.equals(label)||term.equals(zh)){
                if(en==exact.length)exact=Arrays.copyOf(exact,exact.length*2);
                exact[en++]=i;
            }else if(en==0&&(label.contains(term)||zh!=null&&zh.contains(term))){
                if(n==subset.length)subset=Arrays.copyOf(subset,subset.length*2);
                subset[n++]=i;
            }
        }
        String notice=baseNotice();
        if(en>0){
            int[] ids=Arrays.copyOf(exact,en);
            if(en==1&&term.codePointCount(0,term.length())==1&&AssistRank.role(words[ids[0]]))
                notice="匹配角色 · "+words[ids[0]].label;
            else if(en>1)notice="同名特征 "+en+" 个";
            return new Matches(ids,true,notice);
        }
        return new Matches(Arrays.copyOf(subset,n),false,notice);
    }

    /** All non-exact contains matches, used only after exact matches are confirmed empty in scope. */
    int[] findContains(String text,CancellationSignal signal){
        signal.throwIfCanceled();
        String term=normalize(text);
        if(term.isEmpty())return new int[0];
        CacheKey key=new CacheKey(term,true);
        Matches hit=getCached(key);
        if(hit!=null)return hit.ids;
        int[] subset=new int[32];
        int n=0;
        for(int i=0;i<words.length;i++){
            if((i&511)==0)signal.throwIfCanceled();
            String label=labels[i],zh=translations[i];
            if(label==null)continue;
            if(term.equals(label)||term.equals(zh))continue;
            if(label.contains(term)||zh!=null&&zh.contains(term)){
                if(n==subset.length)subset=Arrays.copyOf(subset,subset.length*2);
                subset[n++]=i;
            }
        }
        signal.throwIfCanceled();
        int[] ids=Arrays.copyOf(subset,n);
        putCached(key,new Matches(ids,false,""));
        return ids;
    }

    private Matches getCached(CacheKey key){
        synchronized(cache){return cache.get(key);}
    }

    private void putCached(CacheKey key,Matches found){
        if(key.term.length()>300||found.ids.length>MAX_CACHE_ENTRY_IDS)return;
        synchronized(cache){
            Matches old=cache.put(key,found);
            if(old!=null)cachedIds-=old.ids.length;
            cachedIds+=found.ids.length;
            Iterator<Map.Entry<CacheKey,Matches>> it=cache.entrySet().iterator();
            while((cache.size()>MAX_CACHE_ENTRIES||cachedIds>MAX_CACHE_TOTAL_IDS)&&it.hasNext()){
                cachedIds-=it.next().getValue().ids.length;
                it.remove();
            }
        }
    }

    int cachedEntryCount(){synchronized(cache){return cache.size();}}
    int cachedIdTotal(){synchronized(cache){return cachedIds;}}

    String describe(int id){
        var f=words[id];
        String type=AssistRank.artist(f)?"画师":AssistRank.role(f)?"角色":"普通";
        String zh=chinese==null?null:chinese[id];
        return type+" · "+f.key+(zh==null?"":"（"+zh+"）");
    }
}
