package com.animeshelf.app;

import android.content.Context;
import java.io.IOException;
import java.util.*;
import java.util.function.BooleanSupplier;

import com.animeshelf.app.MappingStore.Snapshot;
import com.animeshelf.app.MappingStore.Target;

/** Per mapping screen. Lists are detached from the views and safe to filter on a worker. */
final class MappingIndex {
    record Word(String key,String label,String translation,int type) {}
    record Group(Target tag,List<Word> words,int total) {}
    record Query(String text,int type,int source,boolean multi,boolean ignored,String sort,boolean asc) {}

    private static final Comparator<Word> BY_WORD=Comparator.comparing(Word::label,String.CASE_INSENSITIVE_ORDER)
            .thenComparing(Word::key);
    private static final Comparator<Target> BY_TAG=Comparator.comparing(Target::name,String.CASE_INSENSITIVE_ORDER)
            .thenComparingLong(Target::id);

    private static String fold(String text){
        return text.trim().replace('_',' ').toLowerCase(Locale.ROOT);
    }

    /** Lazily prepare the full list only for reverse lookup or inferred mappings.
     * Keep the original vocabulary's label and key strings, normalized translations and
     * ordering across edits. There is no dependency here on the media selection. */
    private static final class Dictionary {
        final List<AssistRank.Feature> vocabulary;
        final String[] chinese;
        volatile Map<String,Word> lookup;
        volatile List<Word> ordered;
        // Most Haruka names and translations are already lowercase.
        final Map<String,String> normalizedTranslations=new HashMap<>();

        Dictionary(Context c,AssistEngine engine){
            List<AssistRank.Feature> features=List.of();
            String[] references=null;
            try{
                features=AssistRank.load(c,engine);
                if(engine==AssistEngine.HARUKA)references=HarukaTranslations.load(c);
            }catch(IOException|NumberFormatException ignored){
                // Keep original labels if only the optional translation table is unreadable.
            }
            vocabulary=features;
            chinese=references;
        }
        Word make(AssistRank.Feature feature){
            String reference=chinese==null?null:chinese[feature.id];
            int type=AssistRank.role(feature)?2:AssistRank.artist(feature)?3:1;
            return new Word(feature.key(),feature.label,reference==null?"":reference,type);
        }
        synchronized boolean prepare(BooleanSupplier stopped){
            if(ordered!=null)return true;
            Map<String,Word> byKey=new HashMap<>(vocabulary.size());
            List<Word> all=new ArrayList<>(vocabulary.size());
            for(var feature:vocabulary){
                if(stopped.getAsBoolean())return false;
                if(!AssistRank.linkable(feature))continue;
                Word word=make(feature);
                String original=word.translation();
                String lower=fold(original);
                if(!original.equals(lower))normalizedTranslations.put(original,lower);
                byKey.put(word.key(),word);
                all.add(word);
            }
            all.sort(BY_WORD);
            lookup=byKey;
            ordered=Collections.unmodifiableList(all);
            return true;
        }
    }

    private final Dictionary dictionary;
    private final Snapshot snapshot;
    private final Map<String,Integer> changed;
    private final List<Long> recent;
    private final Map<Long,String> targetSearch;
    private final List<Target> editable;
    private final Map<String,Word> explicitWords=new HashMap<>();
    private final Map<Long,Target> missingTags=new HashMap<>();
    private final Map<Long,List<Word>> manual;
    private final List<Word> legacy=new ArrayList<>();
    private final Map<String,String> legacyNames=new HashMap<>();
    private final Map<String,String> explicitTranslations=new HashMap<>();
    private volatile Map<String,Target> inferred;
    private volatile Map<Long,List<Word>> linked;
    private volatile List<Word> byFeature,byTag,byCount;

    MappingIndex(Context context,AssistStore store,Snapshot snapshot){
        this(new Dictionary(context,store.engine),null,snapshot,List.of());
    }

    MappingIndex(MappingIndex prior,Snapshot snapshot){
        this(prior,snapshot,List.of());
    }

    MappingIndex(MappingIndex prior,Snapshot snapshot,List<MappingStore.Change> undo){
        this(prior.dictionary,prior,snapshot,undo);
    }

