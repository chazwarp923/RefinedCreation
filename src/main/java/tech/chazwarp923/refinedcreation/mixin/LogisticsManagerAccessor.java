package tech.chazwarp923.refinedcreation.mixin;

import javax.annotation.Nullable;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

import com.simibubi.create.api.packager.InventoryIdentifier;
import com.simibubi.create.content.logistics.packagerLink.LogisticallyLinkedBehaviour;
import com.simibubi.create.content.logistics.packagerLink.LogisticsManager;

/**
 * Lets the workbench count a network's stock link by link the way Create merges it.
 */
@Mixin(value = LogisticsManager.class, remap = false)
public interface LogisticsManagerAccessor {
    @Invoker("getInventoryIdentifierFromLink")
    @Nullable
    static InventoryIdentifier refinedcreation$getInventoryIdentifierFromLink(LogisticallyLinkedBehaviour link) {
        throw new AssertionError();
    }
}
