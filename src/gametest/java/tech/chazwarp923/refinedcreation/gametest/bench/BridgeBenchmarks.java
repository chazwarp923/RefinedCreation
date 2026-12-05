package tech.chazwarp923.refinedcreation.gametest.bench;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

import org.apache.commons.lang3.mutable.MutableBoolean;

import com.refinedmods.refinedstorage.api.core.Action;
import com.refinedmods.refinedstorage.api.storage.Actor;
import com.refinedmods.refinedstorage.common.support.resource.ItemResource;
import com.simibubi.create.AllDataComponents;
import com.simibubi.create.AllItems;
import com.simibubi.create.content.logistics.BigItemStack;
import com.simibubi.create.content.logistics.box.PackageItem;
import com.simibubi.create.content.logistics.filter.FilterItemStack;
import com.simibubi.create.content.logistics.packager.InventorySummary;
import com.simibubi.create.content.logistics.packager.PackagerBlockEntity;
import com.simibubi.create.content.logistics.packager.PackagingRequest;
import com.simibubi.create.content.logistics.packagerLink.LogisticsManager;
import com.simibubi.create.foundation.item.ItemHelper;

import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemContainerContents;
import net.neoforged.neoforge.items.ItemStackHandler;
import tech.chazwarp923.refinedcreation.bridge.BridgeTestAccess;
import tech.chazwarp923.refinedcreation.bridge.NetworkItemHandler;

/**
 * Benchmarks of the Logistics Bridge: what Create's Packager, Stock Link, funnels and the bridge's own tick cost
 * on the large network.
 */
final class BridgeBenchmarks {
    private BridgeBenchmarks() {
    }

