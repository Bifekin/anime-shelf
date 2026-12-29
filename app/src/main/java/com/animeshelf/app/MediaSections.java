package com.animeshelf.app;

import android.database.Cursor;
import java.text.SimpleDateFormat;
import java.util.*;

/** Visual rows preserve the flat media sequence used by viewers and range selection. */
public final class MediaSections {
    public static final String SIMILAR_GROUPS="similarGroups";
    public static final class Row {
        public final boolean header;public final int start,end;public final String key,label;public final int count;
        Row(boolean h,int s,int e,String k,String l,int n){header=h;start=s;end=e;key=k;label=l;count=n;}
    }
    private static final Set<String> TIMES=Set.of("date","oldest","modified","trashed","collected","taken","takenModified");
    public static boolean chronological(String sort){return sort!=null&&TIMES.contains(sort);}
    public static boolean supported(String sort){return chronological(sort)||Arrays.asList("name","rating","size","path","duplicates",SIMILAR_GROUPS).contains(sort);}
    public static long timestamp(Models.MediaItem item,String sort){
        return switch(sort){
            case "trashed" -> item.trashedAt;
            case "collected" -> item.dateCollected;
            case "taken" -> item.dateTaken;
            case "takenModified" -> LibrarySchema.validTime(item.dateTaken)>0?item.dateTaken:item.dateModified;
            default -> item.dateModified;
        };
    }
    static String expression(String sort){
        return switch(sort){
            case "trashed" -> "m.trashed_at";
            case "collected" -> "m.date_collected";
            case "taken" -> "m.date_taken";
            case "takenModified" -> "m.effective_time";
            default -> "m.date_modified";
        };
    }
    static final int MAX_PREFIX=8;
    static int prefixChars(int value){return Math.max(1,Math.min(MAX_PREFIX,value));}
    public static String prefix(String name,int chars){
        if(name==null||name.isEmpty())return "";
        int end=0;
        for(int left=prefixChars(chars);left>0&&end<name.length();left--)
            end+=Character.charCount(name.codePointAt(end));
        return prefixKey(name.substring(0,end));
    }
    // SQLite NOCASE folds ASCII only. Use that exact rule for both the group key and its label,
    // otherwise e.g. Ａ, Ｂ, ａ can produce two sections that share a count and a selection.
    static String prefixKey(String value){return asciiCase(value,'A','a');}
    private static String asciiCase(String value,char from,char to){
        char[] result=null;
        for(int i=0;i<value.length();i++){
            int offset=value.charAt(i)-from;
            if(offset<0||offset>=26)continue;
            if(result==null)result=value.toCharArray();
            result[i]=(char)(to+offset);
        }
        return result==null?value:new String(result);
    }
    static int bucket(long size){return size<102400?0:size<1048576?1:size<5242880?2:size<20971520?3:4;}
    public static String key(Models.MediaItem item,String unit,String sort,int chars,SimpleDateFormat format){
        if(item.similarLeader>0)return Long.toString(item.similarLeader);
        switch(sort){case "duplicates":return item.hash==null?"":item.hash;case SIMILAR_GROUPS:return Long.toString(item.similarLeader);case "name":return prefix(item.name,chars);case "rating":return ""+item.rating;case "size":return ""+bucket(item.size);case "path":return item.volume+"|"+FolderUtils.normalize(item.relativePath);default:
            long time=timestamp(item,sort);
            if(LibrarySchema.validTime(time)==0)return "";
            if("week".equals(unit)){
                Calendar day=format.getCalendar();
                day.setTimeInMillis(time);
                day.add(Calendar.DAY_OF_MONTH,-((day.get(Calendar.DAY_OF_WEEK)+5)%7));
                time=day.getTimeInMillis();
            }
            return format.format(new Date(time));
        }
    }
    public static String label(String key,String sort){
        if("name".equals(sort))return key.trim().isEmpty()?"名称未知":asciiCase(key,'a','A');
        if("rating".equals(sort)){int rating=Integer.parseInt(key);return rating<=0?"未评分":rating+" 星";}
        if("size".equals(sort))return new String[]{"小于 100 KB","100 KB – 1 MB","1 – 5 MB","5 – 20 MB","20 MB 以上"}[Integer.parseInt(key)];
        if("path".equals(sort)){int split=key.indexOf('|');String volume=split<0?"":key.substring(0,split),path=split<0?key:key.substring(split+1);return ("primary".equals(volume)?"内部存储":"存储卡 "+volume)+(path.isEmpty()?"":" / "+path);}
        return key.isEmpty()?"时间未知":key.replace('-','/');
    }
    public static List<Row> rows(List<Models.MediaItem> items,int columns,String unit,String sort,int chars,Map<String,Integer> totals,TimeZone zone){
        SimpleDateFormat format=new SimpleDateFormat("year".equals(unit)?"yyyy":"month".equals(unit)?"yyyy-MM":"yyyy-MM-dd",Locale.ROOT);format.setTimeZone(zone);columns=Math.max(1,columns);boolean grouped=!"none".equals(unit)&&supported(sort);List<Row> rows=new ArrayList<>();
        for(int start=0;start<items.size();){int end=items.size();String key=grouped?key(items.get(start),unit,sort,chars,format):"";
            if(grouped){end=start+1;while(end<items.size()&&key.equals(key(items.get(end),unit,sort,chars,format)))end++;Models.MediaItem first=items.get(start);String label=first.similarLeader>0?similarLabel(first,sort,zone):"duplicates".equals(sort)?first.name:label(key,sort);if(first.similarLeader==0&&"week".equals(unit)&&chronological(sort)&&!key.isEmpty())label+=" 起的一周";rows.add(new Row(true,start,end,key,label,totals.getOrDefault(key,end-start)));}
            for(int offset=start;offset<end;offset+=columns)rows.add(new Row(false,offset,Math.min(end,offset+columns),key,"",0));start=end;
        }return rows;
    }
    private static String similarLabel(Models.MediaItem item,String sort,TimeZone zone){
        return switch(sort){
            case "name" -> item.similarName;
            case "path" -> {
                String path=FolderUtils.normalize(item.similarPath);
                yield path.isEmpty()?"存储根目录":path.substring(path.lastIndexOf('/')+1);
            }
            case "size" -> label(Integer.toString(bucket(item.similarSize)),sort);
            case "rating" -> label(Integer.toString(item.similarRating),sort);
            default -> {
                SimpleDateFormat date=new SimpleDateFormat("yyyy年M月d日",Locale.getDefault());
                date.setTimeZone(zone);
                yield item.similarDate<=0?"日期未知":date.format(new Date(item.similarDate));
            }
        };
    }
    /** Sorted timestamps already pass through the scroll index. Only format the date when
     * crossing a local calendar boundary, including daylight-saving transitions. */
    static final class DateRuns {
        private int[] start=new int[16];
        private long[] time=new long[16];
        private int size;
        void begin(int position,long value){
            if(size==start.length){
                start=java.util.Arrays.copyOf(start,size*2);
                time=java.util.Arrays.copyOf(time,size*2);
            }
            start[size]=position;
            time[size++]=value;
        }
        long at(int position){
            int index=java.util.Arrays.binarySearch(start,0,size,position);
            return time[index>=0?index:-index-2];
        }
        long bytes(){return 12L*start.length+64;}
    }

