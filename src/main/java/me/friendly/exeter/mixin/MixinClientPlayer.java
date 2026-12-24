package me.friendly.exeter.mixin;

import me.friendly.api.event.Stage;
import me.friendly.exeter.core.Exeter;
import me.friendly.exeter.events.TickEvent;
import me.friendly.exeter.module.Module;
import me.friendly.exeter.module.impl.toggle.movement.Sprint;
import me.friendly.exeter.module.impl.toggle.movement.TargetStrafe;
import me.friendly.exeter.util.PlayerUtil;
import net.minecraft.client.player.LocalPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = LocalPlayer.class)
public class MixinClientPlayer {

  @Inject(method = "tick", at = @At("HEAD"))
  public void onTick(CallbackInfo info) {
    Exeter.getInstance().getEventManager().dispatch(new TickEvent(Stage.PRE));
    // Interactions must be sent before vanilla's movement packet for this tick. Grim flags
    // attacks and placements that arrive after a movement packet but before a transaction.
    PlayerUtil.flushSpoofedActions();
  }

  @Inject(method = "tick", at = @At("RETURN"))
  public void onTickReturn(CallbackInfo info) {
    Exeter.getInstance().getEventManager().dispatch(new TickEvent(Stage.POST));
  }

  // After vanilla computes the movement axes for this tick, TargetStrafe may replace them with
  // the orbit direction; travel later this same tick then consumes the steered axes.
  @Inject(method = "applyInput", at = @At("RETURN"))
  private void onApplyInput(CallbackInfo info) {
    Module module = Exeter.getInstance().getModuleManager().getModuleByAlias("targetstrafe");
    if (module instanceof TargetStrafe strafe && strafe.isRunning()) {
      strafe.applyStrafeInput();
    }
  }

  @Inject(method = "sendChanges", at = @At("RETURN"))
  public void onSendChangesReturn(CallbackInfo info) {
    PlayerUtil.releaseSpoofedActions();
  }

  @Inject(method = "shouldStopRunSprinting", at = @At("HEAD"), cancellable = true)
  private void onShouldStopRunSprinting(CallbackInfoReturnable<Boolean> cir) {
    Module module = Exeter.getInstance().getModuleManager().getModuleByAlias("sprint");
    if (module instanceof Sprint sprint && sprint.isRunning() && sprint.isOmni()) {
      LocalPlayer player = (LocalPlayer) (Object) this;
      boolean moving =
          player.input.hasForwardImpulse()
              || player.input.keyPresses.left()
              || player.input.keyPresses.right()
              || player.input.keyPresses.backward();
      boolean clearToSprint =
          sprint.canSprint(player)
              && (!player.horizontalCollision || player.minorHorizontalCollision);
      if (moving && clearToSprint) {
        cir.setReturnValue(false);
      }
    }
  }
}
