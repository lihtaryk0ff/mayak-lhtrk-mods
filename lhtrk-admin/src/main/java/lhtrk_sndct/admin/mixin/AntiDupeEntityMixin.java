package lhtrk_sndct.admin.mixin;

import lhtrk_sndct.admin.LhtrkAdminMod;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.animal.equine.AbstractChestedHorse;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.entity.vehicle.boat.AbstractChestBoat;
import net.minecraft.world.entity.vehicle.minecart.AbstractMinecartContainer;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.HopperMenu;
import net.minecraft.world.inventory.HorseInventoryMenu;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Entity.class)
public abstract class AntiDupeEntityMixin {

    @Shadow
    public abstract Level level();

    @Inject(method = "canUsePortal", at = @At("HEAD"), cancellable = true)
    private void lhtrk$blockDupePortals(boolean ignorePassenger, CallbackInfoReturnable<Boolean> cir) {
        Entity self = (Entity) (Object) this;

        // Block gravity-block duping (sand, gravel, concrete powder, dragon egg, anvils, etc.) via portals
        if (LhtrkAdminMod.isBlockGravityPortalDupe() && self instanceof FallingBlockEntity) {
            cir.setReturnValue(false);
            return;
        }

        // Prevent container-entity portal dupes (donkey/mule/llama, chest boat, chest/hopper minecart)
        if (LhtrkAdminMod.isBlockEntityContainerPortalDupe()
                && (self instanceof AbstractChestedHorse || self instanceof AbstractChestBoat || self instanceof AbstractMinecartContainer)
                && this.level() instanceof ServerLevel serverLevel) {
            for (ServerPlayer sp : serverLevel.players()) {
                if (sp.distanceToSqr(self) <= 100.0 && sp.containerMenu != sp.inventoryMenu) {
                    if ((self instanceof AbstractChestedHorse && sp.containerMenu instanceof HorseInventoryMenu)
                            || (self instanceof AbstractChestBoat && sp.containerMenu instanceof ChestMenu)
                            || (self instanceof AbstractMinecartContainer && (sp.containerMenu instanceof ChestMenu || sp.containerMenu instanceof HopperMenu))) {
                        sp.closeContainer();
                    }
                }
            }
        }
    }
}
