package com.animeshelf.app;

import android.content.Context;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.*;
import org.json.*;

/** Versioned offline data. The pack can select bounded fields, never supply arbitrary regex code. */
final class SourceFilenameRules {
    static final int VERSION=1;
    private static volatile SourceFilenameRules instance;
    private static final Pattern FIELD=Pattern.compile("\\{([a-z]+)\\}");
    private static final Pattern COPY=Pattern.compile(" \\([1-9][0-9]{0,19}\\)$");
    private final Set<String> extensions=new HashSet<>();
    private final Map<Character,List<Entry>> byInitial=new HashMap<>();
    record Hit(String id,int revision,String key,boolean eligible,boolean validated){
        String evidence(){return "file/"+id+"/"+revision+":"+key;}
        boolean automatic(boolean allowPixiv){return eligible&&(validated||allowPixiv&&id.equals("PX01"));}
    }
    private record Entry(Pattern pattern,Hit hit){}

    static SourceFilenameRules get(Context context){
        SourceFilenameRules value=instance;
        if(value!=null)return value;
        synchronized(SourceFilenameRules.class){
            if(instance==null){
                try(InputStream raw=context.getResources().openRawResource(R.raw.source_filename_rules);
                    BufferedReader reader=new BufferedReader(new InputStreamReader(raw,StandardCharsets.UTF_8))){
                    StringBuilder text=new StringBuilder();
                    for(String line;(line=reader.readLine())!=null;)text.append(line);
                    instance=new SourceFilenameRules(new JSONObject(text.toString()));
                }catch(IOException|JSONException e){throw new IllegalStateException(e);}
            }
            return instance;
        }
    }
    SourceFilenameRules(JSONObject root) throws JSONException{
        if(root.getInt("formatVersion")!=1||root.getInt("contentVersion")!=VERSION)
            throw new IllegalArgumentException();
        JSONArray ext=root.getJSONArray("extensions");
        for(int i=0;i<ext.length();i++)extensions.add(ext.getString(i));
        JSONArray rules=root.getJSONArray("rules");
        Set<String> ids=new HashSet<>();
        for(int i=0;i<rules.length();i++){
            JSONObject row=rules.getJSONObject(i);
            String id=row.getString("id"),key=row.getString("platform");
            if(!ids.add(id)||!OriginRules.KEYS.contains(key)||!"template".equals(row.getString("type")))
                throw new IllegalArgumentException();
            if(!row.getBoolean("enabled"))continue;
            Hit hit=new Hit(id,row.getInt("revision"),key,"AUTO".equals(row.getString("policy")),row.getBoolean("validated"));
            JSONArray templates=row.getJSONObject("parameters").getJSONArray("templates");
            for(int t=0;t<templates.length();t++){
                String template=templates.getString(t);
                if(template.length()>96)throw new IllegalArgumentException();
                char first=template.startsWith("{work}")?'0':template.charAt(0);
                byInitial.computeIfAbsent(first,c->new ArrayList<>()).add(new Entry(compile(template),hit));
            }
        }
    }
    private static Pattern compile(String template){
        Matcher fields=FIELD.matcher(template);
        int end=0;
        StringBuilder pattern=new StringBuilder();
        while(fields.find()){
            pattern.append(Pattern.quote(template.substring(end,fields.start())));
            pattern.append(switch(fields.group(1)){
                case "id" -> "(?=[0-9]{0,19}[1-9])[0-9]{1,20}";
                case "work" -> "(?=[0-9]{0,11}[1-9])[0-9]{5,12}";
                case "post" -> "(?=[0-9]{0,19}[1-9])[0-9]{15,20}";
                case "page" -> "[0-9]{1,20}";
                case "part" -> "[0-9]{1,3}";
                case "n" -> "[0-9]{1,4}";
                case "hex" -> "[0-9a-f]{32}";
                case "title" -> "\\S[^\\r\\n]{0,254}";
                default -> throw new IllegalArgumentException();
            });
            end=fields.end();
        }
        return Pattern.compile(pattern.append(Pattern.quote(template.substring(end))).toString());
    }
    Hit match(String filename){
        int start=1+Math.max(filename.lastIndexOf('/'),filename.lastIndexOf('\\'));
        int dot=filename.lastIndexOf('.');
        if(dot<=start||dot-start>512||filename.length()-dot>6)return null;
        char c=Character.toLowerCase(filename.charAt(start));
        List<Entry> candidates=byInitial.get(c>='0'&&c<='9'?'0':c);
        if(candidates==null||!extensions.contains(filename.substring(dot+1).toLowerCase(Locale.ROOT)))return null;
        String name=filename.substring(start,dot).toLowerCase(Locale.ROOT);
        for(Entry entry:candidates)if(entry.pattern.matcher(name).matches())return entry.hit;
        if(name.endsWith(")")){
            Matcher copy=COPY.matcher(name);
            if(copy.find()){
                String bare=name.substring(0,copy.start());
                for(Entry entry:candidates)if(entry.pattern.matcher(bare).matches())return entry.hit;
            }
        }
        return null;
    }
}
