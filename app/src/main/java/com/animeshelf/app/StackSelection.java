package com.animeshelf.app;

import java.util.AbstractSet;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

final class StackSelection extends AbstractSet<Long> {
    record Card(long stack, int count) {}
    private final LinkedHashSet<Long> ids = new LinkedHashSet<>();
    private final Map<Long, Card> selectedStacks = new LinkedHashMap<>();
    private Map<Long, Card> visibleStacks = Map.of();
    private java.util.Set<Long> expanded = java.util.Set.of();
    private int extra;
    private Map<Long, Long> inlineRanks;

    void rememberInlineRank(long id, long rank) {
        if (inlineRanks == null) inlineRanks = new java.util.HashMap<>();
        inlineRanks.put(id, rank);
    }

    boolean hasInlineRanks() { return inlineRanks != null && !inlineRanks.isEmpty(); }
    Long inlineRank(long id) { return inlineRanks == null ? null : inlineRanks.get(id); }
    void resetInlineRanks() { inlineRanks = null; }

    int stacks() { return selectedStacks.size(); }
    int expandedSize() { return size() + extra; }
    @Override public int size() { return ids.size(); }
    @Override public boolean contains(Object id) { return ids.contains(id); }

    void use(Map<Long, Card> badges) {
        if (visibleStacks != badges) resetInlineRanks();
        visibleStacks = badges;
        selectedStacks.clear();
        extra = 0;
        for (long id : ids) track(id);
    }

    void setExpandedStacks(java.util.Set<Long> stacks) {
        if (expanded.equals(stacks)) return;
        expanded = java.util.Set.copyOf(stacks);
        use(visibleStacks);
    }

    private void track(long id) {
        Card card = visibleStacks.get(id);
        if (card != null && !expanded.contains(card.stack)) {
            selectedStacks.put(id, card);
            extra += card.count - 1;
        }
    }

    private void untrack(Object id) {
        if (inlineRanks != null) inlineRanks.remove(id);
        Card card = selectedStacks.remove(id);
        if (card != null) extra -= card.count - 1;
    }

    @Override public boolean add(Long id) {
        if (!ids.add(id)) return false;
        track(id);
        return true;
    }

    @Override public boolean remove(Object id) {
        if (!ids.remove(id)) return false;
        untrack(id);
        return true;
    }

    @Override public void clear() {
        resetInlineRanks();
        ids.clear();
        selectedStacks.clear();
        extra = 0;
    }

    @Override public Iterator<Long> iterator() {
        Iterator<Long> source = ids.iterator();
        return new Iterator<>() {
            private Long current;
            @Override public boolean hasNext() { return source.hasNext(); }
            @Override public Long next() { return current = source.next(); }
            @Override public void remove() { source.remove(); untrack(current); }
        };
    }

    List<Long> snapshot(List<Long> ordered) {
        return selectedStacks.isEmpty() ? ordered : new Targets(ordered, selectedStacks, expandedSize());
    }

    static final class Targets extends ArrayList<Long> {
        final List<Long> stacks;
        final int expandedSize;
        final Map<Long, Card> representatives;
        Targets(List<Long> ids, Map<Long,Card> cards, int expandedSize) {
            this(ids,cards.values(),expandedSize,Map.copyOf(cards));
        }
        Targets(List<Long> ids, Collection<Card> cards, int expandedSize) {
            this(ids,cards,expandedSize,Map.of());
        }
        private Targets(List<Long> ids, Collection<Card> cards, int expandedSize, Map<Long,Card> representatives) {
            super(ids);
            this.representatives=representatives;
            LinkedHashSet<Long> stacks = new LinkedHashSet<>();
            for (Card card : cards) stacks.add(card.stack);
            this.stacks = List.copyOf(stacks);
            this.expandedSize = expandedSize;
        }
    }
}
