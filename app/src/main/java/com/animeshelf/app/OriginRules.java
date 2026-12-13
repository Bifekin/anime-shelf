package com.animeshelf.app;

import android.content.Context;
import java.util.*;
import java.util.regex.Pattern;
import org.json.*;

/** Immutable decision rules. No content resolver, file, network or database access. */
final class OriginRules {
    static final String UNKNOWN="unknown";
    static final List<String> KEYS=List.of("pixiv","x","danbooru","gelbooru","fanbox","fantia",
            "weibo","bilibili","lofter","yandere","konachan","other",UNKNOWN);
    static final int MANUAL=1,AUTO=2,HINT=3,CONFLICT=4;
    private static final Pattern KEY=Pattern.compile("(?:[a-z]+|custom_[0-9a-f]{32})");

    private static final Pattern NUMBER=Pattern.compile("\\([0-9]{1,8}\\)");
    private static final Map<String,String> DOMAINS=Map.ofEntries(
            Map.entry("pixiv.net","pixiv"),Map.entry("x.com","x"),Map.entry("twitter.com","x"),
            Map.entry("danbooru.donmai.us","danbooru"),Map.entry("gelbooru.com","gelbooru"),
            Map.entry("fanbox.cc","fanbox"),Map.entry("fantia.jp","fantia"),Map.entry("weibo.com","weibo"),
            Map.entry("weibo.cn","weibo"),Map.entry("bilibili.com","bilibili"),Map.entry("lofter.com","lofter"));
    record Result(String platform,int state,String evidence) {
        static Result manual(String key){return new Result(UNKNOWN.equals(key)?null:key,MANUAL,"");}
    }
    record Rule(String type,String value,String key,boolean children,boolean automatic) {
        Rule {
            value=value.trim();
            if(!List.of("folder","prefix","word","glob").contains(type)||value.isEmpty()
                    ||value.length()>(type.equals("folder")?2048:100)||!validKey(key)||UNKNOWN.equals(key))
                throw new IllegalArgumentException();
            if(type.equals("folder")){
                int split=value.indexOf('|');
                if(split<1)throw new IllegalArgumentException();
                value=directory(value.substring(0,split),value.substring(split+1));
            }else{
                value=value.toLowerCase(Locale.ROOT);
                if(value.indexOf('/')>=0||value.indexOf('\\')>=0||value.chars().allMatch(c->c=='*'||c=='?'))
                    throw new IllegalArgumentException();
            }
        }
        boolean matches(String name){
            return switch(type){
                case "prefix" -> name.startsWith(value);
                case "word" -> name.contains(value);
                case "glob" -> glob(value,name);
                default -> false;
            };
        }
        JSONObject json() throws JSONException {
            return new JSONObject().put("type",type).put("value",value).put("key",key)
                    .put("children",children).put("automatic",automatic);
        }
    }
    static boolean validKey(String key){
        return key!=null&&KEY.matcher(key).matches()&&(key.startsWith("custom_")||KEYS.contains(key));
    }
    static String hostPlatform(String host){
        if(host==null)return null;
        String name=host.toLowerCase(Locale.ROOT);
        for(;;){
            String key=DOMAINS.get(name);
            if(key!=null)return key;
            int pos=name.indexOf('.');
            if(pos<0)return null;
            name=name.substring(pos+1);
        }
    }
    static String directory(String volume,String path){
        String folder=path==null||path.isEmpty()?"":FolderUtils.normalize(path);
        return (volume==null?"primary":volume.toLowerCase(Locale.ROOT))+"|"+folder;
    }
    // At most 100 pattern characters, no regular-expression engine or recursion.
    private static boolean glob(String p,String n){
        int i=0,j=0,star=-1,start=0;
        while(i<n.length()){
            if(j<p.length()&&p.charAt(j)=='*'){star=j++;start=i;}
            else if(j<p.length()&&(p.charAt(j)=='?'||p.charAt(j)==n.charAt(i))){i++;j++;}
            else if(star>=0){j=star+1;i=++start;}
            else return false;
        }
        while(j<p.length()&&p.charAt(j)=='*')j++;
        return j==p.length();
    }

