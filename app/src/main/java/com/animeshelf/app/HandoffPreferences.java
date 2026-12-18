package com.animeshelf.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.provider.DocumentsContract;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Serialize the application's public preference types only. Never clone Android Keystore slots. */
final class HandoffPreferences {
    private static final String[] GROUPS = {"app_lock","display","viewer","assist","haruka_acceleration",
            "imageSearch","maintenance","fileTasks","folderPositions","browseState","search_history",
            "viewPositions"};
    private static final int LIMIT = 2_000_000;

    static void write(Context c, DataOutput out) throws IOException {
        for (String group : GROUPS) {
            out.writeUTF(group);
            Map<String,?> items = c.getSharedPreferences(group,0).getAll();
            for (var item : items.entrySet()) {
                if (omit(group,item.getKey())) continue;
                out.writeBoolean(true);
                string(out,item.getKey());
                put(out,item.getValue());
            }
            out.writeBoolean(false);
        }
        Set<String> trees = new LinkedHashSet<>();
        String vault=c.getSharedPreferences("vault",0).getString("tree","");
        for (var permission : c.getContentResolver().getPersistedUriPermissions()) {
            Uri uri = permission.getUri();
            if (permission.isReadPermission() && !vault.equals(uri.toString()) && DocumentsContract.isTreeUri(uri)) trees.add(uri.toString());
        }
        put(out,trees);
    }

    static void stage(DataInput in, File staged) throws IOException {
        try (var file = new FileOutputStream(staged);
             var copy = new DataOutputStream(new BufferedOutputStream(file))) {
            read(in,copy,null);
            copy.flush();
            file.getFD().sync();
        }
    }

    static void install(Context c, File staged) throws IOException {
        try (var input = new DataInputStream(new BufferedInputStream(new FileInputStream(staged)))) {
            read(input,null,c);
            if (input.read() != -1) throw invalid();
        }
    }

    private static boolean omit(String group,String key) {
        return "app_lock".equals(group) && "biometric".equals(key);
    }

    @SuppressWarnings("unchecked")
    private static void read(DataInput in, DataOutput copy, Context c) throws IOException {
        for (String group : GROUPS) {
            if (!group.equals(in.readUTF())) throw invalid();
            if (copy != null) copy.writeUTF(group);
            SharedPreferences.Editor editor = c == null ? null : c.getSharedPreferences(group,0).edit().clear();
            int n = 0;
            while (in.readBoolean()) {
                if (++n > LIMIT) throw invalid();
                String key = string(in);
                if (omit(group,key)) throw invalid();
                Object value = get(in);
                if (copy != null) {
                    copy.writeBoolean(true);
                    string(copy,key);
                    put(copy,value);
                } else if (value instanceof String) editor.putString(key,(String)value);
                else if (value instanceof Integer) editor.putInt(key,(Integer)value);
                else if (value instanceof Long) editor.putLong(key,(Long)value);
                else if (value instanceof Boolean) editor.putBoolean(key,(Boolean)value);
                else if (value instanceof Float) editor.putFloat(key,(Float)value);
                else editor.putStringSet(key,(Set<String>)value);
            }
            if (copy != null) copy.writeBoolean(false);
            if (editor != null && !editor.commit()) throw new IOException("偏好设置写入失败");
        }
        Object trees = get(in);
        if (!(trees instanceof Set<?>)) throw invalid();
        if (copy != null) put(copy,trees);
        if (c != null && !c.getSharedPreferences(LibraryHandoff.PREFS,0).edit()
                .putStringSet("trees",(Set<String>)trees).commit()) throw new IOException("授权清单写入失败");
    }

    private static void put(DataOutput out, Object v) throws IOException {
        if (v instanceof Boolean) { out.writeByte(1); out.writeBoolean((boolean)v); }
        else if (v instanceof Integer) { out.writeByte(2); out.writeInt((int)v); }
        else if (v instanceof Long) { out.writeByte(3); out.writeLong((long)v); }
        else if (v instanceof Float) { out.writeByte(4); out.writeFloat((float)v); }
        else if (v instanceof String) { out.writeByte(5); string(out,(String)v); }
        else if (v instanceof Set<?>) {
            Set<?> set = (Set<?>) v;
            out.writeByte(6);
            out.writeInt(set.size());
            for (Object s : set) string(out,(String)s);
        } else throw invalid();
    }

    private static Object get(DataInput in) throws IOException {
        switch (in.readUnsignedByte()) {
            case 1: return in.readBoolean();
            case 2: return in.readInt();
            case 3: return in.readLong();
            case 4: return in.readFloat();
            case 5: return string(in);
            case 6:
                int count = in.readInt();
                if (count < 0 || count > LIMIT) throw invalid();
                Set<String> set = new LinkedHashSet<>();
                while (count-- > 0) set.add(string(in));
                return set;
            default: throw invalid();
        }
    }

    private static String string(DataInput in) throws IOException {
        int n = in.readInt();
        if (n < 0 || n > 32*1024*1024) throw invalid();
        byte[] b = new byte[n];
        in.readFully(b);
        return new String(b,StandardCharsets.UTF_8);
    }

    private static void string(DataOutput out,String s) throws IOException {
        byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
        out.writeInt(bytes.length);
        out.write(bytes);
    }

    private static IOException invalid() { return new IOException("旧版设置清单不完整"); }
    private HandoffPreferences() {}
}
