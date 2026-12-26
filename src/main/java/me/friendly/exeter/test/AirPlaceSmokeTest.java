package me.friendly.exeter.test;

import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import me.friendly.exeter.core.Exeter;
import me.friendly.exeter.module.Module;
import me.friendly.exeter.module.ToggleableModule;
import me.friendly.exeter.properties.Property;
import me.friendly.exeter.util.PlayerUtil;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;

/**
 * Automated AirPlace scenario for the local dedicated server. Active only with {@code
 * EXETER_AIRPLACE_TEST=1}: connects, waits for dirt in the hotbar (delivered via RCON), aims at the
 * cell three blocks south of the feet at eye level (seeded with an insta-breakable torch cover by
 * the harness), holds use, records the client-side block state at the target, then quits.
 * Server-side verification is done by the harness over RCON. Optional env: {@code
 * EXETER_AIRPLACE_MODE=GRIM|VANILLA} (default GRIM).
 */
public final class AirPlaceSmokeTest {

  private AirPlaceSmokeTest() {}

  public static void maybeStart() {
    String env = System.getenv("EXETER_AIRPLACE_TEST");
    if (!"1".equals(env) && !Boolean.getBoolean("exeter.airPlaceTest")) return;
    Thread thread = new Thread(AirPlaceSmokeTest::run, "Exeter-AirPlaceSmokeTest");
    thread.setDaemon(true);
    thread.start();
  }

  private static void mark(String message) {
    String line = "[Exeter] AirPlaceSmokeTest: " + message;
    System.out.println(line);
    try (java.io.FileWriter writer = new java.io.FileWriter("smoke-markers.log", true)) {
      writer.write("[" + java.time.LocalTime.now() + "] " + line + "\n");
    } catch (java.io.IOException ignored) {
    }
  }

  private static <T> T onMain(Minecraft mc, Supplier<T> call) throws Exception {
    return mc.submit(call).get(10, TimeUnit.SECONDS);
  }

  private static void run() {
    try {
      Minecraft mc = Minecraft.getInstance();
      if (!waitForTitle(mc)) return;
      // The dedicated server occasionally drops the first connect during join ("entity ID
      // before ID assignment"); retry a few times before giving up.
      boolean joined = false;
      for (int attempt = 0; attempt < 4 && !joined; attempt++) {
        mc.execute(
            () -> {
              Screen parent = mc.gui.screen();
              ServerData data =
                  new ServerData("ExeterSmoke", "127.0.0.1:25565", ServerData.Type.OTHER);
              ConnectScreen.startConnecting(
                  parent, mc, ServerAddress.parseString("127.0.0.1:25565"), data, false, null);
            });
        mark("connecting to local server");
        long deadline = System.currentTimeMillis() + 90_000;
        while ((mc.level == null || mc.player == null) && System.currentTimeMillis() < deadline) {
          Thread.sleep(1000);
        }
        joined = mc.level != null && mc.player != null;
        if (!joined) {
          mark("connect attempt " + attempt + " failed, retrying");
          Thread.sleep(3000);
        }
      }
      if (!joined) {
        mark("failed: could not join after retries");
        return;
      }
      mark("joined world");
      if (!waitForItems(mc)) return;
      mark("items present, settling");
      Thread.sleep(4000);

      String mode = System.getenv().getOrDefault("EXETER_AIRPLACE_MODE", "GRIM");
      BlockPos target =
          onMain(
              mc,
              () -> {
                setAnticheatMode(mode);
                enableModule("anticheat");
                disableModule("sprint");
                disableModule("speed");
                // Stand still south-facing (RCON tp): target is the open cell 3 south of the
                // feet column at one above feet level, with air on every side.
                BlockPos feet = mc.player.blockPosition();
                BlockPos cell = new BlockPos(feet.getX(), feet.getY() + 1, feet.getZ() + 3);
                // Hold the dirt stack the harness delivered.
                int dirt = -1;
                for (int i = 0; i < 9; i++) {
                  if (mc.player.getInventory().getItem(i).is(Items.DIRT)) {
                    dirt = i;
                    break;
                  }
                }
                if (dirt >= 0) {
                  mc.player.getInventory().setSelectedSlot(dirt);
                  PlayerUtil.swapTo(dirt);
                }
                aimAt(mc, cell);
                enableModule("airplace");
                return cell;
              });
      // Let the aimed rotation reach the server on a flying packet before pressing use, so
      // Grim dig/place raycasts use this rotation instead of the teleport facing.
      for (int i = 0; i < 5; i++) {
        onMain(
            mc,
            () -> {
              aimAt(mc, target);
              return null;
            });
        Thread.sleep(200);
      }
      onMain(
          mc,
          () -> {
            mc.options.keyUse.setDown(true);
            return null;
          });
      mark("enabled airplace mode=" + mode + " target=" + target.toShortString());
      // Keep aiming at the (now filled) cell while use is held, like a player staring at it.
      for (int i = 0; i < 15; i++) {
        onMain(
            mc,
            () -> {
              aimAt(mc, target);
              return null;
            });
        Thread.sleep(200);
      }
      onMain(
          mc,
          () -> {
            mc.options.keyUse.setDown(false);
            return null;
          });
      Thread.sleep(1500);
      String state = onMain(mc, () -> String.valueOf(mc.level.getBlockState(target)));
      mark("client target state=" + state + " at " + target.toShortString());
      onMain(
          mc,
          () -> {
            disableModule("airplace");
            return null;
          });
      Thread.sleep(500);
      mc.execute(mc::stop);
    } catch (InterruptedException ignored) {
      Thread.currentThread().interrupt();
    } catch (Exception e) {
      mark("failed: " + e);
    }
  }

