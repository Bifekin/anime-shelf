package com.animeshelf.app;

import android.webkit.MimeTypeMap;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.attribute.FileTime;
import java.util.*;

/** Per-task directory indexes. Local stamps invalidate an index after outside changes. */
final class TransferDirectories {
    private final StorageAccess storage;
    private final Map<String, Listing> cache = new LinkedHashMap<String, Listing>(12, .75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Listing> entry) {
            return size() > 8;
        }
    };
    int enumerations;

    TransferDirectories(StorageAccess storage) { this.storage = storage; }

    Listing get(StorageAccess.Ref directory) throws Exception {
        return get(directory, null);
    }

    Listing get(StorageAccess.Ref directory, String expectedSource) throws Exception {
        StorageAccess.Ref dir = storage.resolved(directory);
        FileTime stamp = dir.file == null ? null : Files.getLastModifiedTime(dir.file.toPath());
        String token = dir.token();
        Listing known = cache.get(token);
        if (stamp != null && known != null && stamp.equals(known.stamp)) {
            // Another image can appear in the same directory clock tick. Refresh its
            // siblings too so XMP ownership and name conflicts use the same listing.
            if (expectedSource == null || known.names.containsKey(expectedSource)
                    || !new File(dir.file, expectedSource).isFile()) return known;
        }
        Listing result = new Listing(dir, stamp, storage.list(dir));
        enumerations++;
        if (stamp != null) cache.put(token, result);
        return result;
    }

    void changed(StorageAccess.Ref directory, String name, StorageAccess.Ref ref) throws Exception {
        StorageAccess.Ref dir = storage.resolved(directory);
        Listing known = cache.get(dir.token());
        if (known == null) return;
        try {
            known.set(name, ref);
            known.stamp = Files.getLastModifiedTime(dir.file.toPath());
        } catch (IOException ignored) {
            cache.remove(dir.token());
        }
    }

    void putEmpty(StorageAccess.Ref directory) throws Exception {
        StorageAccess.Ref dir = storage.resolved(directory);
        if (dir.file == null) return;
        try {
            FileTime stamp = Files.getLastModifiedTime(dir.file.toPath());
            cache.put(dir.token(), new Listing(dir, stamp, Collections.emptyMap()));
        } catch (IOException ignored) {
            cache.remove(dir.token());
        }
    }

    void clear() { cache.clear(); }

    static final class Listing {
        final StorageAccess.Ref directory;
        FileTime stamp;
        private final Map<String, Map<String, StorageAccess.Ref>> names = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        private final Map<String, Set<String>> stems = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);

        Listing(StorageAccess.Ref directory, FileTime stamp, Map<String, StorageAccess.Ref> entries) {
            this.directory = directory;
            this.stamp = stamp;
            entries.forEach(this::set);
        }

        void set(String name, StorageAccess.Ref ref) {
            String stem = SidecarManager.baseName(name);
            if (ref != null) {
                names.computeIfAbsent(name, ignored -> new HashMap<>()).put(name, ref);
                stems.computeIfAbsent(stem, ignored -> new HashSet<>()).add(name);
            } else {
                Map<String, StorageAccess.Ref> aliases = names.get(name);
                if (aliases != null && aliases.remove(name) != null && aliases.isEmpty()) names.remove(name);
                Set<String> siblings = stems.get(stem);
                if (siblings != null && siblings.remove(name) && siblings.isEmpty()) stems.remove(stem);
            }
        }

        StorageAccess.Ref named(String name) throws IOException {
            Map<String, StorageAccess.Ref> matches = names.get(name);
            if (matches == null) return null;
            if (matches.size() != 1) throw new IOException("存在多个仅大小写不同的文件：" + name);
            return matches.values().iterator().next();
        }

        boolean occupiedStem(String stem) { return stems.containsKey(stem); }

        Set<String> sharedNames(String imageName) {
            Set<String> result = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
            for (String name : stems.getOrDefault(SidecarManager.baseName(imageName), Collections.emptySet())) {
                if (!name.equals(imageName) && sharesSidecar(name)) result.add(name);
            }
            return result;
        }

        private boolean sharesSidecar(String name) {
            String extension = NaturalNames.extension(name);
            String mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension);
            if (!VaultSources.isImage(name, mime) && (mime == null || !mime.startsWith("video/"))) return false;
            for (StorageAccess.Ref ref : names.get(name).values()) {
                if (ref.file == null || ref.file.isFile()) return true;
            }
            return false;
        }

        boolean sharesCanonicalXmp(String imageName) {
            for (String name : stems.getOrDefault(SidecarManager.baseName(imageName), Collections.emptySet())) {
                if (!name.equals(imageName) && sharesSidecar(name)) return true;
            }
            return false;
        }
    }
}