    static final class DateCounts {
        private final String unit;
        private final java.time.ZoneId zone;
        private final Map<String,Integer> counts = new HashMap<>();
        private long first, limit;
        private String key;
        private int size, position;
        final DateRuns runs;

        DateCounts(String unit, java.time.ZoneId zone) { this(unit,zone,false); }
        DateCounts(String unit, java.time.ZoneId zone, boolean preview) {
            runs=preview?new DateRuns():null;
            this.unit = unit;
            this.zone = zone;
        }

        void add(long time) {
            int at=position++;
            if (LibrarySchema.validTime(time)==0) {
                if(runs!=null && (at==0||limit!=0)){
                    runs.begin(at,0);
                    first=limit=0;
                }
                counts.merge("", 1, Integer::sum);
                return;
            }
            if (time < first || time >= limit) {
                flush();
                if(runs!=null)runs.begin(at,time);
                java.time.LocalDate day = java.time.Instant.ofEpochMilli(time).atZone(zone).toLocalDate();
                java.time.LocalDate end;
                switch (unit) {
                    case "year" -> {
                        day = day.withDayOfYear(1);
                        end = day.plusYears(1);
                        key = Integer.toString(day.getYear());
                    }
                    case "month" -> {
                        day = day.withDayOfMonth(1);
                        end = day.plusMonths(1);
                        key = java.time.YearMonth.from(day).toString();
                    }
                    case "week" -> {
                        java.time.LocalDate monday=day.minusDays(day.getDayOfWeek().getValue()-1L);
                        key=monday.toString();
                        // The bubble displays a day even when the section title is a week.
                        if(runs==null)day=monday;
                        end=runs!=null?day.plusDays(1):day.plusWeeks(1);
                    }
                    default -> {
                        end = day.plusDays(1);
                        key = "none".equals(unit)?null:day.toString();
                    }
                }
                first = day.atStartOfDay(zone).toInstant().toEpochMilli();
                limit = end.atStartOfDay(zone).toInstant().toEpochMilli();
            }
            size++;
        }

