package tech.chazwarp923.refinedcreation;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.createmod.ponder.foundation.PonderIndex;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.neoforge.client.gui.ConfigurationScreen;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.RegisterClientReloadListenersEvent;
import net.neoforged.neoforge.client.event.RegisterMenuScreensEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;
import tech.chazwarp923.refinedcreation.ponder.RefinedCreationPonderPlugin;
import tech.chazwarp923.refinedcreation.registry.ModMenus;
import tech.chazwarp923.refinedcreation.workbench.StockView;
import tech.chazwarp923.refinedcreation.workbench.client.LogisticsWorkbenchScreen;
import tech.chazwarp923.refinedcreation.workbench.client.WorkbenchClientPackets;

@Mod(value = RefinedCreation.MODID, dist = Dist.CLIENT)
public class RefinedCreationClient {
    public RefinedCreationClient(IEventBus modEventBus, ModContainer container) {
        container.registerConfig(ModConfig.Type.CLIENT, ClientConfig.SPEC);
        PonderIndex.addPlugin(new RefinedCreationPonderPlugin());
        container.registerExtensionPoint(IConfigScreenFactory.class, ConfigurationScreen::new);
        modEventBus.addListener(RefinedCreationClient::registerScreens);
        NeoForge.EVENT_BUS.addListener((ClientPlayerNetworkEvent.LoggingOut event) -> WorkbenchClientPackets.forget());
        // The stock list's kept item names: a language or resource pack change can rename items.
        modEventBus.addListener((RegisterClientReloadListenersEvent event) -> event.registerReloadListener(
                (ResourceManagerReloadListener) resources -> StockView.forgetNames()));
    }

    private static void registerScreens(RegisterMenuScreensEvent event) {
        event.register(ModMenus.LOGISTICS_WORKBENCH.get(), LogisticsWorkbenchScreen::new);
    }
}
