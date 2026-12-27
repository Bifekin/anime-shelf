package com.animeshelf.app;

import android.database.Cursor;
import java.time.ZonedDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Bounded read-only preview for chronological searches. Never used for selection or writes. */
final class SearchPrefix extends SmartRule.Sql {
    private static final int MAX_MEMBERS=2048;
    private static final Set<String> FIELDS=Set.of("favorite","rating","video","tagId","tagCount","dateModified",
            "dateAdded","dateCollected","dateTaken","width","height","size","duration","pending","stack","orientation");
    private final String probe;

    private SearchPrefix(String where,List<String> args,String probe) {
        super(where,args);
        this.probe=probe;
    }

    static SmartRule.Sql plan(SmartRule rule,SmartRule.Sql part,ZonedDateTime at) {
        if (part instanceof GlobalSearch.IdFilter || rule.not || !"all".equals(rule.match)
                || !rule.groups.isEmpty() || rule.conditions.size()>8) return part;
        // Only conditions guaranteed to be subsets of normal live media. In particular no
        // old scopes, explicit offline/excluded sources, text, album references or OR trees.
        SmartRule copy=new SmartRule();
        boolean tags=false;
        for (var c:rule.conditions) {
            if (SmartTagRules.matches(c)) {
                if ("anyTags".equals(c.op)||SmartTagRules.ids(c.value).size()>8) return part;
                tags=true;
            } else if (!FIELDS.contains(c.field)) return part;
            var other=new SmartRule.Condition(c.field,c.op,c.value);
            if ("tagId".equals(c.field) || SmartTagRules.matches(c)) {
                other.anchorTag=TagQueryPlan.POINT_LOOKUP;
                tags=true;
            }
            copy.conditions.add(other);
        }
        // Use the identical clock, bindings and comparison logic. Only the lookup direction
        // changes for positive tags on a bounded list of already identified rows.
        SmartRule.Sql point=tags?QueryDefinition.compile(copy,at):part;
        if (!point.args.equals(part.args)) return part;
        return new SearchPrefix(part.where,part.args,point.where);
    }

    SearchPrefix withVisibility(String base,List<String> bindings) {
        return new SearchPrefix(base+" AND ("+where+")",bindings,base+" AND ("+probe+")");
    }

    record Page(long[] ids,Map<Long,StackSelection.Card> cards) {}

    Page read(AppDatabase db,LibraryQuery query,boolean folded,int size) {
        if (size<1 || size>96 || !MediaSections.chronological(query.sort)
                || !"globalSearch".equals(query.mode) || query.matchedStack!=0) return null;
        // The representative of a visible stack may be well outside the leading sorted
        // rows. Evaluate complete membership, then only keep representatives in the prefix.
        var live=new LibraryQuery.Browse("media m",LibraryQuery.visibleMedia("all"),List.of(),false);
        String recent="WITH recent AS ("+query.orderedRows(live,"m.id,m.stack_id")+" LIMIT "+size*4+")";
        String picked="SELECT id FROM recent";
        String enough="";
        if (folded) {
            recent+=",members AS (SELECT m.id FROM media m WHERE m.stack_id>0 AND m.stack_id IN"
                    +"(SELECT stack_id FROM recent WHERE stack_id>0) LIMIT "+(MAX_MEMBERS+1)+")";
            picked+=" UNION SELECT id FROM members";
            enough=" AND (SELECT COUNT(*) FROM members)<="+MAX_MEMBERS;
        }
        var scope=new GlobalSearch.IdFilter("m.id IN("+picked+")"+enough+" AND ("+probe+")",args);
        var source=query.browse(scope,folded);
        String sql=recent+" "+source.select("m.id,m.stack_id,"+(folded?"cards.visible_count":"1"))
                +(folded?" AND m.id IN(SELECT id FROM recent)":"")+" ORDER BY "+query.order()+" LIMIT "+size;
        try (Cursor c=db.getReadableDatabase().rawQuery(sql,args.toArray(new String[0]),query.searchSignal)) {
            if (c.getCount()!=size) return null;
            long[] ids=new long[size];
            Map<Long,StackSelection.Card> cards=new HashMap<>();
            for (int i=0;i<size;i++) {
                if (!c.moveToNext())return null;
                ids[i]=c.getLong(0);
                if (c.getInt(2)>1) cards.put(ids[i],new StackSelection.Card(c.getLong(1),c.getInt(2)));
            }
            return new Page(ids,cards);
        }
    }
}