    private MappingIndex(Dictionary dictionary,MappingIndex prior,Snapshot snapshot,List<MappingStore.Change> undo){
        this.dictionary=dictionary;
        this.snapshot=snapshot;
        // Only successful edits count. An undo is also an edit during this visit.
        if(undo.isEmpty()){
            changed=prior==null?Map.of():prior.changed;
            recent=prior==null?List.of():prior.recent;
        }else{
            changed=new HashMap<>(prior.changed);
            int sequence=prior.changed.isEmpty()?1:Collections.max(prior.changed.values())+1;
            var targets=new LinkedHashSet<Long>();
            for(var delta:undo){
                changed.put(delta.key(),sequence);
                Target now=delta.before().explicit();
                if(now!=null&&targets.size()<20)targets.add(now.id());
            }
            for(long id:prior.recent){
                if(targets.size()>=20)break;
                targets.add(id);
            }
            recent=List.copyOf(targets);
        }
        if(prior!=null&&snapshot.tags.equals(prior.snapshot.tags)&&snapshot.search.equals(prior.snapshot.search)){
            targetSearch=prior.targetSearch;
            editable=prior.editable;
            inferred=prior.inferred; // inferred independently of explicit overrides
        }else{
            targetSearch=new HashMap<>();
            editable=new ArrayList<>();
            for(Target tag:snapshot.tags.values()){
                targetSearch.put(tag.id(),fold(snapshot.search.getOrDefault(tag.id(),tag.name())));
                if(!AssistRank.reservedRating(tag.name()))editable.add(tag);
            }
            editable.sort(BY_TAG);
        }
        // The default manual page needs only linked labels and does not build a
        // searchable copy of 90k terms. Reuse known entries when editing a group.
        Map<String,Word> lookup=dictionary.lookup;
        Map<String,Word> available=lookup!=null?lookup:prior==null?Map.of():prior.explicitWords;
        Set<String> missing=new HashSet<>();
        for(String key:snapshot.explicit.keySet()){
            Word word=available.get(key);
            if(word==null)missing.add(key);
            else explicitWords.put(key,word);
        }
        if(!missing.isEmpty()&&lookup==null){
            for(var feature:dictionary.vocabulary){
                if(AssistRank.linkable(feature)&&missing.remove(feature.key())){
                    explicitWords.put(feature.key(),dictionary.make(feature));
                    if(missing.isEmpty())break;
                }
            }
        }
        for(String key:missing)explicitWords.put(key,new Word(key,key.replace('_',' '),"",4));
        Map<Long,List<Word>> grouped=new HashMap<>();
        snapshot.explicit.forEach((key,tag)->{
            Word word=explicitWords.get(key);
            if(!snapshot.tags.containsKey(tag.id()))missingTags.put(tag.id(),tag);
            if(word.type()==4){
                legacy.add(word);
                legacyNames.put(key,fold(key));
            }else if(!word.translation().isEmpty()){
                explicitTranslations.put(key,fold(word.translation()));
            }
            grouped.computeIfAbsent(tag.id(),x->new ArrayList<>()).add(word);
        });
        manual=orderedGroups(grouped);
    }

    boolean available(){return !dictionary.vocabulary.isEmpty();}
    boolean hasChanges(){return !changed.isEmpty();}
    boolean recent(Target tag){return recent.contains(tag.id());}
    Word word(String key){
        Word word=explicitWords.get(key);
        return word!=null||dictionary.lookup==null?word:dictionary.lookup.get(key);
    }
    List<Word> manual(long id){return manual.getOrDefault(id,List.of());}
    private Target tag(long id){return snapshot.tags.getOrDefault(id,missingTags.get(id));}
    private Map<Long,List<Word>> orderedGroups(Map<Long,List<Word>> groups){
        List<Long> ids=new ArrayList<>(groups.keySet());
        ids.sort(Comparator.comparing(this::tag,BY_TAG));
        Map<Long,List<Word>> result=new LinkedHashMap<>();
        for(long id:ids){
            List<Word> members=groups.get(id);
            members.sort(BY_WORD);
            result.put(id,List.copyOf(members));
        }
        return result;
    }
    private boolean matches(Target target,String term){
        String name=targetSearch.get(target.id());
        return (name==null?fold(target.name()):name).contains(term);
    }

    private boolean prepare(BooleanSupplier stopped){
        if(stopped.getAsBoolean()||!dictionary.prepare(stopped))return false;
        if(inferred==null){
            Map<String,Target> found=new HashMap<>();
            if(!snapshot.tags.isEmpty()){
                for(Word w:dictionary.ordered){
                    if(stopped.getAsBoolean())return false;
                    Target target=snapshot.link(w.key()).inferred();
                    if(target!=null)found.put(w.key(),target);
                }
            }
            inferred=found;
        }
        return !stopped.getAsBoolean();
    }

    private Target effective(Word word){
        Target manual=snapshot.explicit.get(word.key());
        return manual!=null?manual:inferred.get(word.key());
    }

