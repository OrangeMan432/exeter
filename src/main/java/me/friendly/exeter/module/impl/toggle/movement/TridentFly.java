package me.friendly.exeter.module.impl.toggle.movement;

import me.friendly.api.event.Listener;
import me.friendly.api.event.Stage;
import me.friendly.exeter.events.PacketEvent;
import me.friendly.exeter.events.TickEvent;
import me.friendly.exeter.logging.DebugLogger;
import me.friendly.exeter.module.ModuleType;
import me.friendly.exeter.module.ToggleableModule;
import me.friendly.exeter.module.impl.toggle.client.Anticheat;
import me.friendly.exeter.properties.EnumProperty;
import me.friendly.exeter.properties.NumberProperty;
import me.friendly.exeter.properties.Property;
import me.friendly.exeter.util.PlayerUtil;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Riptide flight powered by the Grim CompensatedWorld duplicate-sequence desync: a water bucket
 * placement prediction is orphaned in Grim's compensated world by a second predicting packet
 * reusing the same sequence, leaving a permanent ghost water cell Grim still believes in after the
 * real water is scooped back up. The module then repeatedly charges and releases a riptide trident
 * from that ghost water.
 */
public class TridentFly extends ToggleableModule {

  /** Mirrors ElytraFly's yaw lock: how the launch direction is chosen. */
  public enum YawLock {
    NONE,
    SMART,
    SIMPLE
  }

  private enum Phase {
    AIM_ORPHAN,
    AIM_WATER,
    SETUP,
    SCOOP,
    CHARGE,
    COOLDOWN,
    WAIT_LAND
  }

  private final NumberProperty<Double> pitch =
      new NumberProperty<Double>(-35.0, -90.0, 90.0, "Pitch", "pitch");
  private final EnumProperty<YawLock> yawLockMode =
      new EnumProperty<>(YawLock.SMART, "Yaw Lock", "yawlock");
  private final NumberProperty<Double> yaw =
      new NumberProperty<Double>(0.0, 0.0, 360.0, "Yaw", "yaw");
  private final NumberProperty<Double> power =
      new NumberProperty<Double>(2.2, 0.5, 4.0, "Power", "power");
  private final NumberProperty<Integer> chargeTicks =
      new NumberProperty<Integer>(10, 1, 40, "Charge Ticks", "charge");
  private final NumberProperty<Integer> throwDelay =
      new NumberProperty<Integer>(8, 0, 40, "Throw Delay", "delay");
  private final Property<Boolean> scoopWater = new Property<Boolean>(true, "Scoop Water", "scoop");
  private final Property<Boolean> manualVelocity =
      new Property<Boolean>(true, "Manual Velocity", "manualvel");
  private final Property<Boolean> repeat = new Property<Boolean>(true, "Repeat", "repeat");

  private Phase phase = Phase.SETUP;
  private int phaseTicks;
  private int waterSlot = -1;
  private BlockPos waterPos;
  private boolean chargeStarted;
  private int chargeAge;
  private boolean manualPushAllowed;
  private boolean ghostReady;
  private boolean chargedInRealWater;
  private boolean scoopedMidCharge;
  private Phase scoopNext = Phase.CHARGE;
  private float lockedYaw;
  private boolean yawCaptured;

  public TridentFly() {
    super("TridentFly", new String[] {"tridentfly", "tfly"}, 0x33CCFF, ModuleType.MOVEMENT);
    setDescription("Riptide flight using a ghost-water desync (Grim).");
    yaw.visibleWhen(() -> yawLockMode.getValue() == YawLock.SIMPLE);
    offerProperties(
        pitch,
        yawLockMode,
        yaw,
        power,
        chargeTicks,
        throwDelay,
        scoopWater,
        manualVelocity,
        repeat);
    pitch.setDescription("Launch pitch in degrees (negative looks up).");
    yawLockMode.setDescription("How launch facing direction is controlled.");
    yaw.setDescription("Fixed facing direction for Simple yaw lock.");
    power.setDescription("Velocity applied on release when vanilla did not launch you.");
    chargeTicks.setDescription("Ticks to hold the trident charge before releasing.");
    throwDelay.setDescription("Ticks between riptide throws while airborne.");
    scoopWater.setDescription(
        "On Grim, scoop the placed water mid-charge (after the server registered the charge)"
            + " to refill the bucket and release from ghost water.");
    manualVelocity.setDescription("Apply riptide velocity manually if the client did not.");
    repeat.setDescription("Rebuild the ghost water after landing and keep cycling.");
    this.listeners.add(
        new Listener<TickEvent>("tridentfly_tick") {
          @Override
          public void call(TickEvent event) {
            if (event.getStage() != Stage.PRE) return;
            onTick();
          }
        });
    // Server metadata updates cancel the client using state mid-charge, which makes vanilla
    // send an early RELEASE_USE_ITEM that ends the server-side charge before it can launch.
    // Suppress those early releases; the intentional release at full charge goes through.
    this.listeners.add(
        new Listener<PacketEvent>("tridentfly_packet") {
          @Override
          public void call(PacketEvent event) {
            if (event.isSending()) {
              if (event.getPacket()
                  instanceof net.minecraft.network.protocol.game.ServerboundUseItemPacket use) {
                DebugLogger.get()
                    .logFile(
                        getLabel(),
                        "use packet sent seq=" + use.sequence() + " hand=" + use.hand());
              }
              if (event.getPacket() instanceof ServerboundPlayerActionPacket action
                  && action.getAction() == ServerboundPlayerActionPacket.Action.RELEASE_USE_ITEM) {
                boolean suppress =
                    phase == Phase.CHARGE && chargeAge < Math.max(16, chargeTicks.getValue());
                DebugLogger.get()
                    .logFile(
                        getLabel(),
                        "release packet "
                            + (suppress ? "SUPPRESSED" : "sent")
                            + " age="
                            + chargeAge
                            + " phase="
                            + phase);
                if (suppress) {
                  event.setCanceled(true);
                }
              }
              return;
            }
            if (minecraft.player != null
                && event.getPacket()
                    instanceof
                    net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket motion
                && motion.id() == minecraft.player.getId()) {
              DebugLogger.get()
                  .logFile(getLabel(), "server velocity packet motion=" + round(motion.movement()));
            }
          }
        });
  }

