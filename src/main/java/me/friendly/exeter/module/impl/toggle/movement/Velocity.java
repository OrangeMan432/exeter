package me.friendly.exeter.module.impl.toggle.movement;

import me.friendly.api.event.Listener;
import me.friendly.exeter.events.PacketEvent;
import me.friendly.exeter.logging.DebugLogger;
import me.friendly.exeter.module.ModuleType;
import me.friendly.exeter.module.ToggleableModule;
import net.minecraft.network.protocol.game.ClientboundAddEntityMotionPacket;
import net.minecraft.network.protocol.game.ClientboundDamageEventPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.world.phys.Vec3;

public class Velocity extends ToggleableModule {

  private static final double MIN_KNOCKBACK_MOTION_SQUARED = 0.04;
  // Walking velocity-sync packets top out near sprint speed (~0.28); true knockback is >= 0.4.
  private static final double LARGE_KNOCKBACK_MOTION_SQUARED = 0.16;
  private static final long DAMAGE_WINDOW_MS = 500L;

  private long lastSelfDamageMs = Long.MIN_VALUE;
  private int passedMotionLogCount;
  // PacketEvents fire on the netty thread before packets reach the main thread, so player.hurtTime
  // (set by the damage-event handler) still reads 0 when the velocity packet is decided. Track
  // damage at the packet layer instead.
  private final Listener<PacketEvent> packetListener =
      new Listener<PacketEvent>("velocity_packet") {
        @Override
        public void call(PacketEvent event) {
          if (minecraft.player == null) return;

          if (event.getPacket() instanceof ClientboundDamageEventPacket damage) {
            if (damage.entityId() == minecraft.player.getId()) {
              lastSelfDamageMs = System.currentTimeMillis();
            }
            return;
          }

          int entityId;
          Vec3 motion;
          String source;
          if (event.getPacket() instanceof ClientboundSetEntityMotionPacket packet) {
            entityId = packet.id();
            motion = packet.movement();
            source = "set entity motion";
          } else if (event.getPacket() instanceof ClientboundAddEntityMotionPacket packet) {
            entityId = packet.id();
            motion = packet.impulse();
            source = "add entity motion";
          } else {
            return;
          }
          if (entityId != minecraft.player.getId()) return;

          double motionSquared = motion.x * motion.x + motion.y * motion.y + motion.z * motion.z;
          long damageAgeMs =
              lastSelfDamageMs == Long.MIN_VALUE
                  ? Long.MAX_VALUE
                  : System.currentTimeMillis() - lastSelfDamageMs;
          boolean recentDamage = damageAgeMs < DAMAGE_WINDOW_MS || minecraft.player.hurtTime > 0;
          boolean knockback =
              motionSquared >= LARGE_KNOCKBACK_MOTION_SQUARED
                  || (recentDamage && motionSquared >= MIN_KNOCKBACK_MOTION_SQUARED);
          if (knockback) {
            cancelMotion(event, source, motion);
            DebugLogger.get()
                .log(
                    getLabel(),
                    DebugLogger.Level.INFO,
                    "motionSquared="
                        + motionSquared
                        + " damageAgeMs="
                        + damageAgeMs
                        + " hurtTime="
                        + minecraft.player.hurtTime);
          } else if (motionSquared >= MIN_KNOCKBACK_MOTION_SQUARED
              && passedMotionLogCount++ < 100) {
            DebugLogger.get()
                .logFile(
                    getLabel(),
                    "passed "
                        + source
                        + " at "
                        + format(motion)
                        + " motionSquared="
                        + motionSquared
                        + " damageAgeMs="
                        + damageAgeMs
                        + " hurtTime="
                        + minecraft.player.hurtTime);
          }
        }
      };

  public Velocity() {
    super("Velocity", new String[] {"velocity", "velocity-cancel"}, 0xFF0000, ModuleType.MOVEMENT);
    setDescription("Reduces or cancels knockback from attacks.");
    this.listeners.add(packetListener);
  }

  @Override
  protected void onEnable() {
    super.onEnable();
    DebugLogger.get().log(getLabel(), DebugLogger.Level.INFO, "enabled");
  }

  @Override
  protected void onDisable() {
    super.onDisable();
    DebugLogger.get().log(getLabel(), DebugLogger.Level.INFO, "disabled");
  }

  private void cancelMotion(PacketEvent event, String source, Vec3 motion) {
    event.setCanceled(true);
    DebugLogger.get()
        .log(
            getLabel(),
            DebugLogger.Level.INFO,
            "cancelled " + source + " at " + format(motion) + " blocks per tick");
  }

  private static String format(Vec3 motion) {
    return round(motion.x) + ", " + round(motion.y) + ", " + round(motion.z);
  }

  private static double round(double value) {
    return Math.round(value * 1000.0) / 1000.0;
  }
}
