package tech.chazwarp923.refinedcreation.mixin;

import java.util.function.Predicate;

import javax.annotation.Nullable;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.simibubi.create.Create;
import com.simibubi.create.api.registry.CreateBuiltInRegistries;
import com.simibubi.create.content.logistics.box.PackageItem;
import com.simibubi.create.content.logistics.filter.FilterItemStack;
import com.simibubi.create.content.logistics.filter.FilterItemStack.AttributeFilterItemStack;
import com.simibubi.create.content.logistics.filter.FilterItemStack.ListFilterItemStack;
import com.simibubi.create.content.logistics.item.filter.attribute.ItemAttribute;
import com.simibubi.create.foundation.blockEntity.behaviour.filtering.FilteringBehaviour;
import com.simibubi.create.foundation.blockEntity.behaviour.inventory.InvManipulationBehaviour;
import com.simibubi.create.foundation.item.ItemHelper;
import com.simibubi.create.foundation.item.ItemHelper.ExtractionCountMode;

import net.createmod.catnip.data.Pair;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.items.IItemHandler;
import tech.chazwarp923.refinedcreation.bridge.NetworkItemHandler;

/**
 * A funnel (or other filtered extractor) pulling from a Logistics Bridge walks every slot, one per item type in the
 * network. When its filter can only pass some items, the bridge shows the other items' slots as empty for the
 * duration, so the walk skips them. Create's extraction itself is unchanged.
 * <ul>
 * <li>A single plain item matches by item alone, so only that item's slots are left.</li>
 * <li>For a list or attribute filter, the bridge works out once which slots it passes, then reuses that until the
 * filter, the network's item types or the game's data change.</li>
 * </ul>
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
            FilteringBehaviour filtering = refinedcreation$filtering();
            FilterItemStack filter = filtering == null ? null
                    : ((FilteringBehaviourAccessor) filtering).refinedcreation$getFilter();
            if (filter != null && !filter.isEmpty()) {
                ItemStack only = refinedcreation$onlyMatch(filter);
                if (!only.isEmpty()) {
                    return handler.scanOnly(only.getItem(), () -> original.call(inv, test, mode, amount, simulate));
                }
                if (refinedcreation$ignoresCount(filter)) {
                    return handler.scanMatching(filter, filtering::test,
                            () -> original.call(inv, test, mode, amount, simulate));
                }
            }
        }
        return original.call(inv, test, mode, amount, simulate);
    }

    /**
     * @return the block's filter, if it's one whose test is exactly its {@link FilterItemStack}'s
     */
    @Nullable
    private FilteringBehaviour refinedcreation$filtering() {
        FilteringBehaviour filtering = ((InvManipulationBehaviour) (Object) this).blockEntity
                .getBehaviour(FilteringBehaviour.TYPE);
        // Subclasses (sided filters, table cloths) may test differently; an inactive filter passes everything.
        if (filtering == null || filtering.getClass() != FilteringBehaviour.class || !filtering.isActive()) {
            return null;
        }
        return filtering;
    }

    /**
     * @return the filter item, if the filter can only pass stacks of that item, otherwise empty
     */
    private static ItemStack refinedcreation$onlyMatch(FilterItemStack filter) {
        // List and attribute filters are subclasses. A plain filter passes stacks of its item, whatever their
        // components (FilterItem.testDirect), except that any package passes a package filter.
        if (filter.getClass() != FilterItemStack.class || PackageItem.isPackage(filter.item())) {
            return ItemStack.EMPTY;
        }
        return filter.item();
    }

    /**
     * @return whether the filter passes or fails a stack whatever its count, so that a slot's item decides it: true
     * of plain and list filters, and of attribute filters using only Create's own attributes, none of which read
     * the count. Other mods' attributes and filter kinds might.
     */
    private static boolean refinedcreation$ignoresCount(FilterItemStack filter) {
        if (filter.getClass() == FilterItemStack.class) {
            return true;
        }
        if (filter instanceof ListFilterItemStack list && filter.getClass() == ListFilterItemStack.class) {
            for (FilterItemStack contained : list.containedItems) {
                if (!refinedcreation$ignoresCount(contained)) {
                    return false;
                }
            }
            return true;
        }
        if (filter instanceof AttributeFilterItemStack attributes
                && filter.getClass() == AttributeFilterItemStack.class) {
            for (Pair<ItemAttribute, Boolean> test : attributes.attributeTests) {
                ResourceLocation type = CreateBuiltInRegistries.ITEM_ATTRIBUTE_TYPE.getKey(test.getFirst().getType());
                if (type == null || !Create.ID.equals(type.getNamespace())) {
                    return false;
                }
            }
            return true;
        }
        return false;
    }
}
