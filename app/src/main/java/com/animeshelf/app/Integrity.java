package com.animeshelf.app;

import android.os.CancellationSignal;

import java.io.File;
import java.util.List;

/** Values shared by the read-only check, its result window and the range picker. */
final class Integrity {
    private Integrity() {}

    enum Kind { ALL, FOLDER, ALBUM, PICKS }

    record Scope(Kind kind, String key, boolean recursive, long[] ids, String label) {
        static Scope all() { return new Scope(Kind.ALL, "", false, new long[0], "全部图库"); }
        Scope {
            if (ids == null) ids = new long[0];
            if (key == null) key = "";
        }
    }

    record Choice(String key, String label, String subtitle) {}

    enum State { BLOCKED, REVIEW, PENDING, VERIFIED, UNCHANGED, UNKNOWN, NORMAL }
    enum Phase { IDLE, PREPARING, RUNNING, PAUSING, PAUSED, STOPPING, STOPPED, DONE, FAILED }

    record Progress(Scope scope, boolean standard, boolean recheck, Phase phase, int total,
                    int processed, int blocked, int review, int pending, int verified, int unchanged,
                    int unknown, int normal, int issues, long files, long time, String message) {
        boolean active() {
            return switch (phase) {
                case PREPARING, RUNNING, PAUSING, PAUSED, STOPPING -> true;
                default -> false;
            };
        }
    }

    record Row(long id, String volume, String folder, String name, String path, String uri,
               String parent, boolean offline, boolean busy, int rating, boolean favorite,
               int tagCount, String status, String hash, long size, long modified, long revision,
               String relation, long mediaSize, long mediaModified) {
        boolean sameEvidence(Row other) {
            return other!=null && id==other.id && revision==other.revision && busy==other.busy
                    && offline==other.offline && mediaSize==other.mediaSize && mediaModified==other.mediaModified
                    && size==other.size && modified==other.modified && rating==other.rating
                    && favorite==other.favorite && tagCount==other.tagCount
                    && status.equals(other.status) && hash.equals(other.hash)
                    && uri.equals(other.uri) && name.equals(other.name) && folder.equals(other.folder)
                    && parent.equals(other.parent) && path.equals(other.path) && volume.equals(other.volume);
        }

        String dirKey() {
            if (parent != null && !parent.isEmpty()) return parent;
            if (path != null && !path.isEmpty()) {
                int slash = path.lastIndexOf(File.separatorChar);
                if (slash > 0) return path.substring(0, slash);
            }
            return volume + "|" + folder;
        }
    }

    record Result(State state, String code, String detail) {}
    record Issue(long id, String code, String title, String folder, String detail, State state) {}
    record Page(List<Issue> items, boolean more) {}

    interface Control {
        void check();
        CancellationSignal signal();
    }
}
