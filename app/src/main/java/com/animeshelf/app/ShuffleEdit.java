package com.animeshelf.app;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.StringJoiner;

/** Original values of fields edited on the displayed photo. Never persisted or applied to another row. */
record ShuffleEdit(long id, Integer favorite, Integer rating, List<Long> tags) {
    static final ShuffleEdit NONE=new ShuffleEdit(0,null,null,null);

    private static ShuffleEdit of(long target,Integer favorite,Integer rating,List<Long> tags) {
        return favorite==null && rating==null && tags==null?NONE:new ShuffleEdit(target,favorite,rating,tags);
    }

    ShuffleEdit favorite(long target,boolean before) {
        var e=forId(target);
        int old=before?1:0;
        return of(target,e.favorite==null?Integer.valueOf(old):null,e.rating,e.tags);
    }

    ShuffleEdit rating(long target,int before,int after) {
        var e=forId(target);
        int old=e.rating==null?before:e.rating;
        return of(target,e.favorite,old==after?null:Integer.valueOf(old),e.tags);
    }

    ShuffleEdit tags(long target,List<Long> before) {
        var e=forId(target);
        return e.tags!=null?e:new ShuffleEdit(target,e.favorite,e.rating,
                Collections.unmodifiableList(new ArrayList<>(before)));
    }

    private ShuffleEdit forId(long target) { return target==id?this:NONE; }

    // Only the point check may look through a local edit. Evaluate the full original
    // predicate against one row, with live album, folder, visibility and all other fields.
    // Project only known columns from the media cursor, never user-provided expressions.
    String pointQuery(String select,String condition,String[] columns) {
        StringBuilder sql=new StringBuilder();
        if(tags!=null) {
            var members=new StringJoiner(",");
            for(long tag:tags) members.add(Long.toString(tag));
            sql.append("WITH media_tags(media_id,tag_id) AS (SELECT ").append(id)
                    .append(",id FROM tags WHERE ").append(tags.isEmpty()?"0":"id IN ("+members+")").append(") ");
        }
        var projection=new StringJoiner(",");
        for(String name:columns) {
            if(name.equals("stack_primary") || name.equals("actual_stack")) continue;
            Integer original=switch(name) {
                case "favorite" -> favorite;
                case "rating" -> rating;
                case "tag_count" -> tags==null?null:Integer.valueOf(tags.size());
                default -> null;
            };
            projection.add(original==null?"m."+name:"CAST("+original+" AS INTEGER) AS "+name);
        }
        return sql.append(select).append(" AND m.id=").append(id)
                .append(" AND EXISTS(SELECT 1 FROM (SELECT ").append(projection)
                .append(" FROM media m WHERE m.id=").append(id).append(") m WHERE ")
                .append(condition).append(")").toString();
    }
}
