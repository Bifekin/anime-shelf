package com.animeshelf.app;
import java.util.*;
import java.util.regex.*;
final class NaturalNames {
    static String extension(String name){if(name==null)return "";int dot=name.lastIndexOf('.');return dot<0?"":name.substring(dot+1).toLowerCase(Locale.ROOT);}
    static String key(String name){
        if(name==null)return "";Matcher m=Pattern.compile("\\d+|\\D+").matcher(name.toLowerCase(Locale.ROOT));StringBuilder key=new StringBuilder();
        while(m.find()){
            String part=m.group();
            if(Character.isDigit(part.charAt(0))){String numeric=part.replaceFirst("^0+(?!$)","");key.append('\u0001').append(String.format(Locale.ROOT,"%06d",numeric.length())).append(numeric).append('\u0002');}
            else key.append(part);
        }return key.toString();
    }
}
