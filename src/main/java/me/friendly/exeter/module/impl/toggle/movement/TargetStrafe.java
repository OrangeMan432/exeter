package me.friendly.exeter.module.impl.toggle.movement;

import me.friendly.exeter.core.Exeter;
import me.friendly.exeter.logging.DebugLogger;
import me.friendly.exeter.module.ModuleType;
import me.friendly.exeter.module.ToggleableModule;
import me.friendly.exeter.properties.NumberProperty;
import me.friendly.exeter.properties.Property;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.Blocks;

/**
 * Orbits the nearest target at Preferred Distance by steering the movement input axes toward the
 * orbit direction. Velocity magnitude and movement physics stay with vanilla (and Speed when
 * enabled); this module only chooses the direction. Flips orbit direction when stuck on a wall.
 */
public class TargetStrafe extends ToggleableModule {

  private final NumberProperty<Integer> targetRange =
      new NumberProperty<Integer>(20, 0, 256, "Target Range");
  private final Property<Boolean> jump = new Property<Boolean>(true, "Jump");
  private final Property<Boolean> antiStuck = new Property<Boolean>(true, "Anti Stuck");
  private final NumberProperty<Double> preferredDistance =
      new NumberProperty<Double>(1.0, 0.0, 10.0, "Preferred Distance");
  private final NumberProperty<Double> maxDistance =
      new NumberProperty<Double>(10.0, 1.0, 32.0, "Max Distance");
  private final NumberProperty<Double> turnAmount =
      new NumberProperty<Double>(5.0, 1.0, 90.0, "Turn Amount");

  private int direction = 1;
  private boolean wasHorizontalCollision;
  private String lastTargetKey;

  public TargetStrafe() {
    super("TargetStrafe", new String[] {"targetstrafe", "strafe"}, 0x00FF00, ModuleType.MOVEMENT);
    setDescription("Orbits the nearest player.");
    offerProperties(targetRange, jump, antiStuck, preferredDistance, maxDistance, turnAmount);
    targetRange.setDescription("Nearest targetable player within this many blocks.");
    jump.setDescription("Hop while orbiting.");
    antiStuck.setDescription("Flip orbit direction when stuck against a wall.");
    preferredDistance.setDescription("Orbit ring radius around the target.");
    maxDistance.setDescription("Past this range, run straight at the target instead.");
    turnAmount.setDescription("Degrees steered inward or outward per tick to hold the ring.");
  }

  @Override
  protected void onEnable() {
    super.onEnable();
    direction = 1;
    wasHorizontalCollision = false;
    lastTargetKey = null;
    DebugLogger.get()
        .log(
            getLabel(),
            DebugLogger.Level.INFO,
            "enabled: targetRange="
                + targetRange.getValue()
                + ", preferredDistance="
                + preferredDistance.getValue()
                + ", maxDistance="
                + maxDistance.getValue()
                + ", turnAmount="
                + turnAmount.getValue()
                + ", jump="
                + jump.getValue()
                + ", antiStuck="
                + antiStuck.getValue());
  }

  @Override
  protected void onDisable() {
    super.onDisable();
    lastTargetKey = null;
    wasHorizontalCollision = false;
    DebugLogger.get().log(getLabel(), DebugLogger.Level.WARN, "disabled");
  }

  @Override
  public String getTag() {
    return lastTargetKey;
  }

  /**
   * Called from the applyInput hook after vanilla computes the movement axes for this tick.
   * Replaces the axes with the orbit direction expressed relative to the camera yaw, so vanilla
   * travel (and Speed, which reads the same axes) produces movement along the ring without this
   * module touching velocity or speed itself.
   */
  public void applyStrafeInput() {
    if (minecraft.level == null || minecraft.player == null || minecraft.player.isDeadOrDying()) {
      return;
    }
    Player target = findTarget();
    if (target == null || isLiquid() || inWeb()) {
      lastTargetKey = null;
      wasHorizontalCollision = minecraft.player.horizontalCollision;
      return;
    }
    String targetKey = target.getName().getString();
    if (!targetKey.equals(lastTargetKey)) {
      lastTargetKey = targetKey;
      DebugLogger.get().log(getLabel(), DebugLogger.Level.INFO, "target=" + targetKey);
    }

    boolean colliding = minecraft.player.horizontalCollision;
    if (antiStuck.getValue() && colliding && !wasHorizontalCollision) {
      direction = -direction;
    }
    wasHorizontalCollision = colliding;

    double dx = target.getX() - minecraft.player.getX();
    double dz = target.getZ() - minecraft.player.getZ();
    float yaw = (float) Math.toDegrees(Math.atan2(dz, dx)) - 90.0F;
    float orbitYaw = yaw + 90.0F * direction;
    double distance = Math.sqrt(dx * dx + dz * dz);
    if (distance < maxDistance.getValue()) {
      if (distance > preferredDistance.getValue()) {
        orbitYaw -= turnAmount.getValue() * direction;
      } else if (distance < preferredDistance.getValue()) {
        orbitYaw += turnAmount.getValue() * direction;
      }
    } else {
      orbitYaw = yaw;
    }

    double angle = Math.toRadians(orbitYaw + 90.0);
    double worldX = Math.cos(angle);
    double worldZ = Math.sin(angle);

    // Invert the input-to-world mapping vanilla and Speed use:
    // worldX = -sin(yaw) * zza + cos(yaw) * xxa, worldZ = cos(yaw) * zza + sin(yaw) * xxa.
    double yawRad = Math.toRadians(minecraft.player.getYRot());
    double sin = Math.sin(yawRad);
    double cos = Math.cos(yawRad);
    minecraft.player.zza = (float) (-sin * worldX + cos * worldZ);
    minecraft.player.xxa = (float) (cos * worldX + sin * worldZ);

    if (jump.getValue() && minecraft.player.onGround()) {
      minecraft.player.jumpFromGround();
    }
  }

  private Player findTarget() {
    Player best = null;
    double bestDist = targetRange.getValue();
    for (Player player : minecraft.level.players()) {
      if (player == minecraft.player || !player.isAlive()) continue;
      if (!Exeter.getInstance().getFriendManager().isTargetable(player.getName().getString())) {
        continue;
      }
      double dist = minecraft.player.distanceTo(player);
      if (dist < bestDist) {
        bestDist = dist;
        best = player;
      }
    }
    return best;
  }

  private boolean isLiquid() {
    return minecraft.player.isInWater() || minecraft.player.isInLava();
  }

  private boolean inWeb() {
    for (BlockPos pos :
        BlockPos.betweenClosed(
            BlockPos.containing(
                minecraft.player.getBoundingBox().minX,
                minecraft.player.getBoundingBox().minY,
                minecraft.player.getBoundingBox().minZ),
            BlockPos.containing(
                minecraft.player.getBoundingBox().maxX,
                minecraft.player.getBoundingBox().maxY,
                minecraft.player.getBoundingBox().maxZ))) {
      if (minecraft.level.getBlockState(pos).is(Blocks.COBWEB)) return true;
    }
    return false;
  }
}
