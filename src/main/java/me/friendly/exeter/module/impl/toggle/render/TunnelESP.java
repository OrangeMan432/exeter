package me.friendly.exeter.module.impl.toggle.render;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import me.friendly.api.event.Listener;
import me.friendly.api.event.Stage;
import me.friendly.exeter.events.TickEvent;
import me.friendly.exeter.events.WorldRenderEvent;
import me.friendly.exeter.logging.DebugLogger;
import me.friendly.exeter.module.ModuleType;
import me.friendly.exeter.module.ToggleableModule;
import me.friendly.exeter.properties.EnumProperty;
import me.friendly.exeter.properties.NumberProperty;
import me.friendly.exeter.properties.Property;
import me.friendly.exeter.render.EspRenderManager;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.util.ARGB;
import net.minecraft.world.phys.AABB;

/**
 * Tunnel ESP: finds 1-wide, 2-tall player-dug tunnels and 1x1 vertical shafts in loaded chunks and
 * boxes them.
 *
 * <p>Natural caves are filtered out by requiring a solid floor, ceiling and full side walls along
 * the whole run, plus a minimum run length. The scan only looks at air, so vegetation, water and
 * other non-solid blocks inside a corridor do not break the run.
 */
public final class TunnelESP extends ToggleableModule {

  public enum RenderMode {
    OUTLINED,
    FILLED,
    BOTH
  }

  /** Upper bound on a single run so a pathological corridor cannot stall the scan. */
  private static final int MAX_RUN = 512;

  /** Upper bound on rendered boxes so a huge scan cannot flood the gizmo buffer. */
  private static final int MAX_BOXES = 512;

  private final NumberProperty<Integer> range = new NumberProperty<Integer>(48, 8, 128, "Range");
  private final NumberProperty<Integer> yRange = new NumberProperty<Integer>(24, 4, 64, "Y Range");
  private final Property<Boolean> showTunnels =
      new Property<Boolean>(true, "Tunnels", "horizontal");
  private final Property<Boolean> showShafts = new Property<Boolean>(true, "Shafts", "vertical");
  private final NumberProperty<Integer> minLength =
      new NumberProperty<Integer>(6, 2, 64, "Min Length");
  private final NumberProperty<Integer> minDepth =
      new NumberProperty<Integer>(4, 2, 64, "Min Depth");
  private final NumberProperty<Integer> rescanInterval =
      new NumberProperty<Integer>(10, 1, 50, "Rescan Ticks");
  private final EnumProperty<RenderMode> renderMode =
      new EnumProperty<RenderMode>(RenderMode.BOTH, "Render", "mode");
  private final NumberProperty<Float> lineWidth =
      new NumberProperty<Float>(2.0f, 0.5f, 5.0f, "Line Width");
  private final Property<Boolean> useCustomAlpha =
      new Property<Boolean>(false, "Custom Alpha", "CustomAlpha");
  private final NumberProperty<Float> fillAlpha =
      new NumberProperty<Float>(40f, 0f, 255f, "Fill Alpha", "FillAlpha");
  private final NumberProperty<Float> outlineAlpha =
      new NumberProperty<Float>(255f, 0f, 255f, "Outline Alpha", "OutlineAlpha");

  private final List<AABB> boxes = new ArrayList<>();
  private final Set<String> knownRuns = new HashSet<>();
  private final Set<String> scanRuns = new HashSet<>();
  private int horizontalCount;
  private int verticalCount;
  private int lastHorizontalCount;
  private int lastVerticalCount;
  private String tag;
  private int tickCounter;

