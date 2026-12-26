package me.friendly.exeter.util;

import java.lang.reflect.Field;
import java.util.List;
import java.util.function.Predicate;
import me.friendly.exeter.events.PacketEvent;
import me.friendly.exeter.logging.DebugLogger;
import me.friendly.exeter.module.impl.toggle.client.Anticheat;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.network.protocol.game.ServerboundPunchPacket;
import net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.SwingAnimation;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

public class PlayerUtil {

  private static final Minecraft mc = Minecraft.getInstance();
  private static int previousSlot = -1;

  public static int findInHotbar(Predicate<ItemStack> predicate) {
    if (mc.player == null) return -1;
    Inventory inv = mc.player.getInventory();
    for (int i = 0; i < 9; i++) {
      if (predicate.test(inv.getItem(i))) {
        return i;
      }
    }
    return -1;
  }

  public static int findInInventory(Predicate<ItemStack> predicate) {
    if (mc.player == null) return -1;
    Inventory inv = mc.player.getInventory();
    for (int i = 0; i < 36; i++) {
      if (predicate.test(inv.getItem(i))) {
        return i;
      }
    }
    return -1;
  }

  public static int findBed() {
    return findInHotbar(
        stack -> {
          if (stack.isEmpty() || !(stack.getItem() instanceof BlockItem)) return false;
          Block block = ((BlockItem) stack.getItem()).getBlock();
          return block instanceof BedBlock;
        });
  }

  public static void swapTo(int slot) {
    if (mc.player == null || slot < 0 || slot > 8) return;
    previousSlot = mc.player.getInventory().getSelectedSlot();
    mc.player.connection.send(new ServerboundSetCarriedItemPacket(slot));
    syncCarriedIndex(slot);
  }

  public static void swapBack() {
    if (mc.player == null || previousSlot < 0 || previousSlot > 8) return;
    mc.player.connection.send(new ServerboundSetCarriedItemPacket(previousSlot));
    syncCarriedIndex(previousSlot);
    previousSlot = -1;
  }

  /** Drops a pending silent-swap slot without sending another held-item packet. */
  public static void clearSwapState() {
    previousSlot = -1;
  }

  /**
   * Forces the server selection to match the client's actual selected slot. Silent swaps move only
   * the server selection, so any unbalanced swap (switch-back off, early return, stale slot) leaves
   * the two diverged and later placements consume from the wrong stack. Call at the end of a
   * placement sequence to heal it unconditionally.
   */
  public static void resyncSlot() {
    if (mc.player == null || mc.player.connection == null) return;
    previousSlot = -1;
    int selected = mc.player.getInventory().getSelectedSlot();
    mc.player.connection.send(new ServerboundSetCarriedItemPacket(selected));
    syncCarriedIndex(selected);
  }

  /**
   * Keeps MultiPlayerGameMode's carriedIndex in sync with slot packets sent manually here. Vanilla
   * resends the selected slot before every use or attack when carriedIndex diverges, which
   * duplicates the packet just sent and trips Grim duplicate-slot checks.
   */
  private static Field carriedIndexField;

  private static boolean carriedIndexLookupFailed;

  private static void syncCarriedIndex(int slot) {
    if (mc.gameMode == null) return;
    try {
      if (carriedIndexField == null) {
        if (carriedIndexLookupFailed) return;
        carriedIndexField = MultiPlayerGameMode.class.getDeclaredField("carriedIndex");
        carriedIndexField.setAccessible(true);
      }
      carriedIndexField.setInt(mc.gameMode, slot);
    } catch (Exception e) {
      carriedIndexLookupFailed = true;
      DebugLogger.get().logFile("Spoof", "carriedIndex sync failed: " + e);
    }
  }

