package me.friendly.exeter.module.impl.toggle.client;

import me.friendly.api.event.Listener;
import me.friendly.exeter.events.PacketEvent;
import me.friendly.exeter.logging.DebugLogger;
import me.friendly.exeter.module.ModuleType;
import me.friendly.exeter.module.ToggleableModule;
import me.friendly.exeter.properties.EnumProperty;
import me.friendly.exeter.properties.Property;
import me.friendly.exeter.util.PlayerUtil;

/** Global anticheat compatibility settings used by modules and movement/rotation hooks. */
public final class Anticheat extends ToggleableModule {

  public enum Mode {
    VANILLA,
    NCP,
    GRIM
  }

  private static Anticheat instance;
  private static boolean moveFixLogged;

  private final EnumProperty<Mode> mode = new EnumProperty<>(Mode.VANILLA, "Mode", "m");
  private final Property<Boolean> movementFix =
      new Property<>(false, "MovementFix", "movefix", "mf");

  public Anticheat() {
    super("Anticheat", new String[] {"anticheat", "ac"}, 0xFFAA55, ModuleType.CLIENT);
    instance = this;
    setDescription(
        "Global anticheat compatibility: movement fix for rotations and Vanilla/NCP/Grim module"
            + " behavior.");
    this.offerProperties(mode, movementFix);
    mode.setDescription(
        "Global anticheat mode used by modules. NCP-specific modes are only implemented where"
            + " noted.");
    movementFix.setDescription(
        "Adjusts movement while silently rotating so server-side movement matches spoofed"
            + " rotations.");
    this.listeners.add(
        new Listener<PacketEvent>("anticheat_packet") {
          @Override
          public void call(PacketEvent event) {
            if (movementFix.getValue()) PlayerUtil.spoofMovement(event);
          }
        });
  }

  @Override
  protected void onEnable() {
    super.onEnable();
    moveFixLogged = false;
    PlayerUtil.resetSpoofState();
    DebugLogger.get()
        .log(
            getLabel(),
            DebugLogger.Level.INFO,
            "enabled: mode=" + mode.getValue() + ", movementFix=" + movementFix.getValue());
  }

  @Override
  protected void onDisable() {
    super.onDisable();
    moveFixLogged = false;
    PlayerUtil.resetSpoofState();
    DebugLogger.get()
        .log(
            getLabel(),
            DebugLogger.Level.INFO,
            "disabled: mode=" + mode.getValue() + ", movementFix=" + movementFix.getValue());
  }

  @Override
  public String getTag() {
    return mode.getValue().name();
  }

  public static Anticheat get() {
    return instance;
  }

  public static Mode getMode() {
    Anticheat anticheat = get();
    if (anticheat == null || !anticheat.isRunning()) return Mode.VANILLA;
    return anticheat.mode.getValue();
  }

  public static boolean isGrim() {
    return getMode() == Mode.GRIM;
  }

  public static boolean isNcp() {
    return getMode() == Mode.NCP;
  }

  public static boolean isMovementFixEnabled() {
    Anticheat anticheat = get();
    return anticheat != null && anticheat.isRunning() && anticheat.movementFix.getValue();
  }

  /** Logged once per activation from the travel hook, so diagnostics stay off the per-tick path. */
  public static void logMovementFixApplied(float originalYaw, float originalPitch) {
    if (moveFixLogged) return;
    moveFixLogged = true;
    DebugLogger.get()
        .log(
            "Anticheat",
            DebugLogger.Level.INFO,
            "movement fix applied: yaw="
                + originalYaw
                + " -> "
                + PlayerUtil.getSpoofYaw()
                + ", pitch="
                + originalPitch
                + " -> "
                + PlayerUtil.getSpoofPitch());
  }

  public Mode getCurrentMode() {
    return mode.getValue();
  }

  public boolean isMovementFix() {
    return movementFix.getValue();
  }
}