    static void run(LargeNetwork net, Bench bench) {
        GameTestHelper helper = net.helper();
        PackagerBlockEntity packager = net.bridgePackager();
        NetworkItemHandler handler = net.itemHandler();
        ItemStack diamond = new ItemStack(Items.DIAMOND);

        // B1: every network change makes the Packager rebuild its summary the next time anyone asks for stock.
        bench.measure("B1", "Packager stock summary rebuild after a network change", 5, 30,
                () -> {
                    net.touchNetwork();
                    net.nextTick();
                },
                packager::getAvailableItems);
        // B1b: the same after a few item types changed count, as on a busy network.
        int[] busyRound = new int[1];
        bench.measure("B1b", "Packager stock summary rebuild after a few item types changed", 5, 30,
                () -> {
                    net.changeFew(busyRound[0]++);
                    net.nextTick();
                },
                packager::getAvailableItems);
        if (busyRound[0] % 2 == 1) {
            net.changeFew(busyRound[0]++);
        }
        long storedDiamonds = net.storage().get(new ItemResource(Items.DIAMOND));
        int summarised = packager.getAvailableItems().getCountOf(diamond);
        helper.assertTrue(summarised == storedDiamonds, "Summary lists " + summarised + " diamonds, network holds "
                + storedDiamonds);

        // B2: what a Stock Keeper, Stock Link request or Workbench pays for the whole logistics network's stock.
        bench.measure("B2a", "Network summary (accurate), Packager summary cached", 10, 50,
                LogisticsManager.ACCURATE_SUMMARIES::invalidateAll,
                () -> LogisticsManager.getSummaryOfNetwork(net.frequency(), true));
        bench.measure("B2b", "Network summary (accurate) after a network change", 5, 30,
                () -> {
                    net.touchNetwork();
                    net.nextTick();
                    LogisticsManager.ACCURATE_SUMMARIES.invalidateAll();
                },
                () -> LogisticsManager.getSummaryOfNetwork(net.frequency(), true));
        InventorySummary network = LogisticsManager.getSummaryOfNetwork(net.frequency(), true);
        for (ItemResource output : net.patternOutputs()) {
            helper.assertTrue(network.getCountOf(output.toItemStack()) >= BigItemStack.INF,
                    "Network summary lost craftable " + output);
        }

        // B3: a big single-item order, e.g. 2,000 diamonds from a Stock Keeper.
        int[] packaged = new int[1];
        long diamondsBefore = net.storage().get(new ItemResource(Items.DIAMOND));
        // Bench runs the order as many times as its time budget needs, so count them.
        int[] b3Runs = new int[1];
        bench.measure("B3", "Package a 2,000-item order of one item", 3, 20,
                () -> {
                    LargeNetwork.clearOutgoing(packager);
                    net.nextTick();
                },
                () -> {
                    packaged[0] = packageOrder(packager, List.of(request(diamond, 2000)));
                    b3Runs[0]++;
                });
        helper.assertTrue(packaged[0] == 2000, "Packaged " + packaged[0] + " of 2,000 diamonds");
        long diamondsTaken = diamondsBefore - net.storage().get(new ItemResource(Items.DIAMOND));
        helper.assertTrue(diamondsTaken == 2000L * b3Runs[0], "Network lost " + diamondsTaken + " diamonds over "
                + b3Runs[0] + " orders");

        // B4: an order of many different items, e.g. a factory restock.
        List<ItemStack> mixed = new ArrayList<>();
        for (ItemResource type : net.stockedTypes()) {
            if (mixed.size() < 20 && type.item().getDefaultMaxStackSize() == 64
                    && net.storage().get(type) >= 100L) {
                mixed.add(type.toItemStack(1));
            }
        }
        helper.assertTrue(mixed.size() == 20, "Found only " + mixed.size() + " well-stocked item types");
        // Bench runs the order as many times as its time budget needs, so the setup puts each order's items back.
        boolean[] ordered = new boolean[1];
        bench.measure("B4", "Package a 20-item-type order (100 of each)", 3, 20,
                () -> {
                    LargeNetwork.clearOutgoing(packager);
                    if (ordered[0]) {
                        for (ItemStack stack : mixed) {
                            net.storage().insert(ItemResource.ofItemStack(stack), 100, Action.EXECUTE, Actor.EMPTY);
                        }
                    }
                    net.nextTick();
                },
                () -> {
                    List<PackagingRequest> requests = new ArrayList<>();
                    for (ItemStack stack : mixed) {
                        requests.add(request(stack, 100));
                    }
                    packaged[0] = packageOrder(packager, requests);
                    ordered[0] = true;
                });
        helper.assertTrue(packaged[0] == 2000, "Packaged " + packaged[0] + " of 2,000 mixed items");

        // B5: a delivery arriving at the bridge's Packager.
        List<ItemStack> delivery = new ArrayList<>();
        for (int i = 0; i < 9; i++) {
            delivery.add(mixed.get(i).copyWithCount(16));
        }
        ItemStack box = PackageItem.containing(delivery);
        boolean[] unpacked = new boolean[1];
        bench.measure("B5", "Unpack a 9-stack package into the network", 10, 50,
                () -> {
                    LargeNetwork.clearOutgoing(packager);
                    net.nextTick();
                },
                () -> unpacked[0] = packager.unwrapBox(box.copy(), false));
        helper.assertTrue(unpacked[0], "Package was not unpacked");

        // B6: the bridge re-reads RS's craftable outputs once a second.
        bench.measure("B6", "20 bridge crafting ticks (one craftables refresh)", 5, 30, null,
                () -> {
                    for (int i = 0; i < 20; i++) {
                        BridgeTestAccess.craftingTick(net.bridge().getCrafting());
                    }
                });

        // B7: the bridge's own tick, which runs whether or not anything uses it.
        bench.measure("B7a", "Bridge server tick, network unchanged", 20, 200, net::nextTick,
                () -> BridgeTestAccess.serverTick(net.bridge()));
        bench.measure("B7b", "Bridge server tick, network changed", 20, 200,
                () -> {
                    net.touchNetwork();
                    net.nextTick();
                },
                () -> BridgeTestAccess.serverTick(net.bridge()));

        // B8: a funnel or hopper with a filter pulling from the bridge: Create walks the slots until it finds one.
        net.nextTick();
        int slots = handler.getSlots();
        // ItemHelper.extract keeps scanning until it has 64, so the target must fill 64 from its own slot, or the
        // scan runs on to the last slot. RS's slot order changes from run to run, so look for one from the middle.
        int targetSlot = slots / 2;
        while (targetSlot < slots && (handler.getStackInSlot(targetSlot).getMaxStackSize() < 64
                || handler.extractItem(targetSlot, 64, true).getCount() < 64)) {
            targetSlot++;
        }
        helper.assertTrue(targetSlot < slots, "No full stack after the middle slot");
        ItemStack target = handler.getStackInSlot(targetSlot).copyWithCount(1);
        ItemStack[] found = new ItemStack[1];
        bench.measure("B8", "Filtered funnel extract (simulated), item in the middle of " + slots + " slots", 3, 20,
                null,
                () -> found[0] = ItemHelper.extract(handler, stack -> ItemStack.isSameItemSameComponents(stack, target),
                        true));
        helper.assertTrue(ItemStack.isSameItemSameComponents(found[0], target),
                "Funnel extract found " + found[0] + " instead of " + target);
        bench.measure("B8b", "Filtered funnel extract (simulated) after a network change", 3, 20,
                () -> {
                    net.touchNetwork();
                    net.nextTick();
                },
                () -> found[0] = ItemHelper.extract(handler, stack -> ItemStack.isSameItemSameComponents(stack, target),
                        true));
        helper.assertTrue(ItemStack.isSameItemSameComponents(found[0], target),
                "Funnel extract found " + found[0] + " instead of " + target);

        // B8c: the worst case. A filter on an unstackable item (a tool, potion or enchanted book) never reaches 64,
        // so ItemHelper.extract scans every slot wherever the item sits.
        int unstackableSlot = 0;
        while (unstackableSlot < slots && (handler.getStackInSlot(unstackableSlot).isEmpty()
                || handler.getStackInSlot(unstackableSlot).getMaxStackSize() != 1)) {
            unstackableSlot++;
        }
        helper.assertTrue(unstackableSlot < slots, "No unstackable item in the network");
        ItemStack unstackable = handler.getStackInSlot(unstackableSlot).copyWithCount(1);
        bench.measure("B8c", "Filtered funnel extract (simulated), unstackable item: scans all " + slots + " slots",
                3, 20, null,
                () -> found[0] = ItemHelper.extract(handler,
                        stack -> ItemStack.isSameItemSameComponents(stack, unstackable), true));
        helper.assertTrue(ItemStack.isSameItemSameComponents(found[0], unstackable) && found[0].getCount() == 1,
                "Funnel extract found " + found[0] + " instead of one " + unstackable);

        // B8d/B8e: B8 and B8c as a funnel with a plain item filter runs them, through InvManipulationBehaviourMixin:
        // the bridge shows other items' slots as empty, so the scan skips them.
        bench.measure("B8d", "Filtered funnel extract (simulated), plain item filter, item in the middle", 3, 20,
                null,
                () -> found[0] = handler.scanOnly(target.getItem(), () -> ItemHelper.extract(handler,
                        stack -> ItemStack.isSameItemSameComponents(stack, target), true)));
        helper.assertTrue(ItemStack.isSameItemSameComponents(found[0], target),
                "Funnel extract found " + found[0] + " instead of " + target);
        bench.measure("B8e", "Filtered funnel extract (simulated), plain item filter, unstackable item", 3, 20,
                null,
                () -> found[0] = handler.scanOnly(unstackable.getItem(), () -> ItemHelper.extract(handler,
                        stack -> ItemStack.isSameItemSameComponents(stack, unstackable), true)));
        helper.assertTrue(ItemStack.isSameItemSameComponents(found[0], unstackable) && found[0].getCount() == 1,
                "Funnel extract found " + found[0] + " instead of one " + unstackable);

        // B8f/B8g: B8 and B8c as a funnel with a list filter runs them, through InvManipulationBehaviourMixin: the
        // bridge works out once which slots the filter passes, and the scan skips the rest.
        FilterItemStack targetList = FilterItemStack.of(listFilter(target));
        Predicate<ItemStack> targetTest = stack -> targetList.test(helper.getLevel(), stack);
        bench.measure("B8f", "Filtered funnel extract (simulated), list filter, item in the middle", 3, 20, null,
                () -> found[0] = handler.scanMatching(targetList, targetTest,
                        () -> ItemHelper.extract(handler, targetTest, true)));
        helper.assertTrue(ItemStack.isSameItemSameComponents(found[0], target),
                "Funnel extract found " + found[0] + " instead of " + target);
        FilterItemStack unstackableList = FilterItemStack.of(listFilter(unstackable));
        Predicate<ItemStack> unstackableTest = stack -> unstackableList.test(helper.getLevel(), stack);
        bench.measure("B8g", "Filtered funnel extract (simulated), list filter, unstackable item", 3, 20, null,
                () -> found[0] = handler.scanMatching(unstackableList, unstackableTest,
                        () -> ItemHelper.extract(handler, unstackableTest, true)));
        helper.assertTrue(ItemStack.isSameItemSameComponents(found[0], unstackable) && found[0].getCount() == 1,
                "Funnel extract found " + found[0] + " instead of one " + unstackable);
        // B8h: the first extract after the filter is set, which tests every slot's item against it once.
        FilterItemStack[] fresh = new FilterItemStack[1];
        bench.measure("B8h", "Filtered funnel extract (simulated), list filter, first extract after setting it", 3,
                20,
                () -> fresh[0] = FilterItemStack.of(listFilter(target)),
                () -> found[0] = handler.scanMatching(fresh[0], stack -> fresh[0].test(helper.getLevel(), stack),
                        () -> ItemHelper.extract(handler, stack -> fresh[0].test(helper.getLevel(), stack), true)));
        helper.assertTrue(ItemStack.isSameItemSameComponents(found[0], target),
                "Funnel extract found " + found[0] + " instead of " + target);
        LargeNetwork.clearOutgoing(packager);
    }

