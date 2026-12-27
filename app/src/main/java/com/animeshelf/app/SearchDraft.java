package com.animeshelf.app;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.*;

/** Local, uncommitted state. Only validated SearchSpec values leave the sheet. */
final class SearchDraft {
    static final String COMMON="common", SCOPE="scope", FIELDS="fields", DISPLAY="display";
    static final List<String> ADVANCED=List.of("Date","Size","Dimensions","Extension","Tags");
    static final BigDecimal MB=BigDecimal.valueOf(1048576);
    final SearchSpec spec;
    final Map<String,String> pending=new HashMap<>();
    SearchDraft(SearchSpec source){spec=SearchSpec.parse(source.json());}

    static List<String> keys(String group){
        return switch(group){
            case "Dimensions" -> List.of("minWidth","minHeight");
            case "Extension" -> List.of("extension");
            default -> List.of("min"+group,"max"+group);
        };
    }
    static String group(String key){
        if(ADVANCED.contains(key))return key;
        if(key.startsWith("min")||key.startsWith("max")){
            String suffix=key.substring(3);
            if(suffix.equals("Width")||suffix.equals("Height"))return "Dimensions";
            if(ADVANCED.contains(suffix))return suffix;
        }
        if(key.equals("dateField"))return "Date";
        if(key.equals("extension"))return "Extension";
        if(key.equals(FIELDS))return FIELDS;
        return key.contains(":")||key.equals("any")||key.equals("children")?SCOPE:COMMON;
    }
    static void normalize(SearchSpec s){
        if(!s.hasDates())s.filters.remove("dateField");
        if(s.filters.keySet().stream().noneMatch(k->k.startsWith("tag:")))s.filters.remove("any");
        if(s.filters.keySet().stream().noneMatch(k->k.startsWith("folder:")))s.filters.remove("children");
    }
    static Set<String> items(SearchSpec s){
        Set<String> result=new LinkedHashSet<>();
        for(String key:s.filters.keySet()){
            if(key.equals("any")&&s.filters.keySet().stream().noneMatch(k->k.startsWith("tag:")))continue;
            if(key.equals("children")&&s.filters.keySet().stream().noneMatch(k->k.startsWith("folder:")))continue;
            if(key.equals("knownOrientation")){result.add("orientation");continue;}
            if(key.equals("minRating")||key.equals("maxRating")){result.add("rating");continue;}
            if(key.endsWith("Set")&&SearchSets.KEYS.contains(key.substring(0,key.length()-3))){
                result.add(key.substring(0,key.length()-3));continue;
            }
            String row=group(key);
            result.add(ADVANCED.contains(row)?row:key);
        }
        if(!s.fields.equals(new SearchSpec().fields))result.add(FIELDS);
        return result;
    }
    int advanced(){Set<String> active=items(spec);return (int)ADVANCED.stream().filter(active::contains).count();}
    static void remove(SearchSpec s,String item){
        if(FIELDS.equals(item)){s.fields.clear();s.fields.addAll(new SearchSpec().fields);}
        else if(SearchSets.KEYS.contains(item))SearchSets.clear(s,item);
        else if("Rating".equals(item)||ADVANCED.contains(item))keys(item).forEach(s.filters::remove);
        else s.filters.remove(item);
        normalize(s);
    }
    void clear(String item){
        if(ADVANCED.contains(item))keys(item).forEach(pending::remove);
        if("Date".equals(item))pending.remove("dateField");
        remove(spec,item);
    }
    void reset(){spec.filters.clear();pending.clear();remove(spec,FIELDS);}
    String input(String key){
        if(pending.containsKey(key))return pending.get(key);
        String raw=spec.filters.getOrDefault(key,"");
        if(key.endsWith("Size")&&!raw.isEmpty()){
            try{return new BigDecimal(raw).divide(MB).stripTrailingZeros().toPlainString();}
            catch(NumberFormatException ignored){return raw;}
        }
        return raw;
    }
    // Choosing a clock without dates must not create a phantom filter or a badge.
    String dateField(){return pending.getOrDefault("dateField",spec.dateField());}
    void dateField(String field){
        if(!SmartRule.DATE_FIELDS.contains(field))throw new IllegalArgumentException("日期类型无效");
        pending.put("dateField",field);
        if(spec.hasDates()&&!"dateModified".equals(field))spec.filters.put("dateField",field);
        else spec.filters.remove("dateField");
    }
    void edit(String key,String text){
        String value=text.trim();
        if(key.equals("rating"))clear("Rating");
        if(key.endsWith("Rating"))spec.filters.remove("rating");
        if(key.equals("untagged"))clear("Tags");
        if(key.endsWith("Tags"))spec.filters.remove("untagged");
        pending.remove(key);
        if(key.equals("minDate")||key.equals("maxDate")){
            String field=dateField();
            if(value.isEmpty())spec.filters.remove(key);else spec.filters.put(key,value);
            dateField(field);
            return;
        }
        if(value.isEmpty()){spec.filters.remove(key);normalize(spec);return;}
        if(key.endsWith("Size")){
            pending.put(key,text);
            if(!value.matches("(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)"))value="invalid";
            else try{
                value=Long.toString(new BigDecimal(value).multiply(MB)
                        .setScale(0,key.startsWith("min")?RoundingMode.CEILING:RoundingMode.FLOOR).longValueExact());
            }catch(ArithmeticException e){value="invalid";}
        }
        if(key.equals("extension")){
            pending.put(key,text);
            value=value.replaceFirst("^\\.","").toLowerCase(Locale.ROOT);
        }
        spec.filters.put(key,value);
    }
    void range(String row,String low,String high){
        List<String> keys=keys(row);
        edit(keys.get(0),low);edit(keys.get(1),high);
    }
    boolean valid(String row){
        if(COMMON.equals(row))return SearchSets.KEYS.stream().noneMatch(k->SearchSets.selected(spec,k).isEmpty());
        if(FIELDS.equals(row))return !spec.fields.isEmpty();
        if(SCOPE.equals(row)){
            for(String k:spec.filters.keySet())if(k.startsWith("tag:")&&
                    (spec.filters.containsKey("exclude:"+k.substring(4))||spec.filters.containsKey("untagged")))return false;
            return true;
        }
        if(row.equals("Date")&&!SmartRule.DATE_FIELDS.contains(dateField()))return false;
        if(!ADVANCED.contains(row))return true;
        var names=keys(row);
        String low=spec.filters.get(names.get(0));
        if(row.equals("Extension"))return low==null||low.matches("[\\p{L}\\p{N}_+-]+");
        String high=spec.filters.get(names.get(1));
        try{
            for(String value:new String[]{low,high})if(value!=null){
                if(row.equals("Date")){
                    if(!value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}"))return false;
                    LocalDate.parse(value);
                }else if(!value.matches("[0-9]+")||Long.parseLong(value)>
                        (row.equals("Rating")?5:row.equals("Size")?Long.MAX_VALUE:Integer.MAX_VALUE))return false;
            }
            if(low==null||high==null||row.equals("Dimensions"))return true;
            return row.equals("Date")?low.compareTo(high)<=0:Long.parseLong(low)<=Long.parseLong(high);
        }catch(java.time.DateTimeException|NumberFormatException invalid){return false;}
    }
    boolean valid(){return valid(COMMON)&&valid(FIELDS)&&valid(SCOPE)&&ADVANCED.stream().allMatch(this::valid);}
    boolean same(SearchSpec other){
        return spec.filters.equals(other.filters)&&spec.fields.equals(other.fields)&&spec.sort.equals(other.sort)
                &&spec.grouping.equals(other.grouping)&&spec.namePrefixChars==other.namePrefixChars
                &&spec.ascending==other.ascending&&spec.fold==other.fold;
    }
    String summary(String row,String width,String height,String unit){
        if(!valid(row))return "";
        var names=keys(row);
        String a=input(names.get(0));
        if(row.equals("Extension"))return spec.filters.getOrDefault("extension","").toUpperCase(Locale.ROOT);
        String b=input(names.get(1));
        if(a.isEmpty()&&b.isEmpty())return "";
        if(row.equals("Dimensions")){
            StringJoiner result=new StringJoiner(" · ");
            if(!a.isEmpty())result.add(width+" ≥"+a);
            if(!b.isEmpty())result.add(height+" ≥"+b);
            return result+" px";
        }
        if(row.equals("Date")){
            a=a.replace('-','.');b=b.replace('-','.');
            if(!a.equals(b)&&a.length()==10&&b.startsWith(a.substring(0,5)))b=b.substring(5);
        }
        String value=a.isEmpty()?"≤"+b:b.isEmpty()?"≥"+a:a.equals(b)?a:a+"–"+b;
        return value+unit;
    }
}
