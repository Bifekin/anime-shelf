package com.animeshelf.app;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.res.Configuration;
import android.text.format.Formatter;
import java.text.DateFormat;
import java.text.NumberFormat;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Locale-aware formatting utilities for dates, file sizes, numbers, and quantity plurals
 * across Simplified Chinese, English, and Japanese locales.
 */
public final class LocaleFormat {
    public static final String PREF_LANGUAGE = "language";
    public static final String LANG_SYSTEM = "system";
    public static final String LANG_ZH = "zh";
    public static final String LANG_EN = "en";
    public static final String LANG_JA = "ja";
    public static final String[] LANGUAGE_CODES = {LANG_SYSTEM, LANG_ZH, LANG_EN, LANG_JA};

    private LocaleFormat() {}

    public static String selectedLanguage(Context context) {
        if (context == null) return LANG_SYSTEM;
        String code = context.getSharedPreferences("display", 0).getString(PREF_LANGUAGE, LANG_SYSTEM);
        if (LANG_ZH.equals(code) || LANG_EN.equals(code) || LANG_JA.equals(code)) return code;
        return LANG_SYSTEM;
    }

    public static void saveLanguage(Context context, String code) {
        if (context == null) return;
        String normalized = (LANG_ZH.equals(code) || LANG_EN.equals(code) || LANG_JA.equals(code))
                ? code : LANG_SYSTEM;
        context.getSharedPreferences("display", 0).edit().putString(PREF_LANGUAGE, normalized).apply();
    }

    public static Locale preferredLocale(Context context) {
        String code = selectedLanguage(context);
        if (LANG_ZH.equals(code)) return Locale.SIMPLIFIED_CHINESE;
        if (LANG_EN.equals(code)) return Locale.ENGLISH;
        if (LANG_JA.equals(code)) return Locale.JAPANESE;
        return null;
    }

    public static void applyLanguage(Context base, Configuration configuration) {
        Locale preferred = preferredLocale(base);
        if (preferred != null && configuration != null) {
            configuration.setLocale(preferred);
        }
    }

    public static String languageLabel(Context context, String code) {
        if (LANG_ZH.equals(code)) return context.getString(R.string.settings_language_zh);
        if (LANG_EN.equals(code)) return context.getString(R.string.settings_language_en);
        if (LANG_JA.equals(code)) return context.getString(R.string.settings_language_ja);
        return context.getString(R.string.settings_language_system);
    }

    public static Locale localeOf(Context context) {
        if (context == null) return Locale.getDefault();
        Configuration config = context.getResources().getConfiguration();
        Locale locale = config.getLocales().isEmpty() ? Locale.getDefault() : config.getLocales().get(0);
        return locale == null ? Locale.getDefault() : locale;
    }

    @SuppressLint("AppBundleLocaleChanges")
    public static Context forLocale(Context context, Locale locale) {
        Configuration config = new Configuration(context.getResources().getConfiguration());
        config.setLocale(locale);
        return context.createConfigurationContext(config);
    }

    public static String integer(Context context, long value) {
        return NumberFormat.getIntegerInstance(localeOf(context)).format(value);
    }

    public static String fileSize(Context context, long bytes) {
        if (bytes <= 0) return "0 B";
        if (context != null) {
            Locale locale = localeOf(context);
            if (!"zh".equalsIgnoreCase(locale.getLanguage())) {
                return Formatter.formatShortFileSize(context, bytes);
            }
        }
        return Ui.size(bytes);
    }

    public static String dateTime(Context context, long epochMs) {
        if (epochMs <= 0) {
            return context != null ? context.getString(R.string.common_unknown) : "未知";
        }
        Locale locale = localeOf(context);
        if ("zh".equalsIgnoreCase(locale.getLanguage())) {
            return new SimpleDateFormat("yyyy-MM-dd HH:mm", locale).format(new Date(epochMs));
        }
        DateFormat df = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, locale);
        return df.format(new Date(epochMs));
    }

    public static String mediaCount(Context context, int count) {
        String formatted = integer(context, Math.max(0, count));
        return context.getResources().getQuantityString(R.plurals.media_item_count, Math.max(0, count), formatted);
    }

    public static String selectedCount(Context context, int count) {
        String formatted = integer(context, Math.max(0, count));
        return context.getResources().getQuantityString(R.plurals.selected_item_count, Math.max(0, count), formatted);
    }

    public static String tagCount(Context context, int count) {
        String formatted = integer(context, Math.max(0, count));
        return context.getResources().getQuantityString(R.plurals.tag_count, Math.max(0, count), formatted);
    }

    public static String albumCount(Context context, int count) {
        String formatted = integer(context, Math.max(0, count));
        return context.getResources().getQuantityString(R.plurals.album_count, Math.max(0, count), formatted);
    }

    public static String folderCount(Context context, int count) {
        String formatted = integer(context, Math.max(0, count));
        return context.getResources().getQuantityString(R.plurals.folder_count, Math.max(0, count), formatted);
    }

    public static String pendingTasks(Context context, int count) {
        String formatted = integer(context, Math.max(0, count));
        return context.getResources().getQuantityString(R.plurals.pending_task_count, Math.max(0, count), formatted);
    }

    public static String diagnosticLogs(Context context, int count) {
        if (count <= 0) return context.getString(R.string.settings_diagnostics_empty);
        return context.getResources().getQuantityString(R.plurals.diagnostic_log_count, count, count);
    }
}