        private void flush() {
            if (size > 0 && key!=null) counts.merge(key, size, Integer::sum);
            size = 0;
        }

        Map<String,Integer> finish() {
            flush();
            return counts;
        }
    }

    static String groupKeySql(LibraryQuery query){
        if(query.similarClusters())return "g.leader";
        switch(query.sort){
            case "duplicates":return "d.hash";
            case SIMILAR_GROUPS:return "g.leader";
            case "name":return "substr(m.name,1,"+prefixChars(query.namePrefixChars)+") COLLATE NOCASE";
            case "rating":return "m.rating";
            case "size":return "CASE WHEN m.size<102400 THEN 0 WHEN m.size<1048576 THEN 1 WHEN m.size<5242880 THEN 2 WHEN m.size<20971520 THEN 3 ELSE 4 END";
            case "path":return "m.volume||'|'||m.folder_key";
            default:
                String timestamp=expression(query.sort),format="year".equals(query.grouping)?"%Y":"month".equals(query.grouping)?"%Y-%m":"%Y-%m-%d";
                String time="("+timestamp+")/1000,'unixepoch','localtime'";
                String group="week".equals(query.grouping)?"date("+time+",'weekday 0','-6 days')":"strftime('"+format+"',"+time+")";
                return "CASE WHEN ("+timestamp+") BETWEEN 1 AND "+LibrarySchema.MAX_MEDIA_TIME+" THEN "+group+" ELSE '' END";
        }
    }
    public static Map<String,Integer> counts(AppDatabase db,LibraryQuery query){
        Map<String,Integer> out=new LinkedHashMap<>();
        if("none".equals(query.grouping)||!supported(query.sort))return out;
        LibraryQuery.Browse source=query.browse(db);
        String order=SIMILAR_GROUPS.equals(query.sort)?" ORDER BY 1 DESC":"";
        String sql=source.select(groupKeySql(query)+",COUNT(*)")+" GROUP BY 1"+order;
        try(Cursor cursor=db.getReadableDatabase().rawQuery(sql,source.args().toArray(new String[0]))){
            while(cursor.moveToNext()){
                String value=cursor.isNull(0)?"":cursor.getString(0);
                if(!query.similarClusters()&&"name".equals(query.sort))value=prefixKey(value);
                out.merge(value,cursor.getInt(1),Integer::sum);
            }
        }
        return out;
    }
    public static List<Long> groupIds(AppDatabase db,LibraryQuery query,String groupKey){
        List<Long> ids=new ArrayList<>();
        if(groupKey==null||"none".equals(query.grouping)||!supported(query.sort))return ids;
        LibraryQuery.Browse filter=query.browse(db);
        String keyExpr=groupKeySql(query);
        String matchExpr="COALESCE(CAST(("+keyExpr+") AS TEXT),'')";
        if("name".equals(query.sort)&&!query.similarClusters())matchExpr+=" COLLATE NOCASE";
        List<String> args=new ArrayList<>(filter.args());
        args.add(groupKey);
        String from=filter.from();
        if(query.similarClusters()){
            try{from=query.from(List.of(Long.parseLong(groupKey)));}
            catch(NumberFormatException invalid){return ids;}
        }
        try(Cursor cursor=db.getReadableDatabase().rawQuery(
                "SELECT m.id FROM "+from+" WHERE ("+filter.where()+") AND "+matchExpr+"=? ORDER BY "+query.order(),
                args.toArray(new String[0]))){
            while(cursor.moveToNext())ids.add(cursor.getLong(0));
        }
        return ids;
    }
}
