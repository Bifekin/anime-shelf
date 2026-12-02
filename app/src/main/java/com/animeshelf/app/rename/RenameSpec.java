package com.animeshelf.app.rename;

import com.animeshelf.app.FolderUtils;
import com.animeshelf.app.Models;
import com.animeshelf.app.SidecarManager;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.regex.*;

public final class RenameSpec {
    public static final String CASE_NONE = "none";
    public static final String CASE_LOWER = "lower";
    public static final String CASE_UPPER = "upper";
    public static final String CASE_TITLE = "title";

    public static final class Transform {
        public final String find;
        public final String replace;
        public final boolean regex;
        public final boolean ignoreCase;

        public Transform(String find, String replace, boolean regex, boolean ignoreCase) {
            this.find = find == null ? "" : find;
            this.replace = replace == null ? "" : replace;
            this.regex = regex;
            this.ignoreCase = ignoreCase;
        }
    }

    public String literalStem;
    public String pattern = "{name}";
    public long start = 1, step = 1, now = System.currentTimeMillis();
    public int digits = 4;
    public String find = "";
    public String replace = "";
    public boolean useRegex;
    public boolean ignoreCase;
    public String caseMode = CASE_NONE;
    public final List<Transform> chain = new ArrayList<>();

    static String date(long time, String format) {
        return time > 0 ? new SimpleDateFormat(format, Locale.ROOT).format(new Date(time)) : "";
    }

    private static String applyTransform(String stem, String findExpr, String replaceExpr, boolean regex, boolean ignoreCase) {
        if (findExpr == null || findExpr.isEmpty()) return stem;
        String replacement = replaceExpr == null ? "" : replaceExpr;
        int flags = ignoreCase ? (Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE) : 0;
        if (!regex) {
            Pattern p = Pattern.compile(Pattern.quote(findExpr), flags);
            return p.matcher(stem).replaceAll(Matcher.quoteReplacement(replacement));
        }
        Pattern compiled;
        try {
            compiled = Pattern.compile(findExpr, flags);
        } catch (PatternSyntaxException e) {
            throw new IllegalArgumentException("正则表达式无效：" + e.getDescription());
        }
        try {
            return compiled.matcher(stem).replaceAll(replacement);
        } catch (IllegalArgumentException | IndexOutOfBoundsException e) {
            throw new IllegalArgumentException("替换表达式无效：" + e.getMessage());
        }
    }

    private static String applyCase(String stem, String mode) {
        if (mode == null || CASE_NONE.equals(mode)) return stem;
        switch (mode) {
            case CASE_LOWER:
                return stem.toLowerCase(Locale.ROOT);
            case CASE_UPPER:
                return stem.toUpperCase(Locale.ROOT);
            case CASE_TITLE: {
                StringBuilder out = new StringBuilder(stem.length());
                boolean capitalizeNext = true;
                for (int i = 0; i < stem.length(); i++) {
                    char ch = stem.charAt(i);
                    if (ch == ' ' || ch == '_' || ch == '-' || ch == '.') {
                        out.append(ch);
                        capitalizeNext = true;
                    } else if (capitalizeNext) {
                        out.append(Character.toUpperCase(ch));
                        capitalizeNext = false;
                    } else {
                        out.append(Character.toLowerCase(ch));
                    }
                }
                return out.toString();
            }
            default:
                return stem;
        }
    }

    public boolean usesTags() {
        return pattern != null && (pattern.contains("{tags}")
                || pattern.contains("{#tags#}")
                || pattern.contains("{metadata:tags}")
                || pattern.contains("{#metadata:tags#}"));
    }

