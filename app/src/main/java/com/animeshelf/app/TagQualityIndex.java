package com.animeshelf.app;

import android.os.CancellationSignal;

import com.animeshelf.app.TagQualityScan.Finding;
import com.animeshelf.app.TagQualityScan.Type;

import java.util.*;

/**
 * One bucket per loose spelling, one linked entry per name. No graph closure, pair
 * enumeration or duplicate expansion for tags with aliases in several buckets.
 */
final class TagQualityIndex {
    private record Term(long id, String raw, String strict, boolean alias, Term next) {}
    private final Map<String,Term> buckets;
    private final Map<String,List<Finding>> results;

    TagQualityIndex() {
        buckets=new HashMap<>();
        results=new HashMap<>();
    }

    private TagQualityIndex(TagQualityIndex old) {
        buckets=new HashMap<>(old.buckets);
        results=new HashMap<>(old.results);
    }

    void add(long id,String raw,boolean alias,Set<String> dirty) {
        String strict=TagQualityRules.folded(raw,false);
        if (strict.isEmpty()) return;
        String key=TagQualityRules.loose(strict);
        if (key.isEmpty()) key=strict;
        buckets.put(key,new Term(id,raw,strict,alias,buckets.get(key)));
        if (dirty!=null) dirty.add(key);
    }

    // Remove all affected terms from each bucket once, even in a large group edit.
    TagQualityIndex removing(Set<Long> changed,Set<String> dirty,CancellationSignal signal) {
        TagQualityIndex next=new TagQualityIndex(this);
        for (var key:dirty) {
            signal.throwIfCanceled();
            Term kept=null;
            for (Term t=buckets.get(key);t!=null;t=t.next) {
                if (!changed.contains(t.id)) kept=new Term(t.id,t.raw,t.strict,t.alias,kept);
            }
            if (kept==null) next.buckets.remove(key);
            else next.buckets.put(key,kept);
        }
        return next;
    }

    static void changedKey(String raw,Set<String> keys) {
        String strict=TagQualityRules.folded(raw,false);
        String loose=TagQualityRules.loose(strict);
        if (!strict.isEmpty()) keys.add(loose.isEmpty()?strict:loose);
    }

    void compare(Set<Long> allowed,Set<String> dirty,CancellationSignal signal,Runnable checkpoint) {
        int i=0;
        for (String key:dirty==null ? buckets.keySet() : dirty) {
            if ((i++&255)==0) {
                checkpoint.run();
                signal.throwIfCanceled();
            }
            Term first=buckets.get(key);
            if (dirty!=null) results.remove(key);
            if (first==null || first.next==null) continue;
            var out=new ArrayList<Finding>();
            var exact=new HashMap<String,Owners>();
            var strict=new HashMap<String,Owners>();
            var loose=new Owners();
            int n=0;
            for (Term t=first;t!=null;t=t.next) {
                if ((n++&255)==0) signal.throwIfCanceled();
                boolean showAlias=t.alias && allowed.contains(t.id);
                exact.computeIfAbsent(t.raw,unused->new Owners()).add(t,t.raw,showAlias);
                strict.computeIfAbsent(t.strict,unused->new Owners()).add(t,t.raw,showAlias);
                // A loose group adds evidence only if its *formal names* span
                // distinct strict spellings. An alias alone cannot widen that set.
                loose.add(t,t.strict,showAlias);
            }
            exact.forEach((spelling,match)->match.emit(out,allowed,0,spelling));
            if (exact.size()>1) strict.forEach((spelling,match)->match.emit(out,allowed,1,spelling));
            if (strict.size()>1) loose.emit(out,allowed,2,key);
            if (!out.isEmpty()) results.put(key,List.copyOf(out));
        }
    }

    void collect(Map<String,Finding> findings,CancellationSignal signal) {
        for (var group:results.values()) {
            signal.throwIfCanceled();
            for (Finding hit:group) findings.putIfAbsent(hit.key(),hit);
        }
    }

    private static final class Owners {
        final Set<Long> names=new TreeSet<>();
        final Set<Long> aliases=new TreeSet<>();
        String firstName,firstAny,example;
        boolean distinctNames,distinctTerms;
        void add(Term t,String spelling,boolean showAlias) {
            if (showAlias && (example==null || t.raw.compareTo(example)<0)) example=t.raw;
            if (t.alias) aliases.add(t.id);
            else names.add(t.id);
            // Compare the full bucket before hiding owners outside the scope.
            if (firstAny==null) firstAny=spelling;
            else distinctTerms|=!firstAny.equals(spelling);
            if (!t.alias) {
                if (firstName==null) firstName=spelling;
                else distinctNames|=!firstName.equals(spelling);
            }
        }
        void emit(List<Finding> out,Set<Long> allowed,int level,String basis) {
            String match=switch(level) {
                case 0 -> "原文相同";
                case 1 -> "忽略大小写、空白及组合字符写法后相同";
                default -> "下划线与空格、全半角归一后相同";
            };
            if (names.size()>1 && (level==0 || distinctNames))
                finding(out,allowed,Type.NEAR,"name"+level,"正式名"+match,names);
            if (!aliases.isEmpty() && (level==0 || distinctTerms)) {
                if (level==0) for (long id:aliases) if (names.contains(id) && allowed.contains(id))
                    out.add(new Finding(Type.ALIAS,"别名与自己的现用名重复",List.of(id),"self:"+id));
                aliases.addAll(names);
                // The same two tags can independently conflict on several aliases.
                // Each basis is also derivable from a visible term in this bucket.
                if (aliases.size()>1) {
                    String reason=level==0 ? "别名与其他标签的原文冲突" : "别名与其他标签"+match;
                    if (example!=null) {
                        String label=example.codePointCount(0,example.length())<=40 ? example
                                : example.substring(0,example.offsetByCodePoints(0,40))+"…";
                        reason+=" · 「"+label+"」";
                    }
                    finding(out,allowed,Type.ALIAS,"alias"+level+":"+basis,reason,aliases);
                }
            }
        }

        private static void finding(List<Finding> out,Set<Long> allowed,Type type,String rule,
                                    String reason,Set<Long> owners) {
            var ids=new ArrayList<Long>();
            for (Long id:owners) if (allowed.contains(id)) ids.add(id);
            if (ids.isEmpty()) return;
            boolean external=ids.size()!=owners.size();
            out.add(new Finding(type,external ? reason+"（含范围外占用）" : reason,
                    List.copyOf(ids),rule+(external?"x:":":")+ids));
        }
    }
}
