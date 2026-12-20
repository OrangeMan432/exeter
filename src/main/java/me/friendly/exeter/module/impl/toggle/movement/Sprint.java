package me.friendly.exeter.module.impl.toggle.movement;

import me.friendly.api.event.Listener;
import me.friendly.api.event.Stage;
import me.friendly.exeter.events.TickEvent;
import me.friendly.exeter.logging.DebugLogger;
import me.friendly.exeter.module.ModuleType;
import me.friendly.exeter.module.ToggleableModule;
import me.friendly.exeter.properties.Property;
import net.minecraft.client.player.LocalPlayer;

public class Sprint extends ToggleableModule {

  private final Property<Boolean> omni = new Property<>(false, "Omnidirectional");

  public boolean isOmni() {
    return omni.getValue();
  }

  public Sprint() {
    super("Sprint", new String[] {"sprint", "autosprint"}, 0xFF0000, ModuleType.MOVEMENT);
    setDescription("Automatically sprints in the direction you are moving.");
    offerProperties(omni);
    omni.setDescription("Sprint in all directions, not just forward.");

    this.listeners.add(
        new Listener<TickEvent>("sprint_tick") {
          @Override
          public void call(TickEvent event) {
            if (event.getStage() != Stage.PRE) return;
            Sprint.this.onTick();
          }
        });
  }

  @Override
  protected void onEnable() {
    super.onEnable();
    DebugLogger.get()
        .log(getLabel(), DebugLogger.Level.INFO, "enabled, omnidirectional=" + omni.getValue());
  }

  @Override
  protected void onDisable() {
    super.onDisable();
    if (minecraft.player != null) {
      minecraft.player.setSprinting(false);
    }
    DebugLogger.get().log(getLabel(), DebugLogger.Level.INFO, "disabled");
  }

  /** Mirrors vanilla sprint eligibility so the server sees the same stop conditions. */
  public boolean canSprint(LocalPlayer player) {
    if (player.isMobilityRestricted() || player.isUsingItem() || player.isMovingSlowly())
      return false;
    if (player.isPassenger() && !player.getVehicle().canSprint()) return false;
    if (!player.getFoodData().hasEnoughFood() && !player.getAbilities().mayfly) return false;
    return player.getAbilities().flying || !player.isInShallowWater();
  }

  private void onTick() {
    if (minecraft.player == null || minecraft.player.isUsingItem()) return;

    boolean moving;
    if (omni.getValue()) {
      moving =
          minecraft.player.input.hasForwardImpulse()
              || minecraft.player.input.keyPresses.left()
              || minecraft.player.input.keyPresses.right()
              || minecraft.player.input.keyPresses.backward();
    } else {
      moving = minecraft.player.input.hasForwardImpulse();
    }

    boolean clearToSprint =
        canSprint(minecraft.player)
            && (!minecraft.player.horizontalCollision || minecraft.player.minorHorizontalCollision);
    if (moving && clearToSprint) {
      minecraft.player.setSprinting(true);
    } else {
      minecraft.player.setSprinting(false);
    }
  }
}
