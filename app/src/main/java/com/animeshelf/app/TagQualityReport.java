package com.animeshelf.app;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import android.os.CancellationSignal;

import com.animeshelf.app.TagQualityScan.Finding;
import com.animeshelf.app.TagQualityScan.Type;

import java.util.*;

/** Session-only views over the same findings. A very large bucket remains one list entry. */
final class TagQualityReport {
    final TagQualityScan scan;
    private final EnumMap<Type,List<Finding>> categories=new EnumMap<>(Type.class);
    private final List<Finding> primary=new ArrayList<>();
    private final Set<String> skipped=java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final int affected;
    private final int candidates;

    TagQualityReport(TagQualityScan scan,TagQualityReport old,CancellationSignal signal) {
        this.scan=scan;
        var tags=new HashSet<Long>();
        int groups=0;
        for (var f:scan.findings()) {
            signal.throwIfCanceled();
            if (old!=null && old.skipped.contains(f.key())) skipped.add(f.key());
            if (f.type()!=Type.OPTIONAL) {
                tags.addAll(f.ids());
                if (f.type()==Type.NEAR || f.ids().size()>1) groups++;
                primary.add(f);
            }
            categories.computeIfAbsent(f.type(),ignored->new ArrayList<>()).add(f);
        }
        candidates=groups;
        affected=tags.size();
    }

    int affected() { return affected; }
    int candidates() { return candidates; }
    int skipped() { return skipped.size(); }
    void skip(Finding f) { skipped.add(f.key()); }
    void restore() { skipped.clear(); }
    List<Finding> items(Type type) {
        return type==null ? primary : categories.getOrDefault(type,List.of());
    }
    List<Finding> remaining(Type type,CancellationSignal signal) {
        List<Finding> all=items(type);
        if (skipped.isEmpty()) return all;
        var result=new ArrayList<Finding>();
        for (var f:all) {
            signal.throwIfCanceled();
            if (!skipped.contains(f.key())) result.add(f);
        }
        return result;
    }

    record Stats(int visible,int overlap,int manual,boolean personal,boolean ignored) {}

    // Two covering index ranges. Keep only one bounded page of media identities while
    // validating selected-photo permissions; never materialize the whole intersection.
    static List<Stats> compare(Context context,List<Long> ids,CancellationSignal signal) {
        if (ids.isEmpty() || ids.size()>2) return List.of();
        SQLiteDatabase db=AppDatabase.get(context).getReadableDatabase();
        var access=new IntegrityLibraryAccess(context);
        var result=new ArrayList<Stats>();
        for(int i=0;i<ids.size();i++) {
            long id=ids.get(i);
            boolean intersection=i==0 && ids.size()==2;
            String overlap=intersection?"EXISTS(SELECT 1 FROM media_tags x WHERE x.media_id=t.media_id AND x.tag_id=?)":"0";
            String sql="SELECT m.id,m.uri,m.is_video,"+overlap
                    +" FROM media_tags t JOIN media m ON m.id=t.media_id WHERE t.tag_id=? AND t.media_id>? AND "
                    +IntegrityLibrary.VISIBLE+" AND m.offline=0 AND NOT "+IntegrityLibrary.BUSY
                    +" ORDER BY t.media_id LIMIT "+IntegrityLibrary.BATCH;
            String[] args=intersection?new String[]{""+ids.get(1),""+id,""}:new String[]{""+id,""};
            int visible=0,both=0,rows;
            long after=Long.MIN_VALUE;
            Map<Long,Boolean> pending=new HashMap<>();
            do {
                signal.throwIfCanceled();
                rows=0;
                args[args.length-1]=Long.toString(after);
                try (var c=db.rawQuery(sql,args,signal)) {
                    while (c.moveToNext()) {
                        if ((rows++&127)==0) signal.throwIfCanceled();
                        after=c.getLong(0);
                        if (access.accept(after,c.getString(1),c.getInt(2)!=0)) pending.put(after,c.getInt(3)!=0);
                    }
                }
                access.filter(pending,signal);
                visible+=pending.size();
                if (intersection) both+=Collections.frequency(pending.values(),true);
                pending.clear();
            } while (rows==IntegrityLibrary.BATCH);
            if (i==1) both=result.get(0).overlap();
            String key=Long.toString(id);
            try (var c=db.rawQuery("SELECT (SELECT COUNT(*) FROM assist_mapping WHERE tag_id=?),"
                    +"(SELECT enabled FROM assist_personal WHERE tag_id=?),"
                    +"EXISTS(SELECT 1 FROM assist_ignore_tags WHERE tag_id=?)",new String[]{key,key,key},signal)) {
                if (!c.moveToFirst()) throw new IllegalStateException();
                result.add(new Stats(visible,both,c.getInt(0),c.getInt(1)!=0,c.getInt(2)!=0));
            }
        }
        return List.copyOf(result);
    }
}