    private Map<Long,List<Word>> groupsByTarget(BooleanSupplier stopped){
        if(linked!=null)return linked;
        Map<Long,List<Word>> found=new HashMap<>();
        manual.forEach((id,words)->found.put(id,new ArrayList<>(words)));
        for(var entry:inferred.entrySet()){
            if(stopped.getAsBoolean())return Map.of();
            if(!snapshot.explicit.containsKey(entry.getKey()))
                found.computeIfAbsent(entry.getValue().id(),id->new ArrayList<>()).add(word(entry.getKey()));
        }
        linked=orderedGroups(found);
        return linked;
    }

    private boolean accepts(Query q,Word word,Target target){
        if(q.type()!=0&&word.type()!=q.type())return false;
        if(q.multi()&&(target==null||manual(target.id()).size()<2))return false;
        if(q.ignored()&&!snapshot.ignoredFeatures.contains(word.key())
                &&(target==null||!snapshot.ignoredTags.contains(target.id())))return false;
        return switch(q.source()){
            case 1 -> snapshot.explicit.containsKey(word.key());
            case 2 -> target!=null&&!snapshot.explicit.containsKey(word.key());
            case 3 -> target==null;
            case 4 -> !snapshot.explicit.containsKey(word.key());
            default -> true;
        };
    }

    private boolean matches(Word w,String term,String raw){
        if(term.isEmpty())return true;
        if(w.type()==4)return legacyNames.get(w.key()).contains(term);
        if(w.label().contains(term)||w.key().contains(raw))return true;
        String translation=w.translation();
        if(translation.isEmpty())return false;
        return (dictionary.ordered==null?explicitTranslations.get(w.key())
                :dictionary.normalizedTranslations.getOrDefault(translation,translation)).contains(term);
    }

    List<Group> groups(Query q,BooleanSupplier stopped){
        if(q.source()==3||stopped.getAsBoolean())return List.of();
        if(q.source()!=1&&!prepare(stopped))return List.of();
        Map<Long,List<Word>> source=q.source()==1?manual:groupsByTarget(stopped);
        String term=fold(q.text()),raw=term.replace(' ','_');
        List<Group> result=new ArrayList<>();
        for(var entry:source.entrySet()){
            if(stopped.getAsBoolean())return List.of();
            Target tag=tag(entry.getKey());
            boolean hit=term.isEmpty()||matches(tag,term);
            if(q.multi()&&manual(tag.id()).size()<2)continue;
            if(hit&&q.type()==0&&q.source()<2&&!q.ignored()){
                result.add(new Group(tag,entry.getValue(),entry.getValue().size()));
                continue;
            }
            List<Word> selected=null;
            int total=0;
            for(Word w:entry.getValue()){
                if(stopped.getAsBoolean())return List.of();
                if((q.source()==2||q.source()==4)&&snapshot.explicit.containsKey(w.key()))continue;
                total++;
                if(accepts(q,w,tag)&&(hit||matches(w,term,raw))){
                    if(selected==null)selected=new ArrayList<>();
                    selected.add(w);
                }
            }
            if(selected!=null)result.add(new Group(tag,selected,total));
        }
        // The tag order is fixed. Count and feature sorting depend on the matching subset.
        if("tag".equals(q.sort())){
            if(!q.asc())Collections.reverse(result);
            return result;
        }
        Comparator<Group> byName=Comparator.comparing(Group::tag,BY_TAG);
        Comparator<Group> order=switch(q.sort()){
            case "feature" -> Comparator.comparing((Group g)->g.words().get(0),BY_WORD).thenComparing(byName);
            case "count" -> Comparator.comparingInt((Group g)->g.words().size()).thenComparing(byName);
            default -> byName;
        };
        result.sort(q.asc()?order:order.reversed());
        return result;
    }

    private List<Word> ordered(String sort,BooleanSupplier stopped){
        if("feature".equals(sort)){
            if(legacy.isEmpty())return dictionary.ordered;
            if(byFeature!=null)return byFeature;
        }
        if("tag".equals(sort)&&byTag!=null)return byTag;
        if("count".equals(sort)&&byCount!=null)return byCount;
        List<Word> ordered=new ArrayList<>(dictionary.ordered.size()+legacy.size());
        if("feature".equals(sort)){
            ordered.addAll(dictionary.ordered);
            ordered.addAll(legacy);
            ordered.sort(BY_WORD);
            byFeature=ordered;
            return ordered;
        }
        var linked=groupsByTarget(stopped);
        List<Long> ids=new ArrayList<>(linked.keySet());
        Comparator<Long> byName=Comparator.comparing(this::tag,BY_TAG);
        if("count".equals(sort))ids.sort(Comparator.comparingInt((Long id)->manual(id).size()).thenComparing(byName));
        for(long id:ids)ordered.addAll(linked.get(id));
        for(Word w:dictionary.ordered){
            if(stopped.getAsBoolean())return List.of();
            if(effective(w)==null)ordered.add(w);
        }
        if("tag".equals(sort))byTag=ordered;
        else byCount=ordered;
        return ordered;
    }

