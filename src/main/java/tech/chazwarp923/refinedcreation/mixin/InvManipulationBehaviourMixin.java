package tech.chazwarp923.refinedcreation.mixin;

import java.util.function.Predicate;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.simibubi.create.content.logistics.box.PackageItem;
import com.simibubi.create.content.logistics.filter.FilterItemStack;
import com.simibubi.create.foundation.blockEntity.behaviour.filtering.FilteringBehaviour;
import com.simibubi.create.foundation.blockEntity.behaviour.inventory.InvManipulationBehaviour;
import com.simibubi.create.foundation.item.ItemHelper;
import com.simibubi.create.foundation.item.ItemHelper.ExtractionCountMode;

import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.items.IItemHandler;
import tech.chazwarp923.refinedcreation.bridge.NetworkItemHandler;

/**
 * A funnel (or other filtered extractor) pulling from a Logistics Bridge walks every slot, one per item type in the
 * network. When its filter is a single plain item, which matches by item alone, no slot of another item can pass,
 * so the bridge shows those slots as empty for the duration. Create's extraction itself is unchanged.
 */
@Mixin(value = InvManipulationBehaviour.class, remap = false)
public abstract class InvManipulationBehaviourMixin {
    @WrapOperation(method = "extract(Lcom/simibubi/create/foundation/item/ItemHelper$ExtractionCountMode;ILjava/util/function/Predicate;)Lnet/minecraft/world/item/ItemStack;",
            at = @At(value = "INVOKE",
                    target = "Lcom/simibubi/create/foundation/item/ItemHelper;extract(Lnet/neoforged/neoforge/items/IItemHandler;Ljava/util/function/Predicate;Lcom/simibubi/create/foundation/item/ItemHelper$ExtractionCountMode;IZ)Lnet/minecraft/world/item/ItemStack;"))
    private ItemStack refinedcreation$scanOnlyFilteredItem(IItemHandler inv, Predicate<ItemStack> test,
                                                           ExtractionCountMode mode, int amount, boolean simulate,
                                                           Operation<ItemStack> original) {
        if (inv instanceof NetworkItemHandler handler) {
            ItemStack only = refinedcreation$onlyMatch();
            if (!only.isEmpty()) {
                return handler.scanOnly(only.getItem(), () -> original.call(inv, test, mode, amount, simulate));
            }
        }
        return original.call(inv, test, mode, amount, simulate);
    }

    /**
     * @return the filter item, if the block's filter can only pass stacks of that item, otherwise empty
     */
    private ItemStack refinedcreation$onlyMatch() {
        FilteringBehaviour filtering = ((InvManipulationBehaviour) (Object) this).blockEntity
                .getBehaviour(FilteringBehaviour.TYPE);
        // Subclasses (sided filters, table cloths) may test differently; an inactive filter passes everything.
        if (filtering == null || filtering.getClass() != FilteringBehaviour.class || !filtering.isActive()) {
            return ItemStack.EMPTY;
        }
        FilterItemStack filter = ((FilteringBehaviourAccessor) filtering).refinedcreation$getFilter();
        // List and attribute filters are subclasses. A plain filter passes stacks of its item, whatever their
        // components (FilterItem.testDirect), except that any package passes a package filter.
        if (filter == null || filter.getClass() != FilterItemStack.class || filter.isEmpty()
                || PackageItem.isPackage(filter.item())) {
            return ItemStack.EMPTY;
        }
        return filter.item();
    }
}
