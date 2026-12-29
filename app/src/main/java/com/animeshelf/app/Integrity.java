package com.animeshelf.app;

import android.os.CancellationSignal;

import java.io.File;
import java.util.List;

/** Values shared by the read-only check, its result window and the range picker. */
final class Integrity {
    private Integrity() {}

    enum Kind { ALL, FOLDER, ALBUM, PICKS }

    record AlbumStamp(long created, boolean smart, long definitionRevision) {}

    record Scope(Kind kind, String key, boolean recursive, long[] ids, String label,
                 boolean deep, boolean orphans, AlbumStamp album) {
        Scope(Kind kind,String key,boolean recursive,long[] ids,String label,boolean deep,boolean orphans) {
            this(kind,key,recursive,ids,label,deep,orphans,null);
        }
        Scope(Kind kind,String key,boolean recursive,long[] ids,String label) {
            this(kind,key,recursive,ids,label,false,false);
        }
        static Scope all() { return new Scope(Kind.ALL, "", false, new long[0], "全部图库"); }
        Scope {
            if (ids == null) ids = new long[0];
            if (key == null) key = "";
        }
    }

    record Choice(String key, String label, String subtitle, AlbumStamp album) {
        Choice(String key,String label,String subtitle) { this(key,label,subtitle,null); }
    }

    enum State { BLOCKED, REVIEW, PENDING, VERIFIED, UNCHANGED, UNKNOWN, NORMAL }
    enum Phase { IDLE, PREPARING, RUNNING, PAUSING, PAUSED, STOPPING, STOPPED, DONE, FAILED }

    record Extras(int relations,int orphans,int limited,String directoryNote) {
        static final Extras NONE=new Extras(0,0,0,"");
        boolean incomplete() { return limited>0 || !directoryNote.isEmpty(); }
    }

    record Progress(Scope scope, boolean standard, boolean recheck, Phase phase, int total,
                    int processed, int blocked, int review, int pending, int verified, int unchanged,
                    int unknown, int normal, int issues, long files, long time, String message,Extras extras) {
        Progress(Scope scope,boolean standard,boolean recheck,Phase phase,int total,int processed,
                 int blocked,int review,int pending,int verified,int unchanged,int unknown,int normal,
                 int issues,long files,long time,String message) {
            this(scope,standard,recheck,phase,total,processed,blocked,review,pending,verified,unchanged,
                    unknown,normal,issues,files,time,message,Extras.NONE);
        }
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

    /** Flags are independent of the primary status and are never reconstructed from a rendered subtitle. */
    static final class Flag {
        static final int MISSING=1, DUAL=2, SHARED=4, INVALID=8, LEGACY=16, CONFLICT=32,
                RELATION=64, OFFLINE=128, BUSY=256, DENIED=512, ORPHAN=1024, PENDING=2048,
                FAILED=4096, PARTIAL=8192, DIFFERENT=16384, CHANGED=32768, EMPTY=65536;
        static int of(String code) {
            return switch(code) {
                case "原有 XMP 缺失", "XMP 缺失", "缺失" -> MISSING;
                case "双份 XMP 内容相同","双份 XMP 内容不同","双份" -> DUAL;
                case "共享 XMP 差异","共享 XMP","共享" -> SHARED;
                case "XMP 无法解析","无法解析","XMP 标签无法完整读取" -> INVALID;
                case "XMP 为空","空文件" -> EMPTY;
                case "旧命名 XMP" -> LEGACY;
                case "已有冲突","两边均有变化" -> CONFLICT;
                case "图库关系异常" -> RELATION;
                case "存储离线" -> OFFLINE;
                case "等待原任务","暂缓核对","写入记录待核实" -> BUSY;
                case "访问受限","权限不足" -> DENIED;
                case "待保存" -> PENDING;
                case "上次保存失败" -> FAILED;
                case "外部字段不全" -> PARTIAL;
                case "标注不一致" -> DIFFERENT;
                case "仅文件内容变化" -> CHANGED;
                default -> 0;
            };
        }

        static int filter(String code) {
            return switch(code) {
                case "MISSING" -> MISSING;
                case "DUAL" -> DUAL;
                case "SHARED" -> SHARED;
                case "INVALID" -> INVALID;
                case "EMPTY" -> EMPTY;
                case "LEGACY" -> LEGACY;
                case "CONFLICT" -> CONFLICT;
                case "RELATION" -> RELATION;
                case "OFFLINE" -> OFFLINE;
                case "BUSY" -> BUSY;
                case "DENIED" -> DENIED;
                case "ORPHAN" -> ORPHAN;
                case "PENDING" -> PENDING;
                case "FAILED" -> FAILED;
                case "PARTIAL" -> PARTIAL;
                case "DIFFERENT" -> DIFFERENT;
                case "CHANGED" -> CHANGED;
                default -> of(code);
            };
        }
    }

    record Result(State state, String code, String detail, int flags) {
        Result(State state,String code,String detail) { this(state,code,detail,Flag.of(code)); }
        Result withFlags(int extra) {
            return (flags|extra)==flags ? this : new Result(state,code,detail,flags|extra);
        }
    }

    record Document(String name,String token,String hash,XmpCodec.Data data,boolean shared,boolean legacy,String error) {
        Document(String name,String token,String hash,XmpCodec.Data data,boolean shared,boolean legacy) {
            this(name,token,hash,data,shared,legacy,"");
        }
    }
    record Orphan(String key,String name,String code,String detail,XmpCodec.Data data,
                  String token,State state,int flags,String hash) {}
    record Field(String label,String local,String external,boolean same) {}
    record Decision(long epoch,Row row,String originalToken,String token,String hash,java.util.Set<String> tags,
                    boolean externalAvailable) {
        Decision(long epoch,Row row,String originalToken,String token,String hash,java.util.Set<String> tags) {
            this(epoch,row,originalToken,token,hash,tags,hash!=null);
        }
        boolean missing() { return hash==null; }
        @Override public String toString() { return "单项复核凭据"; }
    }
    record Issue(long id,String code,String title,String folder,String detail,State state,int flags,
                 List<Field> fields,Decision decision) {
        Issue(long id,String code,String title,String folder,String detail,State state) {
            this(id,code,title,folder,detail,state,Flag.of(code),List.of(),null);
        }
        Issue(long id,String code,String title,String folder,String detail,State state,int flags) {
            this(id,code,title,folder,detail,state,flags,List.of(),null);
        }
    }
    record Page(List<Issue> items, boolean more, int index) {
        Page(List<Issue> items,boolean more) { this(items,more,0); }
        static Page unavailable() { return new Page(List.of(),false,-1); }
        boolean failed() { return index<0; }
    }

    interface Control {
        void check();
        CancellationSignal signal();
    }
}