    /**
     * @return a list filter for exactly {@code item}, components included
     */
    private static ItemStack listFilter(ItemStack item) {
        ItemStack filter = new ItemStack(AllItems.FILTER.get());
        filter.set(AllDataComponents.FILTER_ITEMS, ItemContainerContents.fromItems(List.of(item.copyWithCount(1))));
        filter.set(AllDataComponents.FILTER_ITEMS_RESPECT_NBT, true);
        return filter;
    }

    static PackagingRequest request(ItemStack item, int count) {
        return PackagingRequest.create(item.copyWithCount(1), count, "bench", 0, new MutableBoolean(true), 0, 1,
                null);
    }

    /**
     * Packages {@code requests} the way {@code LogisticsManager.performPackageRequests} does.
     *
     * @return how many items the Packager's outgoing packages hold afterwards
     */
    static int packageOrder(PackagerBlockEntity packager, List<PackagingRequest> requests) {
        List<PackagingRequest> queue = new ArrayList<>(requests);
        for (int i = 0; i < 100 && !queue.isEmpty(); i++) {
            packager.attemptToSend(queue);
        }
        int total = 0;
        List<ItemStack> boxes = new ArrayList<>();
        if (!packager.heldBox.isEmpty()) {
            boxes.add(packager.heldBox);
        }
        for (BigItemStack queued : packager.queuedExitingPackages) {
            for (int i = 0; i < queued.count; i++) {
                boxes.add(queued.stack);
            }
        }
        for (ItemStack packed : boxes) {
            ItemStackHandler contents = PackageItem.getContents(packed);
            for (int slot = 0; slot < contents.getSlots(); slot++) {
                total += contents.getStackInSlot(slot).getCount();
            }
        }
        return total;
    }
}
