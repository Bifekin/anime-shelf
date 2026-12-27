package com.animeshelf.app;
import org.json.*;
import java.util.*;

/** Version 2 boolean tree; malformed legacy rules fail closed instead of becoming "all". */
public class SmartRule {
    public static final String[] FIELD_KEYS={"favorite","rating","video","tag","tagId","tagCount","name","path","mime","extension",
        "width","height","size","dateAdded","dateModified","dateTaken","duration","aspectRatio","megapixels","orientation",
        "cameraMake","cameraModel","lens","iso","aperture","exposure","focalLength","albumId","offline","folder","albumRef","fullPath","hasGps","unavailable","queryScope","nestedFolder","origin","stack","pending","tagGroup","mediaText","dateCollected"};
    public static final String[] FIELD_LABELS={"收藏","评分","类型","标签","指定标签","标签数量","文件名","目录路径","媒体格式（MIME）","扩展名",
        "宽度","高度","文件大小","加入日期","修改时间","拍摄时间","时长","宽高比","百万像素","方向",
        "相机厂商","相机型号","镜头","ISO","光圈","曝光（秒）","焦距","普通相册","离线","文件夹","来源相册","完整路径","GPS 信息","条件暂不可用","图库范围","嵌套文件夹","来源平台","堆叠状态","待保存元数据","正式标签组","媒体文字","收录时间"};
    static final List<String> DATE_FIELDS=List.of("dateCollected","dateModified","dateTaken");
    public static final String[] OP_KEYS={"eq","neq","gte","lte","gt","lt","contains","notContains","startsWith","endsWith","has","notHas","none","isEmpty","isNotEmpty","between","in","notIn"};
    public static final String[] OP_LABELS={"等于","不等于","大于等于","小于等于","大于","小于","包含","不包含","开头是","结尾是","有标签","无此标签","没有任何标签","为空","不为空","范围内","属于列表","不属于列表"};
    public String match="all",error;
    public boolean not,parentOnly;
    QueryDefinition.ViewSpec view;
    boolean unified;
    public final List<Condition> conditions=new ArrayList<>();
    public final List<Group> groups=new ArrayList<>();
    public static class Condition {
        public String field,op,value;
        transient Sql resolvedText;
        transient long anchorTag;
        public Condition(){}
        public Condition(String f,String o,String v){field=f;op=o;value=v==null?"":v;}
    }
    public static class Group {
        public String match="any";public boolean not;
        boolean libraryScoped;
        public final List<Condition> conditions=new ArrayList<>();
        public final List<Group> groups=new ArrayList<>();
    }
    public static class Sql {
        public final String where;public final List<String> args;
        public Sql(String w,List<String>a){where=w;args=a;}
    }
    static final Map<String,String> NUM=new LinkedHashMap<>(),TEXT=new LinkedHashMap<>();
    static{
        String[][] nums={{"rating","m.rating"},{"width","m.width"},{"height","m.height"},{"size","m.size"},
            {"dateAdded","m.date_added"},{"dateCollected","m.date_collected"},{"dateModified","m.date_modified"},{"dateTaken","m.date_taken"},{"duration","m.duration"},
            {"aspectRatio","(CAST(m.width AS REAL)/NULLIF(m.height,0))"},{"megapixels","(CAST(m.width AS REAL)*m.height/1000000.0)"},
            {"tagCount","m.tag_count"},{"iso","m.iso"},{"aperture","m.aperture"},
            {"exposure","m.exposure"},{"focalLength","m.focal_length"}};
        for(String[] x:nums)NUM.put(x[0],x[1]);
        String[][] texts={{"extension","m.extension"},{"name","m.name"},{"path","m.relative_path"},{"mime","m.mime"},{"cameraMake","m.camera_make"},
            {"cameraModel","m.camera_model"},{"lens","m.lens"}};
        for(String[] x:texts)TEXT.put(x[0],x[1]);
    }
    private static boolean textField(String field){return "fullPath".equals(field)||TEXT.containsKey(field);}
    private static String fullPathExpression(){
        String root=StoragePaths.root("primary").getAbsolutePath().replace('\\','/').replace("'","''");
        return "(CASE WHEN COALESCE(m.path,'')<>'' THEN m.path WHEN COALESCE(m.relative_path,'')<>'' THEN "
                +"(CASE WHEN m.volume COLLATE NOCASE IN('primary','external_primary') THEN '"+root+"/' ELSE '/storage/'||m.volume||'/' END)"
                +"||m.folder_key||'/'||m.name ELSE '' END)";
    }
    public static String[] opsFor(String field){
        if(QueryDefinition.fields.contains(field))return new String[]{"eq"};
        if("queryScope".equals(field))return new String[]{"eq"};
        if("origin".equals(field))return new String[]{"in"};
        if("unavailable".equals(field))return new String[]{"eq"};
        if("hasGps".equals(field))return new String[]{"eq","neq","isEmpty","isNotEmpty"};
        if(SmartValues.isFolder(field))return new String[]{"in","notIn"};
        if("tag".equals(field))return new String[]{"allTags","anyTags","noTags","has","notHas","none","contains","notContains","startsWith","notStartsWith","endsWith","notEndsWith"};
        if("orientation".equals(field))return new String[]{"eq","neq","in","notIn"};
        if(Arrays.asList("favorite","video","offline","tagId","albumId","albumRef").contains(field))return new String[]{"eq","neq"};
        if(textField(field))return new String[]{"eq","neq","contains","notContains","startsWith","notStartsWith","endsWith","notEndsWith","isEmpty","isNotEmpty","in","notIn"};
        if(field.startsWith("date"))return new String[]{"eq","neq","gte","lte","gt","lt","between","in","notIn","isEmpty","isNotEmpty","lastDays","lastMonths","lastYears","calendarDays","rollingDays"};
        return new String[]{"eq","neq","gte","lte","gt","lt","between","in","notIn","isEmpty","isNotEmpty"};
    }
    private static String alias(String f){
        String[][] a={{"displayName","name"},{"isFavorite","favorite"},{"mediaType","video"},{"sizeBytes","size"},{"durationMs","duration"},
            {"lensModel","lens"},{"exposureTime","exposure"},{"focalLength35mm","focalLength"}};
        for(String[] x:a)if(x[0].equals(f))return x[1];return f;
    }
    public static SmartRule fromJson(String json){
        SmartRule r=new SmartRule();
        if(json==null||json.trim().isEmpty()){r.error="规则为空";return r;}
        try{
            JSONObject o=new JSONObject(json);
            int version=o.has("version")?o.getInt("version"):1;if(version<1||version>3)throw new IllegalArgumentException("不支持的规则版本");
            if(version<3&&(o.has("semantics")||o.has("view")||o.has("scope")))throw new IllegalArgumentException("规则与版本不匹配");
            if(version==3){
                if(!o.has("conditions")||!o.has("groups")||!o.has("match")||!o.has("not"))throw new IllegalArgumentException("查询定义不完整");
                if(!"unified-v1".equals(o.getString("semantics"))||!"library".equals(o.getString("scope")))
                    throw new IllegalArgumentException("查询版本或范围不可用");
                r.unified=true;
                if(o.has("view"))r.view=QueryDefinition.ViewSpec.read(o.getJSONObject("view"));
            }
            r.match=o.optString("match","all");r.not=o.optBoolean("not",false);
            r.parentOnly=o.optBoolean("parentOnly",false);
            if(o.has("conditions")||o.has("groups"))readNode(o,r.conditions,r.groups,0);
            else{
                if(o.optBoolean("favorite"))r.conditions.add(new Condition("favorite","eq","1"));
                if(o.optInt("minRating")>0)r.conditions.add(new Condition("rating","gte",""+o.getInt("minRating")));
                if(o.optBoolean("untagged"))r.conditions.add(new Condition("tag","none",""));
                if(o.optBoolean("videos"))r.conditions.add(new Condition("video","eq","1"));
                if(o.optLong("tagId")>0)r.conditions.add(new Condition("tagId","eq",""+o.getLong("tagId")));
            }
            r.validate();
        }catch(Exception e){r.error=e.getMessage()==null?"规则格式错误":e.getMessage();}
        return r;
    }
    private static void readNode(JSONObject o,List<Condition> cs,List<Group> gs,int depth)throws Exception{
        if(depth>8)throw new IllegalArgumentException("条件嵌套最多 8 层");
        JSONArray a=o.optJSONArray("conditions");if(o.has("conditions")&&a==null)throw new IllegalArgumentException("conditions 应是数组");
        if(a!=null)for(int i=0;i<a.length();i++){
            JSONObject c=a.getJSONObject(i);String field=c.getString("field"),op=c.getString("op");
            Object value=c.opt("value");
            if("tags".equals(field)&&value instanceof JSONArray){
                Group group=new Group();group.match="any".equals(op)?"any":"all";group.not="none".equals(op);
                if(!Arrays.asList("all","any","none").contains(op))throw new IllegalArgumentException("旧版标签操作无效");
                JSONArray tags=(JSONArray)value;
                for(int j=0;j<tags.length();j++)group.conditions.add(new Condition("tagId","eq",String.valueOf(tags.get(j))));
                gs.add(group);
            }else{
                field=alias(field);String v=value==null||value==JSONObject.NULL?"":String.valueOf(value);
                if("video".equals(field)&&("Image".equalsIgnoreCase(v)||"Video".equalsIgnoreCase(v)))v="Video".equalsIgnoreCase(v)?"1":"0";
                cs.add(new Condition(field,op,v));
            }
        }
        a=o.optJSONArray("groups");if(o.has("groups")&&a==null)throw new IllegalArgumentException("groups 应是数组");
        if(a!=null)for(int i=0;i<a.length();i++){
            JSONObject n=a.getJSONObject(i);Group g=new Group();g.match=n.getString("match");g.not=n.optBoolean("not",false);g.libraryScoped=n.optBoolean("libraryScoped",false);
            readNode(n,g.conditions,g.groups,depth+1);gs.add(g);
        }
    }
    public void validate(){
        if(error!=null)throw new IllegalArgumentException(error);
        int[] count={0};validateNode(match,conditions,groups,0,count);
        if(bindings(conditions,groups)>900)throw new IllegalArgumentException("条件值过多（最多 900 个），请减少目录或数值列表");
    }
    private static String tagCountExistsSql(Condition c){
        if(!"tagCount".equals(c.field))return null;
        String op=c.op,v=c.value==null?"":c.value.trim();
        if(Arrays.asList("between","in","notIn","isEmpty","isNotEmpty").contains(op))return null;
        double n;try{n=number(v);}catch(IllegalArgumentException e){return null;}
        if(("eq".equals(op)||"lte".equals(op))&&n==0)return "m.tag_count=0";
        if((("gt".equals(op)||"neq".equals(op))&&n==0)||("gte".equals(op)&&n==1))return "m.tag_count>0";
        return null;
    }
    private static int bindings(List<Condition> cs,List<Group> gs){int count=0;for(Condition c:cs){if(Arrays.asList("none","isEmpty","isNotEmpty").contains(c.op))continue;if(tagCountExistsSql(c)!=null)continue;if("queryScope".equals(c.field))count+=SmartSource.where(c.value).args.size();else if(SmartValues.isFolder(c.field))count+=SmartValues.folderSql(c,false).args.size();else if(SmartTagRules.matches(c))count+=SmartTagRules.ids(c.value).size();else if(Arrays.asList("in","notIn","between").contains(c.op))try{count+=new JSONArray(c.value).length();}catch(Exception e){throw new IllegalArgumentException("条件值列表无效");}else if(QueryDefinition.relative(c.op))count+=2;else if("tag".equals(c.field)&&Arrays.asList("has","notHas").contains(c.op))count+=2;else if(c.field.startsWith("date")&&c.value!=null&&c.value.trim().matches("\\d{4}-\\d{2}-\\d{2}")&&("eq".equals(c.op)||"neq".equals(c.op)))count+=2;else count++;}for(Group g:gs)count+=bindings(g.conditions,g.groups);return count;}
    private static void validateNode(String match,List<Condition> cs,List<Group> gs,int depth,int[] count){
        if(depth>8||count[0]>200)throw new IllegalArgumentException("规则过于复杂（最多 8 层、200 个条件）");
        if(!"all".equals(match)&&!"any".equals(match))throw new IllegalArgumentException("组合方式必须是 AND 或 OR");
        if(cs.isEmpty()&&gs.isEmpty())throw new IllegalArgumentException("不能保存空条件组");
        for(Condition c:cs){
            count[0]++;if(count[0]>200)throw new IllegalArgumentException("最多 200 个条件");
            if(c==null||!Arrays.asList(FIELD_KEYS).contains(c.field))throw new IllegalArgumentException("未知筛选字段");
            if(!Arrays.asList(opsFor(c.field)).contains(c.op))throw new IllegalArgumentException(fieldLabel(c.field)+"不支持该操作");
            if(QueryDefinition.fields.contains(c.field)){QueryDefinition.validate(c);continue;}
            if("queryScope".equals(c.field)){SmartSource.parse(c.value);continue;}
            if("origin".equals(c.field)){OriginStore.keys(c.value);continue;}
            if(SmartValues.isFolder(c.field)){SmartValues.folderScope(c);continue;}
            if(SmartTagRules.matches(c)){SmartTagRules.ids(c.value);continue;}
            String v=c.value==null?"":c.value.trim();
            if(Arrays.asList("none","isEmpty","isNotEmpty").contains(c.op))continue;
            if(v.isEmpty())throw new IllegalArgumentException(fieldLabel(c.field)+"缺少值");
            if(textField(c.field)&&Arrays.asList("in","notIn").contains(c.op)){
                try{JSONArray values=new JSONArray(v);if(values.length()==0||values.length()>200)throw new Exception();for(int n=0;n<values.length();n++)if(!(values.get(n) instanceof String)||values.getString(n).trim().isEmpty())throw new Exception();}catch(Exception e){throw new IllegalArgumentException("请选择至少一个有效的文本值");}continue;
            }
            if(QueryDefinition.relative(c.op)){if(!c.field.startsWith("date")||!v.matches("[1-9]\\d{0,3}"))throw new IllegalArgumentException("最近时段数量应为 1–9999");continue;}
            if(NUM.containsKey(c.field)){
                if(Arrays.asList("between","in","notIn").contains(c.op)){
                    try{JSONArray a=new JSONArray(v);if(a.length()==0||a.length()>500||("between".equals(c.op)&&a.length()!=2))throw new Exception();
                        for(int j=0;j<a.length();j++)number(a.getString(j));
                        if("between".equals(c.op)&&a.getDouble(0)>a.getDouble(1))throw new Exception();
                    }catch(Exception e){throw new IllegalArgumentException("范围或列表应写成数字数组，例如 [1,5]");}
                }else if(!c.field.startsWith("date")||!v.matches("\\d{4}-\\d{2}-\\d{2}"))number(v);
                else try{java.time.LocalDate.parse(v);}catch(Exception e){throw new IllegalArgumentException("日期无效");}
            }
            if(Arrays.asList("favorite","video","offline","hasGps").contains(c.field)&&!Arrays.asList("0","1","true","false").contains(v.toLowerCase(Locale.ROOT)))
                throw new IllegalArgumentException("是／否请填 1 或 0");
            if(Arrays.asList("tagId","albumId","albumRef").contains(c.field)&&!v.matches("[1-9]\\d{0,18}"))throw new IllegalArgumentException("ID 必须是正整数");
            if(Arrays.asList("tagId","albumId","albumRef").contains(c.field))try{Long.parseLong(v);}catch(Exception e){throw new IllegalArgumentException("引用编号超出范围");}
            if("orientation".equals(c.field))orientationValues(c);
        }
        for(Group g:gs)validateNode(g.match,g.conditions,g.groups,depth+1,count);
    }
    private static double number(String s){try{double n=Double.parseDouble(s);if(!Double.isFinite(n))throw new Exception();return n;}catch(Exception e){throw new IllegalArgumentException("需要有限数字："+s);}}
    static LinkedHashSet<String> orientationValues(Condition c){
        LinkedHashSet<String> values=new LinkedHashSet<>();try{JSONArray array=Arrays.asList("in","notIn").contains(c.op)?new JSONArray(c.value):new JSONArray().put(c.value);if(array.length()<1||array.length()>3)throw new Exception();for(int n=0;n<array.length();n++){Object item=array.get(n);if(!(item instanceof String))throw new Exception();String value=(String)item;value="竖图".equals(value)?"portrait":"横图".equals(value)?"landscape":"方图".equals(value)?"square":value;if(!Arrays.asList("portrait","landscape","square").contains(value))throw new Exception();values.add(value);}return values;}catch(Exception e){throw new IllegalArgumentException("请选择横向、纵向或方形");}
    }
    public String toJson(){
        try{JSONObject json=node(match,not,conditions,groups).put("version",2);
            if(unified||view!=null||QueryDefinition.modern(conditions,groups)){
                json.put("version",3).put("semantics","unified-v1").put("scope","library");
                if(view!=null)json.put("view",view.json());
            }
            if(parentOnly)json.put("parentOnly",true);return json.toString();}catch(Exception e){throw new IllegalArgumentException(e);}
    }
    private static JSONObject node(String match,boolean not,List<Condition> cs,List<Group> gs)throws Exception{
        JSONObject n=new JSONObject().put("match",match).put("not",not);JSONArray c=new JSONArray(),g=new JSONArray();
        for(Condition x:cs)c.put(new JSONObject().put("field",x.field).put("op",x.op).put("value",x.value));
        for(Group x:gs){JSONObject child=node(x.match,x.not,x.conditions,x.groups);if(x.libraryScoped)child.put("libraryScoped",true);g.put(child);}
        return n.put("conditions",c).put("groups",g);
    }
    public Sql toSql(){
        List<String> args=new ArrayList<>();
        try{validate();if(parentOnly)throw new IllegalArgumentException("需要上级相册范围");return new Sql(build(match,not,conditions,groups,args),args);}
        catch(IllegalArgumentException e){return new Sql("0=1",new ArrayList<>());}
    }