  @Override
  protected void onEnable() {
    super.onEnable();
    phase = Phase.AIM_ORPHAN;
    phaseTicks = 0;
    chargeStarted = false;
    ghostReady = false;
    manualPushAllowed = false;
    yawCaptured = false;
    if (!Anticheat.isGrim()) {
      DebugLogger.get()
          .log(
              getLabel(),
              DebugLogger.Level.WARN,
              "enabled but Anticheat mode is "
                  + Anticheat.getMode()
                  + " (this exploit only works on Grim)");
    }
    DebugLogger.get()
        .log(
            getLabel(),
            DebugLogger.Level.INFO,
            "enabled: pitch="
                + pitch.getValue()
                + ", yawLock="
                + yawLockMode.getValue()
                + ", yaw="
                + yaw.getValue()
                + ", power="
                + power.getValue()
                + ", chargeTicks="
                + chargeTicks.getValue()
                + ", throwDelay="
                + throwDelay.getValue()
                + ", scoopWater="
                + scoopWater.getValue()
                + ", manualVelocity="
                + manualVelocity.getValue()
                + ", repeat="
                + repeat.getValue());
  }

  @Override
  protected void onDisable() {
    super.onDisable();
    if (minecraft.player != null) {
      minecraft.options.keyUse.setDown(false);
      if (minecraft.player.isUsingItem()) {
        minecraft.player.stopUsingItem();
      }
    }
    DebugLogger.get().log(getLabel(), DebugLogger.Level.WARN, "disabled");
  }

  @Override
  public String getTag() {
    return phase.name();
  }

  private void onTick() {
    if (minecraft.player == null || minecraft.level == null) return;
    if (minecraft.player.isDeadOrDying() || minecraft.player.isPassenger()) return;
    if (minecraft.player.getAbilities().flying) return;
    phaseTicks++;
    switch (phase) {
      case AIM_ORPHAN -> tickAimOrphan();
      case AIM_WATER -> tickAimWater();
      case SETUP -> tickSetup();
      case SCOOP -> tickScoop();
      case CHARGE -> tickCharge();
      case COOLDOWN -> tickCooldown();
      case WAIT_LAND -> tickWaitLand();
    }
  }

  /**
   * One-tick prep: aim at the orphan block so its rotation becomes last-tick look. Grim raycasts
   * queued places against current and last rotations, letting the next tick's water and orphan
   * placements both hit their targets despite aiming at different blocks.
   */
  private void tickAimOrphan() {
    if (!hasGroundBelow()) {
      // High altitude with a gentle fall: skip the orphan aim and go straight to water aim;
      // setup will air-place a block below the feet instead.
      if (minecraft.player.getDeltaMovement().y < 0
          && minecraft.player.getDeltaMovement().y > -1.5) {
        lockedYaw = minecraft.player.getYRot();
        setPhase(Phase.AIM_WATER);
      }
      return;
    }
    // Capture the player's own facing before the setup aims overwrite it; the launch direction
    // locks to this (Smart snaps it to 45-degree steps, like ElytraFly). Landed/descent
    // transitions capture earlier (before scoop aims can pollute it); this is the enable path.
    if (!yawCaptured) {
      lockedYaw = minecraft.player.getYRot();
      yawCaptured = true;
    }
    BlockPos feet = minecraft.player.blockPosition();
    BlockPos orphanCell = findOrphanCell(feet);
    if (orphanCell == null) {
      setPhase(Phase.AIM_WATER);
      return;
    }
    BlockHitResult hit = hitAgainst(orphanCell);
    if (hit == null) {
      setPhase(Phase.AIM_WATER);
      return;
    }
    BlockPos clicked = hit.getBlockPos();
    Vec3 target = new Vec3(clicked.getX() + 0.5, clicked.getY() + 0.5, clicked.getZ() + 0.5);
    PlayerUtil.setRotation(PlayerUtil.getYaw(target), PlayerUtil.getPitch(target));
    DebugLogger.get()
        .logFile(
            getLabel(),
            "aiming at orphan block "
                + clicked.toShortString()
                + " for cell "
                + orphanCell.toShortString());
    setPhase(Phase.AIM_WATER);
  }

