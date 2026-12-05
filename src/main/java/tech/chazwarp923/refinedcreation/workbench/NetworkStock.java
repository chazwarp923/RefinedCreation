package tech.chazwarp923.refinedcreation.workbench;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import javax.annotation.Nullable;

import com.simibubi.create.api.packager.InventoryIdentifier;
import com.simibubi.create.content.logistics.BigItemStack;
import com.simibubi.create.content.logistics.packager.InventorySummary;
import com.simibubi.create.content.logistics.packagerLink.LogisticallyLinkedBehaviour;
import com.simibubi.create.content.logistics.packagerLink.LogisticsManager;

import net.minecraft.world.item.ItemStack;
import tech.chazwarp923.refinedcreation.mixin.LogisticsManagerAccessor;

/**
 * How many of a few items a logistics network holds, without building the network's whole stock summary.
 * <p>
 * An order reads one to nine counts, but {@link LogisticsManager#getSummaryOfNetwork} merges every link's summary
 * into one first, which on a network with a Logistics Bridge means thousands of entries. This reads each link's
 * own summary instead, which Create caches and reads again anyway to fill the order, and counts as the merged
 * summary would: each inventory once, however many links present it.
 * <p>
 * If the network's summary was already built this tick it is used as it is, since it also deducts what was ordered
 * earlier in the tick.
 */
final class NetworkStock {
    @Nullable
    private final UUID frequency;
    @Nullable
    private final InventorySummary built;
    @Nullable
    private List<InventorySummary> links;

    /**
     * @param frequency the network, or {@code null} for none, which holds nothing
     */
    NetworkStock(@Nullable UUID frequency) {
        this.frequency = frequency;
        this.built = frequency == null ? InventorySummary.EMPTY
                : LogisticsManager.ACCURATE_SUMMARIES.getIfPresent(frequency);
    }

    /**
     * @return how many of {@code stack} the network holds, as {@code getSummaryOfNetwork(frequency, true)} would
     * count them
     */
    int countOf(ItemStack stack) {
        if (built != null) {
            return built.getCountOf(stack);
        }
        int total = 0;
        boolean found = false;
        for (InventorySummary link : links()) {
            int count = link.getCountOf(stack);
            if (count == 0) {
                continue;
            }
            // As InventorySummary.add merges them: once an entry reaches INF it stops growing.
            if (!found) {
                total = count;
                found = true;
            } else if (total < BigItemStack.INF) {
                total += count;
            }
        }
        return total;
    }

    private List<InventorySummary> links() {
        if (links == null) {
            links = new ArrayList<>();
            // As LogisticsManager.createSummaryOfNetwork: an inventory presented by several links counts once.
            Set<InventoryIdentifier> counted = new HashSet<>();
            for (LogisticallyLinkedBehaviour link : LogisticallyLinkedBehaviour.getAllPresent(frequency, false)) {
                InventoryIdentifier inventory = LogisticsManagerAccessor.refinedcreation$getInventoryIdentifierFromLink(link);
                if (inventory != null && !counted.add(inventory)) {
                    continue;
                }
                InventorySummary summary = link.getSummary(null);
                if (summary != InventorySummary.EMPTY) {
                    links.add(summary);
                }
            }
        }
        return links;
    }
}
