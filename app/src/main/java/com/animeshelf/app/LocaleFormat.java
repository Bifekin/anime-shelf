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
    private LocaleFormat() {}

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
