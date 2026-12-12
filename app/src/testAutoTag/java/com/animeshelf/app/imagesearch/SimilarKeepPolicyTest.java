package com.animeshelf.app.imagesearch;

import com.animeshelf.app.Models;
import com.animeshelf.app.SimilarReview.Candidate;

import org.junit.Test;

import java.util.List;

import static com.animeshelf.app.imagesearch.SimilarKeepPolicy.*;
import static org.junit.Assert.*;

public class SimilarKeepPolicyTest {
    private static Candidate row(long id, String path, long folderTime, long modified, long added, int tags) {
        var item = new Models.MediaItem();
        item.id = id;
        item.relativePath = path;
        item.dateModified = modified;
        item.dateAdded = added;
        return new Candidate(item, tags, folderTime);
    }

    @Test public void newestDirectoryUsesVolumeSpecificTimesEvenWhenRelativeFoldersMatch() {
        var phone = row(1, "Pictures/Anime/", 100, 30, 30, 0);
        var card = row(2, "Pictures/Anime/", 50, 50, 50, 0);
        card.image().volume = "C188-18A0";
        for (var policy : values()) assertEquals(1, policy.choose(List.of(card, phone)));
    }

    @Test public void missingFolderTimesUseImageDatesForTheEntireTieRegardlessOfOrder() {
        var a = row(1, "A", 100, 10, 500, 1);
        var b = row(2, "B", 40, 40, 40, 1);
        var c = row(3, "C", 0, 30, 30, 1);
        for (var policy : values()) {
            assertEquals(2, policy.choose(List.of(a, b, c)));
            assertEquals(2, policy.choose(List.of(c, a, b)));
            assertEquals(2, policy.choose(List.of(b, c, a)));
            assertEquals(3, policy.choose(List.of(a, c)));
        }
    }

    @Test public void tiedDatesPreferAddedTimeThenHigherIdIncludingMissingDates() {
        var early = row(20, "A", 0, 0, 10, 2);
        var later = row(12, "B", 0, 0, 20, 2);
        var largest = row(Long.MAX_VALUE, "C", 0, 0, 20, 2);
        for (var policy : values()) {
            assertEquals(12, policy.choose(List.of(early, later)));
            assertEquals(Long.MAX_VALUE, policy.choose(List.of(largest, later, early)));
            assertEquals(0, policy.choose(List.of()));
        }
    }

    @Test public void moreTagsThenFavoriteThenRatingTakePrecedenceOverDirectoryTime() {
        var fewer = row(1, "A", 0, 90, 100, 1);
        fewer.image().favorite = true;
        fewer.image().rating = 5;
        var more = row(2, "B", 300, 50, 60, 2);
        more.image().rating = 5;
        var favorite = row(3, "C", 200, 40, 50, 2);
        favorite.image().favorite = true;
        var rated = row(4, "D", 100, 30, 40, 2);
        rated.image().favorite = true;
        rated.image().rating = 2;
        assertEquals(2, RICHEST_METADATA.choose(List.of(fewer, more)));
        assertEquals(3, RICHEST_METADATA.choose(List.of(fewer, more, favorite)));
        assertEquals(4, RICHEST_METADATA.choose(List.of(rated, more, favorite, fewer)));
        favorite.image().rating = 2;
        rated.image().dateModified = 90;
        assertEquals(3, RICHEST_METADATA.choose(List.of(fewer, favorite, rated)));
    }

    @Test public void pathUsesNormalizedSegmentsThenLengthIgnoringRepeatedAndTrailingSlashes() {
        var nested = row(9, "a/b/", 200, 100, 100, 9);
        var shallow = row(8, "long-directory/", 100, 50, 50, 0);
        var shortPath = row(7, "//A\\\\", 50, 10, 10, 0);
        var windows = row(6, "A\\B\\", 300, 200, 200, 0);
        var root = row(5, "", 10, 1, 1, 0);
        assertEquals(8, SHALLOWEST_PATH.choose(List.of(nested, shallow, windows)));
        assertEquals(7, SHALLOWEST_PATH.choose(List.of(shallow, shortPath)));
        assertEquals(6, SHALLOWEST_PATH.choose(List.of(nested, windows)));
        assertEquals(5, SHALLOWEST_PATH.choose(List.of(nested, shortPath, root)));
    }
}
