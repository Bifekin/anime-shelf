package com.animeshelf.app.grid;

import android.content.Context;
import android.graphics.drawable.ColorDrawable;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.animeshelf.app.MediaAdapter;
import com.animeshelf.app.MediaCaption;
import com.animeshelf.app.MediaOverlay;
import com.animeshelf.app.MediaGroupHeader;
import com.animeshelf.app.MediaInfoRow;
import com.animeshelf.app.MediaPresentation;
import com.animeshelf.app.MediaSections;
import com.animeshelf.app.Models;
import com.animeshelf.app.R;
import com.animeshelf.app.ThumbnailDecorations;
import com.animeshelf.app.ThumbnailLoader;
import com.animeshelf.app.ThumbnailPress;
import com.animeshelf.app.Ui;
import java.util.*;
import java.util.function.BiConsumer;
import java.util.function.IntConsumer;

/**
 * Shared media adapter for row-based and masonry layouts with synchronous DiffUtil,
 * shared-pool-safe ViewHolder recycling, full-width prefix & group header spans,
 * zero-flicker async fade-in, and targeted selection, display and badge updates.
 */
public final class MediaRecyclerAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
    public static final int TYPE_HEADER = 0;
    public static final int TYPE_MEDIA = 1;
    public static final int TYPE_PREFIX = 2;
    static final int TYPE_INFO = 3;
    public static final Object PAYLOAD_SELECTION = new Object();
    public static final Object PAYLOAD_DISPLAY = new Object();
    public static final Object PAYLOAD_PREFIX = new Object();
    private static final Object PAYLOAD_BADGES = new Object();
    private static final Object PAYLOAD_POSITION = new Object();

    private static final int[] STACK_PALETTE = {
            0x38bdf8, 0xf59e0b, 0x10b981, 0xa78bfa, 0xfb7185, 0x2dd4bf
    };

    public static final class Entry {
        public final boolean header;
        public final int prefixIndex;
        public final Object prefixToken;
        public final String key;
        public final String label;
        public final int count;
        public final Models.MediaItem media;
        public final int mediaIndex;
        public final long expandedStackId;
        public final boolean expandedStackCover;
        public final int similarFlags;
        public final int similarExisting;

        public static Entry prefix(int prefixIndex, Object token) {
            return new Entry(false, prefixIndex, token, null, null, 0, null, -1, 0, false, 0, 0);
        }

        public static Entry header(String key, String label, int count) {
            return header(key, label, count, 0, 0);
        }

        private static Entry header(String key, String label, int count, int flags, int existing) {
            return new Entry(true, -1, null, key, label, count, null, -1, 0, false, flags, existing);
        }

        public static Entry media(Models.MediaItem item, int mediaIndex) {
            return media(item,mediaIndex,0,false);
        }

        static Entry media(Models.MediaItem item,int index,long stack,boolean cover){
            return new Entry(false,-1,null,null,null,0,item,index,stack,cover,0,0);
        }

        private Entry(boolean header, int prefixIndex, Object prefixToken,
                      String key, String label, int count, Models.MediaItem media, int mediaIndex,
                      long expandedStackId, boolean expandedStackCover, int similarFlags, int similarExisting) {
            this.header = header;
            this.prefixIndex = prefixIndex;
            this.prefixToken = prefixToken;
            this.key = key;
            this.label = label;
            this.count = count;
            this.media = media;
            this.mediaIndex = mediaIndex;
            this.expandedStackId=expandedStackId;
            this.expandedStackCover=expandedStackCover;
            this.similarFlags=similarFlags;
            this.similarExisting=similarExisting;
        }

        public boolean isPrefix() {
            return prefixIndex >= 0;
        }


        public boolean isMedia() {
            return !header && prefixIndex < 0 && media != null;
        }
    }

    private static final class EntryDiffCallback extends DiffUtil.Callback {
        private final List<Entry> oldList;
        private final List<Entry> newList;
        private final JustifiedRows gallery;

        EntryDiffCallback(List<Entry> oldList, List<Entry> newList, JustifiedRows gallery) {
            this.oldList = oldList;
            this.newList = newList;
            this.gallery = gallery;
        }

        @Override
        public int getOldListSize() {
            return oldList.size();
        }

        @Override
        public int getNewListSize() {
            return newList.size();
        }

        @Override
        public boolean areItemsTheSame(int oldItemPosition, int newItemPosition) {
            return areEntriesSameItem(oldList.get(oldItemPosition), newList.get(newItemPosition));
        }

        @Override
        public boolean areContentsTheSame(int oldItemPosition, int newItemPosition) {
            Entry next = newList.get(newItemPosition);
            return areEntriesSameContent(oldList.get(oldItemPosition), next)
                    && (!next.isMedia() || gallery == null || !gallery.changed(oldItemPosition, newItemPosition));
        }

        @Override
        public Object getChangePayload(int oldItemPosition, int newItemPosition) {
            Entry old=oldList.get(oldItemPosition),next=newList.get(newItemPosition);
            if(old.isMedia() && next.isMedia() && sameMediaPresentation(old,next))
                return slidePayload(old, next, gallery, oldItemPosition, newItemPosition);
            return null;
        }
    }

    static boolean areEntriesSameItem(Entry a, Entry b) {
        if (a == b) return true;
        if (a.isPrefix() || b.isPrefix()) {
            return a.isPrefix() && b.isPrefix() && a.prefixIndex == b.prefixIndex;
        }
        if (a.header != b.header) return false;
        if (a.header) return Objects.equals(a.key, b.key);
        return a.media.id == b.media.id;
    }

    static boolean areEntriesSameContent(Entry a, Entry b) {
        if (a == b) return true;
        if (a.isPrefix()) {
            return a.prefixIndex == b.prefixIndex && a.prefixToken == b.prefixToken;
        }
        if (a.header) {
            return a.count == b.count && a.similarFlags == b.similarFlags
                    && a.similarExisting == b.similarExisting && Objects.equals(a.label, b.label);
        }
        return a.mediaIndex==b.mediaIndex&&sameMediaPresentation(a, b) && sameBadges(a.media, b.media);
    }

    static boolean isBadgeOnlyChange(Entry a, Entry b) {
        return a.isMedia() && b.isMedia() && sameMediaPresentation(a, b) && !sameBadges(a.media, b.media);
    }

    private static boolean sameMediaPresentation(Entry a, Entry b) {
        Models.MediaItem x = a.media, y = b.media;
        return a.expandedStackId==b.expandedStackId && a.expandedStackCover==b.expandedStackCover
                && x.id == y.id
                && x.dateModified == y.dateModified && x.dateCollected == y.dateCollected && x.dateTaken == y.dateTaken
                && x.size == y.size
                && Objects.equals(x.hash, y.hash)
                && x.width == y.width && x.height == y.height
                && x.offline == y.offline && x.video == y.video && x.coverFrameMs == y.coverFrameMs
                && Objects.equals(x.name, y.name)
                && Objects.equals(x.uri, y.uri)
                && Objects.equals(x.path, y.path)
                && Objects.equals(x.relativePath, y.relativePath);
    }

    private static boolean sameBadges(Models.MediaItem x, Models.MediaItem y) {
        return x.stackId == y.stackId && x.stackVisibleCount == y.stackVisibleCount && x.stackPrimary==y.stackPrimary
                && x.rating == y.rating
                && x.favorite == y.favorite
                && x.hasTags == y.hasTags && x.tagCount == y.tagCount
                && x.modelRead == y.modelRead
                && x.metadataPending == y.metadataPending
                && Objects.equals(x.metadataSaveState, y.metadataSaveState);
    }

    private final ThumbnailLoader loader;
    private final Set<Long> selected = new LinkedHashSet<>();
    private final Map<String, Long> headerIds = new HashMap<>();
    private long nextHeaderId = Long.MIN_VALUE + 1L;
    private List<Entry> entries = Collections.emptyList();
    private MediaRecyclerView.Prefix prefix;
    private boolean selectionMode;
    private boolean fitCenter;
    private long originalMediaId;
    private final Context context;
    private int badgeMask = MediaOverlay.ALL;
    private int captionFields;
    private boolean legacyNames;
    private MediaCaption caption;
    private MediaInfoRow.Style info;
    private boolean wideList;
    private boolean replacingWindow;
    private boolean highlightMemberStacks;

    private boolean showInlineStackOutline=true;

    public void setShowInlineStackOutline(boolean show){
        if(showInlineStackOutline==show)return;
        showInlineStackOutline=show;
        if(!entries.isEmpty())notifyItemRangeChanged(0,entries.size(),PAYLOAD_BADGES);
    }

    public void setHighlightMemberStacks(boolean enabled) {
        if (highlightMemberStacks == enabled) return;
        highlightMemberStacks = enabled;
        if (!entries.isEmpty()) notifyItemRangeChanged(0, entries.size(), PAYLOAD_BADGES);
    }

    public void setOriginalMediaId(long id) {
        originalMediaId=id;
    }
    private boolean showShortPaths;
    private String layoutMode = MediaRecyclerView.LAYOUT_GRID;
    private boolean masonry;
    private int cellSide = 320;
    private JustifiedRows gallery;

    void setGallery(JustifiedRows next) {
        if (gallery == next) return;
        gallery = next;
        if (gallery != null) gallery.replace(Collections.emptyList(), entries);
        if (!entries.isEmpty()) notifyItemRangeChanged(0, entries.size(), PAYLOAD_DISPLAY);
    }

    private void updateRows(List<Entry> old, List<Entry> updated) {
        if (gallery != null) gallery.replace(old, updated);
    }
    private boolean lastSubmitFastPath;
    private IntConsumer onMediaClick;
    private IntConsumer onMediaLongClick;
    private BiConsumer<String, View> onGroupLongClick;
    private java.util.function.Consumer<Models.MediaItem> onStackClick;

    public void setOnStackClick(java.util.function.Consumer<Models.MediaItem> listener) { onStackClick = listener; }
    private java.util.function.LongConsumer onStackOpen;
    public void setOnStackOpen(java.util.function.LongConsumer listener){onStackOpen=listener;}

    // Main-thread only. A picked video frame changes neither browse membership nor category covers.
    private static final Set<MediaRecyclerAdapter> grids=Collections.newSetFromMap(new WeakHashMap<>());

    @Override public void onAttachedToRecyclerView(@NonNull RecyclerView view){
        super.onAttachedToRecyclerView(view);
        grids.add(this);
    }

    @Override public void onDetachedFromRecyclerView(@NonNull RecyclerView view){
        grids.remove(this);
        super.onDetachedFromRecyclerView(view);
    }

    public static void videoCoverChanged(long id,long frameMs){
        for(var grid:new ArrayList<>(grids)){
            for(int i=0;i<grid.entries.size();i++){
                var item=grid.entries.get(i).media;
                if(item!=null&&item.id==id&&item.video){
                    item.coverFrameMs=frameMs;
                    grid.notifyItemChanged(i);
                }
            }
        }
    }

    public MediaRecyclerAdapter(Context context) {
        this.context = context;
        this.loader = ThumbnailLoader.get(context);
        setHasStableIds(true);
    }

    public static List<Entry> buildEntries(
            List<Models.MediaItem> items,
            int columns,
            String grouping,
            String sort,
            int namePrefixChars,
            Map<String, Integer> totals,
            TimeZone tz) {
        return buildEntries(0, null, items, columns, grouping, sort, namePrefixChars, totals, tz);
    }

    public static List<Entry> buildEntries(
            int prefixCount,
            Object prefixToken,
            List<Models.MediaItem> items,
            int columns,
            String grouping,
            String sort,
            int namePrefixChars,
            Map<String, Integer> totals,
            TimeZone tz) {
        return buildEntries(prefixCount,prefixToken,items,columns,grouping,sort,namePrefixChars,totals,tz,Map.of());
    }

    static List<Entry> buildEntries(int prefixCount,Object prefixToken,List<Models.MediaItem> items,
                                    int columns,String grouping,String sort,int namePrefixChars,
                                    Map<String,Integer> totals,TimeZone tz,Map<Long,List<Models.MediaItem>> expanded){
        int prefixes = Math.max(0, prefixCount);
        boolean noMedia = items == null || items.isEmpty();
        if (prefixes == 0 && noMedia) return Collections.emptyList();
        int capacity = prefixes + (noMedia ? 0 : items.size() + 8);
        List<Entry> entries = new ArrayList<>(capacity);
        for (int i = 0; i < prefixes; i++) {
            entries.add(Entry.prefix(i, prefixToken));
        }
        if (noMedia) return entries;

        Map<String, Integer> counts = totals == null ? Collections.emptyMap() : totals;
        List<MediaSections.Row> rows = MediaSections.rows(items, Math.max(1, columns), grouping, sort, namePrefixChars, counts, tz == null ? TimeZone.getDefault() : tz);
        int mediaIndex=0;
        for (MediaSections.Row row : rows) {
            if (row.header) {
                var first=items.get(row.start);
                entries.add(Entry.header(row.key, row.label, row.count, first.similarFlags, first.similarExisting));
            } else {
                for (int i = row.start; i < row.end; i++) {
                    Models.MediaItem item=items.get(i);
                    List<Models.MediaItem> members=expanded.isEmpty()?null:expanded.get(item.stackId);
                    if(members==null)entries.add(Entry.media(item,mediaIndex++));
                    else{
                        for(Models.MediaItem member:members){
                            boolean representative=member.id==item.id;
                            entries.add(Entry.media(representative?item:member,mediaIndex++,item.stackId,representative));
                        }
                    }
                }
            }
        }
        return entries;
    }

    public List<Entry> getCurrentList() {
        return entries;
    }

    public Entry getItem(int position) {
        return entries.get(position);
    }

    public void setPrefix(MediaRecyclerView.Prefix value) {
        this.prefix = value;
    }

    public void invalidatePrefixViews(int prefixCount) {
        int count = Math.min(prefixCount, entries.size());
        if (count > 0) {
            notifyItemRangeChanged(0, count, PAYLOAD_PREFIX);
        }
    }

    public boolean lastSubmitUsedFastPath() {
        return lastSubmitFastPath;
    }

    /** The next synchronous publication is a seek, not an edit to the old page. */
    public void replaceNextWindow() {
        replacingWindow = true;
    }

    // A thumb jump replaces the window wholesale. Computing a move diff between unrelated
    // slices can block the UI, and remove/insert animations would replay the skipped rows.
    @android.annotation.SuppressLint("NotifyDataSetChanged")
    public void submitList(List<Entry> next) {
        boolean seek = replacingWindow;
        replacingWindow = false;
        List<Entry> old = this.entries;
        List<Entry> updated = (next == null || next.isEmpty())
                ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(next));
        if (old.isEmpty() && updated.isEmpty()) {
            lastSubmitFastPath = true;
            return;
        }
        if (old.isEmpty()) {
            updateRows(old, updated);
            lastSubmitFastPath = true;
            this.entries = updated;
            notifyItemRangeInserted(0, updated.size());
            return;
        }
        if (updated.isEmpty()) {
            updateRows(old, updated);
            lastSubmitFastPath = true;
            int oldSize = old.size();
            this.entries = updated;
            notifyItemRangeRemoved(0, oldSize);
            return;
        }
        if (seek) {
            updateRows(old, updated);
            this.entries = updated;
            lastSubmitFastPath = true;
            notifyDataSetChanged();
            return;
        }
        if (tryFastAppendOrContentUpdate(old, updated) || tryFastSlideWindow(old,updated)) {
            lastSubmitFastPath = true;
            return;
        }
        lastSubmitFastPath = false;
        updateRows(old, updated);
        DiffUtil.DiffResult diff = DiffUtil.calculateDiff(new EntryDiffCallback(old, updated, gallery), true);
        this.entries = updated;
        diff.dispatchUpdatesTo(this);
    }

    /**
     * Pagination and badge refreshes preserve the existing row identities in order.
     * Group heading updates can travel with either kind of change.
     */
    private boolean tryFastAppendOrContentUpdate(List<Entry> old, List<Entry> updated) {
        int oldSize = old.size();
        int newSize = updated.size();
        if (newSize < oldSize) return false;
        List<Integer> changedHeaders = null;
        BitSet changedBadges = null;
        for (int i = 0; i < oldSize; i++) {
            Entry a = old.get(i);
            Entry b = updated.get(i);
            if (!areEntriesSameItem(a, b)) return false;
            if (areEntriesSameContent(a, b)) continue;
            if (a.header) {
                if (changedHeaders == null) changedHeaders = new ArrayList<>(2);
                changedHeaders.add(i);
            } else if (isBadgeOnlyChange(a, b)) {
                if (changedBadges == null) changedBadges = new BitSet();
                changedBadges.set(i);
            } else {
                return false;
            }
        }
        int from = gallery != null && newSize > oldSize ? gallery.append(updated) : oldSize;
        this.entries = updated;
        for (int i = from; i < oldSize; ) {
            if (!gallery.changed(i, i)) { i++; continue; }
            int first = i++;
            while (i < oldSize && gallery.changed(i, i)) i++;
            notifyItemRangeChanged(first, i - first, PAYLOAD_DISPLAY);
        }
        if (changedHeaders != null) {
            for (int pos : changedHeaders) {
                notifyItemChanged(pos);
            }
        }
        if (changedBadges != null) {
            for (int start = changedBadges.nextSetBit(0); start >= 0; ) {
                int end = changedBadges.nextClearBit(start);
                notifyItemRangeChanged(start, end - start, PAYLOAD_BADGES);
                start = changedBadges.nextSetBit(end);
            }
        }
        if (newSize > oldSize) {
            notifyItemRangeInserted(oldSize, newSize - oldSize);
        }
        return true;
    }

    /** The retained media keep their order when a window advances past its first page. */
    private boolean tryFastSlideWindow(List<Entry> old,List<Entry> updated){
        int newStart=updated.get(0).header?1:0;
        if(newStart>=updated.size()||!updated.get(newStart).isMedia())return false;
        long first=updated.get(newStart).media.id;
        int oldStart=0,oldHeader=-1;
        for(;oldStart<old.size();oldStart++){
            Entry entry=old.get(oldStart);
            if(entry.header)oldHeader=oldStart;
            else if(entry.isMedia()&&entry.media.id==first)break;
        }
        if(oldStart==0||oldStart==old.size())return false;
        boolean keepHeader=newStart==1;
        if(keepHeader&&(oldHeader<0||!areEntriesSameItem(old.get(oldHeader),updated.get(0))))return false;
        int overlap=old.size()-oldStart;
        int tail=newStart+overlap;
        if(tail>updated.size()||oldStart==newStart)return false;
        for(int i=0;i<overlap;i++){
            Entry previous=old.get(oldStart+i),next=updated.get(newStart+i);
            if(!areEntriesSameItem(previous,next))return false;
            if(next.isMedia()&&!sameMediaPresentation(previous,next))return false;
        }

        // An ID discarded at the head cannot reappear at the tail as part of a reorder.
        if(tail<updated.size()){
            Set<Long> oldMedia=new HashSet<>();
            Set<String> oldHeaders=new HashSet<>();
            for(Entry entry:old){
                if(entry.isMedia())oldMedia.add(entry.media.id);
                else if(entry.header)oldHeaders.add(entry.key);
            }
            for(int i=tail;i<updated.size();i++){
                Entry entry=updated.get(i);
                if(entry.isPrefix()||(entry.header?oldHeaders.contains(entry.key):oldMedia.contains(entry.media.id)))return false;
            }
        }
        updateRows(old,updated);
        entries=updated;
        if(keepHeader){
            if(oldHeader>0)notifyItemRangeRemoved(0,oldHeader);
            if(oldStart>oldHeader+1)notifyItemRangeRemoved(1,oldStart-oldHeader-1);
            if(!areEntriesSameContent(old.get(oldHeader),updated.get(0)))notifyItemChanged(0);
        }else notifyItemRangeRemoved(0,oldStart);
        if(tail<updated.size())notifyItemRangeInserted(tail,updated.size()-tail);

        int pos=newStart;
        while(pos<tail){
            int source=oldStart+pos-newStart;
            Object payload=slidePayload(old.get(source),updated.get(pos),gallery,source,pos);
            if(payload==null){pos++;continue;}
            int end=pos+1;
            while(end<tail){
                int previous=oldStart+end-newStart;
                if(slidePayload(old.get(previous),updated.get(end),gallery,previous,end)!=payload)break;
                end++;
            }
            if(payload==HEADER_CHANGE)notifyItemRangeChanged(pos,end-pos);
            else notifyItemRangeChanged(pos,end-pos,payload);
            pos=end;
        }
        return true;
    }

    private static final Object HEADER_CHANGE=new Object();

    private static Object slidePayload(Entry old, Entry next, JustifiedRows gallery, int from, int to){
        if(next.header)return areEntriesSameContent(old,next)?null:HEADER_CHANGE;
        // Moving to another row alone does not change the caption, badges or selection.
        if(gallery!=null && gallery.changed(from,to))return PAYLOAD_DISPLAY;
        if(!sameBadges(old.media,next.media))return PAYLOAD_BADGES;
        return old.mediaIndex==next.mediaIndex?null:PAYLOAD_POSITION;
    }

    public void setCellSide(int sidePx) {
        int clamped = Math.max(1, sidePx);
        if (this.cellSide != clamped) {
            this.cellSide = clamped;
            if (!entries.isEmpty()) {
                notifyItemRangeChanged(0, entries.size(), PAYLOAD_DISPLAY);
            }
        }
    }

    int groupHeaderHeight() {
        return Ui.dp(context, groupReview == null ? MediaGroupHeader.HEIGHT_DP : MediaGroupHeader.REVIEW_HEIGHT_DP);
    }

    public int cellSide() {
        return cellSide;
    }

    public void setLayoutMode(String mode) {
        String normalized = MediaRecyclerView.normalizeLayoutMode(mode);
        if (!normalized.equals(this.layoutMode)) {
            this.layoutMode = normalized;
            masonry = MediaRecyclerView.LAYOUT_MASONRY.equals(normalized);
            if (MediaRecyclerView.LAYOUT_INFO.equals(normalized)) refreshListOptions();
            else info = null;
            if (!entries.isEmpty()) {
                notifyItemRangeChanged(0, entries.size(), PAYLOAD_DISPLAY);
            }
        }
    }

    int infoHeight() { return info.height; }
    int infoSide() { return info.side; }

    boolean setListWidth(int width) {
        boolean wide = width >= Ui.dp(context, 600);
        if (wideList == wide) return false;
        wideList = wide;
        return info != null && refreshListOptions();
    }

    boolean refreshListOptions() {
        int date = MediaPresentation.listDateField(context);
        boolean path = MediaPresentation.listPath(context);
        if (info != null && info.matches(date, path, wideList)) return false;
        boolean refresh = info != null;
        info = new MediaInfoRow.Style(context, date, path, wideList);
        if (refresh && !entries.isEmpty()) notifyItemRangeChanged(0, entries.size(), PAYLOAD_DISPLAY);
        return true;
    }

    public String layoutMode() {
        return layoutMode;
    }

    public static int cellHeightFor(Models.MediaItem item, int cellSide, String layoutMode) {
        if (item == null || item.width <= 0 || item.height <= 0) return cellSide;
        boolean masonry = MediaRecyclerView.LAYOUT_MASONRY.equals(layoutMode);
        if (!masonry && !MediaRecyclerView.LAYOUT_WATERFALL.equals(layoutMode)) return cellSide;
        float ratio = (float) item.height / (float) item.width;
        float clamped = masonry ? Math.max(0.4f, Math.min(2.8f, ratio))
                : Math.max(0.65f, Math.min(1.85f, ratio));
        return Math.max(1, Math.round(cellSide * clamped));
    }

    /** Match the initial bind and lookahead keys, including tall portraits and rotated videos. */
    public static int masonryBucket(Models.MediaItem item, int cellSide) {
        int height = cellHeightFor(item, cellSide, MediaRecyclerView.LAYOUT_MASONRY);
        return MediaAdapter.thumbBucket(Math.max(cellSide, height));
    }

    public void setDisplayOptions(boolean fitCenter, boolean showFilenames) {
        setDisplayOptions(fitCenter, showFilenames, showShortPaths);
    }

    public void setDisplayOptions(boolean fitCenter, boolean showFilenames, boolean showShortPaths) {
        updateDisplay(fitCenter, MediaOverlay.ALL, showFilenames ? MediaOverlay.NAME : 0, showShortPaths, true);
    }

    void setDisplayOptions(boolean fitCenter, MediaOverlay settings, boolean paths) {
        updateDisplay(fitCenter, settings.visibleBadges(), settings.visibleCaptions(), paths && !settings.clean() && !settings.namePriority(), false);
    }

    private void updateDisplay(boolean fit, int badges, int fields, boolean paths, boolean legacy) {
        boolean labelsChanged = captionFields != fields || showShortPaths != paths || legacyNames != legacy;
        boolean display = labelsChanged || fitCenter != fit;
        if (!display && badgeMask == badges) return;
        fitCenter = fit;
        badgeMask = badges;
        captionFields = fields;
        showShortPaths = paths;
        legacyNames = legacy;
        if (labelsChanged) updateCaption();
        if (!entries.isEmpty()) {
            notifyItemRangeChanged(0, entries.size(), display ? PAYLOAD_DISPLAY : PAYLOAD_BADGES);
        }
    }

    private void updateCaption() {
        caption = legacyNames || (captionFields == 0 && !showShortPaths)
                ? null : new MediaCaption(context, captionFields, showShortPaths);
    }

    public void setListeners(IntConsumer onClick, IntConsumer onLongClick) {
        this.onMediaClick = onClick;
        this.onMediaLongClick = onLongClick;
    }

    public interface GroupReview {
        void select(String key);
        void stack(String key);
        void ignore(String key);
    }
    private GroupReview groupReview;
    private Map<Long,Integer> reviewSelected=Map.of();
    private boolean reviewingSelection,restoreIgnored;
    boolean groupTitleSelects;

    public boolean isGroupReviewActive(){return groupReview!=null;}

    public void setGroupReview(GroupReview review,boolean selecting,Map<Long,Integer> selected){
        setGroupReview(review,selecting,selected,false);
    }

    public void setGroupReview(GroupReview review,boolean selecting,Map<Long,Integer> selected,boolean restore){
        boolean modeChanged=groupReview!=review||reviewingSelection!=selecting||restoreIgnored!=restore;
        restoreIgnored=restore;
        if(!modeChanged&&reviewSelected.equals(selected))return;
        groupReview=review;
        reviewingSelection=selecting;
        Map<Long,Integer> previous=reviewSelected;
        reviewSelected=selected;
        for(int i=0;i<entries.size();i++){
            Entry entry=entries.get(i);
            if(entry.header&&(modeChanged||!Objects.equals(previous.get(groupId(entry.key)),selected.get(groupId(entry.key)))))
                notifyItemChanged(i);
        }
    }

    private static long groupId(String key){
        try{return Long.parseLong(key);}
        catch(NumberFormatException invalid){return 0;}
    }

    public void setOnGroupLongClickListener(BiConsumer<String, View> listener) {
        this.onGroupLongClick = listener;
        int count = entries.size();
        for (int i = 0; i < count; i++) {
            if (entries.get(i).header) notifyItemChanged(i);
        }
    }

    public void patchSelection(Set<Long> current, Set<Long> changed) {
        for (long id : changed) {
            if (current.contains(id)) selected.add(id); else selected.remove(id);
        }
        if (changed.isEmpty()) return;
        for (int i = 0, left = changed.size(); i < entries.size() && left > 0; i++) {
            Entry entry = entries.get(i);
            if (entry.isMedia() && changed.contains(entry.media.id)) {
                notifyItemChanged(i, PAYLOAD_SELECTION);
                left--;
            }
        }
    }

    public void setSelectionState(boolean active, Set<Long> ids) {
        boolean modeChanged = this.selectionMode != active;
        Set<Long> next = ids == null ? Collections.emptySet() : ids;
        if (!modeChanged) {
            Set<Long> diff = new HashSet<>();
            for (Long id : selected) if (!next.contains(id)) diff.add(id);
            for (Long id : next) if (!selected.contains(id)) diff.add(id);
            if (diff.isEmpty()) return;
            selected.clear();
            selected.addAll(next);
            if (diff.size() <= 32) {
                int count = entries.size();
                int remaining = diff.size();
                for (int i = 0; i < count && remaining > 0; i++) {
                    Entry e = entries.get(i);
                    if (e.isMedia() && diff.contains(e.media.id)) {
                        notifyItemChanged(i, PAYLOAD_SELECTION);
                        remaining--;
                    }
                }
                return;
            }
        } else {
            this.selectionMode = active;
            selected.clear();
            selected.addAll(next);
        }
        if (!entries.isEmpty()) notifyItemRangeChanged(0, entries.size(), PAYLOAD_SELECTION);
    }

    public GridLayoutManager.SpanSizeLookup createSpanLookup(int columns) {
        final int span = Math.max(1, columns);
        GridLayoutManager.SpanSizeLookup lookup = new GridLayoutManager.SpanSizeLookup() {
            @Override
            public int getSpanSize(int position) {
                if (position < 0 || position >= entries.size()) return 1;
                Entry e = entries.get(position);
                return (e.header || e.isPrefix()) ? span : 1;
            }
        };
        lookup.setSpanIndexCacheEnabled(true);
        return lookup;
    }

    @Override
    public int getItemCount() {
        return entries.size();
    }

    @Override
    public int getItemViewType(int position) {
        Entry e = entries.get(position);
        if (e.isPrefix()) return TYPE_PREFIX;
        if (e.header) return TYPE_HEADER;
        return info != null ? TYPE_INFO : TYPE_MEDIA;
    }

    @Override
    public long getItemId(int position) {
        if (position < 0 || position >= entries.size()) return RecyclerView.NO_ID;
        Entry e = entries.get(position);
        if (e.isPrefix()) return (Long.MIN_VALUE / 2L) + e.prefixIndex;
        if (e.header) {
            String key = e.key != null ? e.key : ("#" + position);
            Long id = headerIds.get(key);
            if (id == null) {
                id = nextHeaderId++;
                headerIds.put(key, id);
            }
            return id;
        }
        return e.media.id;
    }

    private static Context poolContext(Context host) {
        Context app = host.getApplicationContext();
        if (app == null) return host;
        Context cfg = app.createConfigurationContext(host.getResources().getConfiguration());
        return new ContextThemeWrapper(cfg, Ui.themeRes(host));
    }

    private void handleMediaClick(MediaHolder holder) {
        if (onMediaClick == null) return;
        int pos = holder.getBindingAdapterPosition();
        if (pos >= 0 && pos < entries.size()) {
            Entry e = entries.get(pos);
            if (e.isMedia()) {
                onMediaClick.accept(e.mediaIndex);
                return;
            }
        }
        if (holder.boundMediaIndex >= 0) {
            onMediaClick.accept(holder.boundMediaIndex);
        }
    }

    private boolean handleMediaLongClick(MediaHolder holder) {
        if (onMediaLongClick == null) return false;
        int pos = holder.getBindingAdapterPosition();
        if (pos >= 0 && pos < entries.size()) {
            Entry e = entries.get(pos);
            if (e.isMedia()) {
                onMediaLongClick.accept(e.mediaIndex);
                return true;
            }
        }
        if (holder.boundMediaIndex >= 0) {
            onMediaLongClick.accept(holder.boundMediaIndex);
            return true;
        }
        return false;
    }

    @NonNull
    @Override
    public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        if (viewType == TYPE_PREFIX) {
            FrameLayout container = new FrameLayout(parent.getContext());
            container.setLayoutParams(new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            return new PrefixHolder(container);
        }
        if (viewType == TYPE_HEADER) {
            Context themed = poolContext(parent.getContext());
            MediaGroupHeader header = new MediaGroupHeader(themed);
            header.setLayoutParams(new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(parent.getContext(), MediaGroupHeader.HEIGHT_DP)));
            header.setClickable(false);
            return new HeaderHolder(header);
        }
        Context themed = poolContext(parent.getContext());
        View v = viewType == TYPE_INFO ? new MediaInfoRow(themed)
                : LayoutInflater.from(themed).inflate(R.layout.item_media, parent, false);
        View thumbnail = v instanceof MediaInfoRow row ? row.tile : v;
        MediaAdapter.upgradeFadeImage(thumbnail);
        ThumbnailDecorations.initialize(thumbnail);
        MediaHolder holder = new MediaHolder(v);
        ThumbnailPress.attach(v, holder.image);
        v.setFocusable(true);
        v.setDefaultFocusHighlightEnabled(false);
        v.setOnFocusChangeListener((row, focused) -> {
            if (row.getParent() instanceof MediaRecyclerView grid) grid.invalidate();
        });
        v.setOnClickListener(view -> {
            MediaRecyclerAdapter owner = holder.owner;
            if (owner != null) owner.handleMediaClick(holder);
        });
        v.setOnLongClickListener(view -> {
            MediaRecyclerAdapter owner = holder.owner;
            return owner != null && owner.handleMediaLongClick(holder);
        });
        return holder;
    }

    @Override
    public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position, @NonNull List<Object> payloads) {
        if (!payloads.isEmpty() && holder instanceof MediaHolder) {
            Entry e = entries.get(position);
            if (e.isMedia()) {
                MediaHolder mh = (MediaHolder) holder;
                mh.owner = this;
                mh.boundMediaIndex = e.mediaIndex;
                mh.itemView.setTag(R.id.mediaFilename,e.mediaIndex);
                boolean selectionChanged = false;
                boolean displayChanged = false;
                boolean badgesChanged = false;
                for (Object payload : payloads) {
                    if (payload == PAYLOAD_DISPLAY) displayChanged = true;
                    else if (payload == PAYLOAD_BADGES) badgesChanged = true;
                    else if (payload == PAYLOAD_SELECTION) selectionChanged = true;
                    else if (payload != PAYLOAD_POSITION) {
                        onBindViewHolder(holder, position);
                        return;
                    }
                }
                if (displayChanged) {
                    bindDisplayChrome(mh, e, position);
                    recoverVideo(mh, e, position);
                } else if (badgesChanged) bindBadges(mh, e);
                if (selectionChanged || displayChanged) mh.bindSelection(selectionMode && selected.contains(e.media.id));
                return;
            }
        }
        onBindViewHolder(holder, position);
    }

    @Override
    public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
        Entry e = entries.get(position);
        if (holder instanceof PrefixHolder) {
            PrefixHolder ph = (PrefixHolder) holder;
            if (prefix == null || e.prefixIndex < 0 || e.prefixIndex >= prefix.count()) {
                ph.container.removeAllViews();
                ph.content = null;
                return;
            }
            View next = prefix.view(e.prefixIndex, ph.content, ph.container);
            int height = ViewGroup.LayoutParams.WRAP_CONTENT;
            ViewGroup.LayoutParams childLp = next.getLayoutParams();
            if (childLp != null && childLp.height != 0) height = childLp.height;
            FrameLayout.LayoutParams wrappedLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, height);
            next.setLayoutParams(wrappedLp);
            if (next != ph.content) {
                ph.container.removeAllViews();
                ph.container.addView(next);
                ph.content = next;
            }
            ViewGroup.LayoutParams containerLp = ph.container.getLayoutParams();
            if (!(containerLp instanceof RecyclerView.LayoutParams) || containerLp.height != height) {
                ph.container.setLayoutParams(new RecyclerView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, height));
            }
            return;
        }
        if (holder instanceof HeaderHolder) {
            HeaderHolder hh = (HeaderHolder) holder;
            hh.groupKey = e.key;
            GroupReview review=groupReview;
            boolean rapid=review!=null;
            boolean canHold = !rapid&&onGroupLongClick != null;
            hh.header.bind(e.label, e.count, rapid || (canHold && groupTitleSelects) ? "，长按选择或取消本组" : canHold ? "，长按查看分组操作" : "", e.similarFlags, e.similarExisting);
            hh.header.setClickable(false);
            hh.header.setOnLongClickListener(canHold ? v -> {
                onGroupLongClick.accept(e.key, v);
                return true;
            } : null);
            hh.header.setLongClickable(canHold);
            hh.header.review(rapid,reviewingSelection,reviewSelected.getOrDefault(groupId(e.key),0),e.count,
                    rapid?v->review.select(e.key):null,rapid?v->review.stack(e.key):null,rapid?v->review.ignore(e.key):null);
            if(rapid)hh.header.setRestoreIgnored(restoreIgnored);
            return;
        }
        MediaHolder mh = (MediaHolder) holder;
        mh.owner = this;
        mh.boundMediaIndex = e.mediaIndex;
        Models.MediaItem item = e.media;
        mh.itemView.setTag(item.id);
        mh.itemView.setTag(R.id.mediaFilename, e.mediaIndex);
        boolean original=originalMediaId>0&&item.id==originalMediaId;
        mh.originalBadge.setVisibility(original?View.VISIBLE:View.GONE);
        mh.itemView.setContentDescription(original?mh.originalBadge.getText()+" · "+item.name:item.name);
        ThumbnailPress.reset(mh.image);
        mh.image.setAlpha(1f);
        bindDisplayChrome(mh, e, position);
        if (item.offline) {
            if (mh.image instanceof MediaAdapter.FadeImageView) {
                ((MediaAdapter.FadeImageView) mh.image).prepareForBind(false);
            }
            loader.cancel(mh.image);
            mh.image.setImageDrawable(new ColorDrawable(mh.itemView.getContext().getColor(R.color.media_offline)));
        } else {
            loader.load(item, mh.image, thumbnailBucket(position));
        }
        mh.bindSelection(selectionMode && selected.contains(item.id));
    }

    void prefetchGallery(int start, int end) {
        // Media indices skip prefixes and group headers. The position is a
        // lower bound; jump by the remaining media distance on each probe.
        int from = Math.max(0, start), limit = Math.min(end, from + 18);
        for (int pos = from; pos < entries.size();) {
            Entry entry = entries.get(pos);
            if (!entry.isMedia()) { pos++; continue; }
            if (entry.mediaIndex < from) { pos += from - entry.mediaIndex; continue; }
            if (entry.mediaIndex >= limit) return;
            loader.prefetch(entry.media, thumbnailBucket(pos));
            pos++;
        }
    }

    private int thumbnailBucket(int position) {
        if (masonry) return masonryBucket(entries.get(position).media, cellSide);
        int side = info != null ? info.side : gallery == null ? cellSide
                : Math.max(gallery.itemWidth(position), gallery.itemHeight(position));
        return MediaAdapter.thumbBucket(side);
    }

    private void recoverVideo(MediaHolder holder, Entry entry, int position) {
        Models.MediaItem item = entry.media;
        if (item != null && item.video && !item.offline
                && holder.itemView.getTag() instanceof Long id && id == item.id) {
            loader.recoverVideo(item, holder.image, thumbnailBucket(position));
        }
    }

    @Override
    public void onViewAttachedToWindow(@NonNull RecyclerView.ViewHolder holder) {
        super.onViewAttachedToWindow(holder);
        // A cached tile can return to the viewport without another full bind.
        if (!(holder instanceof MediaHolder mh) || mh.owner != this
                || !(mh.image.getDrawable() instanceof ColorDrawable)) return;
        int position = mh.getBindingAdapterPosition();
        if (position >= 0 && position < entries.size()) recoverVideo(mh, entries.get(position), position);
    }

    @Override
    public void onViewRecycled(@NonNull RecyclerView.ViewHolder holder) {
        if (holder instanceof MediaHolder) {
            MediaHolder mh = (MediaHolder) holder;
            loader.cancel(mh.image);
            mh.image.setImageDrawable(null);
            mh.owner = null;
            mh.boundMediaIndex = -1;
            mh.clearStackOutline();
            mh.hideStackBadge();
        } else if (holder instanceof HeaderHolder) {
            HeaderHolder hh = (HeaderHolder) holder;
            hh.groupKey = null;
            hh.header.setOnLongClickListener(null);
            hh.header.setLongClickable(false);
            hh.header.review(false,false,0,0,null,null,null);
        } else if (holder instanceof PrefixHolder) {
            PrefixHolder ph = (PrefixHolder) holder;
            ph.container.removeAllViews();
            ph.content = null;
        }
        super.onViewRecycled(holder);
    }

    private void bindDisplayChrome(MediaHolder mh, Entry entry, int position) {
        Models.MediaItem item=entry.media;
        int width = gallery == null ? cellSide : gallery.itemWidth(position);
        int targetHeight = gallery == null ? cellHeightFor(item, cellSide, layoutMode) : gallery.itemHeight(position);
        mh.badgeSide = gallery != null || masonry ? Math.min(width, targetHeight) : cellSide;
        ViewGroup.LayoutParams lp = mh.itemView.getLayoutParams();
        if (!(lp instanceof RecyclerView.LayoutParams)) {
            mh.itemView.setLayoutParams(new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, targetHeight));
        } else if (lp.height != targetHeight) {
            lp.height = targetHeight;
            mh.itemView.setLayoutParams(lp);
        }
        if (info != null) {
            mh.badgeSide = info.side;
            mh.image.setScaleType(ImageView.ScaleType.FIT_CENTER);
            bindBadges(mh, entry);
            return;
        }
        boolean naturalAspect = gallery != null || masonry || fitCenter || MediaRecyclerView.LAYOUT_WATERFALL.equals(layoutMode);
        ImageView.ScaleType targetScale = naturalAspect ? ImageView.ScaleType.FIT_CENTER : ImageView.ScaleType.CENTER_CROP;
        if (mh.image.getScaleType() != targetScale) mh.image.setScaleType(targetScale);
        int inset = 0;
        if (caption != null) {
            inset = caption.bind(mh.filename, item, targetHeight, width);
        } else if (legacyNames && (captionFields != 0 || showShortPaths)) {
            if (mh.filename.getTag(R.id.mediaFilename) != null) MediaCaption.clear(mh.filename, true);
            String text = showShortPaths ? MediaAdapter.shortPath(item) : item.name;
            if (showShortPaths && captionFields != 0 && text != null && text.contains("/")) {
                text = text.substring(0, text.lastIndexOf('/') + 1) + "\n" + item.name;
            }
            mh.filename.setText(text);
            mh.filename.setVisibility(View.VISIBLE);
        } else if (mh.filename.getVisibility() != View.GONE) {
            MediaCaption.clear(mh.filename, legacyNames);
        }
        // The image and touch target always fill the entire tile. Only the stars move.
        var stars = (FrameLayout.LayoutParams) mh.rating.getLayoutParams();
        if (stars.bottomMargin != inset) {
            stars.bottomMargin = inset;
            mh.rating.setLayoutParams(stars);
        }
        bindBadges(mh, entry);
    }

    private void bindBadges(MediaHolder holder, Entry entry) {
        Models.MediaItem item=entry.media;
        boolean stars = !legacyNames || (captionFields == 0 && !showShortPaths);
        if (info != null) {
            ((MediaInfoRow)holder.itemView).bind(item, info);
            ThumbnailDecorations.bind(holder.tile, item, info.side, false, true, MediaOverlay.VIDEO);
        } else {
            ThumbnailDecorations.bind(holder.tile, item, holder.badgeSide, stars, true, badgeMask);
        }
        boolean highlight = highlightMemberStacks && item.stackId > 0 && entry.expandedStackId == 0;
        long outlineId = entry.expandedStackId > 0 && showInlineStackOutline
                ? entry.expandedStackId : highlight ? item.stackId : 0;
        if (outlineId > 0) holder.showStackOutline(outlineId);
        else holder.clearStackOutline();

        boolean primary = item.stackPrimary;
        boolean member = highlight && !primary;
        boolean expandable = !primary && !member && onStackClick != null
                && (entry.expandedStackCover || (entry.expandedStackId == 0 && item.stackVisibleCount >= 2));
        if (!primary && !member && !expandable) {
            holder.hideStackBadge();
            return;
        }
        holder.stackTarget = expandable ? item : null;
        FrameLayout hit = holder.ensureStackBadge();
        hit.setVisibility(View.VISIBLE);
        String label = primary ? "★" : member ? "⧉" : entry.expandedStackCover ? "−" : "⧉ " + item.stackVisibleCount;
        int memberColor = member ? 0xff000000 | holder.boundStackOutlineColor : 0;
        ThumbnailDecorations.bindStackBadge(holder.stackBadge, holder.badgeSide, label, primary,
                entry.expandedStackCover, memberColor, info == null && (badgeMask & MediaOverlay.STACK) != 0);
        hit.setContentDescription(!expandable?null:entry.expandedStackCover?"收起版本组"
                :"展开 "+item.stackVisibleCount+" 个可见版本"+(onStackOpen!=null?"，长按打开组视图":""));
        hit.setClickable(expandable);
        hit.setLongClickable(expandable&&onStackOpen!=null);
        hit.setFocusable(expandable);
        hit.setImportantForAccessibility(expandable?View.IMPORTANT_FOR_ACCESSIBILITY_YES:View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    public static final class PrefixHolder extends RecyclerView.ViewHolder {
        public final FrameLayout container;
        View content;

        PrefixHolder(FrameLayout container) {
            super(container);
            this.container = container;
        }
    }

    public static final class HeaderHolder extends RecyclerView.ViewHolder {
        public final MediaGroupHeader header;
        public String groupKey;

        HeaderHolder(MediaGroupHeader view) {
            super(view);
            this.header = view;
        }
    }

    public static final class MediaHolder extends RecyclerView.ViewHolder {
        final FrameLayout tile;
        public final ImageView image;
        public final View overlay;
        public final TextView filename;
        final TextView originalBadge;
        final View rating;
        MediaRecyclerAdapter owner;
        int boundMediaIndex = -1;
        int badgeSide;

        FrameLayout stackBadgeHit;
        TextView stackBadge;
        Models.MediaItem stackTarget;
        android.graphics.drawable.GradientDrawable stackOutline;
        int boundStackOutlineColor;

        MediaHolder(View v) {
            super(v);
            tile = v instanceof MediaInfoRow row ? row.tile : (FrameLayout)v;
            image = v.findViewById(R.id.image);
            overlay = v.findViewById(R.id.selectionOverlay);
            filename = v.findViewById(R.id.mediaFilename);
            rating = v.findViewById(R.id.badgeRating);
            originalBadge = v.findViewById(R.id.imageSearchOriginalBadge);
        }

        void showStackOutline(long stackId) {
            int accent = STACK_PALETTE[(int) Math.floorMod(stackId, (long) STACK_PALETTE.length)];
            if (stackOutline == null) stackOutline = new android.graphics.drawable.GradientDrawable();
            if (boundStackOutlineColor != accent) {
                boundStackOutlineColor = accent;
                int width = Math.round(2.5f * itemView.getResources().getDisplayMetrics().density);
                stackOutline.setStroke(Math.max(1, width), 0xe6000000 | accent);
                stackOutline.setColor(0x1a000000 | accent);
            }
            if (itemView.getForeground() != stackOutline) itemView.setForeground(stackOutline);
        }

        void clearStackOutline() {
            if (stackOutline != null && itemView.getForeground() == stackOutline) itemView.setForeground(null);
        }

        void hideStackBadge() {
            stackTarget = null;
            if (stackBadgeHit == null || stackBadgeHit.getVisibility() == View.GONE) return;
            stackBadgeHit.setVisibility(View.GONE);
            stackBadgeHit.setContentDescription(null);
            stackBadgeHit.setClickable(false);
            stackBadgeHit.setLongClickable(false);
            stackBadgeHit.setFocusable(false);
        }

        FrameLayout ensureStackBadge() {
            if (stackBadgeHit != null) return stackBadgeHit;
            Context context = itemView.getContext();
            stackBadgeHit = new FrameLayout(context);
            int touchSide = Ui.dp(context, 36);
            stackBadgeHit.setMinimumWidth(touchSide);
            stackBadgeHit.setMinimumHeight(touchSide);
            tile.addView(stackBadgeHit, new FrameLayout.LayoutParams(-2, -2,
                    android.view.Gravity.TOP | android.view.Gravity.END));
            stackBadge = ThumbnailDecorations.stackBadge(stackBadgeHit);
            // Pooled holders move between galleries. Resolve the current owner and target at click time.
            stackBadgeHit.setOnClickListener(v -> {
                if (owner != null && owner.onStackClick != null && stackTarget != null)
                    owner.onStackClick.accept(stackTarget);
            });
            stackBadgeHit.setOnLongClickListener(v -> {
                if (owner == null || owner.onStackOpen == null || stackTarget == null) return false;
                owner.onStackOpen.accept(stackTarget.stackId);
                return true;
            });
            return stackBadgeHit;
        }

        void bindSelection(boolean selected) {
            overlay.setVisibility(selected ? View.VISIBLE : View.GONE);
            itemView.setSelected(selected);
            itemView.setActivated(selected);
        }
    }
}