  public TunnelESP() {
    super(
        "TunnelESP",
        new String[] {"tunnel", "tunnels", "tunnelesp", "shafts"},
        0x00E5FF,
        ModuleType.RENDER);
    setDescription("Highlights player-made 2x1 tunnels and 1x1 vertical shafts.");
    minLength.visibleWhen(() -> showTunnels.getValue());
    minDepth.visibleWhen(() -> showShafts.getValue());
    fillAlpha.visibleWhen(() -> useCustomAlpha.getValue());
    outlineAlpha.visibleWhen(() -> useCustomAlpha.getValue());
    offerProperties(
        range,
        yRange,
        showTunnels,
        showShafts,
        minLength,
        minDepth,
        rescanInterval,
        renderMode,
        lineWidth,
        useCustomAlpha,
        fillAlpha,
        outlineAlpha);
    range.setDescription("Horizontal radius searched for tunnels and shafts.");
    yRange.setDescription("How far above and below you to search.");
    showTunnels.setDescription("Highlights 1-wide, 2-tall tunnels.");
    showShafts.setDescription("Highlights 1x1 vertical shafts.");
    minLength.setDescription("Shortest horizontal tunnel to draw, in blocks.");
    minDepth.setDescription("Shortest vertical shaft to draw, in blocks.");
    rescanInterval.setDescription("How often the area is rescanned, in ticks.");
    renderMode.setDescription("Whether boxes are filled, outlined, or both.");
    lineWidth.setDescription("Outline thickness in pixels.");
    useCustomAlpha.setDescription(
        "Use the Fill/Outline Alpha below instead of the global ESP alphas.");
    fillAlpha.setDescription("Box fill opacity, 0-255.");
    outlineAlpha.setDescription("Box outline opacity, 0-255.");

    this.listeners.add(
        new Listener<TickEvent>("tunnel_esp_tick") {
          @Override
          public void call(TickEvent event) {
            if (event.getStage() != Stage.PRE) return;
            onTick();
          }
        });
    this.listeners.add(
        new Listener<WorldRenderEvent>("tunnel_esp_render") {
          @Override
          public void call(WorldRenderEvent event) {
            onRender();
          }
        });
  }

  @Override
  protected void onEnable() {
    super.onEnable();
    clearState();
    tickCounter = 0;
    DebugLogger.get()
        .log(
            getLabel(),
            DebugLogger.Level.INFO,
            "enabled (range="
                + range.getValue()
                + ", yRange="
                + yRange.getValue()
                + ", minLength="
                + minLength.getValue()
                + ", minDepth="
                + minDepth.getValue()
                + ", tunnels="
                + showTunnels.getValue()
                + ", shafts="
                + showShafts.getValue()
                + ")");
  }

  @Override
  protected void onDisable() {
    super.onDisable();
    clearState();
    DebugLogger.get().log(getLabel(), DebugLogger.Level.INFO, "disabled");
  }

  @Override
  public String getTag() {
    return tag;
  }

  private void clearState() {
    boxes.clear();
    knownRuns.clear();
    scanRuns.clear();
    horizontalCount = 0;
    verticalCount = 0;
    lastHorizontalCount = 0;
    lastVerticalCount = 0;
    tag = null;
  }

  private void onTick() {
    tickCounter++;
    if (tickCounter < rescanInterval.getValue()) return;
    tickCounter = 0;
    rescan();
  }

  private void rescan() {
    boxes.clear();
    scanRuns.clear();
    horizontalCount = 0;
    verticalCount = 0;
    if (minecraft.level == null || minecraft.player == null) {
      updateTag();
      return;
    }

    BlockPos center = minecraft.player.blockPosition();
    int r = range.getValue();
    int yr = yRange.getValue();
    int minX = center.getX() - r;
    int maxX = center.getX() + r;
    int minY = center.getY() - yr;
    int maxY = center.getY() + yr;
    int minZ = center.getZ() - r;
    int maxZ = center.getZ() + r;

    int minChunkX = minX >> 4;
    int maxChunkX = maxX >> 4;
    int minChunkZ = minZ >> 4;
    int maxChunkZ = maxZ >> 4;
    int sectionMinY = Math.max(minY >> 4, minecraft.level.getMinSectionY());
    int sectionMaxY = Math.min(maxY >> 4, minecraft.level.getMaxSectionY());

    scan:
    for (int cx = minChunkX; cx <= maxChunkX; cx++) {
      for (int cz = minChunkZ; cz <= maxChunkZ; cz++) {
        if (!minecraft.level.hasChunk(cx, cz)) continue;
        var chunk = minecraft.level.getChunk(cx, cz);
        int chunkMinSection = chunk.getMinSectionY();
        for (int sy = sectionMinY; sy <= sectionMaxY; sy++) {
          int sectionIndex = sy - chunkMinSection;
          if (sectionIndex < 0 || sectionIndex >= chunk.getSections().length) continue;
          var section = chunk.getSection(sectionIndex);
          if (section.hasOnlyAir()) continue;
          int baseX = cx << 4;
          int baseY = sy << 4;
          int baseZ = cz << 4;
          for (int y = 0; y < 16; y++) {
            int worldY = baseY + y;
            if (worldY < minY || worldY > maxY) continue;
            for (int z = 0; z < 16; z++) {
              int worldZ = baseZ + z;
              if (worldZ < minZ || worldZ > maxZ) continue;
              for (int x = 0; x < 16; x++) {
                int worldX = baseX + x;
                if (worldX < minX || worldX > maxX) continue;
                if (!section.getBlockState(x, y, z).isAir()) continue;
                checkCell(new BlockPos(worldX, worldY, worldZ));
                if (boxes.size() >= MAX_BOXES) break scan;
              }
            }
          }
        }
      }
    }

    updateTag();
    if (horizontalCount != lastHorizontalCount || verticalCount != lastVerticalCount) {
      lastHorizontalCount = horizontalCount;
      lastVerticalCount = verticalCount;
      DebugLogger.get()
          .logFile(
              getLabel(),
              "scan found "
                  + horizontalCount
                  + " tunnels, "
                  + verticalCount
                  + " shafts (range="
                  + r
                  + ", yRange="
                  + yr
                  + ")");
    }

    collectNewRuns();
  }

