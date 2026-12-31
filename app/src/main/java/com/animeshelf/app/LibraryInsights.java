package com.animeshelf.app;

import android.os.CancellationSignal;
import com.animeshelf.app.hidden.HiddenPrefs;
import com.animeshelf.app.security.AppLockManager;

import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** A read-only projection of the ordinary, unfolded library. No media objects or paths in a report. */
final class LibraryInsights {
    private LibraryInsights() {}
    static final String MODE="insights";
    static final int MONTHS=12;
    static final int PAGE=256;

    enum Bucket {
        ALL("全部媒体","1"), IMAGES("图片","m.is_video=0"), VIDEOS("视频","m.is_video=1"),
        SIZE_UNKNOWN("大小未知","COALESCE(m.size,0)<=0"),
        TIME_UNKNOWN("收录时间未知","COALESCE(m.date_collected,0) NOT BETWEEN 1 AND "+LibrarySchema.MAX_MEDIA_TIME),
        TAGGED("已标注","m.tag_count>0"), UNTAGGED("无标签","m.tag_count=0"),
        FAVORITES("收藏夹","m.favorite=1"), STACKED("堆叠成员",QueryDefinition.stacked(false)),
        UNRATED("未评分","COALESCE(m.rating,0) NOT BETWEEN 1 AND 5"),
        ONE("1 星","m.rating=1"), TWO("2 星","m.rating=2"), THREE("3 星","m.rating=3"),
        FOUR("4 星","m.rating=4"), FIVE("5 星","m.rating=5"),
        UNSAVED("XMP 待处理","j.status<>'SAVED'"),
        PENDING("待保存","j.status IN('PENDING','WAITING_FILE')"),
        CONFLICT("冲突","j.status='CONFLICT'"), FAILED("失败","j.status='FAILED'");

        final String label,sql;
        Bucket(String label,String sql){this.label=label;this.sql=sql;}

        // The aggregate joins the one job per file. The existing gallery uses the same test by ID.
        String predicate(){
            return sql.startsWith("j.")?"EXISTS(SELECT 1 FROM sidecar_jobs j WHERE j.media_id=m.id AND "+sql+")":sql;
        }
    }

    record Month(YearMonth month,long start,long end,long count) {
        String label(){return month.getYear()+"年"+month.getMonthValue()+"月";}
        String rule(){return "month:"+start+":"+end;}
    }

    record Gate(long epoch,long visibility,boolean hidden,int grants) {
        static Gate capture(AppDatabase db){
            return new Gate(db.fileEpoch(),HiddenPrefs.visibilityRevision(),HiddenPrefs.showHiddenInApp(),
                    new IntegrityLibraryAccess(db.appContext()).grantFlags());
        }

        // No DB or provider query on the UI thread. A new visit always rechecks selected-photo IDs.
        boolean current(AppDatabase db){
            return db==AppDatabase.get(db.appContext()) && Long.valueOf(epoch).equals(db.cachedFileEpoch())
                    && visibility==HiddenPrefs.visibilityRevision() && hidden==HiddenPrefs.showHiddenInApp()
                    && !AppLockManager.needsUnlock(db.appContext())
                    && grants==new IntegrityLibraryAccess(db.appContext()).grantFlags();
        }
    }

    static final class Snapshot {
        final Gate gate;
        private final long[] counts;
        final long imageBytes,videoBytes,stacks;
        final List<Month> months;

        Snapshot(Gate gate,long[] counts,long imageBytes,long videoBytes,long stacks,List<Month> months){
            this.gate=gate;this.counts=counts;
            this.imageBytes=imageBytes;this.videoBytes=videoBytes;this.stacks=stacks;
            this.months=List.copyOf(months);
        }

        long count(Bucket bucket){return counts[bucket.ordinal()];}
        long bytes(){return Math.addExact(imageBytes,videoBytes);}

        LibraryQuery query(Bucket bucket){return query(bucket.name());}
        LibraryQuery query(Month month){return query(month.rule());}
        private LibraryQuery query(String key){
            LibraryQuery q=new LibraryQuery();
            q.mode=MODE;
            // Enabling hidden items later must not widen a list opened without them.
            q.rule=(gate.hidden?"visible:":"public:")+key;
            q.sort="collected";
            return q;
        }
    }