  public static void withRotation(double yaw, double pitch, Runnable action) {
    if (mc.player == null) return;
    float origYaw = mc.player.getYRot();
    float origPitch = mc.player.getXRot();
    mc.player.setYRot((float) yaw);
    mc.player.setXRot((float) pitch);
    action.run();
    mc.player.setYRot(origYaw);
    mc.player.setXRot(origPitch);
  }

  public static void setRotation(double yaw, double pitch) {
    if (mc.player == null) return;
    mc.player.setYRot((float) yaw);
    mc.player.setXRot((float) pitch);
  }

  public static void restoreRotation(float yaw, float pitch) {
    if (mc.player == null) return;
    mc.player.setYRot(yaw);
    mc.player.setXRot(pitch);
  }

  /**
   * Silent rotation in the style of Homovore's RotationManager. Modules engage a spoofed look with
   * {@link #setSpoofedLook} and every outgoing movement packet has its look replaced 1:1 by {@link
   * #spoofMovement}, so the server sees the spoofed facing while the client camera never moves.
   * Replacing 1:1 matters: the server kicks on two position packets in one tick, so extra movement
   * packets must never be sent alongside vanilla's own.
   */
  private static boolean spoofing = false;

  private static String spoofOwner = null;
  private static float spoofYaw;
  private static float spoofPitch;
  private static boolean swapping = false;
  private static boolean sendingRotation = false;
  private static boolean deliveredThisTick = false;
  private static boolean flyingSentThisTick = false;
  private static boolean actionRanThisTick = false;
  private static String queuedOwner = null;
  private static int spoofDebugCount = 0;
  private static long lastSpoofSendMs = 0;
  private static float lastSentYaw = Float.NaN;
  private static float lastSentPitch = Float.NaN;
  private static final java.util.ArrayDeque<SpoofAction> spoofActions =
      new java.util.ArrayDeque<>();

  private static final class SpoofAction {
    private final String owner;
    private final float yaw;
    private final float pitch;
    private final Runnable action;

    private SpoofAction(String owner, float yaw, float pitch, Runnable action) {
      this.owner = owner;
      this.yaw = yaw;
      this.pitch = pitch;
      this.action = action;
    }
  }

  public static void setSpoofedLook(String owner, float yaw, float pitch) {
    spoofing = true;
    spoofOwner = owner;
    // Express the target yaw near the last yaw the server saw. Wrapping to [-180, 180] while the
    // camera yaw sits outside that range produces a near-360 snap between movement packets.
    float reference = yaw;
    if (Float.isFinite(lastSentYaw)) {
      reference = lastSentYaw;
    } else if (mc.player != null) {
      reference = mc.player.getYRot();
    }
    spoofYaw = reference + Mth.wrapDegrees(yaw - reference);
    spoofPitch = clampPitch(pitch);
  }

  public static boolean isSpoofing() {
    return spoofing;
  }

  public static float getSpoofYaw() {
    return spoofYaw;
  }

  public static float getSpoofPitch() {
    return spoofPitch;
  }

  /** Releases this owner's spoof and any queued interaction still waiting for a movement packet. */
  public static void clearSpoofedLook(String owner) {
    spoofActions.removeIf(action -> owner.equals(action.owner));
    if (!spoofing || (spoofOwner != null && !spoofOwner.equals(owner))) return;
    spoofing = false;
    spoofOwner = null;
  }

  /**
   * Queues a silent rotation for one interaction. The interaction runs at the start of the next
   * client tick, before vanilla's movement packet, and the spoofed look rides that movement packet
   * (see {@link #flushSpoofedActions}). The camera never moves.
   */
  public static void withSpoofedRotation(String owner, double yaw, double pitch, Runnable action) {
    if (mc.player == null) {
      action.run();
      return;
    }
    float normalizedYaw = Mth.wrapDegrees((float) yaw);
    float normalizedPitch = clampPitch((float) pitch);
    spoofActions.addLast(new SpoofAction(owner, normalizedYaw, normalizedPitch, action));
    setSpoofedLook(owner, normalizedYaw, normalizedPitch);
  }

