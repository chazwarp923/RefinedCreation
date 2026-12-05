package tech.chazwarp923.refinedcreation.gametest.bench;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import com.refinedmods.refinedstorage.api.core.Action;
import com.refinedmods.refinedstorage.api.storage.Actor;
import com.refinedmods.refinedstorage.common.support.resource.ItemResource;
import com.simibubi.create.content.logistics.BigItemStack;
import com.simibubi.create.content.logistics.packager.InventorySummary;
import com.simibubi.create.content.logistics.packagerLink.LogisticsManager;

import io.netty.buffer.Unpooled;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import tech.chazwarp923.refinedcreation.ClientConfig.WorkbenchSort;
import tech.chazwarp923.refinedcreation.workbench.LogisticsWorkbenchBlockEntity;
import tech.chazwarp923.refinedcreation.workbench.LogisticsWorkbenchMenu;
import tech.chazwarp923.refinedcreation.workbench.StockView;
import tech.chazwarp923.refinedcreation.workbench.StockDelta;
import tech.chazwarp923.refinedcreation.workbench.StockSync;
import tech.chazwarp923.refinedcreation.workbench.WorkbenchPackets.StockDeltaPayload;
import tech.chazwarp923.refinedcreation.workbench.WorkbenchPackets.StockPayload;

/**
 * Benchmarks of the Logistics Workbench: its stock sync, its orders, and the client's stock list.
 */
final class WorkbenchBenchmarks {
    private WorkbenchBenchmarks() {
    }

    static void run(LargeNetwork net, Bench bench) {
        GameTestHelper helper = net.helper();
        LogisticsWorkbenchBlockEntity workbench = net.workbench();
        net.nextTick();
        InventorySummary summary = workbench.getNetworkStock(false);
        LogisticsWorkbenchMenu.StockSnapshot sent = LogisticsWorkbenchMenu.snapshotStock(summary);

        // W1: once a second per open workbench, the menu works out how the stock changed: here, not at all.
        boolean[] same = new boolean[1];
        bench.measure("W1", "Stock sync check, stock unchanged", 10, 100, null,
                () -> same[0] = StockDelta.compute(summary, sent).delta().isEmpty());
        helper.assertTrue(same[0], "Unchanged stock was reported as changed");
        // The same, after the network summary was rebuilt: the stacks are new objects with the same contents.
        InventorySummary[] rebuilt = new InventorySummary[1];
        bench.measure("W1b", "Stock sync check, summary rebuilt but stock unchanged", 5, 50,
                () -> {
                    net.touchNetwork();
                    net.nextTick();
                    LogisticsManager.SUMMARIES.invalidateAll();
                    rebuilt[0] = workbench.getNetworkStock(false);
                },
                () -> same[0] = StockDelta.compute(rebuilt[0], sent).delta().isEmpty());
        helper.assertTrue(same[0], "Rebuilt but unchanged stock was reported as changed");

        // W1c: the menu's periodic sync as it runs, through StockSync: with every link's summary unchanged it stops
        // before building the network summary.
        StockSync sync = new StockSync();
        helper.assertTrue(sync.sync(workbench, 0, true) instanceof StockPayload, "A forced sync sent no list");
        LogisticsManager.SUMMARIES.invalidateAll();
        Object[] payload = new Object[1];
        bench.measure("W1c", "Stock sync, network unchanged (link check)", 10, 100, null,
                () -> payload[0] = sync.sync(workbench, 0, false));
        helper.assertTrue(payload[0] == null, "An unchanged network sent " + payload[0]);
        helper.assertTrue(LogisticsManager.SUMMARIES.getIfPresent(workbench.getFrequency()) == null,
                "The sync built the network summary although no link changed");
        // W1d: the same after a network change that leaves the stock as it was: rebuild, then compare.
        bench.measure("W1d", "Stock sync, network changed, stock the same (rebuild + compare)", 5, 50,
                () -> {
                    net.touchNetwork();
                    net.nextTick();
                },
                () -> payload[0] = sync.sync(workbench, 0, false));
        helper.assertTrue(payload[0] == null, "An unchanged stock sent " + payload[0]);
        // W1e: the same after a few item types changed count, as every second on a busy network: a delta to send.
        int[] busyRound = new int[1];
        bench.measure("W1e", "Stock sync, a few item types changed (rebuild + delta)", 5, 50,
                () -> {
                    net.changeFew(busyRound[0]++);
                    net.nextTick();
                },
                () -> payload[0] = sync.sync(workbench, 0, false));
        helper.assertTrue(payload[0] instanceof StockDeltaPayload delta && delta.delta().changedIdx().length == 5
                && delta.delta().removed().length == 0 && delta.delta().added().isEmpty(),
                "Five changed counts sent " + payload[0]);
        if (busyRound[0] % 2 == 1) {
            net.changeFew(busyRound[0]++);
        }

        // W2: the whole list, sent when the menu opens, when it's retuned or when the client asks.
        int[] bytes = new int[1];
        bench.measure("W2", "Stock sync send: copy + encode " + summary.getStacks().size() + " entries", 5, 30,
                null,
                () -> {
                    LogisticsWorkbenchMenu.StockSnapshot snapshot = LogisticsWorkbenchMenu.snapshotStock(summary);
                    RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(),
                            net.level().registryAccess());
                    StockPayload.STREAM_CODEC.encode(buf, new StockPayload(0, 0, true, snapshot.stacks()));
                    bytes[0] = buf.writerIndex();
                    buf.release();
                });
        bench.note("Workbench stock packet size", String.format("%,d bytes", bytes[0]));

