package tech.chazwarp923.refinedcreation.workbench;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import javax.annotation.Nullable;

import com.simibubi.create.content.logistics.BigItemStack;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import tech.chazwarp923.refinedcreation.ClientConfig.WorkbenchSort;

/**
 * The Logistics Workbench's stock list as the screen shows it: searched and sorted.
 * <p>
 * Each item's display name and ID are looked up once, when it first appears in the stock, rather than on every
 * comparison. The names of items without components are kept for later views until {@link #forgetNames}, which
 * makes naming a whole new stock list cheaper; variants with components are named each time, since looking them up
 * by their components would cost about as much. The list is only re-sorted when the stock or the sort changes. Typing in the search box then just
 * filters the sorted list, which keeps its order.
 * <p>
 * A stock delta says exactly which entries went, changed count or arrived, so the view applies it to its sorted list
 * directly: it drops what went, merges in what arrived, and moves an entry whose count changed only when sorting by
 * count. A whole new list is matched against the previous one instead, first by looking a few entries ahead (the
 * server lists the stock in the same order on every update) and then by item for what that misses, so known items
 * keep their names and their place in the sorted list.
 * <p>
 * Each order the list has been sorted in is kept until the stock next changes, so switching the sort back is free.
 */
public final class StockView {
    /** How far ahead in the previous update to look for an entry, past items that have since run out. */
    private static final int LOOKAHEAD = 8;
    private record Names(String name, String searchName, String id) {
    }

    /** Names of items as they come, without components, which would otherwise change their name. */
    private static final Map<Item, Names> PLAIN_NAMES = new IdentityHashMap<>();

    /**
     * Forgets the names kept for every view, as when the language or resource packs change.
     */
    public static void forgetNames() {
        synchronized (PLAIN_NAMES) {
            PLAIN_NAMES.clear();
        }
    }

    /**
     * An item in the view. Updates move it to its stack's new place in place, rather than replacing it, since an
     * update usually leaves thousands of entries as they were.
     */
    private static final class Entry {
        private BigItemStack stack;
        private final String name;
        private final String searchName;
        private final String id;
        /** Where the stack is in the stock list it came from. */
        private int index;

        Entry(BigItemStack stack, String name, String searchName, String id, int index) {
            this.stack = stack;
            this.name = name;
            this.searchName = searchName;
            this.id = id;
            this.index = index;
        }

        Entry at(BigItemStack stack, int index) {
            this.stack = stack;
            this.index = index;
            return this;
        }

        BigItemStack stack() {
            return stack;
        }

        String name() {
            return name;
        }

        String searchName() {
            return searchName;
        }

        String id() {
            return id;
        }

        int index() {
            return index;
        }
    }

    private List<BigItemStack> source = List.of();
    /** The entries of {@link #source}, by index in it. */
    private Entry[] bySource = new Entry[0];
    /** Where each entry of {@link #source} is in {@link #sorted}, by index in {@link #source}. */
    private int[] sortedPosition = new int[0];
    private List<Entry> sorted = List.of();
    private boolean hasSource;
    private WorkbenchSort sortedBy;
    private boolean sortedDescending;
    /**
     * The lists sorted in other orders for the current stock, by {@link #orderKey}. They share their entries with
     * {@link #sorted}, which is safe because entries only change with the stock, and that clears this.
     */
    private final Map<Integer, List<Entry>> otherOrders = new HashMap<>();

    /**
     * @param stock the stock as received from the server; a different list counts as a stock update
     * @return the entries of {@code stock} whose name contains {@code query}, in sort order
     */
    public List<BigItemStack> view(List<BigItemStack> stock, String query, WorkbenchSort sort, boolean descending) {
        return view(stock, null, null, query, sort, descending);
    }

    /**
     * @param stock the stock as received from the server; a different list counts as a stock update
     * @param delta the delta that turned {@code base} into {@code stock}, or {@code null} if it's a whole list
     * @param base  the list {@code delta} was applied to
     * @return the entries of {@code stock} whose name contains {@code query}, in sort order
     */
    public List<BigItemStack> view(List<BigItemStack> stock, @Nullable StockDelta delta,
                                   @Nullable List<BigItemStack> base, String query, WorkbenchSort sort,
                                   boolean descending) {
        boolean newStock = !hasSource || stock != source;
        boolean resort = sort != sortedBy || descending != sortedDescending;
        if (newStock) {
            // A delta applies to the sorted list as it is, so only when that list is of its base, in this order.
            if (delta == null || !hasSource || base != source || resort || !applyDelta(stock, delta)) {
                sorted = entriesFor(stock);
                resort = true;
            }
            hasSource = true;
            source = stock;
            otherOrders.clear();
        }
        if (resort) {
            List<Entry> kept = otherOrders.remove(orderKey(sort, descending));
            if (!newStock) {
                otherOrders.put(orderKey(sortedBy, sortedDescending), sorted);
            }
            if (kept != null) {
                sorted = kept;
            } else {
                // A copy, so the order it was in can be kept.
                sorted = newStock ? sorted : new ArrayList<>(sorted);
                sorted.sort(comparator(sort, descending));
            }
            sortedBy = sort;
            sortedDescending = descending;
            index();
        }

        String needle = query.toLowerCase(Locale.ROOT).strip();
        List<BigItemStack> result = new ArrayList<>(needle.isEmpty() ? sorted.size() : 64);
        for (Entry entry : sorted) {
            if (needle.isEmpty() || entry.searchName().contains(needle)) {
                result.add(entry.stack());
            }
        }
        return result;
    }

