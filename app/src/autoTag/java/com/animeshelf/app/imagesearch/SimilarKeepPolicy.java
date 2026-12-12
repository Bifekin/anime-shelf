package com.animeshelf.app.imagesearch;

import com.animeshelf.app.SimilarReview.Candidate;

import java.util.Comparator;
import java.util.List;

/** Ranks already loaded candidates without sorting the caller's list or opening any files. */
enum SimilarKeepPolicy {
    LATEST_FOLDER("最新文件夹位置"),
    RICHEST_METADATA("标签与元数据更全"),
    SHALLOWEST_PATH("路径更浅");

    private static final Comparator<Candidate> NEWEST_IMAGE = Comparator
            .comparingLong((Candidate c) -> c.image().dateModified)
            .thenComparingLong(c -> c.image().dateAdded)
            .thenComparingLong(c -> c.image().id);
    private static final Comparator<Candidate> NEWEST_FOLDER = Comparator
            .comparingLong(Candidate::folderModified)
            .thenComparing(NEWEST_IMAGE);
    private static final Comparator<Candidate> METADATA = Comparator
            .comparingInt(Candidate::tagCount)
            .thenComparing(c -> c.image().favorite)
            .thenComparingInt(c -> c.image().rating);

    private final String label;

    SimilarKeepPolicy(String label) { this.label = label; }
    String label() { return label; }

    long choose(List<Candidate> candidates) {
        if (candidates.isEmpty()) return 0;
        Candidate newest = null;
        Candidate activeFolder = null;
        boolean missingFolder = false;
        for (Candidate next : candidates) {
            int priority = newest == null ? 1 : comparePriority(next, newest);
            if (priority < 0) continue;
            if (priority > 0) {
                newest = activeFolder = next;
                missingFolder = next.folderModified() <= 0;
            } else {
                missingFolder |= next.folderModified() <= 0;
                if (NEWEST_IMAGE.compare(next, newest) > 0) newest = next;
                if (NEWEST_FOLDER.compare(next, activeFolder) > 0) activeFolder = next;
            }
        }
        // Fall back for the whole tied set. Pairwise cache misses would make the result order-dependent.
        return (missingFolder ? newest : activeFolder).image().id;
    }

    private int comparePriority(Candidate a, Candidate b) {
        return switch (this) {
            case LATEST_FOLDER -> 0;
            case RICHEST_METADATA -> METADATA.compare(a, b);
            case SHALLOWEST_PATH -> {
                PathRank left = pathRank(a.image().relativePath);
                PathRank right = pathRank(b.image().relativePath);
                int depth = Integer.compare(right.depth, left.depth);
                yield depth != 0 ? depth : Integer.compare(right.length, left.length);
            }
        };
    }

    private record PathRank(int depth, int length) {}

    private static PathRank pathRank(String path) {
        if (path == null) return new PathRank(0, 0);
        int depth = 0, length = 0;
        boolean separator = true;
        for (int i = 0; i < path.length(); i++) {
            char c = path.charAt(i);
            if (c == '/' || c == '\\') {
                separator = true;
            } else {
                if (separator) depth++;
                separator = false;
                length++;
            }
        }
        return new PathRank(depth, length + Math.max(0, depth - 1));
    }
}