    private static List<String> sanitizeTags(List<String> rawTags) {
        if (rawTags == null || rawTags.isEmpty()) return Collections.emptyList();
        LinkedHashSet<String> clean = new LinkedHashSet<>();
        for (String tag : rawTags) {
            if (tag == null) continue;
            String normalized = tag.trim().replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]+", "_");
            if (!normalized.isEmpty()) clean.add(normalized);
        }
        return new ArrayList<>(clean);
    }

    private static String joinTags(List<String> cleanTags, int limit) {
        if (cleanTags == null || cleanTags.isEmpty() || limit <= 0) return "";
        int count = Math.min(limit, cleanTags.size());
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < count; i++) {
            if (i > 0) sb.append('_');
            sb.append(cleanTags.get(i));
        }
        return sb.toString();
    }

    public String name(Models.MediaItem m, int index) {
        return name(m, index, null);
    }

    public String name(Models.MediaItem m, int index, List<String> tags) {
        int dot = m.name.lastIndexOf('.');
        String extension = dot > 0 ? m.name.substring(dot) : "";
        if (literalStem != null) {
            if (literalStem.trim().isEmpty() || literalStem.equals(".") || literalStem.equals("..")
                    || literalStem.matches(".*[\\\\/:*?\"<>|\\p{Cntrl}].*"))
                throw new IllegalArgumentException("请输入有效的文件名");
            String result = literalStem + extension;
            if (result.getBytes(StandardCharsets.UTF_8).length > 255)
                throw new IllegalArgumentException("文件名超过 255 字节");
            return result;
        }
        if (start < 0 || step < 1 || digits < 0 || digits > 12)
            throw new IllegalArgumentException("起点不能为负，步长至少 1，补零位数为 0–12");
        long number;
        try {
            number = Math.addExact(start, Math.multiplyExact((long) index, step));
        } catch (ArithmeticException e) {
            throw new IllegalArgumentException("计数器超出范围");
        }
        String count = Long.toString(number);
        while (count.length() < digits) count = "0" + count;
        List<String> cleanTags = sanitizeTags(tags);
        Map<String, String> values = new HashMap<>();
        values.put("name", SidecarManager.baseName(m.name));
        values.put("n", count);
        values.put("counter", count);
        values.put("width", "" + m.width);
        values.put("height", "" + m.height);
        values.put("rating", "" + m.rating);
        values.put("ext", extension.startsWith(".") ? extension.substring(1).toLowerCase(Locale.ROOT) : "");
        String path = FolderUtils.normalize(m.relativePath);
        int slash = path.lastIndexOf('/');
        values.put("folder", slash < 0 ? path : path.substring(slash + 1));
        long taken = m.dateTaken > 0 ? m.dateTaken : m.dateModified > 0 ? m.dateModified : m.dateAdded;
        String[][] formats = {{"date", "yyyyMMdd"}, {"time", "HHmmss"}, {"year", "yyyy"}, {"month", "MM"},
                {"day", "dd"}, {"hours", "HH"}, {"minutes", "mm"}, {"seconds", "ss"}};
        for (String[] field : formats) {
            values.put(field[0], date(now, field[1]));
            values.put("metadata:" + field[0], date(taken, field[1]));
            values.put("taken" + Character.toUpperCase(field[0].charAt(0)) + field[0].substring(1), date(taken, field[1]));
        }
        if (pattern == null || pattern.isEmpty()) throw new IllegalArgumentException("请输入名称模板");
        String joinedTags = joinTags(cleanTags, cleanTags.size());
        values.put("tags", joinedTags);
        values.put("metadata:tags", joinedTags);
        String result = evaluatePattern(values, extension);
        if (result.getBytes(StandardCharsets.UTF_8).length > 255 && usesTags() && !cleanTags.isEmpty()) {
            for (int limit = cleanTags.size() - 1; limit >= 0; limit--) {
                String shorter = joinTags(cleanTags, limit);
                values.put("tags", shorter);
                values.put("metadata:tags", shorter);
                try {
                    String candidate = evaluatePattern(values, extension);
                    if (candidate.getBytes(StandardCharsets.UTF_8).length <= 255) {
                        return candidate;
                    }
                } catch (IllegalArgumentException ignored) {
                    break;
                }
            }
        }
        if (result.getBytes(StandardCharsets.UTF_8).length > 255)
            throw new IllegalArgumentException("文件名超过 255 字节，请缩短模板");
        return result;
    }

    private String evaluatePattern(Map<String, String> values, String extension) {
        Matcher matcher = Pattern.compile("\\{([^{}]+)\\}").matcher(pattern);
        StringBuffer output = new StringBuffer();
        int end = 0;
        while (matcher.find()) {
            String between = pattern.substring(end, matcher.start());
            if (between.contains("{") || between.contains("}"))
                throw new IllegalArgumentException("模板括号不完整");
            String key = matcher.group(1);
            if (key.startsWith("#") && key.endsWith("#")) key = key.substring(1, key.length() - 1);
            String value = values.get(key);
            if (value == null) throw new IllegalArgumentException("不支持的变量：" + key);
            matcher.appendReplacement(output, Matcher.quoteReplacement(value.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_")));
            end = matcher.end();
        }
        String tail = pattern.substring(end);
        if (tail.contains("{") || tail.contains("}")) throw new IllegalArgumentException("模板括号不完整");
        matcher.appendTail(output);
        String stem = output.toString();
        if (find != null && !find.isEmpty()) {
            stem = applyTransform(stem, find, replace, useRegex, ignoreCase);
        }
        for (Transform stepTransform : chain) {
            if (stepTransform != null && !stepTransform.find.isEmpty()) {
                stem = applyTransform(stem, stepTransform.find, stepTransform.replace, stepTransform.regex, stepTransform.ignoreCase);
            }
        }
        stem = applyCase(stem, caseMode);
        if (stem.trim().isEmpty() || stem.equals(".") || stem.equals("..")
                || stem.matches(".*[\\\\/:*?\"<>|\\p{Cntrl}].*"))
            throw new IllegalArgumentException("模板产生无效文件名");
        return stem + extension;
    }
}