  /**
   * Runs one queued interaction at the start of the client tick, before vanilla sends movement. No
   * rotation packet goes out here: on 1.21.2+ clients Grim allows exactly one flying packet per
   * tick and flags interactions that arrive after a flying packet, so the interaction goes first
   * (the vanilla order) and the spoofed look rides this tick's own movement packet, which {@link
   * #spoofMovement} replaces 1:1. Grim applies that flying packet's rotation to placements queued
   * earlier in the tick. Remaining queued actions run on later ticks: two interactions needing
   * different facings cannot both be conveyed by one flying packet.
   */
  public static void flushSpoofedActions() {
    deliveredThisTick = false;
    flyingSentThisTick = false;
    actionRanThisTick = false;
    if (spoofActions.isEmpty()) return;
    SpoofAction action = spoofActions.pollFirst();
    setSpoofedLook(action.owner, action.yaw, action.pitch);
    withRotation(action.yaw, action.pitch, action.action);
    queuedOwner = action.owner;
    actionRanThisTick = true;
    if (!spoofActions.isEmpty()) {
      DebugLogger.get()
          .logFile(
              "Spoof",
              "deferred "
                  + spoofActions.size()
                  + " queued spoofed action(s) to later ticks, ran owner="
                  + action.owner);
    }
  }

  /**
   * Releases the queued spoof after this tick's movement packet has gone out. When vanilla sent no
   * movement packet this tick (idle), sends one rotation top-up so the spoofed look still reaches
   * the server before the tick-end packet. Deferred actions stay queued for later ticks.
   */
  public static void releaseSpoofedActions() {
    if (queuedOwner != null) {
      if (actionRanThisTick && spoofing && !deliveredThisTick && !flyingSentThisTick) {
        sendRotationPacket(spoofYaw, spoofPitch);
        deliveredThisTick = true;
      }
      if (spoofOwner != null && spoofOwner.equals(queuedOwner)) {
        spoofing = false;
        spoofOwner = null;
      }
      queuedOwner = null;
    }
    actionRanThisTick = false;
  }

  /** Drops stale spoof state when the Anticheat module toggles or the player disconnects. */
  public static void resetSpoofState() {
    spoofing = false;
    spoofOwner = null;
    queuedOwner = null;
    spoofActions.clear();
    deliveredThisTick = false;
    flyingSentThisTick = false;
    actionRanThisTick = false;
    lastSentYaw = Float.NaN;
    lastSentPitch = Float.NaN;
  }

  private static boolean sameLook(float yaw, float pitch, float otherYaw, float otherPitch) {
    return Math.abs(Mth.wrapDegrees(yaw - otherYaw)) < 0.01f
        && Math.abs(pitch - otherPitch) < 0.01f;
  }

  private static float clampPitch(float pitch) {
    return Math.max(-90.0f, Math.min(90.0f, pitch));
  }

