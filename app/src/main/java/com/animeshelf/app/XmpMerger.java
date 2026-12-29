package com.animeshelf.app;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * XMP metadata merger shared by file transfer operations and
 * metadata conflict resolution.
 *
 * Rules:
 * - Tags: union (OR), trimmed, deduplicated, preserving stable insertion order.
 * - Favorite: logical OR (favoriteA || favoriteB).
 * - Rating: max(ratingA, ratingB), clamped to [0, 5].
 * - Extension fields: two independent templates must agree before one is discarded.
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
            // write verifies the template's extensions before it returns. The two
            // independent source packets still have to pass requirePreserved in merge().
            byte[] output=XmpCodec.write(templateBytes, templateParsed, tags, rating, favorite);
            if(!matchesData(XmpCodec.read(output)))throw new SidecarManager.Conflict("合并结果核验失败，保留原件");
            return output;
        }

        boolean matchesData(XmpCodec.Data other) {
            if (other == null || other.hasUnreadableTags()) return false;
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

    static void requirePreserved(XmpCodec.Data prior,byte[] original,byte[] kept)throws Exception{
        // A discarded legacy packet must be interpretable even if it has no extra attributes.
        prior.requireCompleteTags();
        if(prior.hasUnknownFields && !XmpCodec.preservesExtensions(original,kept))
            throw new SidecarManager.Conflict("两份 XMP 的扩展字段有差异，已保留原件，请先单独核对");
    }

    static MergedResult merge(XmpCodec.Data a, byte[] rawA, XmpCodec.Data b, byte[] rawB) {
        if ((a != null && a.hasUnreadableTags()) || (b != null && b.hasUnreadableTags()))
            throw new IllegalArgumentException(XmpCodec.IncompleteTags.MESSAGE);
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
            if (a == null || b == null) throw new IllegalArgumentException("双份 XMP 无法解析，已保留原件");
            if (unknownA && unknownB && !java.util.Arrays.equals(rawA,rawB)) {
                try { requirePreserved(a,rawA,rawB); }
                catch(Exception conflict){ throw new IllegalArgumentException("两份 XMP 的扩展字段无法安全合并，已保留原件",conflict); }
            }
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
