package com.animeshelf.app;

import java.text.Normalizer;
import java.util.Locale;

/** Comparison keys only. No key produced here is a valid substitute for a stored name. */
final class TagQualityRules {
    private TagQualityRules() {}

    private static boolean space(int c) {
        return Character.isWhitespace(c) || Character.isSpaceChar(c);
    }

    // Width folding is deliberately limited to full-width ASCII. In particular, do not
    // NFKC-fold circled numbers, Roman numerals, half-width kana or mathematical symbols.
    static String folded(String value, boolean loose) {
        var key=new StringBuilder(value.length());
        boolean pending=false;
        for (int i=0;i<value.length();) {
            int c=value.codePointAt(i);
            i+=Character.charCount(c);
            if (loose && c>=0xff01 && c<=0xff5e) c-=0xfee0;
            if (space(c) || loose && c=='_') {
                pending=key.length()>0;
            } else {
                if (pending) key.append(' ');
                pending=false;
                key.appendCodePoint(c);
            }
        }
        return Normalizer.normalize(key.toString().toLowerCase(Locale.ROOT),Normalizer.Form.NFC);
    }

    static String loose(String folded) {
        for (int i=0;i<folded.length();i++) {
            char c=folded.charAt(i);
            if (c=='_' || c>=0xff01 && c<=0xff5e) return folded(folded,true);
        }
        return folded;
    }

    // Suggested spelling is presentation-only. Keep case, underscores, punctuation,
    // joining marks and variation selectors. Ambiguous format marks require a manual decision.
    static String suggestion(String raw) {
        var text=new StringBuilder(raw.length());
        boolean gap=false;
        for (int i=0;i<raw.length();) {
            int c=raw.codePointAt(i);
            i+=Character.charCount(c);
            if (space(c)) {
                gap=text.length()!=0;
            } else {
                if (Character.isISOControl(c) || Character.getType(c)==Character.FORMAT && c!=0x200c && c!=0x200d)
                    return "";
                if (gap) text.append(' ');
                gap=false;
                text.appendCodePoint(c);
            }
        }
        return text.toString();
    }

    /** Identify one concrete position at a time. Never remove format marks on the user's behalf. */
    static String format(String raw) {
        if (raw.isEmpty()) return "名称为空";
        boolean previous=false;
        int position=0,extra=0;
        for (int i=0;i<raw.length();) {
            int c=raw.codePointAt(i);
            i+=Character.charCount(c);
            position++;
            if (c=='\n' || c=='\r' || c==0x2028 || c==0x2029)
                return "第 "+position+" 个字符为换行";
            if (Character.isISOControl(c) ||
                    Character.getType(c)==Character.FORMAT && c!=0x200d && c!=0x200c)
                return "第 "+position+" 个字符可能不可见（U+"+Integer.toHexString(c).toUpperCase(Locale.ROOT)+"）";
            boolean blank=space(c);
            if (blank && previous && extra==0) extra=position;
            previous=blank;
        }
        if (space(raw.codePointAt(0))) {
            if (raw.codePoints().allMatch(TagQualityRules::space)) return "名称仅含空白";
            return "开头有空白";
        }
        if (previous) return "末尾有空白";
        return extra>0 ? "第 "+extra+" 个字符处有连续空白" : "";
    }
}