  /**
   * PacketEvent handler for outgoing movement. Cancels vanilla's packet and resends it with the
   * spoofed look, keeping exactly one movement packet on the wire. While a spoof is active every
   * movement packet carries the spoofed look: a plain position update is upgraded to PosRot and a
   * status-only update to Rot, never an extra packet.
   */
  public static void spoofMovement(PacketEvent event) {
    // Inbound reads (either side, e.g. the integrated server reading our packet over loopback)
    // must never be touched: canceling + resending those loops forever and the server would
    // never apply movement.
    if (!event.isSending()) return;
    if (sendingRotation || swapping) return;
    if (event.isCanceled()) return;
    if (!(event.getPacket() instanceof ServerboundMovePlayerPacket move)) return;
    flyingSentThisTick = true;
    // Keep the cached server facing honest when the user moves the camera between queued actions.
    // Otherwise a later action with the old spoof yaw could be suppressed as an exact duplicate.
    if (!spoofing && move.hasRotation()) {
      lastSentYaw = Mth.wrapDegrees(move.getYRot(0.0f));
      lastSentPitch = clampPitch(move.getXRot(0.0f));
    }
    if (!spoofing) return;
    double x = move.getX(0.0);
    double y = move.getY(0.0);
    double z = move.getZ(0.0);
    if (!Double.isFinite(x)
        || !Double.isFinite(y)
        || !Double.isFinite(z)
        || !Float.isFinite(spoofYaw)
        || !Float.isFinite(spoofPitch)) {
      DebugLogger.get()
          .logFile(
              "Spoof",
              "dropping non-finite movement, vanilla=("
                  + x
                  + ","
                  + y
                  + ","
                  + z
                  + ") spoof=("
                  + spoofYaw
                  + ","
                  + spoofPitch
                  + ") owner="
                  + spoofOwner);
      event.setCanceled(true);
      return;
    }
    // Exactly one flying packet goes out per tick and it carries the spoofed look, so a plain
    // position or status-only update is upgraded to include rotation while a spoof is active.
    Packet<?> replacement;
    if (move.hasPosition()) {
      replacement =
          new ServerboundMovePlayerPacket.PosRot(
              x, y, z, spoofYaw, spoofPitch, move.isOnGround(), move.horizontalCollision());
    } else {
      replacement =
          new ServerboundMovePlayerPacket.Rot(
              spoofYaw, spoofPitch, move.isOnGround(), move.horizontalCollision());
    }
    event.setCanceled(true);
    swapping = true;
    try {
      if (mc.player != null && mc.player.connection != null) {
        DebugLogger.get()
            .logFile(
                "Spoof",
                event.getPacket().getClass().getSimpleName()
                    + " -> "
                    + replacement.getClass().getSimpleName()
                    + ": look=("
                    + spoofYaw
                    + ","
                    + spoofPitch
                    + ") owner="
                    + spoofOwner);
        if (spoofDebugCount < 40) {
          spoofDebugCount++;
          DebugLogger.get()
              .logFile(
                  "SpoofDbg", Thread.currentThread().getName() + " sender=" + findPacketSender());
        }
        mc.player.connection.send(replacement);
        deliveredThisTick = true;
        if (replacement instanceof ServerboundMovePlayerPacket.PosRot
            || replacement instanceof ServerboundMovePlayerPacket.Rot) {
          lastSentYaw = spoofYaw;
          lastSentPitch = spoofPitch;
          lastSpoofSendMs = System.currentTimeMillis();
        }
      }
    } finally {
      swapping = false;
    }
  }

  /** Temporary: identifies who is sending movement packets at burst rates. */
  private static String findPacketSender() {
    for (StackTraceElement frame : Thread.currentThread().getStackTrace()) {
      String cls = frame.getClassName();
      if (cls.startsWith("java.")
          || cls.startsWith("jdk.")
          || cls.contains("me.friendly.exeter.util.PlayerUtil")
          || cls.contains("me.friendly.api.event")
          || cls.contains("me.friendly.exeter.mixin.MixinNetworkManager")
          || cls.contains("net.minecraft.network.Connection")
          || cls.contains("io.netty")
          || cls.contains("org.spongepowered")) {
        continue;
      }
      return cls + "." + frame.getMethodName() + ":" + frame.getLineNumber();
    }
    return "?";
  }

  /**
   * Returns and clears the per-tick delivery flag. Modules call this on tick end: if vanilla sent
   * nothing replaceable that tick (idle ticks), a rotation-only top-up is needed instead.
   */
  public static boolean consumeDeliveredFlag() {
    boolean delivered = deliveredThisTick;
    deliveredThisTick = false;
    return delivered;
  }

  /** Rotation-only spoof top-up for ticks where vanilla sent no movement packet. Never kicks. */
  public static void sendSpoofTopUp() {
    if (!spoofing) return;
    sendRotationPacket(spoofYaw, spoofPitch);
  }

