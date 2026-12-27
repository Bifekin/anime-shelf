package com.animeshelf.app;

import java.util.StringJoiner;

/** Bit n selects exactly n stars. An empty selection leaves the entry query unchanged. */
final class ShuffleRatings {
    private static final int ALL=(1<<6)-1;

    private ShuffleRatings(){}

    static int normalize(int mask){
        if((mask & ~ALL)!=0)throw new IllegalArgumentException("评级范围无效");
        return mask==ALL?0:mask;
    }

    static int fromLegacy(int minimum){
        return switch(minimum){
            case 0 -> 0;
            case 4 -> (1<<4)|(1<<5);
            case 5 -> 1<<5;
            default -> throw new IllegalArgumentException("评级范围无效");
        };
    }

    static boolean selected(int mask,int star){
        return (mask & (1<<star))!=0;
    }

    static int toggle(int mask,int star){
        if(star<0||star>5)throw new IllegalArgumentException("评级范围无效");
        return normalize(mask^(1<<star));
    }

    static String predicate(int mask){
        if(normalize(mask)==0)return "";
        if(Integer.bitCount(mask)==1)return " AND m.rating="+Integer.numberOfTrailingZeros(mask);
        var values=new StringJoiner(","," AND m.rating IN (",")");
        for(int star=0;star<=5;star++)if(selected(mask,star))values.add(Integer.toString(star));
        return values.toString();
    }
}