  private static void aimAt(Minecraft mc, BlockPos cell) {
    Vec3 center = Vec3.atCenterOf(cell);
    PlayerUtil.setRotation(PlayerUtil.getYaw(center), PlayerUtil.getPitch(center));
  }

  @SuppressWarnings({"unchecked", "rawtypes"})
  private static void setAnticheatMode(String mode) {
    Module module = Exeter.getInstance().getModuleManager().getModuleByAlias("anticheat");
    if (module == null) return;
    Property<?> prop = module.getPropertyByAlias("m");
    if (prop == null) return;
    try {
      ((Property) prop).setValue(Enum.valueOf((Class<Enum>) prop.getValue().getClass(), mode));
    } catch (Exception e) {
      mark("set anticheat mode failed: " + e);
    }
  }

  private static void disableModule(String alias) {
    Module module = Exeter.getInstance().getModuleManager().getModuleByAlias(alias);
    if (module instanceof ToggleableModule toggleable && toggleable.isRunning()) {
      toggleable.setRunning(false);
    }
  }

  private static void enableModule(String alias) {
    Module module = Exeter.getInstance().getModuleManager().getModuleByAlias(alias);
    if (module instanceof ToggleableModule toggleable) {
      toggleable.setRunning(true);
    }
  }

  private static boolean waitForTitle(Minecraft mc) throws InterruptedException {
    long deadline = System.currentTimeMillis() + 180_000;
    while (System.currentTimeMillis() < deadline) {
      Screen screen = mc.gui == null ? null : mc.gui.screen();
      if (screen instanceof TitleScreen) {
        mark("at title screen");
        return true;
      }
      Thread.sleep(1000);
    }
    mark("timed out waiting for title screen");
    return false;
  }

  private static boolean waitForWorld(Minecraft mc) throws InterruptedException {
    long deadline = System.currentTimeMillis() + 240_000;
    while ((mc.level == null || mc.player == null) && System.currentTimeMillis() < deadline) {
      Thread.sleep(1000);
    }
    if (mc.level == null || mc.player == null) {
      mark("timed out waiting for world");
      return false;
    }
    return true;
  }

  private static boolean waitForItems(Minecraft mc) throws Exception {
    long deadline = System.currentTimeMillis() + 600_000;
    while (System.currentTimeMillis() < deadline) {
      Boolean ready =
          onMain(
              mc,
              () -> {
                if (mc.player == null) return false;
                var inv = mc.player.getInventory();
                for (int i = 0; i < 9; i++) {
                  if (inv.getItem(i).is(Items.DIRT)) return true;
                }
                return false;
              });
      if (Boolean.TRUE.equals(ready)) return true;
      Thread.sleep(2000);
    }
    mark("timed out waiting for items");
    return false;
  }
}
