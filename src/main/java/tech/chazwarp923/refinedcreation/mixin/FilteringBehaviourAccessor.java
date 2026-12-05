package tech.chazwarp923.refinedcreation.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import com.simibubi.create.content.logistics.filter.FilterItemStack;
import com.simibubi.create.foundation.blockEntity.behaviour.filtering.FilteringBehaviour;

/**
 * Lets {@code InvManipulationBehaviourMixin} see what kind of filter a block has.
 */
@Mixin(value = FilteringBehaviour.class, remap = false)
public interface FilteringBehaviourAccessor {
    @Accessor("filter")
    FilterItemStack refinedcreation$getFilter();
}