  /** Sends a rotation-only packet unless the server already has this exact facing. */
  private static void sendRotationPacket(float yaw, float pitch) {
    if (mc.player == null || mc.player.connection == null) return;
    // Yaw arrives already expressed near the last sent yaw (see setSpoofedLook); do not re-wrap.
    float normalizedYaw = yaw;
    float normalizedPitch = clampPitch(pitch);
    if (sameLook(normalizedYaw, normalizedPitch, lastSentYaw, lastSentPitch)) return;
    sendingRotation = true;
    try {
      mc.player.connection.send(
          new ServerboundMovePlayerPacket.Rot(
              normalizedYaw, normalizedPitch, mc.player.onGround(), mc.player.horizontalCollision));
    } finally {
      sendingRotation = false;
    }
    lastSentYaw = normalizedYaw;
    lastSentPitch = normalizedPitch;
    lastSpoofSendMs = System.currentTimeMillis();
    DebugLogger.get()
        .logFile("Spoof", "Rot sent: look=(" + normalizedYaw + "," + normalizedPitch + ")");
  }

  /** Millis timestamp of the last spoofed-look packet sent, for placement freshness gates. */
  public static long lastSpoofSendMs() {
    return lastSpoofSendMs;
  }

  /** Survival block-interact reach enforced by the server on use-item packets. */
  public static final double INTERACT_RANGE = 4.5;

  /**
   * Clicks the surface of the block face, like vanilla. The server spawns fireworks at click +
   * face*0.15 and places blocks against the clicked face, so a block-center click ends up inside
   * solid geometry (rockets detonate embedded with all damage rays blocked).
   */
  public static void useItemOn(BlockPos pos, Direction face) {
    if (mc.player == null || mc.gameMode == null) return;
    Vec3 click =
        new Vec3(
            pos.getX() + 0.5 + face.getStepX() * 0.5,
            pos.getY() + 0.5 + face.getStepY() * 0.5,
            pos.getZ() + 0.5 + face.getStepZ() * 0.5);
    BlockHitResult hit = new BlockHitResult(click, face, pos, false);
    mc.gameMode.useItemOn(mc.player, InteractionHand.MAIN_HAND, hit);
  }