    private static int orderKey(WorkbenchSort sort, boolean descending) {
        return sort.ordinal() * 2 + (descending ? 1 : 0);
    }

    /**
     * Rebuilds {@link #bySource} and {@link #sortedPosition} from {@link #sorted}.
     */
    private void index() {
        bySource = new Entry[sorted.size()];
        sortedPosition = new int[sorted.size()];
        for (int i = 0; i < sorted.size(); i++) {
            Entry entry = sorted.get(i);
            bySource[entry.index()] = entry;
            sortedPosition[entry.index()] = i;
        }
    }

    /**
     * Updates {@link #sorted} for {@code delta}, keeping it in the current sort order.
     *
     * @param stock {@link #source} with {@code delta} applied, as {@link StockDelta#apply} returns it
     * @return {@code false}, changing nothing, if {@code stock} isn't what {@code delta} makes of {@link #source}
     */
    private boolean applyDelta(List<BigItemStack> stock, StockDelta delta) {
        int size = source.size();
        int kept = size - delta.removed().length;
        if (kept < 0 || stock.size() != kept + delta.added().size()) {
            return false;
        }
        boolean[] gone = new boolean[size];
        for (int index : delta.removed()) {
            if (index < 0 || index >= size) {
                return false;
            }
            gone[index] = true;
        }
        boolean[] changed = new boolean[size];
        for (int index : delta.changedIdx()) {
            if (index < 0 || index >= size) {
                return false;
            }
            changed[index] = true;
        }
        // Survivors keep their order in the list, closing up over the entries that went.
        int[] newIndex = new int[size];
        int next = 0;
        for (int i = 0; i < size; i++) {
            newIndex[i] = gone[i] ? -1 : next++;
        }
        // StockDelta.apply keeps every unchanged entry's object, and a recounted one's item stack. Check the
        // recounted ones before changing anything: a list this delta wasn't applied to fails here.
        for (int index : delta.changedIdx()) {
            if (gone[index] || stock.get(newIndex[index]).stack != source.get(index).stack) {
                return false;
            }
        }

        // A count change only moves an entry when sorting by count; the rest of the list stays in order.
        boolean countsOrder = sortedBy == WorkbenchSort.QUANTITY;
        List<Entry> stay = new ArrayList<>(stock.size());
        List<Entry> placing = new ArrayList<>();
        boolean renumber = delta.removed().length > 0;
        for (Entry entry : sorted) {
            int i = entry.index;
            if (gone[i]) {
                continue;
            }
            if (renumber) {
                entry.index = newIndex[i];
            }
            if (changed[i]) {
                entry.stack = stock.get(entry.index);
                if (countsOrder) {
                    placing.add(entry);
                    continue;
                }
            }
            stay.add(entry);
        }
        for (int i = kept; i < stock.size(); i++) {
            placing.add(newEntry(stock.get(i), i));
        }

        Comparator<Entry> order = comparator(sortedBy, sortedDescending);
        placing.sort(order);
        // Usually a few entries go into thousands: find each one's place by binary search rather than comparing
        // along the whole list, unless so many move that one merge along it is cheaper. The order is total, so no
        // two entries compare equal.
        List<Entry> merged = new ArrayList<>(stock.size());
        if ((long) placing.size() * (32 - Integer.numberOfLeadingZeros(stay.size() + 1)) < stay.size()) {
            int from = 0;
            for (Entry entry : placing) {
                int low = from;
                int high = stay.size();
                while (low < high) {
                    int mid = (low + high) >>> 1;
                    if (order.compare(stay.get(mid), entry) < 0) {
                        low = mid + 1;
                    } else {
                        high = mid;
                    }
                }
                merged.addAll(stay.subList(from, low));
                merged.add(entry);
                from = low;
            }
            merged.addAll(stay.subList(from, stay.size()));
        } else {
            int a = 0;
            int b = 0;
            while (a < stay.size() && b < placing.size()) {
                merged.add(order.compare(placing.get(b), stay.get(a)) < 0 ? placing.get(b++) : stay.get(a++));
            }
            merged.addAll(stay.subList(a, stay.size()));
            merged.addAll(placing.subList(b, placing.size()));
        }
        sorted = merged;
        index();
        return true;
    }