    Sql toLibrarySql(){
        List<String> args=new ArrayList<>();
        try{
            validate();if(parentOnly)throw new IllegalArgumentException("需要上级相册范围");
            if(!hasSpecialScopes(conditions,groups))
                return new Sql(LibraryQuery.visibleMedia("all")+" AND "+build(match,not,conditions,groups,args),args);
            return flattenIndexedBindings(scopeNode(match,not,conditions,groups,args).visible(),args);
        }catch(IllegalArgumentException invalid){return new Sql("0=1",new ArrayList<>());}
    }

    private static final java.util.regex.Pattern NUMBERED_BINDINGS=java.util.regex.Pattern.compile("'(?:''|[^'])*'|\\?[0-9]+");

    static Sql flattenIndexedBindings(String sql,List<String> args){
        java.util.regex.Matcher tokens=NUMBERED_BINDINGS.matcher(sql);
        List<String> bindings=new ArrayList<>();
        StringBuffer flattened=new StringBuffer();
        while(tokens.find()){
            String token=tokens.group();
            if(token.charAt(0)=='?'){
                int index=Integer.parseInt(token.substring(1))-1;
                if(index<0||index>=args.size())throw new IllegalArgumentException("智能规则参数无效");
                bindings.add(args.get(index));
                tokens.appendReplacement(flattened,"?");
            }else tokens.appendReplacement(flattened,java.util.regex.Matcher.quoteReplacement(token));
        }
        return new Sql(tokens.appendTail(flattened).toString(),bindings);
    }

