package dev.rasti.knockerplus.mixin;

import com.theneru.knocker.entity.KnockerEntity;
import com.theneru.knocker.entity.KnockerHelp;
import dev.rasti.knockerplus.core.KnockerPlusHost;
import dev.rasti.knockerplus.core.TaskManager;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.registry.RegistryWrapper;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;

/**
 * The single hook into AI Knocker. Methods are targeted by name only, so the injections do not
 * depend on mapping-specific descriptors of the third-party class.
 */
@Mixin(KnockerHelp.class)
public abstract class KnockerHelpMixin implements KnockerPlusHost {
    @Shadow @Final private KnockerEntity knocker;
    @Shadow @Final private List<ItemStack> carried;

    @Unique private TaskManager knockerplus$manager;

    @Override
    public TaskManager knockerplus$manager() {
        if (knockerplus$manager == null) {
            knockerplus$manager = new TaskManager(knocker, (KnockerHelp) (Object) this, carried);
        }
        return knockerplus$manager;
    }

    @Inject(method = "handleChat", at = @At("HEAD"), cancellable = true)
    private void knockerplus$onChat(PlayerEntity player, String message, CallbackInfoReturnable<String> cir) {
        TaskManager m = knockerplus$manager();
        if (m.isInternal()) return; // a task is calling AI Knocker's own command
        String reply = m.handleChat(player, message);
        if (reply != null) cir.setReturnValue(reply);
    }

    /** RETURN (not TAIL) so early returns inside KnockerHelp.tick are covered too. */
    @Inject(method = "tick", at = @At("RETURN"), cancellable = true)
    private void knockerplus$onTick(PlayerEntity player, CallbackInfoReturnable<Boolean> cir) {
        if (knocker.getWorld().isClient) return;
        if (knockerplus$manager().tick(player)) cir.setReturnValue(true);
    }

    @Inject(method = "writeNbt", at = @At("TAIL"))
    private void knockerplus$save(NbtCompound nbt, RegistryWrapper.WrapperLookup lookup, CallbackInfo ci) {
        nbt.put("knockerplus", knockerplus$manager().save());
    }

    @Inject(method = "readNbt", at = @At("TAIL"))
    private void knockerplus$load(NbtCompound nbt, RegistryWrapper.WrapperLookup lookup, CallbackInfo ci) {
        if (nbt.contains("knockerplus")) knockerplus$manager().load(nbt.getCompound("knockerplus"));
    }
}