    /**
     * @return an entry per stack: those matched to the previous update first, in their previous sorted order, then
     * the new ones
     */
    private List<Entry> entriesFor(List<BigItemStack> stock) {
        Entry[] placed = new Entry[sorted.size()];
        boolean[] matched = new boolean[source.size()];
        List<Integer> unmatched = new ArrayList<>();
        int next = 0;
        // In a list that came in another order the look ahead keeps missing, each miss comparing components, so
        // once it has missed far more than it matched the rest is left to the match by item.
        int misses = 0;
        int hits = 0;
        for (int i = 0; i < stock.size(); i++) {
            BigItemStack stack = stock.get(i);
            int match = -1;
            // Every 64th entry still looks, so a list that falls back into step is noticed.
            int reach = misses > 64 && misses > hits * 4 && i % 64 != 0 ? 0 : LOOKAHEAD;
            for (int j = next; j < Math.min(source.size(), next + reach); j++) {
                ItemStack previous = source.get(j).stack;
                // Count updates keep the stack objects, so most entries match without comparing components.
                if (stack.stack == previous || ItemStack.isSameItemSameComponents(stack.stack, previous)) {
                    match = j;
                    break;
                }
            }
            if (match >= 0) {
                hits++;
                next = match + 1;
                matched[match] = true;
                placed[sortedPosition[match]] = bySource[match].at(stack, i);
            } else {
                misses++;
                unmatched.add(i);
            }
        }

        List<Entry> added = new ArrayList<>();
        if (!unmatched.isEmpty()) {
            // The list came in another order, as after reopening the screen: match the rest by item.
            Map<StockDelta.Key, Integer> previous = new HashMap<>();
            for (int j = 0; j < source.size(); j++) {
                if (!matched[j]) {
                    previous.put(new StockDelta.Key(source.get(j).stack), j);
                }
            }
            for (int i : unmatched) {
                BigItemStack stack = stock.get(i);
                Integer match = previous.isEmpty() ? null : previous.remove(new StockDelta.Key(stack.stack));
                if (match != null) {
                    placed[sortedPosition[match]] = bySource[match].at(stack, i);
                } else {
                    added.add(newEntry(stack, i));
                }
            }
        }

        List<Entry> entries = new ArrayList<>(stock.size());
        for (Entry entry : placed) {
            if (entry != null) {
                entries.add(entry);
            }
        }
        entries.addAll(added);
        return entries;
    }

    private static Entry newEntry(BigItemStack stack, int index) {
        Names names = namesOf(stack.stack);
        return new Entry(stack, names.name(), names.searchName(), names.id(), index);
    }

    private static Names namesOf(ItemStack stack) {
        if (!stack.isComponentsPatchEmpty()) {
            return lookUpNames(stack);
        }
        synchronized (PLAIN_NAMES) {
            return PLAIN_NAMES.computeIfAbsent(stack.getItem(), item -> lookUpNames(stack));
        }
    }

    private static Names lookUpNames(ItemStack stack) {
        String name = stack.getHoverName().getString();
        return new Names(name, name.toLowerCase(Locale.ROOT),
                BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
    }

    /**
     * The order for the stock list, as in a Refined Storage grid. Ties fall back to the name and then the item
     * ID, so the order is stable from one sync to the next. Names compare by their lowercase form, computed once
     * per item, which orders the same as a case-insensitive comparison but costs far less per comparison.
     */
    private static Comparator<Entry> comparator(WorkbenchSort sort, boolean descending) {
        Comparator<Entry> primary = switch (sort) {
            case QUANTITY -> (a, b) -> Integer.compare(a.stack().count, b.stack().count);
            case NAME -> StockView::compareNames;
            case ID -> (a, b) -> a.id().compareTo(b.id());
        };
        Comparator<Entry> ordered = descending ? primary.reversed() : primary;
        return (a, b) -> {
            int result = ordered.compare(a, b);
            if (result == 0) {
                result = compareNames(a, b);
            }
            if (result == 0) {
                result = a.id().compareTo(b.id());
            }
            // Variants of one item can share a name (enchanted books, potions): fall back to their place in the
            // stock list, which a delta never reorders, so the order is total and the same however it was reached.
            return result != 0 ? result : Integer.compare(a.index(), b.index());
        };
    }

    private static int compareNames(Entry a, Entry b) {
        int result = a.searchName().compareTo(b.searchName());
        return result != 0 ? result : a.name().compareTo(b.name());
    }
}