    private static boolean hasSpecialScopes(List<Condition> conditions,List<Group> groups){
        for(Condition c:conditions)if("queryScope".equals(c.field)&&SmartSource.includesSpecialMedia(c.value))return true;
        for(Group g:groups)if(hasSpecialScopes(g.conditions,g.groups))return true;
        return false;
    }

    private static final class ScopeMatch {
        final String predicate,admission;
        ScopeMatch(String predicate,String admission){this.predicate=predicate;this.admission=admission;}
        String visible(){
            String normal=LibraryQuery.visibleMedia("all");
            return "("+predicate+" AND ("+normal+(admission==null?"":" OR "+admission)+"))";
        }
    }

    private static ScopeMatch scopeNode(String mode,boolean invert,List<Condition> conditions,List<Group> groups,List<String> args){
        List<ScopeMatch> terms=new ArrayList<>();
        for(Condition c:conditions){
            int offset=args.size();
            String predicate=indexedBindings(condition(c,args),offset);
            boolean special=!invert&&"queryScope".equals(c.field)&&SmartSource.includesSpecialMedia(c.value);
            terms.add(new ScopeMatch(invert?"NOT ("+predicate+")":predicate,special?predicate:null));
        }
        for(Group g:groups){
            if(g.libraryScoped){
                ScopeMatch source=scopeNode(g.match,g.not,g.conditions,g.groups,args);
                terms.add(new ScopeMatch(invert?"NOT "+source.visible():source.visible(),invert?null:source.admission));
            }else terms.add(scopeNode(g.match,g.not^invert,g.conditions,g.groups,args));
        }
        boolean all="all".equals(mode)^invert;
        List<String> predicates=new ArrayList<>(),admissions=new ArrayList<>();
        for(ScopeMatch term:terms){
            predicates.add(term.predicate);
            if(term.admission!=null){
                // In an OR, the same branch must both match and explicitly admit the item.
                admissions.add(all||term.admission.equals(term.predicate)?term.admission:"("+term.predicate+" AND "+term.admission+")");
            }
        }
        return new ScopeMatch("("+String.join(all?" AND ":" OR ",predicates)+")",
                admissions.isEmpty()?null:"("+String.join(" OR ",admissions)+")");
    }

