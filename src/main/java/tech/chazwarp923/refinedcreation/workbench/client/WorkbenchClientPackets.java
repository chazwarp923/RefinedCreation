package tech.chazwarp923.refinedcreation.workbench.client;

import java.util.List;
import java.util.Objects;

import javax.annotation.Nullable;

import com.simibubi.create.content.logistics.BigItemStack;

import net.minecraft.client.Minecraft;
import net.minecraft.core.GlobalPos;
import net.minecraft.world.entity.player.Player;
import net.neoforged.neoforge.network.PacketDistributor;
import tech.chazwarp923.refinedcreation.workbench.LogisticsWorkbenchMenu;
import tech.chazwarp923.refinedcreation.workbench.StockView;
import tech.chazwarp923.refinedcreation.workbench.WorkbenchPackets.StatusPayload;
import tech.chazwarp923.refinedcreation.workbench.WorkbenchPackets.StockDeltaPayload;
import tech.chazwarp923.refinedcreation.workbench.WorkbenchPackets.StockPayload;
import tech.chazwarp923.refinedcreation.workbench.WorkbenchPackets.StockRequestPayload;

/**
 * Client-side handlers for the Logistics Workbench payloads. This is kept apart from {@code WorkbenchPackets}
 * so dedicated servers never load it.
 */
public final class WorkbenchClientPackets {
    /**
     * The last stock list received, and the workbench it came from. Reopening that workbench shows it straight
     * away, as Create's Stock Keeper does, and the server, which kept the same list, sends only what changed.
     */
    @Nullable
    private static GlobalPos lastStockSource;
    private static List<BigItemStack> lastStock = List.of();
    private static boolean lastTuned;
    /** The server's number for {@link #lastStock}, or -1 if it's not one the server could have kept. */
    private static int lastSequence = -1;
    /**
     * The sorted list the last screen showed, for {@link #lastStockSource}, so a reopened screen doesn't sort the
     * whole stock again. Its names are in {@link #lastViewLanguage}.
     */
    @Nullable
    private static StockView lastView;
    @Nullable
    private static String lastViewLanguage;

    private WorkbenchClientPackets() {
    }

    public static void handleStock(StockPayload payload) {
        LogisticsWorkbenchMenu menu = openMenu(payload.containerId());
        if (menu != null) {
            menu.receiveStock(payload.tuned(), payload.stock(), payload.sequence());
            remember(source(menu), payload.stock(), payload.tuned(), payload.sequence());
        }
    }

    /**
     * Applies a stock delta to the list this menu holds. Unchanged entries stay the same objects, which the
     * screen's stock list recognises cheaply. If the delta is for another list, or doesn't fit this one, asks
     * for the whole stock again and ignores deltas until it arrives.
     */
    public static void handleStockDelta(StockDeltaPayload payload) {
        LogisticsWorkbenchMenu menu = openMenu(payload.containerId());
        if (menu == null) {
            return;
        }
        int sequence = menu.getStockSequence();
        if (sequence < 0) {
            // Already waiting for the whole stock.
            return;
        }
        List<BigItemStack> updated = payload.delta().sequence() == sequence
                ? payload.delta().apply(menu.getStock())
                : null;
        if (updated == null) {
            menu.forgetStockSequence();
            lastSequence = -1;
            PacketDistributor.sendToServer(new StockRequestPayload(menu.containerId, -1));
            return;
        }
        menu.receiveStockDelta(updated, payload.delta(), sequence + 1);
        remember(source(menu), updated, menu.isTuned(), sequence + 1);
    }

    private static void remember(@Nullable GlobalPos source, List<BigItemStack> stock, boolean tuned,
                                 int sequence) {
        if (!Objects.equals(source, lastStockSource)) {
            lastView = null;
        }
        lastStockSource = source;
        lastStock = stock;
        lastTuned = tuned;
        lastSequence = sequence;
    }

    /**
     * Called when the screen opens: shows the remembered stock if it's from this workbench, and asks the server
     * for the current stock, or for what changed since the remembered one.
     *
     * @return the stock list view to use: the last screen's if it showed this workbench, so it needn't sort the
     * remembered stock again
     */
    public static StockView onScreenOpened(LogisticsWorkbenchMenu menu) {
        GlobalPos source = source(menu);
        String language = Minecraft.getInstance().getLanguageManager().getSelected();
        int held = -1;
        if (menu.getStockVersion() == 0 && source != null && source.equals(lastStockSource)) {
            menu.receiveStock(lastTuned, lastStock, lastSequence);
            held = lastSequence;
        } else {
            lastView = null;
        }
        PacketDistributor.sendToServer(new StockRequestPayload(menu.containerId, held));
        if (lastView == null || !language.equals(lastViewLanguage)) {
            lastView = new StockView();
            lastViewLanguage = language;
        }
        return lastView;
    }

    /**
     * Forgets the remembered stock, on leaving a world or server.
     */
    public static void forget() {
        lastStockSource = null;
        lastStock = List.of();
        lastSequence = -1;
        lastView = null;
        lastViewLanguage = null;
        StockView.forgetNames();
    }

    @Nullable
    private static GlobalPos source(LogisticsWorkbenchMenu menu) {
        Player player = Minecraft.getInstance().player;
        return player == null ? null : GlobalPos.of(player.level().dimension(), menu.getPos());
    }

    public static void handleStatus(StatusPayload payload) {
        LogisticsWorkbenchMenu menu = openMenu(payload.containerId());
        if (menu != null) {
            menu.receiveStatus(payload.message());
        }
    }

    private static LogisticsWorkbenchMenu openMenu(int containerId) {
        Player player = Minecraft.getInstance().player;
        if (player != null && player.containerMenu instanceof LogisticsWorkbenchMenu menu
                && menu.containerId == containerId) {
            return menu;
        }
        return null;
    }
}