    // Only internal bucket names or numeric half-open bounds can enter a saved gallery query.
    static String condition(String rule){
        boolean ordinary=rule.startsWith("public:");
        if(!ordinary&&!rule.startsWith("visible:"))throw new IllegalArgumentException("统计范围已失效");
        String key=rule.substring(rule.indexOf(':')+1);
        String where;
        if(key.startsWith("month:")){
            String[] dates=key.split(":",-1);
            if(dates.length!=3)throw new IllegalArgumentException("月份已失效");
            where=interval(Long.parseLong(dates[1]),Long.parseLong(dates[2]));
        }else where=Bucket.valueOf(key).predicate();
        return (ordinary?"m.hidden=0 AND ":"")+"("+where+")";
    }

    private static String interval(long from,long until){
        if(from<1||from>=until||until>LibrarySchema.MAX_MEDIA_TIME+1)throw new IllegalArgumentException("月份超出范围");
        return "m.date_collected>="+from+" AND m.date_collected<"+until;
    }

    /** Shared by the aggregation and drill-down. Only exceptional URI forms cross the cursor. */
    static String access(AppDatabase db,String scope,List<String> args,CancellationSignal stop){
        if(stop==null)stop=new CancellationSignal();
        stop.throwIfCanceled();
        if(AppLockManager.needsUnlock(db.appContext()))return "0";
        var access=new IntegrityLibraryAccess(db.appContext());
        String direct=access.directMediaSql();
        var allowed=new FeatureSearch.Ids();
        var page=new HashMap<Long,Boolean>();
        String test="SELECT m.id,m.uri,m.is_video FROM media m NOT INDEXED WHERE m.id>? AND ("+scope+")"
                +" AND m.is_video IN(0,1) AND NOT "+direct+" ORDER BY m.id LIMIT "+PAGE;
        String[] bindings=new String[args.size()+1];
        for(int i=0;i<args.size();i++)bindings[i+1]=args.get(i);
        long after=0;
        int read;
        do{
            stop.throwIfCanceled();
            bindings[0]=Long.toString(after);
            read=0;
            try(var rows=db.getReadableDatabase().rawQuery(test,bindings,stop)){
                while(rows.moveToNext()){
                    stop.throwIfCanceled();
                    after=rows.getLong(0);
                    if(access.accept(after,rows.getString(1),rows.getInt(2)==1))page.put(after,true);
                    read++;
                }
            }
            access.filter(page,stop);
            if(access.selectionUnavailable())throw new IllegalStateException("暂时无法核实已授权的照片");
            for(long id:page.keySet())allowed.add(id);
            page.clear();
        }while(read==PAGE);
        if(!access.rootsCurrent()||access.grantFlags()!=new IntegrityLibraryAccess(db.appContext()).grantFlags())
            throw new IllegalStateException("媒体访问权限已变化");
        return allowed.n==0?direct:"("+direct+" OR m.id IN("+allowed.rows(args)+"))";
    }

    // PagedGrid has already resolved the ordered IDs. Recheck only the current page, not every URI.
    static SmartRule.Sql pageScope(AppDatabase db,LibraryQuery query){
        if(!MODE.equals(query.mode)||!"all".equals(query.filter))return new SmartRule.Sql("0",List.of());
        var scope=new LibraryQuery().whereForIds(db);
        String where=scope.where+" AND ("+condition(query.rule)+")";
        if(query.filename==null||query.filename.isEmpty())return new SmartRule.Sql(where,scope.args);
        // A page already has its IDs. Reapply the final name test without rebuilding a text index.
        var args=new ArrayList<>(scope.args);
        args.add("%"+LibraryQuery.escape(query.filename)+"%");
        return new SmartRule.Sql(where+" AND m.name LIKE ? ESCAPE '\\'",args);
    }

    static boolean readablePage(AppDatabase db,List<Models.MediaItem> items,CancellationSignal stop){
        if(AppLockManager.needsUnlock(db.appContext()))return false;
        var access=new IntegrityLibraryAccess(db.appContext());
        for(var item:items){
            stop.throwIfCanceled();
            if(!access.accept(item.id,item.uri,item.video))return false;
        }
        if(access.hasDeferredChecks()){
            var page=new HashMap<Long,Boolean>();
            for(var item:items)page.put(item.id,true);
            access.filter(page,stop);
            if(page.size()!=items.size())return false;
        }
        return access.rootsCurrent();
    }