        // W2c: most syncs only change counts, and then only the changed counts are sent.
        // One in ten item types gains an item on the network, as the network would rebuild it.
        List<ItemResource> topped = new ArrayList<>();
        for (int i = 0; i < summary.getStacks().size(); i += 10) {
            BigItemStack entry = summary.getStacks().get(i);
            if (entry.count < BigItemStack.INF) {
                topped.add(ItemResource.ofItemStack(entry.stack));
            }
        }
        topped.forEach(resource -> net.storage().insert(resource, 1, Action.EXECUTE, Actor.EMPTY));
        net.nextTick();
        LogisticsManager.SUMMARIES.invalidateAll();
        InventorySummary recounted = workbench.getNetworkStock(false);
        topped.forEach(resource -> net.storage().extract(resource, 1, Action.EXECUTE, Actor.EMPTY));
        net.nextTick();
        LogisticsManager.SUMMARIES.invalidateAll();
        StockDelta[] countsDelta = new StockDelta[1];
        bench.measure("W2c", "Stock sync send, counts only: delta + encode", 5, 50, null,
                () -> {
                    countsDelta[0] = StockDelta.compute(recounted, sent).delta();
                    RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(),
                            net.level().registryAccess());
                    StockDelta.STREAM_CODEC.encode(buf, countsDelta[0]);
                    bytes[0] = buf.writerIndex();
                    buf.release();
                });
        helper.assertTrue(countsDelta[0].removed().length == 0 && countsDelta[0].added().isEmpty()
                        && countsDelta[0].changedIdx().length == topped.size(),
                "A counts-only change gave " + countsDelta[0].removed().length + " removed, "
                        + countsDelta[0].added().size() + " added, " + countsDelta[0].changedIdx().length
                        + " recounted of " + topped.size());
        bench.note("Workbench counts-only delta size", String.format("%,d bytes", bytes[0]));

        RegistryFriendlyByteBuf encoded = new RegistryFriendlyByteBuf(Unpooled.buffer(), net.level().registryAccess());
        StockPayload.STREAM_CODEC.encode(encoded, new StockPayload(0, 0, true, sent.stacks()));
        List<BigItemStack> received = new ArrayList<>();
        bench.measure("W2b", "Stock packet decode (client)", 5, 30, null,
                () -> {
                    RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(encoded.copy(),
                            net.level().registryAccess());
                    received.clear();
                    received.addAll(StockPayload.STREAM_CODEC.decode(buf).stock());
                    buf.release();
                });
        helper.assertTrue(received.size() == sent.stacks().size(), "Decoded " + received.size() + " entries");

        // W2d: when item types come or go, the delta (removed, recounted and new entries) against the whole list.
        // Named variants are plain stored types, never craftables.
        List<ItemResource> named = new ArrayList<>();
        for (BigItemStack entry : sent.stacks()) {
            if (entry.stack.has(DataComponents.CUSTOM_NAME) && entry.count < BigItemStack.INF) {
                named.add(ItemResource.ofItemStack(entry.stack));
            }
        }
        List<ItemResource> newTypes = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            ItemStack stack = new ItemStack(Items.STONE);
            stack.set(DataComponents.CUSTOM_NAME, Component.literal("Delta " + i));
            newTypes.add(ItemResource.ofItemStack(stack));
        }
        deltaScenario(net, bench, workbench, sent, "W2d1", "one item type added", newTypes.subList(0, 1), List.of(),
                List.of());
        deltaScenario(net, bench, workbench, sent, "W2d2", "one item type removed", List.of(),
                named.subList(named.size() / 2, named.size() / 2 + 1), List.of());
        List<ItemResource> removedTypes = named.subList(named.size() / 2, named.size() / 2 + 10);
        List<ItemResource> bumped = new ArrayList<>();
        for (int i = 0; i < sent.stacks().size(); i += 10) {
            BigItemStack entry = sent.stacks().get(i);
            ItemResource resource = ItemResource.ofItemStack(entry.stack);
            if (entry.count < BigItemStack.INF && !removedTypes.contains(resource)) {
                bumped.add(resource);
            }
        }
        deltaScenario(net, bench, workbench, sent, "W2d3", "10 types added, 10 removed, 1 in 10 recounted",
                newTypes, removedTypes, bumped);

        // W3: ordering one item from the stock list.
        Component[] status = new Component[1];
        ItemStack diamond = new ItemStack(Items.DIAMOND);
        bench.measure("W3", "Order 64 diamonds from the stock list", 5, 30,
                () -> {
                    LargeNetwork.clearOutgoing(net.bridgePackager());
                    net.nextTick();
                },
                () -> status[0] = workbench.requestItem(diamond, 64));
        assertStatus(helper, status[0], "refinedcreation.workbench.status.ordered");

        // W4: ordering the ingredients of a 9-ingredient recipe for 64 crafts.
        for (int i = 0; i < 9; i++) {
            workbench.getCraftGrid().setItem(i, new ItemStack(LargeNetwork.INGREDIENTS.get(i)));
        }
        bench.measure("W4", "Order ingredients for 64 crafts of a 9-ingredient pattern", 5, 30,
                () -> {
                    LargeNetwork.clearOutgoing(net.bridgePackager());
                    net.nextTick();
                },
                () -> status[0] = workbench.orderPattern(64));
        assertStatus(helper, status[0], "refinedcreation.workbench.status.ordered_crafts");

        // W5: a JEI "+" transfer for 8 crafts where every ingredient comes from the network.
        Player player = helper.makeMockPlayer(GameType.SURVIVAL);
        List<List<ItemStack>> options = new ArrayList<>();
        for (Item ingredient : LargeNetwork.INGREDIENTS) {
            options.add(List.of(new ItemStack(ingredient)));
        }
        bench.measure("W5", "Recipe transfer for 8 crafts, all 9 ingredients from the network", 5, 30,
                () -> {
                    for (int i = 0; i < 9; i++) {
                        workbench.getCraftGrid().setItem(i, ItemStack.EMPTY);
                    }
                    player.getInventory().clearContent();
                    LargeNetwork.clearOutgoing(net.bridgePackager());
                    net.nextTick();
                },
                () -> status[0] = workbench.transferRecipe(player, options, false, 8));
        assertStatus(helper, status[0], "refinedcreation.workbench.status.ordered_crafts");
        LargeNetwork.clearOutgoing(net.bridgePackager());

        // Orders count the network link by link rather than building its whole summary: they must count the same.
        net.nextTick();
        helper.assertTrue(LogisticsManager.ACCURATE_SUMMARIES.getIfPresent(workbench.getFrequency()) == null,
                "The network summary is already built this tick, so the link-by-link count isn't tested");
        List<BigItemStack> sample = new ArrayList<>();
        for (int i = 0; i < sent.stacks().size(); i += 37) {
            sample.add(sent.stacks().get(i));
        }
        sample.add(new BigItemStack(new ItemStack(Items.DRAGON_EGG), 0));
        int[] linkCounts = new int[sample.size()];
        for (int i = 0; i < sample.size(); i++) {
            linkCounts[i] = workbench.countInNetwork(sample.get(i).stack);
        }
        InventorySummary merged = workbench.getNetworkStock(true);
        for (int i = 0; i < sample.size(); i++) {
            helper.assertTrue(linkCounts[i] == merged.getCountOf(sample.get(i).stack), "Counted "
                    + linkCounts[i] + " of " + sample.get(i).stack + " link by link, but the network summary has "
                    + merged.getCountOf(sample.get(i).stack));
        }

        // W6: the client's stock list, on every stock update and keystroke.
        StockView view = new StockView();
        List<BigItemStack> stock = sent.stacks();
        List<BigItemStack>[] shown = new List[1];
        // Every update is decoded from a packet, so each one brings new stack objects.
        List<BigItemStack>[] update = new List[1];
        bench.measure("W6a", "Client stock list: stock update (names + sort)", 5, 30,
                () -> {
                    RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(encoded.copy(),
                            net.level().registryAccess());
                    update[0] = StockPayload.STREAM_CODEC.decode(buf).stock();
                    buf.release();
                },
                () -> shown[0] = view.view(update[0], "", WorkbenchSort.NAME, false));
        encoded.release();
        List<BigItemStack> fresh = new StockView().view(update[0], "", WorkbenchSort.NAME, false);
        helper.assertTrue(shown[0].equals(fresh), "An updated stock list differs from a fresh one");
        bench.measure("W6a1", "Client stock list: first stock after opening (names + sort)", 5, 30,
                StockView::forgetNames,
                () -> shown[0] = new StockView().view(stock, "", WorkbenchSort.NAME, false));
        // W6a6: the same for a second workbench in the session, with the names kept from the first.
        bench.measure("W6a6", "Client stock list: first stock, names kept (another workbench)", 5, 30, null,
                () -> shown[0] = new StockView().view(stock, "", WorkbenchSort.NAME, false));
        // A counts update: the client applies a delta of one count in ten to its list, then the view updates
        // its sorted list from the delta.
        StockView countsView = new StockView();
        countsView.view(stock, "", WorkbenchSort.QUANTITY, true);
        List<BigItemStack>[] held = new List[] {stock};
        StockDelta[] nextDelta = new StockDelta[1];
        int[] round = new int[1];
        bench.measure("W6a2", "Client stock list: counts update (apply delta + update by count)", 5, 30,
                () -> {
                    List<BigItemStack> current = held[0];
                    int first = round[0] % 10;
                    int[] idx = new int[(current.size() - first + 9) / 10];
                    int[] next = new int[idx.length];
                    for (int k = 0; k < idx.length; k++) {
                        idx[k] = first + k * 10;
                        next[k] = current.get(idx[k]).count + 1 + round[0];
                    }
                    round[0]++;
                    nextDelta[0] = new StockDelta(0, new int[0], idx, next, List.of());
                },
                () -> {
                    List<BigItemStack> updated = nextDelta[0].apply(held[0]);
                    shown[0] = countsView.view(updated, nextDelta[0], held[0], "", WorkbenchSort.QUANTITY, true);
                    held[0] = updated;
                });
        helper.assertTrue(shown[0].equals(new StockView().view(held[0], "", WorkbenchSort.QUANTITY, true)),
                "The counts-updated stock list differs from a fresh one");
        // W6a3: one item type runs out and another arrives, sorted by name.
        StockView typesView = new StockView();
        typesView.view(stock, "", WorkbenchSort.NAME, false);
        held[0] = stock;
        bench.measure("W6a3", "Client stock list: one type out, one in (apply delta + update by name)", 5, 30,
                () -> {
                    ItemStack arrival = new ItemStack(Items.PAPER);
                    arrival.set(DataComponents.CUSTOM_NAME, Component.literal("Arrival " + round[0]));
                    int gone = (round[0]++ * 37) % held[0].size();
                    nextDelta[0] = new StockDelta(0, new int[] {gone}, new int[0], new int[0],
                            List.of(new BigItemStack(arrival, 5)));
                },
                () -> {
                    List<BigItemStack> updated = nextDelta[0].apply(held[0]);
                    shown[0] = typesView.view(updated, nextDelta[0], held[0], "", WorkbenchSort.NAME, false);
                    held[0] = updated;
                });
        helper.assertTrue(shown[0].equals(new StockView().view(held[0], "", WorkbenchSort.NAME, false)),
                "The type-updated stock list differs from a fresh one");
        // W6a4: the whole stock again in another order, as after reopening the screen.
        StockView reopenView = new StockView();
        reopenView.view(stock, "", WorkbenchSort.NAME, false);
        Random shuffle = new Random(11);
        bench.measure("W6a4", "Client stock list: whole stock in another order (reopened screen)", 5, 30,
                () -> {
                    List<BigItemStack> reordered = new ArrayList<>(stock.size());
                    for (BigItemStack entry : stock) {
                        reordered.add(new BigItemStack(entry.stack.copy(), entry.count));
                    }
                    Collections.shuffle(reordered, shuffle);
                    held[0] = reordered;
                },
                () -> shown[0] = reopenView.view(held[0], "", WorkbenchSort.NAME, false));
        helper.assertTrue(shown[0].equals(new StockView().view(held[0], "", WorkbenchSort.NAME, false)),
                "The reopened stock list differs from a fresh one");
        // W6a5: a reopened screen of the same workbench keeps the last screen's view and list, and the server
        // sends only what changed since: here a few counts.
        StockView heldView = new StockView();
        heldView.view(stock, "", WorkbenchSort.NAME, false);
        held[0] = stock;
        bench.measure("W6a5", "Client stock list: reopened screen, held list + small delta", 5, 30,
                () -> {
                    int[] idx = new int[5];
                    int[] next = new int[idx.length];
                    for (int k = 0; k < idx.length; k++) {
                        idx[k] = (round[0] * 131 + k * 1999) % held[0].size();
                    }
                    Arrays.sort(idx);
                    for (int k = 0; k < idx.length; k++) {
                        next[k] = held[0].get(idx[k]).count + 1;
                    }
                    round[0]++;
                    nextDelta[0] = new StockDelta(0, new int[0], idx, next, List.of());
                },
                () -> {
                    // The screen shows the held list as it opens, then applies the server's delta.
                    shown[0] = heldView.view(held[0], "", WorkbenchSort.NAME, false);
                    List<BigItemStack> updated = nextDelta[0].apply(held[0]);
                    shown[0] = heldView.view(updated, nextDelta[0], held[0], "", WorkbenchSort.NAME, false);
                    held[0] = updated;
                });
        helper.assertTrue(shown[0].equals(new StockView().view(held[0], "", WorkbenchSort.NAME, false)),
                "The reopened stock list differs from a fresh one");
        List<BigItemStack> fixed = new ArrayList<>(stock);
        view.view(fixed, "", WorkbenchSort.NAME, false);
        String[] typing = {"b", "ba", "bat", "batc", "batch", "batch ", "batch 1", "batch 12"};
        int[] key = new int[1];
        bench.measure("W6b", "Client stock list: one keystroke in the search box", 16, 160, null,
                () -> shown[0] = view.view(fixed, typing[key[0]++ % typing.length], WorkbenchSort.NAME, false));
        // W6c: a sort the list hasn't been in since the stock last changed. The setup's stock update (the same
        // stacks, in a new list) drops the orders the view kept.
        WorkbenchSort[] current = {WorkbenchSort.NAME};
        List<List<BigItemStack>> stockNow = new ArrayList<>(List.of(fixed));
        bench.measure("W6c", "Client stock list: change sort", 5, 30,
                () -> {
                    stockNow.set(0, new ArrayList<>(fixed));
                    view.view(stockNow.get(0), "", current[0], false);
                },
                () -> {
                    current[0] = current[0] == WorkbenchSort.NAME ? WorkbenchSort.QUANTITY : WorkbenchSort.NAME;
                    shown[0] = view.view(stockNow.get(0), "", current[0], false);
                });
        // W6c2: switching back and forth with the stock unchanged reuses the orders the view kept.
        bench.measure("W6c2", "Client stock list: change sort back (order kept)", 16, 160, null,
                () -> {
                    current[0] = current[0] == WorkbenchSort.NAME ? WorkbenchSort.QUANTITY : WorkbenchSort.NAME;
                    shown[0] = view.view(stockNow.get(0), "", current[0], false);
                });
        for (WorkbenchSort sort : new WorkbenchSort[] {WorkbenchSort.QUANTITY, WorkbenchSort.NAME}) {
            helper.assertTrue(view.view(stockNow.get(0), "", sort, false)
                            .equals(new StockView().view(stockNow.get(0), "", sort, false)),
                    "A kept " + sort + " order differs from a fresh sort");
        }
    }

    /**
     * Changes the network, captures its stock, puts the network back, then measures sending the change as a
     * delta (server and client) against resending the whole list, and checks the delta is exact.
     */
    @SuppressWarnings("unchecked")
    private static void deltaScenario(LargeNetwork net, Bench bench, LogisticsWorkbenchBlockEntity workbench,
                                      LogisticsWorkbenchMenu.StockSnapshot sent, String id, String change,
                                      List<ItemResource> add, List<ItemResource> remove, List<ItemResource> bump) {
        GameTestHelper helper = net.helper();
        Map<ItemResource, Long> removedAmounts = new HashMap<>();
        for (ItemResource resource : remove) {
            long amount = net.storage().get(resource);
            removedAmounts.put(resource, net.storage().extract(resource, amount, Action.EXECUTE, Actor.EMPTY));
        }
        add.forEach(resource -> net.storage().insert(resource, 5, Action.EXECUTE, Actor.EMPTY));
        bump.forEach(resource -> net.storage().insert(resource, 1, Action.EXECUTE, Actor.EMPTY));
        net.nextTick();
        LogisticsManager.SUMMARIES.invalidateAll();
        InventorySummary current = workbench.getNetworkStock(false);
        add.forEach(resource -> net.storage().extract(resource, 5, Action.EXECUTE, Actor.EMPTY));
        bump.forEach(resource -> net.storage().extract(resource, 1, Action.EXECUTE, Actor.EMPTY));
        removedAmounts.forEach((resource, amount) -> net.storage().insert(resource, amount, Action.EXECUTE,
                Actor.EMPTY));
        net.nextTick();
        LogisticsManager.SUMMARIES.invalidateAll();

        int[] bytes = new int[1];
        StockDelta.Result[] result = new StockDelta.Result[1];
        bench.measure(id, "Stock sync send as a delta, " + change + ": compare + encode", 5, 30, null,
                () -> {
                    result[0] = StockDelta.compute(current, sent);
                    RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(),
                            net.level().registryAccess());
                    StockDelta.STREAM_CODEC.encode(buf, result[0].delta());
                    bytes[0] = buf.writerIndex();
                    buf.release();
                });
        bench.note(id + " delta packet size", String.format("%,d bytes", bytes[0]));
        StockDelta delta = result[0].delta();
        helper.assertTrue(delta.added().size() == add.size() && delta.removed().length == remove.size()
                        && delta.changedIdx().length == bump.size(),
                String.format("%s: expected %d added, %d removed, %d recounted; got %d, %d, %d", id, add.size(),
                        remove.size(), bump.size(), delta.added().size(), delta.removed().length,
                        delta.changedIdx().length));

        bench.measure(id + "full", "Stock sync send as the whole list, " + change + ": copy + encode", 5, 30, null,
                () -> {
                    LogisticsWorkbenchMenu.StockSnapshot snapshot = LogisticsWorkbenchMenu.snapshotStock(current);
                    RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(),
                            net.level().registryAccess());
                    StockPayload.STREAM_CODEC.encode(buf, new StockPayload(0, 0, true, snapshot.stacks()));
                    bytes[0] = buf.writerIndex();
                    buf.release();
                });
        bench.note(id + " whole-list packet size", String.format("%,d bytes", bytes[0]));

        RegistryFriendlyByteBuf encoded = new RegistryFriendlyByteBuf(Unpooled.buffer(), net.level().registryAccess());
        StockDelta.STREAM_CODEC.encode(encoded, delta);
        List<BigItemStack>[] applied = new List[1];
        bench.measure(id + "c", "Stock delta decode + apply (client), " + change, 5, 30, null,
                () -> {
                    RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(encoded.copy(),
                            net.level().registryAccess());
                    applied[0] = StockDelta.STREAM_CODEC.decode(buf).apply(sent.stacks());
                    buf.release();
                });
        encoded.release();

        // The client's list must now hold exactly the network's stock, and match what the server would remember.
        Map<StockDelta.Key, Integer> counts = new HashMap<>();
        for (BigItemStack entry : applied[0]) {
            counts.put(new StockDelta.Key(entry.stack), entry.count);
        }
        List<BigItemStack> expected = current.getStacks();
        helper.assertTrue(applied[0].size() == expected.size() && counts.size() == expected.size(),
                id + ": client holds " + applied[0].size() + " entries, network has " + expected.size());
        for (BigItemStack entry : expected) {
            Integer count = counts.get(new StockDelta.Key(entry.stack));
            helper.assertTrue(count != null && count == entry.count,
                    id + ": client has " + count + " of " + entry.stack + ", network has " + entry.count);
        }
        helper.assertTrue(applied[0].size() == result[0].stock().stacks().size(),
                id + ": server and client disagree on the list");
        for (int i = 0; i < applied[0].size(); i++) {
            helper.assertTrue(ItemStack.isSameItemSameComponents(applied[0].get(i).stack,
                            result[0].stock().stacks().get(i).stack)
                            && applied[0].get(i).count == result[0].stock().stacks().get(i).count,
                    id + ": server and client disagree at entry " + i);
        }
    }

    private static void assertStatus(GameTestHelper helper, Component status, String key) {
        helper.assertTrue(status.getContents() instanceof TranslatableContents contents
                && contents.getKey().equals(key), "Expected " + key + ", got: " + status.getString());
    }
}