  private void checkCell(BlockPos pos) {
    if (boxes.size() >= MAX_BOXES) return;

    if (showTunnels.getValue()) {
      if (isTunnelCell(pos, true) && !isTunnelCell(pos.west(), true)) {
        int endX = extendTunnel(pos, true);
        if (endX - pos.getX() + 1 >= minLength.getValue()) {
          addBox(
              runKey('X', pos, endX - pos.getX() + 1),
              new AABB(
                  pos.getX(), pos.getY(), pos.getZ(), endX + 1, pos.getY() + 2, pos.getZ() + 1),
              true);
        }
      }
      if (boxes.size() < MAX_BOXES
          && isTunnelCell(pos, false)
          && !isTunnelCell(pos.north(), false)) {
        int endZ = extendTunnel(pos, false);
        if (endZ - pos.getZ() + 1 >= minLength.getValue()) {
          addBox(
              runKey('Z', pos, endZ - pos.getZ() + 1),
              new AABB(
                  pos.getX(), pos.getY(), pos.getZ(), pos.getX() + 1, pos.getY() + 2, endZ + 1),
              true);
        }
      }
    }

    if (showShafts.getValue() && boxes.size() < MAX_BOXES) {
      if (isShaftCell(pos) && !isShaftCell(pos.below())) {
        int endY = extendShaft(pos);
        if (endY - pos.getY() + 1 >= minDepth.getValue()) {
          addBox(
              runKey('Y', pos, endY - pos.getY() + 1),
              new AABB(
                  pos.getX(), pos.getY(), pos.getZ(), pos.getX() + 1, endY + 1, pos.getZ() + 1),
              false);
        }
      }
    }
  }

  /** True when pos is the lower cell of a 2-tall, 1-wide corridor running along X or Z. */
  private boolean isTunnelCell(BlockPos pos, boolean alongX) {
    if (!isOpen(pos) || !isOpen(pos.above())) return false;
    if (!isSolid(pos.below()) || !isSolid(pos.above(2))) return false;
    if (alongX) {
      return isSolid(pos.north())
          && isSolid(pos.north().above())
          && isSolid(pos.south())
          && isSolid(pos.south().above());
    }
    return isSolid(pos.east())
        && isSolid(pos.east().above())
        && isSolid(pos.west())
        && isSolid(pos.west().above());
  }

  /** True when pos is part of a 1x1 vertical shaft: open, four solid sides, open above or below. */
  private boolean isShaftCell(BlockPos pos) {
    if (!isOpen(pos)) return false;
    for (Direction dir : Direction.Plane.HORIZONTAL) {
      if (!isSolid(pos.relative(dir))) return false;
    }
    return isOpen(pos.above()) || isOpen(pos.below());
  }