  public static void swingHand() {
    if (mc.player == null) return;
    if (!me.friendly.exeter.module.impl.toggle.misc.Swing.allowReset() && mc.player.isSwinging()) {
      return;
    }
    mc.player.swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT, false);
  }

  /**
   * Vanilla 26.3+ sends an attack packet and a separate Punch packet. Modules calling {@code
   * gameMode.attack} directly skip the Punch, and Grim cancels those attacks. Send both in the
   * vanilla order: attack, visual swing, then punch.
   */
  public static void attackEntity(Entity entity, boolean swing) {
    if (mc.player == null || mc.gameMode == null || entity == null) return;
    // Queued actions can run a tick late; never attack an entity the client already dropped.
    if (entity.isRemoved()) return;
    mc.gameMode.attack(mc.player, entity);
    if (swing) swingHand();
    mc.player.connection.send(ServerboundPunchPacket.INSTANCE);
  }

  /**
   * Clicks a solid neighbour when one exists so the block lands in the cell; otherwise clicks the
   * replaceable cell itself.
   */
  public static void clickPlace(BlockPos cell) {
    if (mc.player == null || mc.gameMode == null || mc.level == null) return;
    for (Direction dir : Direction.values()) {
      BlockPos neighbour = cell.relative(dir);
      var state = mc.level.getBlockState(neighbour);
      if (state.isAir() || state.canBeReplaced()) continue;
      useItemOn(neighbour, dir.getOpposite());
      return;
    }
    useItemOn(cell, Direction.UP);
  }

  /**
   * True when the block at the cell breaks instantly with the held item (hardness 0, or enough
   * destroy speed), mirroring Grim's instant-break damage rule. Such a cell can be dig-replaced: a
   * START_DESTROY_BLOCK plus a same-tick placement is the legit break-then-place flow Grim
   * explicitly allows (see its AirLiquidPlace history notes), and the server breaks hardness-0
   * blocks on the dig packet alone.
   */
  public static boolean isInstaBreakable(BlockPos pos) {
    if (mc.player == null || mc.level == null) return false;
    var state = mc.level.getBlockState(pos);
    if (state.isAir()) return false;
    float hardness = state.getDestroySpeed(mc.level, pos);
    if (hardness < 0.0f) return false;
    if (hardness == 0.0f) return true;
    float speed = mc.player.getDestroySpeed(state);
    if (speed <= 0.0f) return false;
    // Grim divides by 30 for the correct tool and 100 otherwise; stay conservative.
    float divisor = state.requiresCorrectToolForDrops() ? 100.0f : 30.0f;
    return speed / hardness / divisor >= 1.0f;
  }

  /** Last client prediction sequence used, read from the level's prediction handler, or -1. */
  public static int currentSequenceId() {
    if (mc.level == null) return -1;
    try {
      Field handlerField = mc.level.getClass().getDeclaredField("blockStatePredictionHandler");
      handlerField.setAccessible(true);
      Object handler = handlerField.get(mc.level);
      return (Integer) handler.getClass().getMethod("currentSequence").invoke(handler);
    } catch (Exception e) {
      DebugLogger.get().logFile("PlayerUtil", "sequence read failed: " + e);
      return -1;
    }
  }

  /** Next unused client prediction sequence, or -1 when the counter is unreadable. */
  public static int nextSequenceId() {
    int current = currentSequenceId();
    return current < 0 ? -1 : current + 1;
  }

  /** Bumps the client prediction counter to a crafted sequence so later actions stay monotonic. */
  public static void syncSequenceId(int sequence) {
    if (mc.level == null || sequence < 0) return;
    try {
      Field handlerField = mc.level.getClass().getDeclaredField("blockStatePredictionHandler");
      handlerField.setAccessible(true);
      Object handler = handlerField.get(mc.level);
      Field sequenceField = handler.getClass().getDeclaredField("currentSequenceNr");
      sequenceField.setAccessible(true);
      sequenceField.setInt(handler, sequence);
    } catch (Exception e) {
      DebugLogger.get().logFile("PlayerUtil", "sequence sync failed: " + e);
    }
  }

  /** True when the player eye can reach the center of the given cell within interact range. */
  public static boolean canReachCell(BlockPos cell) {
    if (mc.player == null) return false;
    Vec3 center = Vec3.atCenterOf(cell);
    return mc.player.getEyePosition().distanceToSqr(center) <= INTERACT_RANGE * INTERACT_RANGE;
  }

  /**
   * The shared midair placement used by AirPlace and TridentFly: places the main-hand {@code
   * BlockItem} into the given cell by spoofing a hit on the cell itself. Vanilla/NCP go through
   * {@code gameMode.useItemOn} so client prediction and the server ack stay in sync. Grim cancels
   * placements clicked on air, so on Grim a non-replaceable insta-breakable cover block in the cell
   * is first dig-replaced (same-tick START_DESTROY_BLOCK, the legit break-then-place flow) and the
   * placement rides that window; a replaceable cover (plant, snow) needs no dig. The caller must
   * already be aiming at the cell: Grim raycasts queued placements against the current and last
   * flying rotations. Returns true when a placement was sent.
   */
  public static boolean airPlaceBlock(BlockPos target, Direction face, String owner) {
    if (mc.player == null || mc.gameMode == null || mc.level == null || target == null) {
      return false;
    }
    ItemStack held = mc.player.getMainHandItem();
    if (!(held.getItem() instanceof BlockItem blockItem)) {
      DebugLogger.get()
          .logFile(owner, "air-place refused, main hand is not a block: " + held.getItem());
      return false;
    }
    Block block = blockItem.getBlock();
    var targetState = mc.level.getBlockState(target);
    boolean replaceable = targetState.isAir() || targetState.canBeReplaced();
    // Dig-replace cover: a non-replaceable insta-breakable block (torch, plant) sitting in the
    // cell. Grim records the instant break and lets a same-tick placement into the freed cell
    // pass its air-place gate; the server breaks hardness-0 covers on the dig packet alone.
    boolean digReplace = !replaceable && isInstaBreakable(target);
    if ((!replaceable && !digReplace) || !block.defaultBlockState().canSurvive(mc.level, target)) {
      DebugLogger.get()
          .logFile(
              owner,
              "air-place refused at "
                  + target.toShortString()
                  + ", cell="
                  + targetState
                  + ", block="
                  + block);
      return false;
    }
    if (!canReachCell(target)) {
      DebugLogger.get()
          .logFile(owner, "air-place refused, out of reach: " + target.toShortString());
      return false;
    }
    if (digReplace) {
      int digSequence = nextSequenceId();
      mc.player.connection.send(
          new ServerboundPlayerActionPacket(
              ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK,
              target,
              face,
              Math.max(0, digSequence)));
      mc.level.setBlock(
          target, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
      if (digSequence >= 0) syncSequenceId(digSequence);
      DebugLogger.get()
          .logFile(
              owner,
              "air-place dig-replace cover at "
                  + target.toShortString()
                  + " cover="
                  + targetState
                  + " digSequence="
                  + digSequence);
    }
    BlockHitResult hit = new BlockHitResult(Vec3.atCenterOf(target), face, target, false);
    Anticheat.Mode mode = Anticheat.getMode();
    if (mode != Anticheat.Mode.GRIM) {
      var result = mc.gameMode.useItemOn(mc.player, InteractionHand.MAIN_HAND, hit);
      DebugLogger.get()
          .logFile(
              owner,
              "air-place ("
                  + mode
                  + ", gameMode) at "
                  + target.toShortString()
                  + " block="
                  + block
                  + " result="
                  + result
                  + " cell="
                  + mc.level.getBlockState(target));
      return result != null && result.consumesAction();
    }
    // Grim: raw placement packet with a real sequence plus a manual local prediction. This
    // tested clean (zero alerts) where the gameMode path drew AirLiquidPlace flags, because
    // the dig packet above already entered the break-then-place window in packet order.
    int sequence = nextSequenceId();
    if (sequence < 0) return false;
    mc.player.connection.send(
        new ServerboundUseItemOnPacket(InteractionHand.MAIN_HAND, hit, sequence));
    mc.level.setBlock(target, block.defaultBlockState(), Block.UPDATE_ALL);
    syncSequenceId(sequence);
    swingHand();
    DebugLogger.get()
        .logFile(
            owner,
            "air-place (GRIM, main packet) at "
                + target.toShortString()
                + " block="
                + block
                + " sequence="
                + sequence);
    return true;
  }

  /** Hotbar slot holding the given block, or -1. */
  public static int findBlock(Block block) {
    return findInHotbar(
        stack ->
            stack.getItem() instanceof BlockItem
                && ((BlockItem) stack.getItem()).getBlock() == block);
  }

  /** Yaw facing a horizontal piston direction. */
  public static float yawFor(Direction dir) {
    return switch (dir) {
      case NORTH -> 180f;
      case SOUTH -> 0f;
      case EAST -> -90f;
      case WEST -> 90f;
      default -> 0f;
    };
  }

  /**
   * Every block column at feet level touched by the entity's bounding box: one column when
   * centered, up to 2x2 when off-center.
   */
  public static List<BlockPos> footprintColumns(
      net.minecraft.world.entity.LivingEntity entity, int feetY) {
    java.util.Set<BlockPos> footprint = new java.util.LinkedHashSet<>();
    var box = entity.getBoundingBox();
    int minX = net.minecraft.util.Mth.floor(box.minX);
    int maxX = net.minecraft.util.Mth.floor(box.maxX - 1e-7);
    int minZ = net.minecraft.util.Mth.floor(box.minZ);
    int maxZ = net.minecraft.util.Mth.floor(box.maxZ - 1e-7);
    for (int x = minX; x <= maxX; x++) {
      for (int z = minZ; z <= maxZ; z++) {
        footprint.add(new BlockPos(x, feetY, z));
      }
    }
    return new java.util.ArrayList<>(footprint);
  }

  /**
   * Horizontal ring around every column the entity's bounding box touches, stacked layers high from
   * feetY. A centered entity gets the normal 1-wide ring, an off-center one a 2x2 ring.
   */
  public static List<BlockPos> ringCells(
      net.minecraft.world.entity.LivingEntity entity, int feetY, int layers) {
    List<BlockPos> footprint = footprintColumns(entity, feetY);
    java.util.Set<BlockPos> footprintSet = new java.util.HashSet<>(footprint);
    java.util.Set<BlockPos> ring = new java.util.LinkedHashSet<>();
    for (BlockPos foot : footprint) {
      for (Direction dir : Direction.Plane.HORIZONTAL) {
        BlockPos side = foot.relative(dir);
        if (footprintSet.contains(side)) continue;
        for (int l = 0; l < layers; l++) {
          ring.add(side.above(l));
        }
      }
    }
    return new java.util.ArrayList<>(ring);
  }

  public static double getYaw(BlockPos pos) {
    if (mc.player == null) return 0;
    return getYaw(new Vec3(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5));
  }

  public static double getYaw(Vec3 pos) {
    if (mc.player == null) return 0;
    double dx = pos.x - mc.player.getX();
    double dz = pos.z - mc.player.getZ();
    return Math.toDegrees(Math.atan2(dz, dx)) - 90.0;
  }

  public static double getPitch(BlockPos pos) {
    if (mc.player == null) return 0;
    return getPitch(new Vec3(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5));
  }

  public static double getPitch(Vec3 pos) {
    if (mc.player == null) return 0;
    double dx = pos.x - mc.player.getX();
    double dy = pos.y - (mc.player.getY() + mc.player.getEyeHeight());
    double dz = pos.z - mc.player.getZ();
    double dist = Math.sqrt(dx * dx + dz * dz);
    return -Math.toDegrees(Math.atan2(dy, dist));
  }

  public static boolean isMoving() {
    if (mc.player == null) return false;
    // The axes count too: TargetStrafe steers them directly, and Speed/NoAccel should treat that
    // synthetic input as movement even when no physical key is held.
    return mc.player.input.hasForwardImpulse()
        || mc.player.input.keyPresses.backward()
        || mc.player.input.keyPresses.left()
        || mc.player.input.keyPresses.right()
        || mc.player.zza != 0
        || mc.player.xxa != 0;
  }

  public static boolean isSolid(BlockPos pos) {
    if (mc.level == null) return false;
    BlockState state = mc.level.getBlockState(pos);
    return state.canOcclude();
  }

  public static boolean isAirOrReplaceable(BlockPos pos) {
    if (mc.level == null) return false;
    BlockState state = mc.level.getBlockState(pos);
    return state.isAir() || state.canBeReplaced();
  }

  public static boolean inRange(BlockPos pos, double range) {
    if (mc.player == null) return false;
    return mc.player.distanceToSqr(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5)
        <= range * range;
  }

  public static void breakBlock(BlockPos pos, Direction face) {
    if (mc.player == null || mc.gameMode == null) return;
    mc.player.connection.send(
        new ServerboundPlayerActionPacket(
            ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK, pos, face));
    mc.player.swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT, false);
    mc.player.connection.send(
        new ServerboundPlayerActionPacket(
            ServerboundPlayerActionPacket.Action.STOP_DESTROY_BLOCK, pos, face));
  }
}
