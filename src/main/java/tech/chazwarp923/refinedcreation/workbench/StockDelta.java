package tech.chazwarp923.refinedcreation.workbench;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import javax.annotation.Nullable;

import com.simibubi.create.content.logistics.BigItemStack;
import com.simibubi.create.content.logistics.packager.InventorySummary;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.world.item.ItemStack;
import tech.chazwarp923.refinedcreation.workbench.LogisticsWorkbenchMenu.StockSnapshot;

/**
 * How the network's stock differs from the list a workbench's client holds: which of its entries were removed,
 * which changed count, and which items are new. Survivors keep their place in the client's list and new entries
 * go at the end, so the client's order drifts from the network's; its screen sorts the list anyway.
 *
 * @param sequence      the sequence number of the client list this applies to
 * @param removed       indices into that list, ascending
 * @param changedIdx    indices into that list whose count changed, ascending
 * @param changedCounts their new counts
 * @param added         new entries, appended in this order
 */
public record StockDelta(int sequence, int[] removed, int[] changedIdx, int[] changedCounts,
                         List<BigItemStack> added) {
    /** How far ahead the merge walk looks to realign the two lists after an item type came or went. */
    static final int LOOKAHEAD = 8;
    /** How far it looks when that fails, as when a run of neighbouring item types ran out together. */
    static final int WIDE_LOOKAHEAD = 256;
    /** How many times one sync may look that far. */
    static final int WIDE_SEARCHES = 16;

    public static final StreamCodec<RegistryFriendlyByteBuf, StockDelta> STREAM_CODEC = StreamCodec.of(
            (buf, delta) -> {
                buf.writeVarInt(delta.sequence());
                buf.writeVarInt(delta.removed().length);
                int last = 0;
                for (int index : delta.removed()) {
                    buf.writeVarInt(index - last);
                    last = index;
                }
                buf.writeVarInt(delta.changedIdx().length);
                last = 0;
                for (int i = 0; i < delta.changedIdx().length; i++) {
                    buf.writeVarInt(delta.changedIdx()[i] - last);
                    last = delta.changedIdx()[i];
                    buf.writeVarInt(delta.changedCounts()[i]);
                }
                BigItemStack.STREAM_CODEC.apply(ByteBufCodecs.list()).encode(buf, delta.added());
            },
            buf -> {
                int sequence = buf.readVarInt();
                int[] removed = new int[buf.readVarInt()];
                int last = 0;
                for (int i = 0; i < removed.length; i++) {
                    last += buf.readVarInt();
                    removed[i] = last;
                }
                int changes = buf.readVarInt();
                int[] changedIdx = new int[changes];
                int[] changedCounts = new int[changes];
                last = 0;
                for (int i = 0; i < changes; i++) {
                    last += buf.readVarInt();
                    changedIdx[i] = last;
                    changedCounts[i] = buf.readVarInt();
                }
                List<BigItemStack> added = BigItemStack.STREAM_CODEC.apply(ByteBufCodecs.list()).decode(buf);
                return new StockDelta(sequence, removed, changedIdx, changedCounts, added);
            });

    /**
     * @return whether applying this would change nothing
     */
    public boolean isEmpty() {
        return removed.length == 0 && changedIdx.length == 0 && added.isEmpty();
    }

    /**
     * @param delta what to send, with sequence 0 until {@link #withSequence} sets it
     * @param stock what the client will hold after applying it
     */
    public record Result(StockDelta delta, StockSnapshot stock) {
    }

    public StockDelta withSequence(int sequence) {
        return new StockDelta(sequence, removed, changedIdx, changedCounts, added);
    }

    /**
     * Matches stacks by item and components.
     */
    public record Key(ItemStack stack) {
        @Override
        public boolean equals(Object other) {
            return other instanceof Key key && ItemStack.isSameItemSameComponents(stack, key.stack);
        }

        @Override
        public int hashCode() {
            return ItemStack.hashItemAndComponents(stack);
        }
    }

    /**
     * Works out how {@code current} differs from what the client was last sent. Entries are matched by walking
     * both lists together: an item type coming or going shifts the rest of the list by one, so a short look
     * ahead in either list realigns them without hashing. Only entries the walk can't pair (moved further, or
     * genuinely new or gone) are matched by item and components.
     */
    public static Result compute(InventorySummary current, StockSnapshot previous) {
        List<BigItemStack> entries = current.getStacks();
        List<BigItemStack> sent = previous.stacks();
        List<ItemStack> sources = previous.sources();
        int n = sent.size();
        int m = entries.size();
        // The current entry each sent entry was matched to, or null if it's gone.
        BigItemStack[] match = new BigItemStack[n];
        List<Integer> loosePrevious = new ArrayList<>();
        List<BigItemStack> looseCurrent = new ArrayList<>();
        int i = 0;
        int j = 0;
        int wideSearches = 0;
        while (i < n && j < m) {
            if (same(sent, sources, i, entries.get(j))) {
                match[i++] = entries.get(j++);
                continue;
            }
            int skip = 0;
            // The nearest realignment wins. Looking further than LOOKAHEAD is allowed only a few times, since a
            // list that was reordered throughout is better left to the hashed match.
            int reach = wideSearches < WIDE_SEARCHES ? WIDE_LOOKAHEAD : LOOKAHEAD;
            for (int k = 1; k <= reach && skip == 0; k++) {
                if (j + k < m && same(sent, sources, i, entries.get(j + k))) {
                    // Current entries j .. j+k-1 are new here.
                    for (int t = 0; t < k; t++) {
                        looseCurrent.add(entries.get(j + t));
                    }
                    j += k;
                    skip = k;
                } else if (i + k < n && same(sent, sources, i + k, entries.get(j))) {
                    // Sent entries i .. i+k-1 are gone from here.
                    for (int t = 0; t < k; t++) {
                        loosePrevious.add(i + t);
                    }
                    i += k;
                    skip = k;
                }
            }
            if (skip == 0 || skip > LOOKAHEAD) {
                wideSearches++;
            }
            if (skip == 0) {
                loosePrevious.add(i++);
                looseCurrent.add(entries.get(j++));
            }
        }
        while (i < n) {
            loosePrevious.add(i++);
        }
        while (j < m) {
            looseCurrent.add(entries.get(j++));
        }

        List<BigItemStack> addedSources = new ArrayList<>();
        if (!loosePrevious.isEmpty() && !looseCurrent.isEmpty()) {
            Map<Key, Integer> index = new HashMap<>();
            for (int at : loosePrevious) {
                index.put(new Key(sent.get(at).stack), at);
            }
            for (BigItemStack entry : looseCurrent) {
                Integer at = index.get(new Key(entry.stack));
                if (at == null) {
                    addedSources.add(entry);
                } else {
                    match[at] = entry;
                }
            }
        } else {
            addedSources.addAll(looseCurrent);
        }
        return finish(sent, match, addedSources);
    }

    private static boolean same(List<BigItemStack> sent, List<ItemStack> sources, int i, BigItemStack entry) {
        // The network usually hands back the same stack objects from one sync to the next.
        return entry.stack == sources.get(i) || ItemStack.isSameItemSameComponents(sent.get(i).stack, entry.stack);
    }

    private static Result finish(List<BigItemStack> sent, BigItemStack[] match, List<BigItemStack> addedSources) {
        int[] removed = new int[16];
        int removedCount = 0;
        int[] changedIdx = new int[16];
        int[] changedCounts = new int[16];
        int changes = 0;
        List<BigItemStack> stock = new ArrayList<>(sent.size() + addedSources.size());
        List<ItemStack> sources = new ArrayList<>(sent.size() + addedSources.size());
        for (int i = 0; i < sent.size(); i++) {
            BigItemStack entry = sent.get(i);
            BigItemStack now = match[i];
            if (now == null) {
                if (removedCount == removed.length) {
                    removed = Arrays.copyOf(removed, removedCount * 2);
                }
                removed[removedCount++] = i;
                continue;
            }
            if (now.count == entry.count) {
                stock.add(entry);
            } else {
                if (changes == changedIdx.length) {
                    changedIdx = Arrays.copyOf(changedIdx, changes * 2);
                    changedCounts = Arrays.copyOf(changedCounts, changes * 2);
                }
                changedIdx[changes] = i;
                changedCounts[changes++] = now.count;
                stock.add(new BigItemStack(entry.stack, now.count));
            }
            sources.add(now.stack);
        }
        // Copied, because Create can change a cached summary after returning it.
        List<BigItemStack> added = new ArrayList<>(addedSources.size());
        for (BigItemStack entry : addedSources) {
            BigItemStack copy = new BigItemStack(entry.stack.copyWithCount(1), entry.count);
            added.add(copy);
            stock.add(copy);
            sources.add(entry.stack);
        }
        StockDelta delta = new StockDelta(0, Arrays.copyOf(removed, removedCount), Arrays.copyOf(changedIdx, changes),
                Arrays.copyOf(changedCounts, changes), added);
        return new Result(delta, new StockSnapshot(stock, sources));
    }

    /**
     * The client side: applies this to the stock list it holds.
     *
     * @return the new list, sharing the unchanged entries of {@code stock}, or {@code null} if this doesn't fit it
     */
    @Nullable
    public List<BigItemStack> apply(List<BigItemStack> stock) {
        if (!fits(removed, stock.size()) || !fits(changedIdx, stock.size())
                || changedCounts.length != changedIdx.length) {
            return null;
        }
        List<BigItemStack> updated = new ArrayList<>(stock.size() - removed.length + added.size());
        int nextRemoved = 0;
        int nextChanged = 0;
        for (int i = 0; i < stock.size(); i++) {
            boolean changed = nextChanged < changedIdx.length && changedIdx[nextChanged] == i;
            if (nextRemoved < removed.length && removed[nextRemoved] == i) {
                if (changed) {
                    // An entry can't both go and change count.
                    return null;
                }
                nextRemoved++;
                continue;
            }
            BigItemStack entry = stock.get(i);
            if (changed) {
                updated.add(new BigItemStack(entry.stack, changedCounts[nextChanged++]));
            } else {
                updated.add(entry);
            }
        }
        updated.addAll(added);
        return updated;
    }

    /**
     * @return whether {@code indices} are strictly ascending and within a list of {@code size}
     */
    private static boolean fits(int[] indices, int size) {
        int last = -1;
        for (int index : indices) {
            if (index <= last || index >= size) {
                return false;
            }
            last = index;
        }
        return true;
    }
}
