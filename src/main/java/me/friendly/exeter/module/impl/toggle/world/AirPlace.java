package me.friendly.exeter.module.impl.toggle.world;

import me.friendly.api.event.Listener;
import me.friendly.api.event.Stage;
import me.friendly.exeter.events.TickEvent;
import me.friendly.exeter.events.WorldRenderEvent;
import me.friendly.exeter.logging.DebugLogger;
import me.friendly.exeter.module.ModuleType;
import me.friendly.exeter.module.ToggleableModule;
import me.friendly.exeter.module.impl.toggle.client.Anticheat;
import me.friendly.exeter.properties.NumberProperty;
import me.friendly.exeter.properties.Property;
import me.friendly.exeter.render.EspRenderManager;
import me.friendly.exeter.util.PlayerUtil;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.util.ARGB;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Places the held block at the cell your crosshair points at in midair, with no supporting block
 * next to it. The placement itself is {@link PlayerUtil#airPlaceBlock}, shared with TridentFly;
 * Grim and vanilla behavior follows the Anticheat module mode.
 */
public class AirPlace extends ToggleableModule {

  private final NumberProperty<Double> distance =
      new NumberProperty<Double>(3.0, 1.0, 4.5, "Distance", "dist");
  private final NumberProperty<Integer> delay =
      new NumberProperty<Integer>(4, 0, 20, "Delay", "delay");
  private final Property<Boolean> swing = new Property<Boolean>(true, "Swing", "swing");
  private final Property<Boolean> render = new Property<Boolean>(true, "Render", "render");
  private final Property<Boolean> useCustomAlpha =
      new Property<Boolean>(false, "Custom Alpha", "CustomAlpha");
  private final NumberProperty<Float> fillAlpha =
      new NumberProperty<Float>(50f, 0f, 255f, "Fill Alpha", "FillAlpha");
  private final NumberProperty<Float> outlineAlpha =
      new NumberProperty<Float>(255f, 0f, 255f, "Outline Alpha", "OutlineAlpha");
  private final NumberProperty<Float> lineWidth =
      new NumberProperty<Float>(1.5f, 0.5f, 5.0f, "Line Width");

  private BlockPos target;
  private int ticksSincePlace;
  private int placements;
  private boolean noBlockLogged;
  private boolean failLogged;
  private boolean prevKeyUse;

  public AirPlace() {
    super("AirPlace", new String[] {"airplace", "air-place"}, 0xFF66CC66, ModuleType.WORLD);
    setDescription("Places blocks in midair where your crosshair points (mode from Anticheat).");
    fillAlpha.visibleWhen(() -> useCustomAlpha.getValue());
    outlineAlpha.visibleWhen(() -> useCustomAlpha.getValue());
    offerProperties(
        distance, delay, swing, render, useCustomAlpha, fillAlpha, outlineAlpha, lineWidth);
    distance.setDescription("How far along the look ray the block is placed.");
    delay.setDescription("Ticks between placements while use is held.");
    swing.setDescription("Swing the hand on place.");
    render.setDescription("Draw the cell the block will be placed in.");
    useCustomAlpha.setDescription(
        "Use the Fill/Outline Alpha below instead of the global ESP alphas.");
    fillAlpha.setDescription("Box fill opacity, 0-255.");
    outlineAlpha.setDescription("Box outline opacity, 0-255.");
    lineWidth.setDescription("Box outline thickness in pixels.");
    this.listeners.add(
        new Listener<TickEvent>("airplace_tick") {
          @Override
          public void call(TickEvent event) {
            if (event.getStage() != Stage.PRE) return;
            onTick();
          }
        });
    // Placements go out before this tick's movement packet (vanilla order, Grim Post-safe).
    this.listeners.add(
        new Listener<WorldRenderEvent>("airplace_render") {
          @Override
          public void call(WorldRenderEvent event) {
            onRender();
          }
        });
  }

  @Override
  protected void onEnable() {
    super.onEnable();
    target = null;
    ticksSincePlace = 0;
    placements = 0;
    prevKeyUse = false;
    noBlockLogged = false;
    failLogged = false;
    DebugLogger.get()
        .log(
            getLabel(),
            DebugLogger.Level.INFO,
            "enabled: mode="
                + Anticheat.getMode()
                + ", distance="
                + distance.getValue()
                + ", delay="
                + delay.getValue()
                + ", held="
                + heldName());
  }

  @Override
  protected void onDisable() {
    super.onDisable();
    DebugLogger.get()
        .log(
            getLabel(),
            DebugLogger.Level.WARN,
            "disabled: placements=" + placements + ", mode=" + Anticheat.getMode());
  }

  @Override
  public String getTag() {
    return Anticheat.getMode().name();
  }

  private void onTick() {
    if (minecraft.player == null || minecraft.level == null) return;
    ticksSincePlace++;
    target = computeTarget();
    boolean keyUse = minecraft.options.keyUse.isDown();
    // Rising edge fires immediately: delay only spaces out held repeats, and waiting it out
    // lets vanilla's own use handling claim the press (and plant a block in front of a cover).
    boolean risingEdge = keyUse && !prevKeyUse;
    prevKeyUse = keyUse;
    if (target == null || !keyUse || minecraft.player.isUsingItem()) {
      return;
    }
    if (!risingEdge && ticksSincePlace < Math.max(1, delay.getValue())) return;
    Direction face = minecraft.player.getMotionDirection().getOpposite();
    BlockPos cell = target.immutable();
    boolean placed = PlayerUtil.airPlaceBlock(cell, face, getLabel());
    if (!placed) {
      if (!failLogged) {
        failLogged = true;
        DebugLogger.get()
            .log(
                getLabel(),
                DebugLogger.Level.WARN,
                "air-place refused at "
                    + cell.toShortString()
                    + " held="
                    + heldName()
                    + " cell="
                    + minecraft.level.getBlockState(cell)
                    + " mode="
                    + Anticheat.getMode());
      }
      return;
    }
    failLogged = false;
    ticksSincePlace = 0;
    placements++;
    DebugLogger.get()
        .log(
            getLabel(),
            DebugLogger.Level.INFO,
            "placed "
                + heldName()
                + " at "
                + cell.toShortString()
                + " mode="
                + Anticheat.getMode()
                + " placements="
                + placements);
  }

  /**
   * The cell at {@code distance} along the look ray, when it is an open cell a held block can
   * survive in and no solid block sits closer along the ray (vanilla would place against that).
   */
  private BlockPos computeTarget() {
    if (!(minecraft.player.getMainHandItem().getItem() instanceof BlockItem)) {
      if (!noBlockLogged) {
        noBlockLogged = true;
        DebugLogger.get()
            .log(
                getLabel(),
                DebugLogger.Level.WARN,
                "main hand is not a block (" + heldName() + "), nothing to air-place");
      }
      return null;
    }
    noBlockLogged = false;
    Vec3 eye = minecraft.player.getEyePosition();
    Vec3 view = minecraft.player.getViewVector(1.0f);
    Vec3 point = eye.add(view.scale(distance.getValue()));
    BlockPos cell = BlockPos.containing(point);
    Block block = ((BlockItem) minecraft.player.getMainHandItem().getItem()).getBlock();
    // Open cells place directly; a non-replaceable insta-breakable cover (torch, plant) is
    // dig-replaced by the shared function (needed on Grim, where clicking air is cancelled).
    if (!PlayerUtil.isAirOrReplaceable(cell) && !PlayerUtil.isInstaBreakable(cell)) return null;
    if (!block.defaultBlockState().canSurvive(minecraft.level, cell)) return null;
    if (!PlayerUtil.canReachCell(cell)) return null;
    // A closer solid on the ray means vanilla would place against it instead; skip then. Cover
    // cells are exempt: the dig-replace sequence targets the cover itself regardless of what
    // sits between eye and cover along the ray.
    var cellState = minecraft.level.getBlockState(cell);
    boolean cover = !cellState.isAir() && !cellState.canBeReplaced();
    if (!cover
        && minecraft.hitResult instanceof BlockHitResult hit
        && hit.getType() == HitResult.Type.BLOCK
        && !PlayerUtil.isAirOrReplaceable(hit.getBlockPos())
        && eye.distanceTo(hit.getLocation()) < distance.getValue() - 0.5) {
      return null;
    }
    return cell;
  }

  private void onRender() {
    if (minecraft.level == null || minecraft.player == null) return;
    if (!render.getValue()) return;
    BlockPos cell = target;
    if (cell == null) return;
    int fill =
        useCustomAlpha.getValue()
            ? Math.round(fillAlpha.getValue())
            : EspRenderManager.getGlobalFillAlpha();
    int outline =
        useCustomAlpha.getValue()
            ? Math.round(outlineAlpha.getValue())
            : EspRenderManager.getGlobalOutlineAlpha();
    int color = EspRenderManager.getClientColor();
    GizmoStyle style =
        GizmoStyle.strokeAndFill(
            ARGB.color(outline, color), lineWidth.getValue(), ARGB.color(fill, color));
    Gizmos.cuboid(new AABB(cell), style).setAlwaysOnTop();
  }

  private String heldName() {
    if (minecraft.player == null) return "?";
    var stack = minecraft.player.getMainHandItem();
    return stack.getItem()
        + "x"
        + stack.getCount()
        + "@slot"
        + minecraft.player.getInventory().getSelectedSlot();
  }
}