  /**
   * One-tick prep: aim straight down at the below-feet block so the flying packet carries that
   * rotation into the placement tick. The server raycasts bucket placement from its last known
   * rotation, so this is what makes real water land at the feet cell server-side.
   */
  private void tickAimWater() {
    BlockPos below = minecraft.player.blockPosition().below();
    // With ground below, aim at its center; midair, aim one cell deeper so the flying rotation
    // also covers the air-place hit box used in setup.
    BlockPos aimBlock = hasGroundBelow() ? below : below.below();
    Vec3 target = new Vec3(aimBlock.getX() + 0.5, aimBlock.getY() + 0.5, aimBlock.getZ() + 0.5);
    PlayerUtil.setRotation(PlayerUtil.getYaw(target), PlayerUtil.getPitch(target));
    DebugLogger.get().logFile(getLabel(), "aiming at water block " + aimBlock.toShortString());
    setPhase(Phase.SETUP);
  }

  /** Places water at the feet cell and orphans its Grim prediction with a duplicate sequence. */
  private void tickSetup() {
    boolean groundBelow = hasGroundBelow();
    if (!groundBelow
        && !(minecraft.player.getDeltaMovement().y < 0
            && minecraft.player.getDeltaMovement().y > -1.5)) {
      return;
    }
    BlockPos feet = minecraft.player.blockPosition();
    if (minecraft.player.isInWaterOrRain()) {
      // Real water (natural, or placed by us last hop): go straight to throwing; the server
      // launches from it, so no manual push.
      manualPushAllowed = false;
      setPhase(Phase.CHARGE);
      return;
    }
    manualPushAllowed = false;
    int tridentSlot = findRiptideTrident();
    waterSlot = PlayerUtil.findInHotbar(stack -> stack.is(Items.WATER_BUCKET));
    int orphanSlot = findOrphanBlockSlot();
    BlockPos below = feet.below();
    boolean feetFree =
        minecraft.level.getBlockState(feet).isAir()
            || minecraft.level.getBlockState(feet).canBeReplaced();
    boolean belowSolid = !minecraft.level.getBlockState(below).canBeReplaced();
    boolean airplace = !groundBelow;
    if (tridentSlot == -1
        || waterSlot == -1
        || orphanSlot == -1
        || !feetFree
        || (groundBelow && !belowSolid)) {
      DebugLogger.get()
          .log(
              getLabel(),
              DebugLogger.Level.WARN,
              "cannot set up ghost water: tridentSlot="
                  + tridentSlot
                  + ", waterSlot="
                  + waterSlot
                  + ", orphanSlot="
                  + orphanSlot
                  + ", feetFree="
                  + feetFree
                  + ", belowSolid="
                  + belowSolid
                  + " at feet="
                  + feet.toShortString());
      setRunning(false);
      return;
    }

    // 1) Place water at the feet cell through gameMode.useItem (the air-use path buckets use in
    // 26.x). Grim predicts the placement from the USE_ITEM packet under its sequence; that
    // prediction is what the duplicate-sequence orphan below leaves behind as ghost water.
    // Grim raycasts placements from the eye, so aim steeply down at the clicked block first or
    // RotationPlace flags and cancels the placements.
    waterPos = feet.immutable();
    int origSlot = minecraft.player.getInventory().getSelectedSlot();
    BlockPos orphanCell = findOrphanCell(feet);
    Vec3 aimPoint = new Vec3(below.getX() + 0.5, below.getY() + 0.5, below.getZ() + 0.5);
    PlayerUtil.setRotation(PlayerUtil.getYaw(aimPoint), PlayerUtil.getPitch(aimPoint));
    if (airplace) {
      swapTo(orphanSlot);
      boolean placed = PlayerUtil.airPlaceBlock(below, Direction.UP, getLabel());
      if (!placed) {
        DebugLogger.get()
            .log(
                getLabel(),
                DebugLogger.Level.WARN,
                "air-place below feet failed at " + below.toShortString());
        setRunning(false);
        return;
      }
      DebugLogger.get().logFile(getLabel(), "airplaced block at " + below.toShortString());
    }
    swapTo(waterSlot);
    // Manual-style sequence: a real crosshair useItemOn first (PASS for buckets, but it puts the
    // interaction packet on the wire like a human click), then the air use that actually places.
    BlockHitResult clipHit = crosshairHit(net.minecraft.world.level.ClipContext.Fluid.NONE);
    if (clipHit != null) {
      minecraft.gameMode.useItemOn(minecraft.player, InteractionHand.MAIN_HAND, clipHit);
    }
    var placeResult = minecraft.gameMode.useItem(minecraft.player, InteractionHand.MAIN_HAND);
    PlayerUtil.swingHand();
    int sequence = currentSequence();
    DebugLogger.get()
        .logFile(
            getLabel(),
            "water placement result="
                + placeResult
                + " sequence="
                + sequence
                + " held="
                + minecraft.player.getMainHandItem().getItem()
                + "x"
                + minecraft.player.getMainHandItem().getCount()
                + " feetState="
                + minecraft.level.getBlockState(waterPos));
    if (sequence < 0) {
      DebugLogger.get()
          .log(
              getLabel(),
              DebugLogger.Level.WARN,
              "water placed but prediction sequence unreadable, orphan step skipped");
    }

    // 2) Immediately place a spare block beside the feet reusing the same sequence. Grim's
    // stopPredicting overwrites the water prediction under this sequence without reverting it,
    // orphaning the ghost water cell permanently.
    ghostReady = false;
    if (orphanCell != null && sequence >= 0) {
      swapTo(orphanSlot);
      BlockHitResult orphanHit = hitAgainst(orphanCell);
      if (orphanHit != null) {
        ghostReady = true;
        sendUseItemOn(orphanHit, sequence);
        PlayerUtil.swingHand();
        DebugLogger.get()
            .logFile(
                getLabel(),
                "orphan block placed at "
                    + orphanCell.toShortString()
                    + " reusing sequence="
                    + sequence);
      }
    } else if (orphanCell == null) {
      DebugLogger.get()
          .log(getLabel(), DebugLogger.Level.WARN, "no orphan cell found next to feet=" + feet);
    }
    restoreSlot(origSlot);
    syncSequence(sequence);

    DebugLogger.get()
        .log(
            getLabel(),
            DebugLogger.Level.INFO,
            "ghost water placed at "
                + waterPos.toShortString()
                + " sequence="
                + sequence
                + ", waterSlot="
                + waterSlot
                + ", orphanSlot="
                + orphanSlot);
    setPhase(Phase.CHARGE);
  }