    private static final java.util.regex.Pattern SQL_TOKENS=java.util.regex.Pattern.compile("'(?:''|[^'])*'|\\?");
    private static String indexedBindings(String sql,int offset){
        // A predicate may also occur in the admission check. Reuse its bind slots.
        java.util.regex.Matcher tokens=SQL_TOKENS.matcher(sql);
        StringBuffer indexed=new StringBuffer();
        while(tokens.find())tokens.appendReplacement(indexed,java.util.regex.Matcher.quoteReplacement(
                "?".equals(tokens.group())?"?"+(++offset):tokens.group()));
        return tokens.appendTail(indexed).toString();
    }
    private static String build(String match,boolean not,List<Condition> cs,List<Group> gs,List<String> args){
        List<String> parts=new ArrayList<>();
        for(Condition c:cs)parts.add(condition(c,args));
        for(Group g:gs)parts.add(build(g.match,g.not,g.conditions,g.groups,args));
        return (not?"NOT ":"")+"("+String.join("all".equals(match)?" AND ":" OR ",parts)+")";
    }
    private static String condition(Condition c,List<String>a){
        String f=c.field,op=c.op,v=c.value==null?"":c.value.trim(),expr;
        if(QueryDefinition.fields.contains(f))return QueryDefinition.predicate(c,a);
        if("origin".equals(f))return OriginStore.filter(v,a,c.anchorTag==TagQueryPlan.POINT_LOOKUP);
        if("albumRef".equals(f))throw new IllegalArgumentException("需要从图库解析相册范围");
        if("unavailable".equals(f))throw new IllegalArgumentException("条件暂不可用："+v);
        if("queryScope".equals(f)){Sql source=SmartSource.where(c.value);a.addAll(source.args);return "("+source.where+")";}
        if(SmartValues.isFolder(f)){Sql folders=SmartValues.folderSql(c,"notIn".equals(op));a.addAll(folders.args);return folders.where;}
        if(SmartTagRules.matches(c)){Sql tags=SmartTagRules.sql(c);a.addAll(tags.args);return tags.where;}
        if("tag".equals(f)||"tagId".equals(f)){
            if("none".equals(op))return "m.tag_count=0";
            boolean neg=Arrays.asList("notHas","neq","notContains","notStartsWith","notEndsWith").contains(op);
            if("tagId".equals(f)){a.add(v);return neg?"NOT EXISTS(SELECT 1 FROM media_tags mt WHERE mt.media_id=m.id AND mt.tag_id=?)":TagQueryPlan.positive(c.anchorTag,Long.parseLong(v));}
            if(Arrays.asList("contains","startsWith","endsWith","notContains","notStartsWith","notEndsWith").contains(op)){
                String q=text("t.name",op.replace("notContains","contains").replace("notStartsWith","startsWith").replace("notEndsWith","endsWith"),v,a);
                return (neg?"NOT ":"")+"EXISTS(SELECT 1 FROM media_tags mt JOIN tags t ON t.id=mt.tag_id WHERE mt.media_id=m.id AND "+q+")";
            }
            a.add(v);a.add(v);
            return (neg?"NOT ":"")+"EXISTS(SELECT 1 FROM media_tags mt WHERE mt.media_id=m.id AND mt.tag_id IN (SELECT id FROM tags WHERE name=? UNION SELECT tag_id FROM tag_aliases WHERE alias=?))";
        }
        if("albumId".equals(f)){
            a.add(v);
            if("neq".equals(op))return "NOT EXISTS(SELECT 1 FROM album_items ai WHERE ai.media_id=m.id AND ai.album_id=?)";
            return c.anchorTag==TagQueryPlan.POINT_LOOKUP
                    ?"EXISTS(SELECT 1 FROM album_items ai WHERE ai.album_id=? AND ai.media_id=m.id)"
                    :"m.id IN(SELECT ai.media_id FROM album_items ai WHERE ai.album_id=?)";
        }
        if("orientation".equals(f)){
            List<String> comparisons=new ArrayList<>();for(String direction:orientationValues(c))comparisons.add("m.width"+("portrait".equals(direction)?"<":"landscape".equals(direction)?">":"=")+"m.height");
            return (Arrays.asList("neq","notIn").contains(op)?"NOT ":"")+"(m.width>0 AND m.height>0 AND ("+String.join(" OR ",comparisons)+"))";
        }
        if(textField(f)){
            String column="fullPath".equals(f)?fullPathExpression():TEXT.get(f);
            boolean ext="extension".equals(f);
            if(Arrays.asList("in","notIn").contains(op)){try{JSONArray values=new JSONArray(v);List<String> marks=new ArrayList<>();for(int n=0;n<values.length();n++){String item=values.getString(n);a.add(ext?item.replaceFirst("^\\.","").toLowerCase(Locale.ROOT):item);marks.add("?");}if(ext&&"in".equals(op))return column+" IN ("+String.join(",",marks)+")";return "COALESCE("+column+",'')"+("notIn".equals(op)?" NOT IN (":" IN (")+String.join(",",marks)+")";}catch(Exception e){throw new IllegalArgumentException(e);}}
            if(ext&&"eq".equals(op)){a.add(v.replaceFirst("^\\.","").toLowerCase(Locale.ROOT));return column+"=?";}
            return text(column,op,ext?v.replaceFirst("^\\.","").toLowerCase(Locale.ROOT):v,a);
        }
        if("hasGps".equals(f)){if("isEmpty".equals(op)||"isNotEmpty".equals(op))return "m.gps_present"+("isEmpty".equals(op)?" IS NULL":" IS NOT NULL");a.add("1".equals(v)||"true".equalsIgnoreCase(v)?"1":"0");return "m.gps_present"+("neq".equals(op)?"<>":"=")+"CAST(? AS INTEGER)";}
        if(Arrays.asList("favorite","video","offline").contains(f)){
            expr="video".equals(f)?"m.is_video":"m."+f;a.add("1".equals(v)||"true".equalsIgnoreCase(v)?"1":"0");
            return expr+("neq".equals(op)?"<>":"=")+"?";
        }
        expr=NUM.get(f);
        if(DATE_FIELDS.contains(f)){
            if("isEmpty".equals(op))return "("+expr+" IS NULL OR "+expr+"<=0)";
            if("isNotEmpty".equals(op))return expr+">0";
        }
        if("calendarDays".equals(op)||"rollingDays".equals(op))return QueryDefinition.interval(c,expr,a);
        if(op.startsWith("last")){long amount=Long.parseLong(v);java.time.ZonedDateTime now=QueryDefinition.now();java.time.ZonedDateTime start="lastDays".equals(op)?now.minusDays(amount):"lastMonths".equals(op)?now.minusMonths(amount):now.minusYears(amount);a.add(""+start.toInstant().toEpochMilli());a.add(""+now.toInstant().toEpochMilli());return "("+expr+">0 AND "+expr+" BETWEEN CAST(? AS NUMERIC) AND CAST(? AS NUMERIC))";}

        if("isEmpty".equals(op)||"isNotEmpty".equals(op))return expr+("isEmpty".equals(op)?" IS NULL":" IS NOT NULL");
        String tagCountSql=tagCountExistsSql(c);
        if(tagCountSql!=null)return tagCountSql;
        boolean calendarDate=c.field.startsWith("date")&&v.matches("\\d{4}-\\d{2}-\\d{2}");
        if(calendarDate){
            java.time.ZoneId zone=QueryDefinition.now().getZone();
            java.time.LocalDate day=java.time.LocalDate.parse(v);
            long startMs=day.atStartOfDay(zone).toInstant().toEpochMilli();
            long nextDayStartMs=day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli();
            // Clamp lower seeks to valid timestamps, with no competing > 0 predicate.
            // Keep the legacy dateAdded field unchanged.
            boolean mediaDate=DATE_FIELDS.contains(f);
            String known=mediaDate?expr+">0 AND ":"";
            if("eq".equals(op)||"neq".equals(op)){
                boolean equal="eq".equals(op);
                a.add(Long.toString(mediaDate&&equal?Math.max(1,startMs):startMs));
                a.add(Long.toString(nextDayStartMs));
                return equal?"("+expr+">=CAST(? AS INTEGER) AND "+expr+"<CAST(? AS INTEGER))"
                        :"("+known+"("+expr+"<CAST(? AS INTEGER) OR "+expr+">=CAST(? AS INTEGER)))";
            }
            if("gt".equals(op)||"gte".equals(op)){
                long from="gt".equals(op)?nextDayStartMs:startMs;
                a.add(Long.toString(mediaDate?Math.max(1,from):from));
                return expr+">=CAST(? AS INTEGER)";
            }
            if("lt".equals(op)||"lte".equals(op)){
                a.add(Long.toString("lt".equals(op)?startMs:nextDayStartMs));
                return "("+known+expr+"<CAST(? AS INTEGER))";
            }
        }
        // rawQuery binds selectionArgs as text; computed SQLite expressions have
        // no column affinity. Cast parameters, including lists and ranges.
        String parameter="CAST(? AS NUMERIC)";
        if(Arrays.asList("between","in","notIn").contains(op)){
            try{
                JSONArray list=new JSONArray(v);
                if("between".equals(op)){a.add(list.getString(0));a.add(list.getString(1));return expr+" BETWEEN "+parameter+" AND "+parameter;}
                List<String> marks=new ArrayList<>();for(int i=0;i<list.length();i++){marks.add(parameter);a.add(list.getString(i));}
                return expr+("notIn".equals(op)?" NOT IN (":" IN (")+String.join(",",marks)+")";
            }catch(Exception e){throw new IllegalArgumentException(e);}
        }
        a.add(v);return expr+" "+numericOp(op)+" "+parameter;
    }
    private static String text(String col,String op,String v,List<String>a){
        if("isEmpty".equals(op))return "("+col+" IS NULL OR "+col+"='')";
        if("isNotEmpty".equals(op))return "("+col+" IS NOT NULL AND "+col+"<>'')";
        if("eq".equals(op)||"neq".equals(op)){a.add(v);return "COALESCE("+col+",'') "+("eq".equals(op)?"=":"<>")+" ?";}
        String x=LibraryQuery.escape(v);
        a.add(("startsWith".equals(op)||"notStartsWith".equals(op))?x+"%":("endsWith".equals(op)||"notEndsWith".equals(op))?"%"+x:"%"+x+"%");
        return "COALESCE("+col+",'') "+(Arrays.asList("notContains","notStartsWith","notEndsWith").contains(op)?"NOT ":"")+"LIKE ? ESCAPE '\\'";
    }
    static String numericOp(String s){switch(s){case "neq":return "<>";case "gt":return ">";case "gte":return ">=";case "lt":return "<";case "lte":return "<=";default:return "=";}}
    public String describe(){return error==null?description(match,not,conditions,groups):"规则错误："+error;}
    private static String description(String m,boolean not,List<Condition> cs,List<Group> gs){
        List<String> p=new ArrayList<>();for(Condition c:cs)p.add("queryScope".equals(c.field)?SmartSource.describe(SmartSource.parse(c.value)):fieldLabel(c.field)+" "+opLabel(c.op)+" "+SmartValues.display(c));
        for(Group g:gs)p.add(description(g.match,g.not,g.conditions,g.groups));
        return (not?"排除 ":"")+"("+String.join("all".equals(m)?" 且 ":" 或 ",p)+")";
    }
    static String fieldLabel(String f){for(int i=0;i<FIELD_KEYS.length;i++)if(FIELD_KEYS[i].equals(f))return FIELD_LABELS[i];return f;}
    public static String opLabel(String o){if("calendarDays".equals(o))return "近 N 个自然日";if("rollingDays".equals(o))return "近 N × 24 小时";if("allTags".equals(o))return "全部包括";if("anyTags".equals(o))return "至少包括一个";if("noTags".equals(o))return "全部不包括";if("lastDays".equals(o))return "最近若干天";if("lastMonths".equals(o))return "最近若干月";if("lastYears".equals(o))return "最近若干年";if("notStartsWith".equals(o))return "开头不是";if("notEndsWith".equals(o))return "结尾不是";for(int i=0;i<OP_KEYS.length;i++)if(OP_KEYS[i].equals(o))return OP_LABELS[i];return o;}
    public static String fieldLabelAt(int i){return FIELD_LABELS[i];}
    public static String fieldKeyAt(int i){return FIELD_KEYS[i];}
    public static String opLabelAt(int i){return OP_LABELS[i];}
    public static String opKeyAt(int i){return OP_KEYS[i];}
    public static String fieldHint(String f){
        if(f.startsWith("date"))return "YYYY-MM-DD 或毫秒时间戳";
        if(Arrays.asList("video","favorite","offline").contains(f))return "1=是，0=否";
        if("orientation".equals(f))return "竖图／横图／方图";
        if("rating".equals(f))return "0–5；范围示例 [3,5]";
        if("tag".equals(f))return "标签或别名";
        return NUM.containsKey(f)?"数字；范围示例 [1,5]":"值";
    }
}
