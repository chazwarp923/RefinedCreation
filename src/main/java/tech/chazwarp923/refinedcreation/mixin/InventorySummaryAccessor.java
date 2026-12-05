package tech.chazwarp923.refinedcreation.mixin;

import java.util.List;
import java.util.Map;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import com.simibubi.create.content.logistics.BigItemStack;
import com.simibubi.create.content.logistics.packager.InventorySummary;

import net.minecraft.world.item.Item;

/**
 * Lets {@code SummaryMerge} and the bridge keep a summary's total count right when they fill the summary directly,
 * and size its map for the number of items to come.
 */
@Mixin(value = InventorySummary.class, remap = false)
public interface InventorySummaryAccessor {
    @Accessor("totalCount")
    void refinedcreation$setTotalCount(int totalCount);

    @Accessor("items")
    void refinedcreation$setItems(Map<Item, List<BigItemStack>> items);
}
