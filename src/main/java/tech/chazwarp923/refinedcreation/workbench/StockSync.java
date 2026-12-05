package tech.chazwarp923.refinedcreation.workbench;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

import javax.annotation.Nullable;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.simibubi.create.api.packager.InventoryIdentifier;
import com.simibubi.create.content.logistics.packager.InventorySummary;
import com.simibubi.create.content.logistics.packagerLink.LogisticallyLinkedBehaviour;
import com.simibubi.create.content.logistics.packagerLink.LogisticsManager;

import net.minecraft.core.GlobalPos;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import tech.chazwarp923.refinedcreation.mixin.LogisticsManagerAccessor;
import tech.chazwarp923.refinedcreation.workbench.LogisticsWorkbenchMenu.StockSnapshot;
import tech.chazwarp923.refinedcreation.workbench.WorkbenchPackets.StockDeltaPayload;
import tech.chazwarp923.refinedcreation.workbench.WorkbenchPackets.StockPayload;

/**
 * The server side of one workbench screen's stock list: what its client was last sent, and what the network looked
 * like then, so a periodic sync can tell cheaply that nothing changed.
 * <p>
 * Each link's Packager keeps returning the same {@link InventorySummary} object until its inventory reports a new
 * version, and no one changes a link's summary once made: merging into a network summary copies its entries. So
 * if every link returns the same objects as at the last sync, the network holds what it held then, and the sync can
 * stop without building the network summary. Inventories that don't report versions return a new summary every
 * time, so a network with one of them is simply checked in full, as before.
 */
public final class StockSync {
    /**
     * Network summaries built for a sync, with the link summaries they were built from, so several screens on one
     * network share a build.
     */
    private static final Cache<UUID, Built> BUILT = CacheBuilder.newBuilder()
            .expireAfterAccess(1, TimeUnit.MINUTES)
            .build();
    private static final List<InventorySummary> NO_LINKS = List.of();

    /**
     * Per player, the sync of the last workbench screen they closed, so reopening it can send a delta against
     * the list their client kept rather than the whole list again.
     */
    private static final Map<UUID, Retained> RETAINED = new HashMap<>();

    private record Built(List<InventorySummary> links, InventorySummary summary) {
    }

    private record Retained(GlobalPos workbench, StockSync sync) {
    }

    @Nullable
    private StockSnapshot lastSent;
    private boolean lastTuned;
    @Nullable
    private UUID lastFrequency;
    private List<InventorySummary> lastLinks = NO_LINKS;
    /**
     * The number of the stock list the client holds, so it can tell whether a delta is for that list. It starts
     * at random, so a list from another screen is unlikely to carry the same number.
     */
    private int sequence = ThreadLocalRandom.current().nextInt(1 << 30);

    /**
     * @param force send the whole list, even if it's what the client was last sent
     * @return what to send the client, or {@code null} if it already has the current stock
     */
    @Nullable
    public CustomPacketPayload sync(LogisticsWorkbenchBlockEntity workbench, int containerId, boolean force) {
        if (!force && lastSent == null) {
            // The screen asks for the stock as it opens, saying what list it kept: wait for that.
            return null;
        }
        UUID frequency = workbench.getFrequency();
        List<InventorySummary> links = frequency == null ? NO_LINKS : linkSummaries(frequency);
        if (!force && lastSent != null && Objects.equals(frequency, lastFrequency) && sameObjects(links, lastLinks)) {
            return null;
        }
        InventorySummary summary = frequency == null ? InventorySummary.EMPTY : networkSummary(frequency, links);
        lastFrequency = frequency;
        lastLinks = links;
        boolean tuned = frequency != null;
        if (force || lastSent == null || tuned != lastTuned) {
            lastSent = LogisticsWorkbenchMenu.snapshotStock(summary);
            lastTuned = tuned;
            sequence++;
            return new StockPayload(containerId, sequence, tuned, lastSent.stacks());
        }
        StockDelta.Result result = StockDelta.compute(summary, lastSent);
        lastSent = result.stock();
        if (result.delta().isEmpty()) {
            return null;
        }
        // The client applies this to the list it holds, numbered sequence, and then holds the next one.
        StockDeltaPayload payload = new StockDeltaPayload(containerId, result.delta().withSequence(sequence));
        sequence++;
        return payload;
    }

    /**
     * @return the number of the stock list the client holds, if it's up to date with this sync
     */
    public int sequence() {
        return sequence;
    }

    /**
     * Keeps {@code sync}, the sync of a screen {@code player} just closed on {@code workbench}, in place of any
     * kept before.
     */
    public static void retain(UUID player, GlobalPos workbench, StockSync sync) {
        if (sync.lastSent != null) {
            RETAINED.put(player, new Retained(workbench, sync));
        }
    }

    /**
     * Takes back the sync kept for {@code player}, if it's for the list their client says it kept.
     *
     * @param heldSequence the number of the list the client kept, or -1 if none
     * @param frequency    the workbench's frequency now: a retuned workbench needs a whole list
     * @return the sync to carry on with, or {@code null} if the client needs the whole list
     */
    @Nullable
    public static StockSync resume(UUID player, GlobalPos workbench, int heldSequence, @Nullable UUID frequency) {
        Retained retained = RETAINED.remove(player);
        if (retained == null || heldSequence < 0 || !retained.workbench().equals(workbench)
                || retained.sync().sequence != heldSequence
                || !Objects.equals(retained.sync().lastFrequency, frequency)) {
            return null;
        }
        return retained.sync();
    }

    /**
     * Drops what's kept for {@code player}, or for everyone if {@code null}.
     */
    public static void forget(@Nullable UUID player) {
        if (player == null) {
            RETAINED.clear();
        } else {
            RETAINED.remove(player);
        }
    }

    /**
     * @return each link's own summary, as {@code LogisticsManager.createSummaryOfNetwork} reads them: an inventory
     * presented by several links once
     */
    private static List<InventorySummary> linkSummaries(UUID frequency) {
        List<InventorySummary> links = new ArrayList<>();
        Set<InventoryIdentifier> counted = new HashSet<>();
        for (LogisticallyLinkedBehaviour link : LogisticallyLinkedBehaviour.getAllPresent(frequency, false)) {
            InventoryIdentifier inventory = LogisticsManagerAccessor.refinedcreation$getInventoryIdentifierFromLink(link);
            if (inventory != null && !counted.add(inventory)) {
                continue;
            }
            links.add(link.getSummary(null));
        }
        return links;
    }

    /**
     * @return the network summary for exactly these link summaries
     */
    private static InventorySummary networkSummary(UUID frequency, List<InventorySummary> links) {
        Built built = BUILT.getIfPresent(frequency);
        if (built != null && sameObjects(built.links(), links)) {
            return built.summary();
        }
        // Create's cached summary may be up to a second older than these links: build it again from them, which
        // also brings the cache up to date for everyone else on the network.
        LogisticsManager.SUMMARIES.invalidate(frequency);
        InventorySummary summary = LogisticsManager.getSummaryOfNetwork(frequency, false);
        BUILT.put(frequency, new Built(links, summary));
        return summary;
    }

    private static boolean sameObjects(List<InventorySummary> a, List<InventorySummary> b) {
        if (a.size() != b.size()) {
            return false;
        }
        for (int i = 0; i < a.size(); i++) {
            if (a.get(i) != b.get(i)) {
                return false;
            }
        }
        return true;
    }
}
