package com.animeshelf.app;

import android.os.CancellationSignal;
import java.util.ArrayList;
import java.util.StringJoiner;

/** Additional constraints only. The immutable entry query is always the first predicate. */
record ShuffleScope(String folder,long album,boolean smart,long tag,long group) {
    static final ShuffleScope NONE=new ShuffleScope("",0,false,0,0);
    static final Names BLANK=new Names("","","","");
    record Names(String folder,String album,String tag,String group){
        String summary(){
            var parts=new StringJoiner(" · ");
            if(!folder.isEmpty())parts.add(folder+"（含子目录）");
            if(!album.isEmpty())parts.add(album);
            if(!tag.isEmpty())parts.add("#"+tag);
            if(!group.isEmpty())parts.add("标签组 "+group);
            return parts.toString();
        }
    }

    ShuffleScope {
        validate(folder,album,smart,tag,group);
    }

    private static void validate(String folder,long album,boolean smart,long tag,long group){
        if(folder==null||album<0||tag<0||group<0||smart&&album==0)
            throw new IllegalArgumentException("随机浏览范围无效");
        if(!folder.isEmpty()){
            int bar=folder.indexOf('|');
            if(bar<=0||folder.substring(0,bar).isBlank()||folder.indexOf('\0')!=-1)
                throw new IllegalArgumentException("文件夹范围无效");
        }
    }

    boolean empty(){return equals(NONE);}

    LibraryQuery tree(boolean folders){
        var q=new LibraryQuery();
        if(folders&&!folder.isEmpty()){
            q.mode="folder";
            q.folder=folder;
            q.descendants=true;
        }else if(!folders&&album>0){
            q.mode=smart?"smart":"album";
            q.id=album;
        }
        return q;
    }

    Names describe(AppDatabase db,CancellationSignal signal){
        if(empty())return BLANK;
        if(!folder.isEmpty())ImageScope.validate(db,tree(true));
        if(album>0)ImageScope.validate(db,tree(false));
        return new Names(folder.isEmpty()?"":SmartValues.folderLabel(folder),
                album==0?"":ScopeCatalog.albumPath(db,album),
                name(db,false,tag,signal),name(db,true,group,signal));
    }

    private static String name(AppDatabase db,boolean group,long id,CancellationSignal signal){
        if(id==0)return "";
        String table=group?"tag_groups":"tags";
        try(var rows=db.getReadableDatabase().rawQuery("SELECT name FROM "+table+" WHERE id=?",
                new String[]{Long.toString(id)},signal)){
            if(!rows.moveToFirst())throw new IllegalArgumentException("标签或标签组已失效");
            return rows.getString(0);
        }
    }

    SmartRule.Sql and(AppDatabase db,SmartRule.Sql base,boolean point,CancellationSignal signal){
        if(empty())return base;
        var filters=new ArrayList<LibraryQuery>(4);
        if(!folder.isEmpty())filters.add(tree(true));
        if(album>0)filters.add(tree(false));
        if(tag>0)filters.add(named("tag",tag));
        if(group>0)filters.add(named("tagGroup",group));
        var where=new StringBuilder("(").append(base.where).append(")");
        var args=new ArrayList<>(base.args);
        boolean ids=base instanceof GlobalSearch.IdFilter||tag>0||album>0&&!smart;
        for(var filter:filters){
            signal.throwIfCanceled();
            filter.searchSignal=signal;
            var part=filter.additionalScope(db,point);
            where.append(" AND (").append(part.where).append(')');
            args.addAll(part.args);
            ids|=part instanceof GlobalSearch.IdFilter;
        }
        return ids?new GlobalSearch.IdFilter(where.toString(),args):new SmartRule.Sql(where.toString(),args);
    }

    private static LibraryQuery named(String mode,long id){
        var q=new LibraryQuery();
        q.mode=mode;
        q.id=id;
        return q;
    }
}