  private int extendTunnel(BlockPos start, boolean alongX) {
    int end = alongX ? start.getX() : start.getZ();
    int limit = end + MAX_RUN;
    while (end < limit) {
      int next = end + 1;
      BlockPos nextPos =
          alongX
              ? new BlockPos(next, start.getY(), start.getZ())
              : new BlockPos(start.getX(), start.getY(), next);
      if (!isTunnelCell(nextPos, alongX)) break;
      end = next;
    }
    return end;
  }

  private int extendShaft(BlockPos start) {
    int endY = start.getY();
    int limit = endY + MAX_RUN;
    while (endY < limit) {
      BlockPos next = new BlockPos(start.getX(), endY + 1, start.getZ());
      if (!isShaftCell(next)) break;
      endY++;
    }
    return endY;
  }

  private void addBox(String key, AABB box, boolean horizontal) {
    if (boxes.size() >= MAX_BOXES) return;
    boxes.add(box);
    scanRuns.add(key);
    if (horizontal) {
      horizontalCount++;
    } else {
      verticalCount++;
    }
  }

  private static String runKey(char kind, BlockPos start, int length) {
    return kind + ":" + start.getX() + ":" + start.getY() + ":" + start.getZ() + ":" + length;
  }

  /**
   * Compares this scan against the previous one and reports runs that were not there before. The
   * message goes through {@link DebugLogger#log}, so it only fires when TunnelESP is enabled in the
   * Debug module and notifications are turned on.
   */
  private void collectNewRuns() {
    int newTunnels = 0;
    int newShafts = 0;
    for (String key : scanRuns) {
      if (knownRuns.contains(key)) continue;
      if (key.charAt(0) == 'Y') {
        newShafts++;
      } else {
        newTunnels++;
      }
    }
    knownRuns.clear();
    knownRuns.addAll(scanRuns);
    if (newTunnels == 0 && newShafts == 0) return;

    StringBuilder message = new StringBuilder("found ");
    if (newTunnels > 0) {
      message.append(newTunnels).append(newTunnels == 1 ? " new tunnel" : " new tunnels");
    }
    if (newShafts > 0) {
      if (newTunnels > 0) message.append(", ");
      message.append(newShafts).append(newShafts == 1 ? " new shaft" : " new shafts");
    }
    DebugLogger.get().log(getLabel(), DebugLogger.Level.INFO, message.toString());
  }

  private void updateTag() {
    if (horizontalCount == 0 && verticalCount == 0) {
      tag = null;
      return;
    }
    StringBuilder builder = new StringBuilder();
    if (horizontalCount > 0) {
      builder.append(horizontalCount).append(" tunnels");
    }
    if (verticalCount > 0) {
      if (builder.length() > 0) builder.append(", ");
      builder.append(verticalCount).append(" shafts");
    }
    tag = builder.toString();
  }

  private boolean isSolid(BlockPos pos) {
    return minecraft.level.getBlockState(pos).isSolid();
  }

  private boolean isOpen(BlockPos pos) {
    return !minecraft.level.getBlockState(pos).isSolid();
  }

  private void onRender() {
    if (boxes.isEmpty()) return;
    boolean filled =
        renderMode.getValue() == RenderMode.FILLED || renderMode.getValue() == RenderMode.BOTH;
    boolean outlined =
        renderMode.getValue() == RenderMode.OUTLINED || renderMode.getValue() == RenderMode.BOTH;

    int fillAlphaVal =
        useCustomAlpha.getValue()
            ? Math.round(fillAlpha.getValue())
            : EspRenderManager.getGlobalFillAlpha();
    int outlineAlphaVal =
        useCustomAlpha.getValue()
            ? Math.round(outlineAlpha.getValue())
            : EspRenderManager.getGlobalOutlineAlpha();

    int color = EspRenderManager.getClientColor();
    int fillColor = ARGB.color(fillAlphaVal, color);
    int outlineColor = ARGB.color(outlineAlphaVal, color);

    GizmoStyle style;
    if (filled && outlined) {
      style = GizmoStyle.strokeAndFill(outlineColor, lineWidth.getValue(), fillColor);
    } else if (filled) {
      style = GizmoStyle.fill(fillColor);
    } else {
      style = GizmoStyle.stroke(outlineColor, lineWidth.getValue());
    }

    for (AABB box : boxes) {
      Gizmos.cuboid(box, style).setAlwaysOnTop();
    }
  }
}
