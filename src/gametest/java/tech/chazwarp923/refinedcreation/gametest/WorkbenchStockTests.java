package tech.chazwarp923.refinedcreation.gametest;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Random;

import com.simibubi.create.content.logistics.BigItemStack;
import com.simibubi.create.content.logistics.packager.InventorySummary;

import io.netty.buffer.Unpooled;

import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import tech.chazwarp923.refinedcreation.ClientConfig.WorkbenchSort;
import tech.chazwarp923.refinedcreation.RefinedCreation;
import tech.chazwarp923.refinedcreation.workbench.LogisticsWorkbenchMenu;
import tech.chazwarp923.refinedcreation.workbench.StockView;
import tech.chazwarp923.refinedcreation.workbench.StockDelta;
import tech.chazwarp923.refinedcreation.workbench.WorkbenchPackets.StockDeltaPayload;

/**
 * The workbench's stock list: searching and sorting a large stock, and syncing only how the stock changed.
 */
@GameTestHolder(RefinedCreation.MODID)
@PrefixGameTestTemplate(false)
public class WorkbenchStockTests {
    /**
     * Searches and sorts a stock of every item in the game, as the screen does while someone types, and logs how
     * long each step took.
     */
    @GameTest(template = "empty_6x3x3")
    public static void stockViewSearchesAndSortsLargeStock(GameTestHelper helper) {
        List<BigItemStack> stock = everyItem();
        StockView view = new StockView();

        long start = System.nanoTime();
        List<BigItemStack> all = view.view(stock, "", WorkbenchSort.NAME, false);
        long firstMicros = (System.nanoTime() - start) / 1000;
        helper.assertTrue(all.size() == stock.size(), "An empty search should show everything");
        for (int i = 1; i < all.size(); i++) {
            helper.assertTrue(String.CASE_INSENSITIVE_ORDER.compare(name(all.get(i - 1)), name(all.get(i))) <= 0,
                    "Not sorted by name at " + i);
        }

        long typingStart = System.nanoTime();
        for (String query : new String[] {"i", "ir", "iro", "iron"}) {
            for (BigItemStack entry : view.view(stock, query, WorkbenchSort.NAME, false)) {
                helper.assertTrue(name(entry).toLowerCase(Locale.ROOT).contains(query),
                        name(entry) + " does not match '" + query + "'");
            }
        }
        long typingMicros = (System.nanoTime() - typingStart) / 1000;

        List<BigItemStack> byCount = view.view(stock, "", WorkbenchSort.QUANTITY, true);
        for (int i = 1; i < byCount.size(); i++) {
            helper.assertTrue(byCount.get(i - 1).count >= byCount.get(i).count, "Not sorted by count at " + i);
        }

        // A stock sync delivers a new list, so the names are looked up again.
        start = System.nanoTime();
        view.view(new ArrayList<>(stock), "", WorkbenchSort.NAME, false);
        long resyncMicros = (System.nanoTime() - start) / 1000;

        RefinedCreation.LOGGER.info("Stock view of {} items: first {} us, typing 4 characters {} us, "
                + "stock update {} us", stock.size(), firstMicros, typingMicros, resyncMicros);
        helper.succeed();
    }

    /**
     * The view reuses the previous update's names and order, so after every kind of update it must show exactly
     * what a fresh view of the same stock shows: counts that change the order, items that run out or arrive, and
     * a change of sort.
     */
    @GameTest(template = "empty_6x3x3")
    public static void stockViewUpdatesMatchFreshView(GameTestHelper helper) {
        StockView view = new StockView();
        List<BigItemStack> stock = everyItem();
        assertSameView(helper, view, stock, WorkbenchSort.QUANTITY, true, "first stock");

        // Counts shift, a few items run out, some new named variants arrive, all as new stack objects.
        List<BigItemStack> update = new ArrayList<>();
        for (int i = 0; i < stock.size(); i++) {
            if (i % 50 != 7) {
                BigItemStack entry = stock.get(i);
                update.add(new BigItemStack(entry.stack.copy(), (entry.count * 7 + i) % 6000 + 1));
            }
        }
        for (int i = 0; i < 40; i++) {
            ItemStack named = new ItemStack(Items.PAPER);
            named.set(DataComponents.CUSTOM_NAME, Component.literal("Note " + i));
            update.add(i * 31 % update.size(), new BigItemStack(named, 1 + i));
        }
        assertSameView(helper, view, update, WorkbenchSort.QUANTITY, true, "updated stock");
        assertSameView(helper, view, update, WorkbenchSort.NAME, false, "updated stock by name");
        assertSameView(helper, view, new ArrayList<>(stock), WorkbenchSort.ID, false, "original stock by ID");
        // The whole list again in another order, as after reopening the screen: matched by item, not position.
        List<BigItemStack> shuffled = copyOf(stock);
        Collections.shuffle(shuffled, new Random(7));
        assertSameView(helper, view, shuffled, WorkbenchSort.ID, false, "the stock in another order");
        helper.succeed();
    }

