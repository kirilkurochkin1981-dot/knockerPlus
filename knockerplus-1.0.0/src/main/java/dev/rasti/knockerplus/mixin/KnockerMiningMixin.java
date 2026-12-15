package dev.rasti.knockerplus.mixin;

import com.theneru.knocker.entity.KnockerHelp;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;

/**
 * Widens the horizontal scan area of AI Knocker's native mining routine from +-4 to +-8.
 * Bytecode check: tickMine contains exactly two bipush -4 and two iconst_4 (X and Z bounds).
 */
@Mixin(value = KnockerHelp.class, remap = false)
public abstract class KnockerMiningMixin {
    private static final int KNOCKERPLUS_MINING_RADIUS = 8;

    @ModifyConstant(method = "tickMine", constant = @Constant(intValue = -4), require = 1)
    private int knockerplus$extendNegativeScanBound(int original) {
        return -KNOCKERPLUS_MINING_RADIUS;
    }

    @ModifyConstant(method = "tickMine", constant = @Constant(intValue = 4), require = 1)
    private int knockerplus$extendPositiveScanBound(int original) {
        return KNOCKERPLUS_MINING_RADIUS;
    }
}
