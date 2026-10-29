package com.animeshelf.app;

import java.util.ArrayList;
import java.util.List;

public final class Models {

    private Models() {}

    public static class MediaItem {
        public long id;
        public String uri = "";
        public String path = "";
        public String name = "";
        public String relativePath = "";
        public String mime = "";
        public String volume = "primary";
        public String documentParent = "";
        public long duration,dateTaken;
        public boolean offline;
        public long size;
        public long dateAdded;
        public long dateModified;
        public int width;
        public int height;
        public boolean video;
        public boolean favorite;
        public int rating;
        public boolean analyzed;
        public boolean hasTags,metadataPending;
        public String metadataSaveState="SAVED";
    }

    public static class Album {
        public long id;
        public String name = "";
        public Long parentId;
        public long coverMediaId;
        public String coverUri;
        public boolean smart;
        public String ruleJson;
        public long createdAt;
        /** Latest image/file modification time in the current direct result. */
        public long modified;
        public long sortOrder;
        public int count;
        public int childCount;
        public int depth;
    }

    public static class Tag {
        public long id;
        public String name = "";
        public int count;
        public Long parentId;
        public int depth;
        public long createdAt;
        public String coverUri,groupNames;
    }

    public static class FolderNode {
        public String path = "";
        public String name = "";
        public int directCount;
        public long modified,directModified;
        public int totalCount;
        public String coverUri;
        public final List<FolderNode> children = new ArrayList<>();
    }

    public static class Suggestion {
        public long id;
        public long mediaId;
        public String tagName = "";
        public double confidence;
        public String reason = "";
        public String status = "PENDING";
        public MediaItem media;
    }

    public static class Stats {
        public int photos;
        public int videos;
        public int albums;
        public int tags;
        public int suggestions;
        public int favorites;
    }

    public static List<Album> flattenAlbums(List<Album> all) {
        List<Album> out = new ArrayList<>();
        for (Album a : all) {
            if (a.parentId == null) {
                addTree(a, all, out, 0);
            }
        }
        // orphans (should not happen) as roots
        for (Album a : all) {
            if (!out.contains(a)) {
                addTree(a, all, out, 0);
            }
        }
        return out;
    }

    private static void addTree(Album root, List<Album> all, List<Album> out, int depth) {
        if (out.contains(root)) return;
        root.depth = depth;
        out.add(root);
        for (Album a : all) {
            if (a.parentId != null && a.parentId == root.id) {
                addTree(a, all, out, depth + 1);
            }
        }
    }

}