    /**
     * Applied to the sorted list directly, each kind of delta must give exactly what a fresh view of the updated
     * stock shows, in every sort and direction.
     */
    @GameTest(template = "empty_6x3x3")
    public static void stockViewAppliesDeltas(GameTestHelper helper) {
        for (WorkbenchSort sort : WorkbenchSort.values()) {
            for (boolean descending : new boolean[] {false, true}) {
                String order = sort + (descending ? " descending" : "");
                StockView view = new StockView();
                List<BigItemStack> stock = everyItem();
                // Variants that tie in every sort: same item, name and count, different components.
                for (int k = 0; k < 40; k++) {
                    ItemStack variant = new ItemStack(Items.PAPER);
                    variant.set(DataComponents.REPAIR_COST, k + 1);
                    stock.add(k * 97 % stock.size(), new BigItemStack(variant, 2500));
                }
                view.view(stock, "", sort, descending);

                int[] recounted = indices(stock.size(), 13, 0);
                int[] counts = new int[recounted.length];
                for (int k = 0; k < counts.length; k++) {
                    counts[k] = (k * 7919) % 6000 + 1;
                }
                stock = assertViewDelta(helper, view, stock, new StockDelta(0, new int[0], recounted, counts,
                        List.of()), sort, descending, order + ": counts changed");

                stock = assertViewDelta(helper, view, stock, new StockDelta(0, indices(stock.size(), 40, 3),
                        new int[0], new int[0], List.of()), sort, descending, order + ": items ran out");

                List<BigItemStack> arrived = new ArrayList<>();
                for (int k = 0; k < 25; k++) {
                    arrived.add(new BigItemStack(note("Arrival " + k), (k * 397) % 5000 + 1));
                }
                stock = assertViewDelta(helper, view, stock, new StockDelta(0, new int[0], new int[0], new int[0],
                        arrived), sort, descending, order + ": items arrived");

                int[] mixedCounts = indices(stock.size(), 17, 5);
                int[] mixedValues = new int[mixedCounts.length];
                Arrays.fill(mixedValues, 2500);
                List<BigItemStack> more = List.of(new BigItemStack(note("Late arrival"), 2500),
                        new BigItemStack(new ItemStack(Items.DIAMOND), 2500));
                stock = assertViewDelta(helper, view, stock, new StockDelta(0, indices(stock.size(), 17, 9),
                        mixedCounts, mixedValues, more), sort, descending, order + ": a mixed delta");

                // A delta for another list is ignored, and the view falls back to matching the whole list.
                StockDelta stray = new StockDelta(0, new int[] {0}, new int[0], new int[0], List.of());
                List<BigItemStack> other = stray.apply(stock);
                List<BigItemStack> shown = view.view(other, stray, List.of(), "", sort, descending);
                assertSameEntries(helper, shown, new StockView().view(other, "", sort, descending),
                        order + ": a delta for another list");
            }
        }
        helper.succeed();
    }