    List<Word> words(Query q,BooleanSupplier stopped){
        if(!prepare(stopped))return List.of();
        List<Word> list=ordered(q.sort(),stopped);
        String term=fold(q.text()),raw=term.replace(' ','_');
        if(q.asc()&&term.isEmpty()&&q.type()==0&&q.source()==0&&!q.multi()&&!q.ignored())
            return Collections.unmodifiableList(list);
        List<Word> found=new ArrayList<>();
        for(int i=0;i<list.size();i++){
            if(stopped.getAsBoolean())return List.of();
            Word w=list.get(q.asc()?i:list.size()-1-i);
            Target target=effective(w);
            if(!accepts(q,w,target))continue;
            if(matches(w,term,raw)||target!=null&&matches(target,term))found.add(w);
        }
        return found;
    }

    /** Only visit keys actually seen in this selection. Never expand an empty batch into the dictionary. */
    List<Word> sessionWords(Query q,MappingHits hits,boolean changesOnly,BooleanSupplier stopped){
        Set<String> keys=hits==null?changed.keySet():hits.keys();
        if(keys.isEmpty()||!dictionary.prepare(stopped))return List.of();
        String term=fold(q.text()),raw=term.replace(' ','_');
        List<Word> result=new ArrayList<>();
        for(String key:keys){
            if(stopped.getAsBoolean())return List.of();
            if(changesOnly&&!changed.containsKey(key))continue;
            Word word=word(key);
            if(word==null)continue;
            Target target=snapshot.link(key).effective();
            if(accepts(q,word,target)&&(matches(word,term,raw)||target!=null&&matches(target,term)))
                result.add(word);
        }
        Comparator<Word> order=switch(q.sort()){
            case "tag" -> Comparator.comparing(w->snapshot.link(w.key()).effective(),Comparator.nullsLast(BY_TAG));
            case "feature" -> BY_WORD;
            case "changed" -> Comparator.comparingInt(w->changed.get(w.key()));
            default -> Comparator.comparingInt(w->hits.count(w.key()));
        };
        result.sort((q.asc()?order:order.reversed()).thenComparing(BY_WORD));
        return result;
    }

    /** Suggestions affect display order only, never the actual mapping. */
    List<Target> targets(String query,List<Word> selected,BooleanSupplier stopped){
        String term=fold(query);
        Set<String> originals=new HashSet<>(),translations=new HashSet<>(),names=new HashSet<>();
        for(Word word:selected){
            if(stopped.getAsBoolean())return List.of();
            originals.add(word.key());
            originals.add(word.label());
            names.add(fold(word.key()));
            names.add(fold(word.label()));
            if(!word.translation().isEmpty())translations.add(fold(word.translation()));
        }
        List<List<Target>> buckets=List.of(new ArrayList<>(),new ArrayList<>(),new ArrayList<>(),
                new ArrayList<>(),new ArrayList<>());
        var promoted=new HashMap<Long,Target>();
        for(Target tag:editable){
            if(stopped.getAsBoolean())return List.of();
            String search=targetSearch.get(tag.id());
            if(!term.isEmpty()&&!search.contains(term))continue;
            String name=fold(tag.name());
            int rank;
            if((!term.isEmpty()&&name.equals(term))||originals.contains(tag.name()))rank=0;
            else if(translations.contains(name))rank=1;
            else if(names.contains(name))rank=2;
            else{
                rank=4;
                if(!selected.isEmpty()&&search.indexOf('\n')>=0){
                    for(String alias:search.split("\n"))
                        if(names.contains(alias)||translations.contains(alias)){rank=3;break;}
                }
            }
            if(rank==4&&term.isEmpty()&&recent(tag))promoted.put(tag.id(),tag);
            else buckets.get(rank).add(tag);
        }
        List<Target> result=new ArrayList<>();
        for(int i=0;i<4;i++)result.addAll(buckets.get(i));
        for(long id:recent)if(promoted.containsKey(id))result.add(promoted.get(id));
        result.addAll(buckets.get(4));
        return result;
    }
}
