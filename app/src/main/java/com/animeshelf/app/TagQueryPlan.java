package com.animeshelf.app;

import android.database.sqlite.SQLiteDatabase;
import android.os.CancellationSignal;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/** Execution hints on a resolved rule copy. Membership always comes from the current relation. */
final class TagQueryPlan {
    static final long POINT_LOOKUP=-1L;
    private static final int MAX_PROBES=8;
    private static final int RARE_LIMIT=2048;
    private static final String MEMBERS="SELECT mt.media_id FROM media_tags mt WHERE mt.tag_id=?";
    private static final String PROBE="EXISTS(SELECT 1 FROM media_tags mt WHERE mt.media_id=m.id AND mt.tag_id=?)";

    private TagQueryPlan() {}

    // Counting only. Bound both member probes and fan-out, including empty
    // tags. Never materialize all the postings of a large group for page one.
    static boolean smallGroup(SQLiteDatabase db,long group){
        String sql="SELECT NOT EXISTS(SELECT 1 FROM tag_group_items WHERE group_id=?1 LIMIT 1 OFFSET 128)"
                +" AND NOT EXISTS(SELECT 1 FROM tag_group_items gi CROSS JOIN media_tags mt ON mt.tag_id=gi.tag_id"
                +" WHERE gi.group_id=?1 LIMIT 1 OFFSET "+RARE_LIMIT+")";
        try(var c=db.rawQuery(sql,new String[]{Long.toString(group)})){
            return c.moveToFirst()&&c.getInt(0)!=0;
        }
    }

    static void choose(SQLiteDatabase db,SmartRule rule,CancellationSignal cancel) {
        // A direct positive operand in an AND must hold for every result. Never promote
        // an operand from below an OR, a NOT, an album reference or an exclusion.
        if (rule.not || !"all".equals(rule.match)) return;
        LinkedHashSet<Long> required=new LinkedHashSet<>();
        List<SmartRule.Condition> terms=new ArrayList<>();
        for (SmartRule.Condition c:rule.conditions) {
            if ("tagId".equals(c.field) && "eq".equals(c.op)) {
                required.add(Long.parseLong(c.value));
            } else if (SmartTagRules.matches(c) && !"noTags".equals(c.op)) {
                var ids=SmartTagRules.ids(c.value);
                if ("anyTags".equals(c.op) && ids.size()!=1) continue;
                required.addAll(ids);
            } else continue;
            if (required.size()>MAX_PROBES) return;
            terms.add(c);
        }
        if (required.isEmpty()) return;
        // A bounded probe of the existing covering index. The count is never a filter,
        // so a cached plan remains correct if a rare tag becomes popular or vice versa.
        String sql="SELECT t.id,(SELECT COUNT(*) FROM (SELECT 1 FROM media_tags mt"
                +" WHERE mt.tag_id=t.id LIMIT "+(RARE_LIMIT+1)+")) AS n FROM tags t"
                +" WHERE t.id IN("+BulkMetadataEdit.marks(required.size())+") ORDER BY n,t.id LIMIT 1";
        try (var row=db.rawQuery(sql,StackRepository.args(required),cancel)) {
            if (!row.moveToFirst() || row.getInt(1)>RARE_LIMIT) return;
            long first=row.getLong(0);
            for (var term:terms) term.anchorTag=first;
        }
    }

    static SmartRule.Sql source(SmartRule rule,SmartRule.Sql sql) {
        for (var term:rule.conditions) if (term.anchorTag>0)
            return new GlobalSearch.IdFilter(sql.where,sql.args);
        return sql;
    }

    static String positive(long first,long id) {
        return first!=0 && id!=first ? PROBE : "m.id IN("+MEMBERS+")";
    }

    static SmartRule.Sql all(LinkedHashSet<Long> ids,long first,List<String> args) {
        if (first==0) return null;
        var predicates=new ArrayList<String>(ids.size());
        for (long id:ids) predicates.add(positive(first,id));
        return new SmartRule.Sql("("+String.join(" AND ",predicates)+")",args);
    }
}