    /**
     * Switching back to a sort the list was already in reuses that order, until the stock changes: then every
     * sort must show the new stock.
     */
    @GameTest(template = "empty_6x3x3")
    public static void stockViewKeepsSortOrdersUntilTheStockChanges(GameTestHelper helper) {
        StockView view = new StockView();
        List<BigItemStack> stock = everyItem();
        assertSameView(helper, view, stock, WorkbenchSort.NAME, false, "by name");
        assertSameView(helper, view, stock, WorkbenchSort.QUANTITY, true, "by count");
        assertSameView(helper, view, stock, WorkbenchSort.ID, false, "by ID");
        assertSameView(helper, view, stock, WorkbenchSort.NAME, false, "back to name");
        assertSameView(helper, view, stock, WorkbenchSort.QUANTITY, true, "back to count");
        assertSameEntries(helper, view.view(stock, "iron", WorkbenchSort.NAME, false),
                new StockView().view(stock, "iron", WorkbenchSort.NAME, false), "back to name, searching");

        // Counts change while sorted by name: the kept count order is out of date.
        int[] recounted = indices(stock.size(), 3, 1);
        int[] counts = new int[recounted.length];
        for (int k = 0; k < counts.length; k++) {
            counts[k] = (k * 4973) % 9000 + 1;
        }
        stock = assertViewDelta(helper, view, stock, new StockDelta(0, new int[0], recounted, counts, List.of()),
                WorkbenchSort.NAME, false, "counts changed");
        assertSameView(helper, view, stock, WorkbenchSort.QUANTITY, true, "by count after the change");
        assertSameView(helper, view, stock, WorkbenchSort.ID, false, "by ID after the change");

        // A whole new list in another order, then back to a sort used before it.
        List<BigItemStack> shuffled = copyOf(stock);
        Collections.shuffle(shuffled, new Random(11));
        assertSameView(helper, view, shuffled, WorkbenchSort.ID, false, "a new list by ID");
        assertSameView(helper, view, shuffled, WorkbenchSort.QUANTITY, true, "a new list by count");
        helper.succeed();
    }

    /**
     * Names are kept across views, per item and per variant: variants of one item keep their own names, whichever
     * view named them first.
     */
    @GameTest(template = "empty_6x3x3")
    public static void stockViewKeepsEachVariantsName(GameTestHelper helper) {
        StockView.forgetNames();
        List<BigItemStack> stock = List.of(new BigItemStack(new ItemStack(Items.PAPER), 5),
                new BigItemStack(note("Note A"), 1), new BigItemStack(note("Note B"), 2));
        for (int round = 0; round < 2; round++) {
            StockView view = new StockView();
            helper.assertTrue(view.view(stock, "paper", WorkbenchSort.NAME, false).equals(List.of(stock.get(0))),
                    "Round " + round + ": searching for paper should find the plain paper only");
            helper.assertTrue(view.view(stock, "note a", WorkbenchSort.NAME, false).equals(List.of(stock.get(1))),
                    "Round " + round + ": searching for Note A should find it only");
            helper.assertTrue(view.view(stock, "note", WorkbenchSort.NAME, false)
                    .equals(List.of(stock.get(1), stock.get(2))), "Round " + round + ": both notes, in name order");
        }
        // The same variant as a different stack object is the same name.
        List<BigItemStack> again = List.of(new BigItemStack(note("Note B"), 9));
        helper.assertTrue(new StockView().view(again, "note b", WorkbenchSort.NAME, false).equals(again),
                "A copy of Note B should be found by its name");
        helper.succeed();
    }

    /**
     * @return every {@code step}th index from {@code first} in a list of {@code size}
     */
    private static int[] indices(int size, int step, int first) {
        List<Integer> picked = new ArrayList<>();
        for (int i = first; i < size; i += step) {
            picked.add(i);
        }
        return picked.stream().mapToInt(Integer::intValue).toArray();
    }

    private static List<BigItemStack> assertViewDelta(GameTestHelper helper, StockView view, List<BigItemStack> stock,
                                                      StockDelta delta, WorkbenchSort sort, boolean descending,
                                                      String what) {
        List<BigItemStack> updated = delta.apply(stock);
        helper.assertTrue(updated != null, what + ": the delta doesn't fit");
        List<BigItemStack> shown = view.view(updated, delta, stock, "", sort, descending);
        assertSameEntries(helper, shown, new StockView().view(updated, "", sort, descending), what);
        return updated;
    }