    static Snapshot read(AppDatabase db,Instant now,ZoneId zone,CancellationSignal stop){
        stop.throwIfCanceled();
        Gate gate=Gate.capture(db);
        var sql=db.getReadableDatabase();
        for(int attempt=0;attempt<2;attempt++){
            if(!gate.current(db))break;
            var revision=CatalogRevision.browse(sql);
            Snapshot snapshot=aggregate(db,gate,now,zone,stop);
            stop.throwIfCanceled();
            if(revision.equals(CatalogRevision.browse(sql))&&gate.current(db))return snapshot;
        }
        throw new IllegalStateException("图库或访问范围已变化，请刷新");
    }

    private static Snapshot aggregate(AppDatabase db,Gate gate,Instant now,ZoneId zone,CancellationSignal stop){
        var scope=new LibraryQuery().where(db);
        List<String> args=new ArrayList<>(scope.args);
        var permissions=new IntegrityLibraryAccess(db.appContext());
        YearMonth first=YearMonth.from(now.atZone(zone)).minusMonths(MONTHS-1);
        long[] bounds=new long[MONTHS+1];
        for(int i=0;i<MONTHS;i++)
            bounds[i]=first.plusMonths(i).atDay(1).atStartOfDay(zone).toInstant().toEpochMilli();
        // Never count a future timestamp as part of the current month.
        bounds[MONTHS]=now.toEpochMilli()+1;
        // With full grants the usual case needs just one pass. The outer WHERE rejects the entire
        // row inside SQLite if even one URI needs an individual SAF/path check.
        if(permissions.fullMediaGrant()){
            String query=summarySql(scope.where,permissions.directMediaSql(),bounds,true);
            Snapshot ready=summary(db,gate,stop,first,bounds,query,args);
            if(ready!=null)return ready;
        }
        String guard=access(db,scope.where,args,stop);
        Snapshot result=summary(db,gate,stop,first,bounds,summarySql(scope.where,guard,bounds,false),args);
        if(result==null)throw new IllegalStateException("无法读取统计");
        return result;
    }

    private static Snapshot summary(AppDatabase db,Gate gate,CancellationSignal stop,YearMonth first,
                                    long[] bounds,String query,List<String> args){
        try(var row=db.getReadableDatabase().rawQuery(query,args.toArray(new String[0]),stop)){
            if(!row.moveToFirst())return null;
            long[] counts=new long[Bucket.values().length];
            int col=0;
            for(Bucket bucket:Bucket.values())counts[bucket.ordinal()]=row.getLong(col++);
            long images=row.getLong(col++),videos=row.getLong(col++),stacks=row.getLong(col++);
            var months=new ArrayList<Month>(MONTHS);
            for(int i=0;i<MONTHS;i++)
                months.add(new Month(first.plusMonths(i),bounds[i],bounds[i+1],row.getLong(col++)));
            return new Snapshot(gate,counts,images,videos,stacks,months);
        }
    }

    static String summarySql(String scope,String guard,long[] bounds,boolean proveAll){
        StringBuilder sql=new StringBuilder("SELECT COUNT(*)");
        for(Bucket bucket:Bucket.values())if(bucket!=Bucket.ALL){
            if(bucket==Bucket.STACKED)sql.append(",COUNT(s.id)");
            else sql.append(",SUM(").append(bucket.sql).append(')');
        }
        sql.append(",SUM(CASE WHEN m.size>0 AND m.is_video=0 THEN m.size ELSE 0 END)")
                .append(",SUM(CASE WHEN m.size>0 AND m.is_video=1 THEN m.size ELSE 0 END)")
                .append(",COUNT(DISTINCT s.id)");
        for(int i=0;i<MONTHS;i++)sql.append(",SUM(").append(interval(bounds[i],bounds[i+1])).append(')');
        if(proveAll)sql.append(",COUNT(*)=COUNT(CASE WHEN ").append(guard).append(" THEN 1 END) AS verified");
        // Both joins are on unique keys. A single visible member still represents one live stack.
        sql.append(" FROM media m NOT INDEXED LEFT JOIN sidecar_jobs j ON j.media_id=m.id")
                .append(" LEFT JOIN media_stacks s ON s.id=CASE WHEN m.stack_id>0 THEN m.stack_id END")
                .append(" AND s.id NOT IN(SELECT stack_id FROM stack_reconcile)")
                .append(" WHERE (").append(scope).append(")");
        if(proveAll)return "SELECT * FROM ("+sql+") WHERE verified=1";
        return sql.append(" AND ").append(guard).toString();
    }
}
