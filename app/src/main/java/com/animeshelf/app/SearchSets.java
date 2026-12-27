package com.animeshelf.app;

import java.util.*;
import org.json.JSONArray;

/** Discrete quick filters. An absent key means unrestricted, including unknown dimensions. */
final class SearchSets {
    static final List<String> KEYS=List.of("rating","type","orientation");
    static List<String> options(String field){
        return switch(field){
            case "rating" -> List.of("0","1","2","3","4","5");
            case "type" -> List.of("image","gif","video");
            case "orientation" -> List.of("landscape","portrait","square");
            default -> throw new IllegalArgumentException("未知筛选维度");
        };
    }
    static Set<String> parse(String field,String encoded){
        List<String> all=options(field);
        Set<String> values=new LinkedHashSet<>();
        for(String v:encoded.split(",",-1))if(!all.contains(v)||!values.add(v))
            throw new IllegalArgumentException("无效选择，请至少选择一项");
        return values;
    }
    static Set<String> selected(SearchSpec spec,String field){
        var f=spec.filters;
        String stored=f.get(field+"Set");
        if(stored!=null){
            try{return parse(field,stored);}catch(IllegalArgumentException invalid){return Set.of();}
        }
        List<String> all=options(field);
        Set<String> set=new LinkedHashSet<>(all);
        if(f.containsKey(field)){
            String old=f.get(field);
            set.retainAll(field.equals("type")&&old.equals("image")?List.of("image","gif"):List.of(old));
        }
        if(field.equals("rating")){
            try{
                int low=Integer.parseInt(f.getOrDefault("minRating","0"));
                int high=Integer.parseInt(f.getOrDefault("maxRating","5"));
                if(low<0||high>5)return Set.of();
                set.removeIf(v->Integer.parseInt(v)<low||Integer.parseInt(v)>high);
            }catch(NumberFormatException bad){return Set.of();}
        }
        return set;
    }
    static void toggle(SearchSpec spec,String field,String option){
        var selected=new LinkedHashSet<>(selected(spec,field));
        if(!selected.remove(option))selected.add(option);
        clear(spec,field);
        var canonical=new ArrayList<>(options(field));
        if(selected.size()==canonical.size())return;
        canonical.retainAll(selected);
        spec.filters.put(field+"Set",String.join(",",canonical));
    }
    static void clear(SearchSpec spec,String field){
        spec.filters.remove(field);spec.filters.remove(field+"Set");
        if(field.equals("orientation"))spec.filters.remove("knownOrientation");
        if(field.equals("rating")){spec.filters.remove("minRating");spec.filters.remove("maxRating");}
    }
    // Only pull independent, losslessly representable operands out of a top-level AND.
    static void project(SearchSpec spec,SmartRule source){
        if(source.not||!"all".equals(source.match)||source.parentOnly||source.error!=null)return;
        SmartRule tree=SmartRule.fromJson(source.toJson());
        if(tree.error!=null)return;
        projectDateRange(spec,tree);
        var rating=tree.conditions.stream().filter(c->"rating".equals(c.field)).collect(java.util.stream.Collectors.toList());
        if(!rating.isEmpty()){
            Map<String,String> values=new HashMap<>();
            for(var c:rating){
                String key=switch(c.op){
                    case "eq"->"rating";case "gte"->"minRating";case "lte"->"maxRating";
                    case "in"->"ratingSet";default->"";
                };
                String v=c.op.equals("in")?ratingList(c.value):c.value.matches("[0-5]")?c.value:null;
                if(key.isEmpty()||v==null||values.put(key,v)!=null){values.clear();break;}
            }
            if(!values.isEmpty()&&(rating.size()==1||values.containsKey("minRating")&&values.containsKey("maxRating"))){
                spec.filters.putAll(values);tree.conditions.removeAll(rating);
            }
        }
        var directions=tree.conditions.stream().filter(c->"orientation".equals(c.field)).collect(java.util.stream.Collectors.toList());
        if(directions.size()==1){
            var c=directions.get(0);
            if(c.op.equals("in")||c.op.equals("eq")){
                var set=SmartRule.orientationValues(c);
                if(set.size()==3)spec.filters.put("knownOrientation","1");
                else spec.filters.put("orientationSet",String.join(",",set));
                tree.conditions.remove(c);
            }
        }
        for(var group:tree.groups){
            String kinds=mediaKinds(group);
            if(kinds!=null){
                spec.filters.put("typeSet",kinds);
                tree.groups.remove(group);break;
            }
        }
        if(spec.filters.isEmpty())return;
        spec.advanced=tree.conditions.isEmpty()&&tree.groups.isEmpty()?"":tree.toJson();
    }
    // The single calendar can represent one pair of bounds, never a mixed or relative date expression.
    private static void projectDateRange(SearchSpec spec,SmartRule tree){
        SmartRule.Condition low=null,high=null;
        for(var c:tree.conditions){
            if(!SmartRule.DATE_FIELDS.contains(c.field))continue;
            if(!c.value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}"))return;
            if("gte".equals(c.op)&&low==null)low=c;
            else if("lte".equals(c.op)&&high==null)high=c;
            else return;
        }
        if(low==null&&high==null)return;
        if(low!=null&&high!=null&&(!low.field.equals(high.field)||low.value.compareTo(high.value)>0))return;
        String field=low!=null?low.field:high.field;
        if(!"dateModified".equals(field))spec.filters.put("dateField",field);
        if(low!=null){spec.filters.put("minDate",low.value);tree.conditions.remove(low);}
        if(high!=null){spec.filters.put("maxDate",high.value);tree.conditions.remove(high);}
    }
    private static String ratingList(String value){
        try{
            JSONArray a=new JSONArray(value);
            StringJoiner joined=new StringJoiner(",");
            for(int i=0;i<a.length();i++)joined.add(a.getString(i));
            String encoded=joined.toString();
            return parse("rating",encoded).size()<6?encoded:null;
        }catch(org.json.JSONException|IllegalArgumentException bad){return null;}
    }
    private static boolean is(SmartRule.Condition c,String field,String op,String value){
        return field.equals(c.field)&&op.equals(c.op)&&value.equals(c.value);
    }
    private static String mediaKinds(SmartRule.Group g){
        if(g.libraryScoped||g.not||!"any".equals(g.match)||g.conditions.size()>1)return null;
        Set<String> kinds=new LinkedHashSet<>();
        for(var sub:g.groups){
            if(sub.libraryScoped||sub.not||!"all".equals(sub.match)||!sub.groups.isEmpty()||sub.conditions.size()!=2
                    ||!is(sub.conditions.get(0),"video","eq","0"))return null;
            var c=sub.conditions.get(1);
            if(is(c,"extension","eq","gif"))kinds.add("gif");
            else if(is(c,"extension","neq","gif"))kinds.add("image");
            else return null;
        }
        if(!g.conditions.isEmpty()){
            if(!is(g.conditions.get(0),"video","eq","1"))return null;
            kinds.add("video");
        }
        return kinds.isEmpty()||kinds.size()==3?null:String.join(",",kinds);
    }
    static void append(SmartRule rule,String key,String encoded){
        String field=key.substring(0,key.length()-3);
        Set<String> selected=parse(field,encoded);
        if(selected.size()==options(field).size())return;
        if(!field.equals("type")){
            rule.conditions.add(new SmartRule.Condition(field,"in",new JSONArray(selected).toString()));
            return;
        }
        SmartRule.Group any=new SmartRule.Group();
        any.match="any";
        for(String kind:selected){
            if(kind.equals("video"))any.conditions.add(new SmartRule.Condition("video","eq","1"));
            else{
                SmartRule.Group image=new SmartRule.Group();image.match="all";
                image.conditions.add(new SmartRule.Condition("video","eq","0"));
                image.conditions.add(new SmartRule.Condition("extension",kind.equals("gif")?"eq":"neq","gif"));
                any.groups.add(image);
            }
        }
        rule.groups.add(any);
    }
}