    private static void assertSameEntries(GameTestHelper helper, List<BigItemStack> shown, List<BigItemStack> fresh,
                                          String what) {
        helper.assertTrue(shown.size() == fresh.size(), what + ": shows " + shown.size() + " of " + fresh.size());
        for (int i = 0; i < shown.size(); i++) {
            helper.assertTrue(shown.get(i) == fresh.get(i), what + ": entry " + i + " is " + shown.get(i).stack
                    + " x" + shown.get(i).count + ", a fresh view has " + fresh.get(i).stack + " x"
                    + fresh.get(i).count);
        }
    }

    private static void assertSameView(GameTestHelper helper, StockView view, List<BigItemStack> stock,
                                       WorkbenchSort sort, boolean descending, String what) {
        assertSameEntries(helper, view.view(stock, "", sort, descending),
                new StockView().view(stock, "", sort, descending), what);
    }

    /**
     * A periodic stock sync sends only how the stock changed since the list the client holds: nothing when only
     * the order changed, counts for changed counts, and the entries that came or went. Applied on the client, the
     * delta must give exactly the list the server remembers sending.
     */
    @GameTest(template = "empty_6x3x3")
    public static void stockDeltaSendsOnlyChanges(GameTestHelper helper) {
        // Variants of one item, which the summary lists in the order they were added.
        List<BigItemStack> base = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            base.add(new BigItemStack(note("Note " + i), i + 1));
        }
        LogisticsWorkbenchMenu.StockSnapshot sent = LogisticsWorkbenchMenu.snapshotStock(summaryOf(base));

        assertDelta(helper, sent, copyOf(base), new int[0], new int[0], 0, "same stock, new stack objects");
        List<BigItemStack> reversed = copyOf(base);
        Collections.reverse(reversed);
        assertDelta(helper, sent, reversed, new int[0], new int[0], 0, "same stock in reverse order");

        List<BigItemStack> recounted = copyOf(base);
        recounted.set(5, new BigItemStack(recounted.get(5).stack, 600));
        assertDelta(helper, sent, recounted, new int[0], new int[] {5}, 0, "a count changed");

        List<BigItemStack> swapped = copyOf(base);
        swapped.set(10, new BigItemStack(note("Swapped"), 7));
        assertDelta(helper, sent, swapped, new int[] {10}, new int[0], 1, "an item was swapped");

        List<BigItemStack> ranOut = copyOf(base);
        ranOut.remove(3);
        assertDelta(helper, sent, ranOut, new int[] {3}, new int[0], 0, "an item ran out");

        List<BigItemStack> drained = copyOf(base);
        drained.subList(5, 17).clear();
        assertDelta(helper, sent, drained, new int[] {5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16}, new int[0], 0,
                "12 neighbouring items ran out");

        List<BigItemStack> inserted = copyOf(base);
        inserted.add(12, new BigItemStack(note("Arrived"), 3));
        inserted.set(21, new BigItemStack(inserted.get(21).stack, 900));
        assertDelta(helper, sent, inserted, new int[0], new int[] {20}, 1, "an item arrived mid-list");