    final String json;
    final boolean enabled,prefixAuto;
    final long version;
    final Map<String,String> custom=new LinkedHashMap<>();
    final Set<String> disabled=new HashSet<>();
    final List<Rule> rules=new ArrayList<>();
    private final Map<String,Rule> folders=new HashMap<>();
    private final List<Rule> names=new ArrayList<>();
    OriginRules(String json) throws JSONException {
        this.json=json;
        JSONObject cfg=new JSONObject(json);
        enabled=cfg.optBoolean("enabled",true);
        prefixAuto=cfg.optBoolean("prefixAuto",false);
        version=cfg.optLong("version",0);
        JSONObject platforms=cfg.optJSONObject("custom");
        if(platforms!=null)for(Iterator<String> it=platforms.keys();it.hasNext();){
            String key=it.next(),name=platforms.getString(key).trim();
            if(!validKey(key)||!key.startsWith("custom_")||name.isEmpty()||name.length()>48)
                throw new IllegalArgumentException();
            custom.put(key,name);
            if(cfg.optJSONObject("disabled")!=null&&cfg.getJSONObject("disabled").optBoolean(key))disabled.add(key);
        }
        JSONArray list=cfg.optJSONArray("rules");
        if(list==null)return;
        if(list.length()>500)throw new IllegalArgumentException();
        Set<String> boundFolders=new HashSet<>();
        for(int i=0;i<list.length();i++){
            JSONObject o=list.getJSONObject(i);
            Rule r=new Rule(o.getString("type"),o.getString("value"),o.getString("key"),
                    o.optBoolean("children"),o.optBoolean("automatic"));
            if(!KEYS.contains(r.key)&&!custom.containsKey(r.key))throw new IllegalArgumentException();
            if("folder".equals(r.type)&&!boundFolders.add(r.value))throw new IllegalArgumentException();
            rules.add(r);
            if(disabled.contains(r.key))continue;
            if("folder".equals(r.type))folders.put(r.value,r);
            else names.add(r);
        }
    }
    List<String> keys(boolean includeDisabled){
        List<String> result=new ArrayList<>(KEYS);
        for(String key:custom.keySet())if(includeDisabled||!disabled.contains(key))result.add(key);
        return result;
    }
    String label(Context c,String key){
        int i=KEYS.indexOf(key==null?UNKNOWN:key);
        return i<0?custom.getOrDefault(key,c.getString(R.string.origin_missing))
                :c.getResources().getStringArray(R.array.origin_names)[i];
    }
    private record Folder(Rule rule,Set<String> hints){}
    private Folder lookup(String volume,String path){
        String dir=directory(volume,path);
        Rule rule=folders.get(dir);
        int split=dir.indexOf('|');
        String relative=dir.substring(split+1);
        int end=dir.length();
        while(rule==null&&end>split+1){
            end=Math.max(split+1,dir.lastIndexOf('/',end-1));
            Rule parent=folders.get(dir.substring(0,end));
            if(parent!=null&&parent.children)rule=parent;
        }
        Set<String> hints=new LinkedHashSet<>();
        for(String part:relative.toLowerCase(Locale.ROOT).split("/")){
            String key=switch(part){
                case "twitter"->"x"; case "微博"->"weibo"; case "哔哩哔哩"->"bilibili";
                default->part;
            };
            if(KEYS.contains(key)&&!key.equals(UNKNOWN)&&!key.equals("other"))hints.add(key);
        }
        return new Folder(rule,hints);
    }
    static String stem(String filename){
        String name=filename.toLowerCase(Locale.ROOT);
        int dot=name.lastIndexOf('.');
        if(dot>0)name=name.substring(0,dot);
        if(name.endsWith(")")){
            int suffix=name.lastIndexOf('(');
            if(suffix>0&&NUMBER.matcher(name).region(suffix,name.length()).matches())
                name=name.substring(0,suffix).trim();
        }
        return name;
    }

    /** Folder decisions live for one batch only. Evidence holds keys, never paths or URLs. */
    final class Batch {
        private final Context context;
        private SourceFilenameRules builtins;
        Batch(Context context){this.context=context.getApplicationContext();}
        private final Map<String,Folder> cache=new HashMap<>();
        Result match(String volume,String path,String filename,Set<String> metadata){
            Folder folder=cache.computeIfAbsent(volume+"|"+path,k->lookup(volume,path));
            if(builtins==null)builtins=SourceFilenameRules.get(context);
            SourceFilenameRules.Hit hit=builtins.match(filename);
            if(hit==null&&names.isEmpty()&&metadata.isEmpty()&&folder.rule==null&&folder.hints.isEmpty())return null;
            String name=names.isEmpty()?"":stem(filename);
            Set<String> strong=new LinkedHashSet<>(),weak=new LinkedHashSet<>();
            Rule dir=folder.rule;
            if(dir!=null)(dir.automatic?strong:weak).add("folder:"+dir.key);
            for(Rule r:names)if(r.matches(name))(r.automatic?strong:weak).add("rule:"+r.key);
            for(String key:metadata)strong.add("host:"+key);

            if(hit!=null)(hit.automatic(prefixAuto)?strong:weak).add(hit.evidence());
            for(String key:folder.hints)weak.add("path:"+key);
            if(strong.isEmpty()&&weak.isEmpty())return null;
            Set<String> chosen=strong.isEmpty()?weak:strong;
            Set<String> keys=new LinkedHashSet<>();
            for(String item:chosen)keys.add(item.substring(item.indexOf(':')+1));
            boolean conflict=keys.size()>1;
            return new Result(!strong.isEmpty()&&!conflict?keys.iterator().next():null,
                    conflict?CONFLICT:strong.isEmpty()?HINT:AUTO,String.join(",",chosen));
        }
    }
}
