package com.animeshelf.app;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Pure, lossless XMP metadata merger shared by file transfer operations and
 * metadata conflict resolution.
 *
 * Rules:
 * - Tags: union (OR), trimmed, deduplicated, preserving stable insertion order.
 * - Favorite: logical OR (favoriteA || favoriteB).
 * - Rating: max(ratingA, ratingB), clamped to [0, 5].
 * - Unknown / third-party XMP namespaces: preserved by choosing the richer
 *   existing raw XMP payload as template for XmpCodec.write(...).
 */
final class XmpMerger {
    private XmpMerger() {}

    static final class MergedResult {
        final LinkedHashSet<String> tags;
        final int rating;
        final boolean favorite;
        final byte[] templateBytes;
        final XmpCodec.Data templateParsed;

        MergedResult(LinkedHashSet<String> tags, int rating, boolean favorite,
                     byte[] templateBytes, XmpCodec.Data templateParsed) {
            this.tags = tags;
            this.rating = rating;
            this.favorite = favorite;
            this.templateBytes = templateBytes;
            this.templateParsed = templateParsed;
        }

        byte[] toBytes() throws Exception {
            return XmpCodec.write(templateBytes, templateParsed, tags, rating, favorite);
        }

        boolean matchesData(XmpCodec.Data other) {
            if (other == null) return false;
            LinkedHashSet<String> otherTags = cleanTags(other.tags);
            int otherRating = normalizeRating(other.rating);
            boolean otherFav = Boolean.TRUE.equals(other.favorite);
            return tags.equals(otherTags) && rating == otherRating && favorite == otherFav;
        }
    }

    static final class DiffSummary {
        final List<String> onlyInLibraryTags;
        final List<String> onlyInExternalTags;
        final int commonTagCount;
        final int libraryRating;
        final int externalRating;
        final boolean ratingDiff;
        final boolean libraryFavorite;
        final boolean externalFavorite;
        final boolean favoriteDiff;

        DiffSummary(List<String> onlyInLibraryTags, List<String> onlyInExternalTags, int commonTagCount,
                    int libraryRating, int externalRating, boolean libraryFavorite, boolean externalFavorite) {
            this.onlyInLibraryTags = onlyInLibraryTags;
            this.onlyInExternalTags = onlyInExternalTags;
            this.commonTagCount = commonTagCount;
            this.libraryRating = libraryRating;
            this.externalRating = externalRating;
            this.ratingDiff = libraryRating != externalRating;
            this.libraryFavorite = libraryFavorite;
            this.externalFavorite = externalFavorite;
            this.favoriteDiff = libraryFavorite != externalFavorite;
        }

        boolean hasAnyDiff() {
            return !onlyInLibraryTags.isEmpty() || !onlyInExternalTags.isEmpty() || ratingDiff || favoriteDiff;
        }
    }

    static XmpCodec.Data fromLibrary(Collection<String> tags, int rating, boolean favorite) {
        XmpCodec.Data data = new XmpCodec.Data();
        data.tagsPresent = true;
        if (tags != null) {
            data.tags.addAll(cleanTags(tags));
        }
        data.rating = normalizeRating(rating);
        data.favorite = favorite;
        return data;
    }

    static MergedResult merge(XmpCodec.Data a, XmpCodec.Data b) {
        return merge(a, null, b, null);
    }

    static MergedResult merge(XmpCodec.Data a, byte[] rawA, XmpCodec.Data b, byte[] rawB) {
        LinkedHashSet<String> mergedTags = new LinkedHashSet<>();
        if (a != null) mergedTags.addAll(cleanTags(a.tags));
        if (b != null) mergedTags.addAll(cleanTags(b.tags));

        boolean favA = a != null && Boolean.TRUE.equals(a.favorite);
        boolean favB = b != null && Boolean.TRUE.equals(b.favorite);
        boolean mergedFav = favA || favB;

        int ratingA = a == null ? 0 : normalizeRating(a.rating);
        int ratingB = b == null ? 0 : normalizeRating(b.rating);
        int mergedRating = Math.max(ratingA, ratingB);

        byte[] templateBytes = null;
        XmpCodec.Data templateParsed = null;
        if (rawA != null && rawB != null) {
            boolean unknownA = a != null && a.hasUnknownFields;
            boolean unknownB = b != null && b.hasUnknownFields;
            if (unknownA && !unknownB) {
                templateBytes = rawA;
                templateParsed = a;
            } else if (unknownB && !unknownA) {
                templateBytes = rawB;
                templateParsed = b;
            } else if (rawB.length > rawA.length) {
                templateBytes = rawB;
                templateParsed = b;
            } else {
                templateBytes = rawA;
                templateParsed = a;
            }
        } else if (rawA != null) {
            templateBytes = rawA;
            templateParsed = a;
        } else if (rawB != null) {
            templateBytes = rawB;
            templateParsed = b;
        }

        return new MergedResult(mergedTags, mergedRating, mergedFav, templateBytes, templateParsed);
    }

    static DiffSummary diff(XmpCodec.Data library, XmpCodec.Data external) {
        Set<String> libTags = library == null ? new LinkedHashSet<>() : cleanTags(library.tags);
        Set<String> extTags = external == null ? new LinkedHashSet<>() : cleanTags(external.tags);

        List<String> onlyLib = new ArrayList<>();
        List<String> onlyExt = new ArrayList<>();
        int common = 0;

        for (String t : libTags) {
            if (extTags.contains(t)) common++;
            else onlyLib.add(t);
        }
        for (String t : extTags) {
            if (!libTags.contains(t)) onlyExt.add(t);
        }

        int libRating = library == null ? 0 : normalizeRating(library.rating);
        int extRating = external == null ? 0 : normalizeRating(external.rating);
        boolean libFav = library != null && Boolean.TRUE.equals(library.favorite);
        boolean extFav = external != null && Boolean.TRUE.equals(external.favorite);

        return new DiffSummary(onlyLib, onlyExt, common, libRating, extRating, libFav, extFav);
    }

    private static LinkedHashSet<String> cleanTags(Collection<String> raw) {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        if (raw == null) return out;
        for (String t : raw) {
            if (t == null) continue;
            String trimmed = t.trim();
            if (!trimmed.isEmpty()) out.add(trimmed);
        }
        return out;
    }

    private static int normalizeRating(Integer rating) {
        if (rating == null) return 0;
        return Math.max(0, Math.min(5, rating));
    }
}