        List<BigItemStack> moved = copyOf(base);
        moved.add(moved.remove(0));
        moved.add(0, moved.remove(28));
        assertDelta(helper, sent, moved, new int[0], new int[0], 0, "items moved further than the lookahead");
        helper.succeed();
    }

    /**
     * The client refuses a delta that can't be for the list it holds, and then asks for the whole stock.
     */
    @GameTest(template = "empty_6x3x3")
    public static void stockDeltaRefusesWhatDoesntFit(GameTestHelper helper) {
        List<BigItemStack> stock = List.of(new BigItemStack(note("A"), 1), new BigItemStack(note("B"), 2),
                new BigItemStack(note("C"), 3));
        helper.assertTrue(new StockDelta(1, new int[] {3}, new int[0], new int[0], List.of()).apply(stock) == null,
                "A removed index past the end");
        helper.assertTrue(new StockDelta(1, new int[0], new int[] {2, 1}, new int[] {5, 5}, List.of())
                .apply(stock) == null, "Changed indices out of order");
        helper.assertTrue(new StockDelta(1, new int[] {1}, new int[] {1}, new int[] {5}, List.of())
                .apply(stock) == null, "An entry both removed and recounted");
        List<BigItemStack> applied = new StockDelta(1, new int[] {0}, new int[] {2}, new int[] {9}, List.of())
                .apply(stock);
        helper.assertTrue(applied != null && applied.size() == 2 && applied.get(0) == stock.get(1)
                && applied.get(1).count == 9, "A delta that fits: " + applied);
        helper.succeed();
    }

    private static void assertDelta(GameTestHelper helper, LogisticsWorkbenchMenu.StockSnapshot sent,
                                    List<BigItemStack> now, int[] removed, int[] changed, int added, String what) {
        InventorySummary current = summaryOf(now);
        StockDelta.Result result = StockDelta.compute(current, sent);
        StockDelta delta = result.delta().withSequence(4);
        helper.assertTrue(Arrays.equals(delta.removed(), removed) && Arrays.equals(delta.changedIdx(), changed)
                        && delta.added().size() == added,
                String.format("%s: expected removed %s, changed %s, %d added; got %s, %s, %d", what,
                        Arrays.toString(removed), Arrays.toString(changed), added, Arrays.toString(delta.removed()),
                        Arrays.toString(delta.changedIdx()), delta.added().size()));

        // Through the packet and onto the client's list, which must end up as the server remembers it.
        RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(),
                helper.getLevel().registryAccess());
        StockDeltaPayload.STREAM_CODEC.encode(buf, new StockDeltaPayload(3, delta));
        StockDeltaPayload received = StockDeltaPayload.STREAM_CODEC.decode(buf);
        buf.release();
        helper.assertTrue(received.containerId() == 3 && received.delta().sequence() == 4,
                what + ": the packet lost its container or sequence");
        List<BigItemStack> client = received.delta().apply(sent.stacks());
        List<BigItemStack> server = result.stock().stacks();
        helper.assertTrue(client != null && client.size() == server.size() && client.size() == now.size(),
                what + ": client has " + (client == null ? "nothing" : client.size()) + " entries, server "
                        + server.size() + ", network " + now.size());
        for (int i = 0; i < client.size(); i++) {
            helper.assertTrue(ItemStack.isSameItemSameComponents(client.get(i).stack, server.get(i).stack)
                    && client.get(i).count == server.get(i).count, what + ": client and server differ at " + i);
            helper.assertTrue(current.getCountOf(client.get(i).stack) == client.get(i).count,
                    what + ": client shows " + client.get(i).count + " of " + client.get(i).stack);
        }
        // Nothing changes on the next sync.
        helper.assertTrue(StockDelta.compute(current, result.stock()).delta().isEmpty(),
                what + ": the next sync of the same stock wasn't empty");
    }

    private static ItemStack note(String name) {
        ItemStack stack = new ItemStack(Items.PAPER);
        stack.set(DataComponents.CUSTOM_NAME, Component.literal(name));
        return stack;
    }

    private static List<BigItemStack> copyOf(List<BigItemStack> stock) {
        List<BigItemStack> copy = new ArrayList<>();
        for (BigItemStack entry : stock) {
            copy.add(new BigItemStack(entry.stack.copy(), entry.count));
        }
        return copy;
    }

    private static InventorySummary summaryOf(List<BigItemStack> stock) {
        InventorySummary summary = new InventorySummary();
        for (BigItemStack entry : stock) {
            summary.add(entry.stack, entry.count);
        }
        return summary;
    }

    private static List<BigItemStack> everyItem() {
        List<BigItemStack> stock = new ArrayList<>();
        int n = 0;
        for (Item item : BuiltInRegistries.ITEM) {
            if (item != Items.AIR) {
                stock.add(new BigItemStack(new ItemStack(item), 1 + (n++ * 37) % 5000));
            }
        }
        return stock;
    }

    private static String name(BigItemStack entry) {
        return entry.stack.getHoverName().getString();
    }
}
