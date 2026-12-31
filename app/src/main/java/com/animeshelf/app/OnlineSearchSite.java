package com.animeshelf.app;

import android.content.Context;

/** Only tested destinations can receive a copy. The stored value is the RC1 site name, never a URL. */
enum OnlineSearchSite {
    SAUCE("SauceNAO","https://saucenao.com/search.php"),
    IQDB("IQDB","https://iqdb.org/"),
    LENS("Google Lens",null);

    private static final String PREFS="onlineImageSearch", KEY="defaultSite";
    final String label, endpoint;

    OnlineSearchSite(String label,String endpoint) {
        this.label=label;
        this.endpoint=endpoint;
    }

    static OnlineSearchSite saved(Context c) {
        String value=c.getSharedPreferences(PREFS,Context.MODE_PRIVATE).getString(KEY,"");
        for (var site:values()) if (site.label.equals(value)) return site;
        return null;
    }

    static void remember(Context c,OnlineSearchSite site) {
        c.getSharedPreferences(PREFS,Context.MODE_PRIVATE).edit().putString(KEY,site==null?null:site.label).apply();
    }

    // A missing receiver suspends its default. Only an explicit selection changes the preference.
    static OnlineSearchSite effective(OnlineSearchSite saved,boolean lensAvailable) {
        return saved==LENS && !lensAvailable?null:saved;
    }

    static String summary(Context c) {
        var site=saved(c);
        if (site==null) return "网络搜图 · 每次询问";
        if (effective(site,site!=LENS || SearchHandoff.lens(c)!=null)==null)
            return site.label+" 暂不可用 · 每次询问";
        return "网络搜图 · "+site.label;
    }
}