  /** Picks the real water back up (when enabled); Grim keeps the ghost cell prediction. */
  private void tickScoop() {
    if (phaseTicks < 1) return;
    StringBuilder hotbar = new StringBuilder();
    for (int i = 0; i < 9; i++) {
      var stack = minecraft.player.getInventory().getItem(i);
      if (!stack.isEmpty()) {
        if (hotbar.length() > 0) hotbar.append(", ");
        hotbar
            .append(i)
            .append('=')
            .append(BuiltInRegistries.ITEM.getKey(stack.getItem()))
            .append('x')
            .append(stack.getCount());
      }
    }
    DebugLogger.get()
        .logFile(
            getLabel(),
            "hotbar at scoop: "
                + hotbar
                + ", waterCell="
                + minecraft.level.getBlockState(waterPos)
                + ", playerInWater="
                + minecraft.player.isInWater());
    // The placement ack may have rolled back our locally mimicked water; re-assert it so the
    // scoop raycast (BucketItem.use) sees the fluid client-side.
    minecraft.level.setBlock(
        waterPos, Fluids.WATER.defaultFluidState().createLegacyBlock(), Block.UPDATE_ALL);
    int slot = PlayerUtil.findInHotbar(stack -> stack.is(Items.BUCKET));
    if (slot == -1) {
      // The water bucket stack becomes an empty bucket in its slot after placing; if that slot
      // no longer holds a bucket either, skip scooping and throw from whatever water remains.
      DebugLogger.get()
          .log(
              getLabel(),
              DebugLogger.Level.WARN,
              "no empty bucket found to scoop ghost water at "
                  + (waterPos == null ? "?" : waterPos.toShortString())
                  + ", continuing anyway");
      setPhase(scoopNext);
      return;
    }
    int origSlot = minecraft.player.getInventory().getSelectedSlot();
    Vec3 scoopAim = new Vec3(waterPos.getX() + 0.5, waterPos.getY() + 0.5, waterPos.getZ() + 0.5);
    PlayerUtil.setRotation(PlayerUtil.getYaw(scoopAim), PlayerUtil.getPitch(scoopAim));
    swapTo(slot);
    // Manual-style scoop: crosshair useItemOn first (PASS for buckets), then air use whose
    // raycast performs the pickup on both client and server.
    BlockHitResult clipHit = crosshairHit(net.minecraft.world.level.ClipContext.Fluid.ANY);
    if (clipHit != null) {
      minecraft.gameMode.useItemOn(minecraft.player, InteractionHand.MAIN_HAND, clipHit);
    }
    var scoopResult = minecraft.gameMode.useItem(minecraft.player, InteractionHand.MAIN_HAND);
    DebugLogger.get().logFile(getLabel(), "scoop result=" + scoopResult);
    minecraft.level.setBlock(waterPos, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
    PlayerUtil.swingHand();
    restoreSlot(origSlot);
    DebugLogger.get()
        .log(
            getLabel(),
            DebugLogger.Level.INFO,
            "scooped water at " + waterPos.toShortString() + " with bucket slot=" + slot);
    setPhase(scoopNext);
  }

  private void tickCharge() {
    // Sprinting while using an item trips Grim MultiActions; vanilla stops sprint on use anyway.
    minecraft.player.setSprinting(false);
    int tridentSlot = findRiptideTrident();
    if (tridentSlot == -1) {
      DebugLogger.get()
          .log(getLabel(), DebugLogger.Level.WARN, "no riptide trident found in hotbar");
      setRunning(false);
      return;
    }
    if (!chargeStarted) {
      // The whole Grim ghost sequence depends on the charge starting in real water: only then
      // does the server register the use (metadata slowed state) that lets Grim add its
      // Trident velocity candidate at release after we scoop.
      chargedInRealWater = minecraft.player.isInWaterOrRain();
      scoopedMidCharge = false;
      if (chargedInRealWater) {
        // Landing in leftover placed water: retarget the scoop to the fluid cell actually
        // under the player instead of the stale setup cell.
        BlockPos feetNow = minecraft.player.blockPosition();
        for (BlockPos cell : new BlockPos[] {feetNow, feetNow.below()}) {
          if (!minecraft.level.getFluidState(cell).isEmpty()) {
            waterPos = cell.immutable();
            break;
          }
        }
      }
      swapTo(tridentSlot);
      PlayerUtil.setRotation(resolveYaw(), pitch.getValue().floatValue());
      // Hold the use key for the whole charge: vanilla auto-releases item use on the next tick
      // when the physical key is up, which would end the charge (and the server's) after 1 tick.
      minecraft.options.keyUse.setDown(true);
      minecraft.gameMode.useItem(minecraft.player, InteractionHand.MAIN_HAND);
      if (!minecraft.player.isUsingItem()) {
        // TridentItem.use refuses to start charging a riptide trident on dry land; force the
        // using state so release still sends the release packet Grim tracks.
        minecraft.player.startUsingItem(InteractionHand.MAIN_HAND);
        DebugLogger.get().logFile(getLabel(), "forced startUsingItem (client was dry)");
      }
      chargeStarted = true;
      chargeAge = 0;
      DebugLogger.get()
          .logFile(
              getLabel(),
              "charge started: tridentSlot="
                  + tridentSlot
                  + ", pitch="
                  + pitch.getValue()
                  + ", yaw="
                  + minecraft.player.getYRot()
                  + ", inRealWater="
                  + chargedInRealWater
                  + ", mode="
                  + Anticheat.getMode());
      return;
    }
    // Keep the locked yaw/pitch for the whole charge so the launch direction cannot drift.
    PlayerUtil.setRotation(resolveYaw(), pitch.getValue().floatValue());
    // Note: do not re-assert startUsingItem here. Each call sends another use packet, resetting
    // the server-side charge timer every tick so the release never reaches vanilla's minimum.
    // Vanilla needs a full 10-tick charge before a trident can be thrown. Track age ourselves:
    // the client's remaining-ticks counter gets zeroed when a server metadata update cancels our
    // forced using state, so it cannot be trusted for timing.
    chargeAge++;
    int releaseAge = Math.max(16, chargeTicks.getValue());
    // Grim ghost burst: a few ticks before release, scoop the real water with the empty bucket
    // and swap straight back to the trident, all between two flying packets. The server already
    // registered the charge (metadata slowed state Grim applies at transaction time), so the
    // release still earns Grim's Trident velocity candidate even though the water is gone
    // server-side by then. Slot-change clearing of that state only runs on flying packets,
    // which this same-tick burst never crosses.
    if (!scoopedMidCharge
        && Anticheat.isGrim()
        && scoopWater.getValue()
        && chargedInRealWater
        && chargeAge >= Math.max(11, releaseAge - 4)) {
      scoopMidCharge(tridentSlot);
    }
    if (chargeAge < releaseAge) return;
    releaseThrow();
    setPhase(Phase.COOLDOWN);
  }

  /** Scoops the placed water mid-charge in one packet burst, then swaps back to the trident. */
  private void scoopMidCharge(int tridentSlot) {
    scoopedMidCharge = true;
    if (waterPos == null || minecraft.level.getFluidState(waterPos).isEmpty()) return;
    int bucketSlot = PlayerUtil.findInHotbar(stack -> stack.is(Items.BUCKET));
    if (bucketSlot == -1) {
      DebugLogger.get()
          .log(
              getLabel(),
              DebugLogger.Level.WARN,
              "mid-charge scoop skipped, no empty bucket at water "
                  + waterPos.toShortString()
                  + " chargeAge="
                  + chargeAge);
      return;
    }
    Vec3 scoopAim = new Vec3(waterPos.getX() + 0.5, waterPos.getY() + 0.5, waterPos.getZ() + 0.5);
    PlayerUtil.setRotation(PlayerUtil.getYaw(scoopAim), PlayerUtil.getPitch(scoopAim));
    swapTo(bucketSlot);
    BlockHitResult clipHit = crosshairHit(net.minecraft.world.level.ClipContext.Fluid.ANY);
    if (clipHit != null) {
      minecraft.gameMode.useItemOn(minecraft.player, InteractionHand.MAIN_HAND, clipHit);
    }
    var scoopResult = minecraft.gameMode.useItem(minecraft.player, InteractionHand.MAIN_HAND);
    minecraft.level.setBlock(waterPos, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
    PlayerUtil.swingHand();
    swapTo(tridentSlot);
    PlayerUtil.setRotation(resolveYaw(), pitch.getValue().floatValue());
    manualPushAllowed = true;
    DebugLogger.get()
        .log(
            getLabel(),
            DebugLogger.Level.INFO,
            "mid-charge scoop at "
                + waterPos.toShortString()
                + " bucketSlot="
                + bucketSlot
                + " result="
                + scoopResult
                + " chargeAge="
                + chargeAge);
  }

  private void releaseThrow() {
    chargeStarted = false;
    yawCaptured = false;
    minecraft.options.keyUse.setDown(false);
    DebugLogger.get()
        .logFile(
            getLabel(),
            "release check: isUsing="
                + minecraft.player.isUsingItem()
                + ", remaining="
                + minecraft.player.getUseItemRemainingTicks()
                + ", chargeAge="
                + chargeAge);
    Vec3 before = minecraft.player.getDeltaMovement();
    // Vanilla mouse-release path: gameMode.releaseUsingItem sends the release packet and runs
    // the local item release (which applies the riptide push client-side in water/rain).
    minecraft.gameMode.releaseUsingItem(minecraft.player);
    Vec3 after = minecraft.player.getDeltaMovement();
    double speedSquared = after.x * after.x + after.z * after.z;
    double strength =
        EnchantmentHelper.getTridentSpinAttackStrength(
            minecraft.player.getMainHandItem(), minecraft.player);
    double wanted = strength > 0 ? strength : power.getValue();
    boolean launched = speedSquared >= wanted * wanted * 0.36;
    // In real water/rain the server applies its own riptide velocity after the release packet;
    // pushing manually on top of that is what Grim mismatches. Only push manually when dry
    // (the ghost-water case), where no server velocity will arrive.
    if (manualVelocity.getValue() && !launched && !manualPushAllowed) {
      DebugLogger.get()
          .logFile(
              getLabel(), "skipping manual push (natural water cycle, awaiting server velocity)");
    }
    if (manualVelocity.getValue() && !launched && manualPushAllowed) {
      if (scoopedMidCharge) {
        // Ghost release: Grim's prediction candidate is client velocity plus its own riptide
        // formula (look normalized, scaled by (3 + level) / 4). Match it exactly, with no
        // extra ground move, or the offset exceeds Grim's trident uncertainty threshold.
        int level = riptideLevel(minecraft.player.getMainHandItem());
        double grimStrength = (3.0 + level) / 4.0;
        Vec3 push = lookVector().scale(grimStrength);
        minecraft.player.push(push.x, push.y, push.z);
        minecraft.player.startAutoSpinAttack(20, 8.0f, minecraft.player.getMainHandItem());
        DebugLogger.get()
            .logFile(
                getLabel(),
                "ghost riptide push applied: look="
                    + round(lookVector())
                    + " grimStrength="
                    + grimStrength
                    + " level="
                    + level
                    + " velocityAfter="
                    + round(minecraft.player.getDeltaMovement()));
      } else {
        // Replicate vanilla TridentItem.releaseUsing: push along the look direction, then an
        // immediate self-move scaled by 1.2 while on the ground.
        Vec3 push = lookVector().scale(wanted);
        minecraft.player.push(push.x, push.y, push.z);
        minecraft.player.startAutoSpinAttack(20, 8.0f, minecraft.player.getMainHandItem());
        if (minecraft.player.onGround()) {
          minecraft.player.move(MoverType.SELF, minecraft.player.getDeltaMovement().scale(1.2));
        }
        DebugLogger.get()
            .logFile(
                getLabel(),
                "manual riptide push applied: look="
                    + round(lookVector())
                    + " strength="
                    + wanted
                    + " beforeSpeedSq="
                    + round(speedSquared));
      }
    }
    DebugLogger.get()
        .log(
            getLabel(),
            DebugLogger.Level.INFO,
            "riptide released: launched="
                + launched
                + ", velocityBefore="
                + round(before)
                + ", velocityAfter="
                + round(minecraft.player.getDeltaMovement())
                + ", inWater="
                + minecraft.player.isInWaterOrRain());
  }

  private void tickCooldown() {
    if (minecraft.player.onGround() && minecraft.player.getDeltaMovement().y > -0.1) {
      if (repeat.getValue()) {
        DebugLogger.get()
            .logFile(
                getLabel(),
                "landed at " + minecraft.player.blockPosition().toShortString() + ", rebuilding");
        lockedYaw = minecraft.player.getYRot();
        yawCaptured = true;
        if (scoopWater.getValue() && canRefillScoop()) {
          scoopNext = Phase.AIM_ORPHAN;
          setPhase(Phase.SCOOP);
        } else {
          setPhase(Phase.AIM_ORPHAN);
        }
      } else {
        setPhase(Phase.WAIT_LAND);
      }
      return;
    }
    // Passing back over the placed cell within reach: scoop it up midair to refill the bucket
    // for the next placement instead of consuming a fresh filled bucket every hop.
    if (scoopWater.getValue() && canRefillScoop()) {
      scoopNext = Phase.COOLDOWN;
      setPhase(Phase.SCOOP);
      return;
    }
    // Falling toward ground within reach: set up the next water placement so the charge happens
    // while splashing into the placed cell, chaining hops without idling on the ground.
    if (minecraft.player.getDeltaMovement().y < 0 && hasGroundBelow()) {
      lockedYaw = minecraft.player.getYRot();
      yawCaptured = true;
      setPhase(Phase.AIM_ORPHAN);
      return;
    }
    // Gentle fall high above the ground: air-place setup (block + water below the feet) so the
    // charge happens while sinking into the placed water instead of wasting the throw dry.
    if (minecraft.player.getDeltaMovement().y < 0
        && minecraft.player.getDeltaMovement().y > -1.5
        && phaseTicks >= throwDelay.getValue()) {
      lockedYaw = minecraft.player.getYRot();
      yawCaptured = true;
      setPhase(Phase.AIM_WATER);
      return;
    }
    // Midair relaunch is only possible in real water/rain (server-side launch); otherwise wait
    // for the descent setup above instead of wasting throws while dry.
    if (phaseTicks >= throwDelay.getValue() && minecraft.player.isInWaterOrRain()) {
      setPhase(Phase.CHARGE);
    }
  }

  /** True when the placed water cell is still fluid-filled, in reach, and we hold a bucket. */
  private boolean canRefillScoop() {
    if (waterPos == null) return false;
    if (PlayerUtil.findInHotbar(stack -> stack.is(Items.BUCKET)) == -1) return false;
    if (minecraft.level.getFluidState(waterPos).isEmpty()) return false;
    return minecraft.player.getEyePosition().distanceToSqr(Vec3.atCenterOf(waterPos)) <= 20.25;
  }

  private boolean hasGroundBelow() {
    BlockPos feet = minecraft.player.blockPosition();
    return !minecraft.level.getBlockState(feet.below()).canBeReplaced();
  }

  private void tickWaitLand() {
    if (minecraft.player.onGround()) {
      setRunning(false);
    }
  }

  private void setPhase(Phase next) {
    phase = next;
    phaseTicks = 0;
    if (next != Phase.CHARGE) {
      chargeStarted = false;
    }
  }

  private int findRiptideTrident() {
    return PlayerUtil.findInHotbar(stack -> stack.is(Items.TRIDENT) && hasRiptide(stack));
  }

  private int riptideLevel(ItemStack stack) {
    if (minecraft.level == null) return 0;
    var riptide =
        minecraft
            .level
            .registryAccess()
            .lookupOrThrow(Registries.ENCHANTMENT)
            .getOrThrow(Enchantments.RIPTIDE);
    return EnchantmentHelper.getItemEnchantmentLevel(riptide, stack);
  }

  private boolean hasRiptide(ItemStack stack) {
    if (minecraft.level == null) return false;
    var riptide =
        minecraft
            .level
            .registryAccess()
            .lookupOrThrow(Registries.ENCHANTMENT)
            .getOrThrow(Enchantments.RIPTIDE);
    return EnchantmentHelper.getItemEnchantmentLevel(riptide, stack) > 0;
  }

  private int findOrphanBlockSlot() {
    return PlayerUtil.findInHotbar(
        stack ->
            stack.getItem() instanceof BlockItem
                && !(((BlockItem) stack.getItem()).getBlock() instanceof BedBlock));
  }

  private BlockPos findOrphanCell(BlockPos feet) {
    // Prefer the cell behind the launch facing so the placed orphan block never sits in the
    // immediate riptide move path.
    Direction preferred = preferredOrphanDir();
    java.util.List<Direction> dirs = new java.util.ArrayList<>();
    if (preferred != null) dirs.add(preferred);
    for (Direction dir : Direction.Plane.HORIZONTAL) {
      if (dir != preferred) dirs.add(dir);
    }
    for (Direction dir : dirs) {
      if (isOrphanCandidate(feet.relative(dir))) return feet.relative(dir);
    }
    // Fall back to ground-level cells beside the block below the feet (cliff edges, dips).
    BlockPos below = feet.below();
    for (Direction dir : dirs) {
      if (isOrphanCandidate(below.relative(dir))) return below.relative(dir);
    }
    return null;
  }

  private boolean isOrphanCandidate(BlockPos cell) {
    var state = minecraft.level.getBlockState(cell);
    if (!state.isAir() && !state.canBeReplaced()) return false;
    return hitAgainst(cell) != null;
  }

  private Direction preferredOrphanDir() {
    double yawRad = Math.toRadians(lockedYaw);
    double fx = -Math.sin(yawRad);
    double fz = Math.cos(yawRad);
    Direction facing =
        Math.abs(fx) > Math.abs(fz)
            ? (fx > 0 ? Direction.EAST : Direction.WEST)
            : (fz > 0 ? Direction.SOUTH : Direction.NORTH);
    return facing.getOpposite();
  }

  /** Hit result clicking a solid neighbour face so a block lands in the given cell. */
  private BlockHitResult hitAgainst(BlockPos cell) {
    for (Direction dir : Direction.values()) {
      BlockPos neighbour = cell.relative(dir);
      var state = minecraft.level.getBlockState(neighbour);
      if (state.isAir() || state.canBeReplaced()) continue;
      Direction face = dir.getOpposite();
      Vec3 click =
          new Vec3(
              neighbour.getX() + 0.5 + face.getStepX() * 0.5,
              neighbour.getY() + 0.5 + face.getStepY() * 0.5,
              neighbour.getZ() + 0.5 + face.getStepZ() * 0.5);
      return new BlockHitResult(click, face, neighbour, false);
    }
    return null;
  }

  /** Real crosshair raycast from the eye along the current view vector, like vanilla picking. */
  private BlockHitResult crosshairHit(net.minecraft.world.level.ClipContext.Fluid fluidMode) {
    Vec3 eye = minecraft.player.getEyePosition(1.0f);
    Vec3 view = minecraft.player.getViewVector(1.0f);
    Vec3 end = eye.add(view.scale(4.5));
    var hit =
        minecraft.level.clip(
            new net.minecraft.world.level.ClipContext(
                eye,
                end,
                net.minecraft.world.level.ClipContext.Block.COLLIDER,
                fluidMode,
                minecraft.player));
    return hit.getType() == net.minecraft.world.phys.HitResult.Type.MISS
        ? null
        : (BlockHitResult) hit;
  }

  private void sendUseItemOn(BlockHitResult hit, int sequence) {
    minecraft.player.connection.send(
        new ServerboundUseItemOnPacket(InteractionHand.MAIN_HAND, hit, sequence));
  }

  private void swapTo(int slot) {
    if (slot == minecraft.player.getInventory().getSelectedSlot()) return;
    PlayerUtil.swapTo(slot);
    minecraft.player.getInventory().setSelectedSlot(slot);
  }

  private void restoreSlot(int origSlot) {
    if (origSlot < 0 || origSlot > 8) return;
    if (minecraft.player.getInventory().getSelectedSlot() == origSlot) return;
    minecraft.player.getInventory().setSelectedSlot(origSlot);
    PlayerUtil.resyncSlot();
  }

  /** ElytraFly yaw lock resolution: Simple is fixed, Smart snaps the captured facing, None free. */
  private float resolveYaw() {
    if (yawLockMode.getValue() == YawLock.SIMPLE) {
      return yaw.getValue().floatValue();
    }
    if (yawLockMode.getValue() == YawLock.SMART) {
      return Math.round((lockedYaw + 1f) / 45f) * 45f;
    }
    return minecraft.player.getYRot();
  }

  private Vec3 lookVector() {
    double yawRad = Math.toRadians(minecraft.player.getYRot());
    double pitchRad = Math.toRadians(minecraft.player.getXRot());
    double horizontal = Math.cos(pitchRad);
    return new Vec3(
        -Math.sin(yawRad) * horizontal, -Math.sin(pitchRad), Math.cos(yawRad) * horizontal);
  }

  /** Next unused client prediction sequence (shared with PlayerUtil). */
  private int nextSequence() {
    return PlayerUtil.nextSequenceId();
  }

  /** Bumps the client prediction counter to a crafted sequence so later actions stay monotonic. */
  private void syncSequence(int sequence) {
    PlayerUtil.syncSequenceId(sequence);
  }

  /** Last client prediction sequence used, read from the level's prediction handler. */
  private int currentSequence() {
    return PlayerUtil.currentSequenceId();
  }

  private static String round(Vec3 v) {
    return round(v.x) + ", " + round(v.y) + ", " + round(v.z);
  }

  private static double round(double value) {
    return Math.round(value * 1000.0) / 1000.0;
  }
}
