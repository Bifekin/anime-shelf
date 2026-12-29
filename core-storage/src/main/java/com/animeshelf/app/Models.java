package com.animeshelf.app;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class Models {

    private Models() {}

    public static class MediaItem {
        public long stackId;
        public boolean stackPrimary;
        public int stackVisibleCount = 1;
        public long id;
        public String hash;
        public long similarLeader,similarDate,similarSize;
        public int similarRating;
        /** Group hints for the similar-image browser, independent of stack membership. */
        public static final int CROSS_DIRECTORY=1, IDENTICAL=2, SAME_NAME=4;
        public int similarFlags;
        /** Visible members of the existing stack when this group offers additions. */
        public int similarExisting;
        public String similarName,similarPath;
        public String uri = "";
        public String path = "";
        public String name = "";
        public String relativePath = "";
        public String mime = "";
        public String volume = "primary";
        public String documentParent = "";
        public long duration,dateTaken;
        public long coverFrameMs;
        public boolean offline;
        public boolean hidden;
        public long size;
        public long dateAdded;
        public long dateModified;
        /** First reliable file modification time in this library (epoch ms), or zero. */
        public long dateCollected,trashedAt;
        public int width;
        public int height;
        public boolean video;
        public boolean favorite;
        public int rating;
        public boolean analyzed,metadataRead;
        public Integer gpsPresent;
        public int tagCount;
        public boolean hasTags,metadataPending,modelRead;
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
        public boolean statsStale;
        public String statsProblem;
        public String countLabel(){
            return statsStale?"…":statsProblem!=null?statsProblem:Integer.toString(count);
        }
    }

    public static class Tag {
        public long id;
        public String name = "";
        public int count, color;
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
        private String cachedNameSource;
        private String cachedNameLower;
        private String cachedPathSource;
        private String cachedPathLower;

        public String nameLower() {
            String src = name == null ? "" : name;
            if (cachedNameLower == null || cachedNameSource != src) {
                cachedNameSource = src;
                cachedNameLower = src.toLowerCase(java.util.Locale.ROOT);
            }
            return cachedNameLower;
        }

        public String pathLower() {
            String src = path == null ? "" : path;
            if (cachedPathLower == null || cachedPathSource != src) {
                cachedPathSource = src;
                cachedPathLower = src.toLowerCase(java.util.Locale.ROOT);
            }
            return cachedPathLower;
        }
    }

    public static class Stats {
        public int photos;
        public int videos;
        public int albums;
        public int tags;
        public int favorites;
    }

    public static List<Album> flattenAlbums(List<Album> all) {
        List<Album> result=new ArrayList<>(all.size());
        Map<Long,List<Album>> children=new HashMap<>();
        for(Album album:all){
            if(album.parentId!=null)children.computeIfAbsent(album.parentId,ignored->new ArrayList<>()).add(album);
        }
        Set<Album> visited=Collections.newSetFromMap(new IdentityHashMap<>());
        for(Album album:all)if(album.parentId==null)appendAlbumTree(album,children,visited,result);
        // Keep disconnected records visible when their original parent is unavailable.
        for(Album album:all)if(!visited.contains(album))appendAlbumTree(album,children,visited,result);
        return result;
    }

    private record AlbumLevel(Album album,int depth){}

    private static void appendAlbumTree(Album root,Map<Long,List<Album>> children,Set<Album> visited,List<Album> result){
        ArrayDeque<AlbumLevel> pending=new ArrayDeque<>();
        pending.push(new AlbumLevel(root,0));
        while(!pending.isEmpty()){
            AlbumLevel next=pending.pop();
            Album album=next.album();
            if(!visited.add(album))continue;
            album.depth=next.depth();
            result.add(album);
            List<Album> nested=children.get(album.id);
            if(nested!=null){
                for(int n=nested.size()-1;n>=0;n--)pending.push(new AlbumLevel(nested.get(n),album.depth+1));
            }
        }
    }

}
