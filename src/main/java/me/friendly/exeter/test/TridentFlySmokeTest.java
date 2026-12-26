package me.friendly.exeter.test;

import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import me.friendly.exeter.core.Exeter;
import me.friendly.exeter.module.Module;
import me.friendly.exeter.module.ToggleableModule;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.world.item.Items;

/**
 * Automated TridentFly scenario for the local Grim server. Active only with {@code
 * EXETER_TRIDENTFLY_TEST=1} (or {@code -Dexeter.tridentFlyTest=true}): connects to the local Paper
 * server, waits until the harness has delivered a riptide trident + water bucket (via RCON),
 * enables TridentFly with forward held, records flight metrics to {@code smoke-markers.log}, then
 * quits. Never runs in normal play.
 */
public final class TridentFlySmokeTest {

  private TridentFlySmokeTest() {}

  public static void maybeStart() {
    String env = System.getenv("EXETER_TRIDENTFLY_TEST");
    if (!"1".equals(env) && !Boolean.getBoolean("exeter.tridentFlyTest")) return;
    Thread thread = new Thread(TridentFlySmokeTest::run, "Exeter-TridentFlySmokeTest");
    thread.setDaemon(true);
    thread.start();
  }

  private static void mark(String message) {
    String line = "[Exeter] TridentFlySmokeTest: " + message;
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
      mc.execute(
          () -> {
            Screen parent = mc.gui.screen();
            ServerData data =
                new ServerData("ExeterSmoke", "127.0.0.1:25565", ServerData.Type.OTHER);
            ConnectScreen.startConnecting(
                parent, mc, ServerAddress.parseString("127.0.0.1:25565"), data, false, null);
          });
      mark("connecting to local server");
      if (!waitForWorld(mc)) return;
      mark("joined world");
      if (!waitForItems(mc)) return;
      mark("items present, settling");
      Thread.sleep(5000);

      double[] start =
          onMain(
              mc,
              () -> {
                setAnticheatMode("GRIM");
                enableModule("anticheat");
                disableModule("sprint");
                disableModule("speed");
                enableModule("tridentfly");
                return new double[] {mc.player.getX(), mc.player.getY(), mc.player.getZ()};
              });
      mark("enabled tridentfly at " + start[0] + "," + start[1] + "," + start[2]);

      double maxY = start[1];
      double maxDist = 0.0;
      long deadline = System.currentTimeMillis() + 35_000;
      long lastSampleMark = 0;
      while (System.currentTimeMillis() < deadline) {
        double[] pos =
            onMain(
                mc,
                () ->
                    mc.player == null
                        ? null
                        : new double[] {mc.player.getX(), mc.player.getY(), mc.player.getZ()});
        if (pos != null) {
          maxY = Math.max(maxY, pos[1]);
          double dist = Math.hypot(pos[0] - start[0], pos[2] - start[2]);
          maxDist = Math.max(maxDist, dist);
          if (System.currentTimeMillis() - lastSampleMark > 5000) {
            lastSampleMark = System.currentTimeMillis();
            mark(
                "sample pos="
                    + pos[0]
                    + ","
                    + pos[1]
                    + ","
                    + pos[2]
                    + " maxHeightGain="
                    + (maxY - start[1])
                    + " maxHorizDist="
                    + maxDist);
          }
        }
        Thread.sleep(100);
      }

      double[] end =
          onMain(
              mc,
              () -> {
                disableModule("tridentfly");
                mc.options.keyUp.setDown(false);
                return mc.player == null
                    ? null
                    : new double[] {mc.player.getX(), mc.player.getY(), mc.player.getZ()};
              });
      String endText = end == null ? "null" : end[0] + "," + end[1] + "," + end[2];
      mark(
          "summary start="
              + start[0]
              + ","
              + start[1]
              + ","
              + start[2]
              + " end="
              + endText
              + " maxHeightGain="
              + (maxY - start[1])
              + " maxHorizDist="
              + maxDist);
      mc.execute(mc::stop);
    } catch (InterruptedException ignored) {
      Thread.currentThread().interrupt();
    } catch (Exception e) {
      mark("failed: " + e);
    }
  }

  @SuppressWarnings({"unchecked", "rawtypes"})
  private static void setAnticheatMode(String mode) {
    Module module = Exeter.getInstance().getModuleManager().getModuleByAlias("anticheat");
    if (module == null) return;
    me.friendly.exeter.properties.Property<?> prop = module.getPropertyByAlias("m");
    if (prop == null) return;
    ((me.friendly.exeter.properties.Property) prop)
        .setValue(Enum.valueOf((Class<Enum>) prop.getValue().getClass(), mode));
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
                boolean water = false;
                boolean trident = false;
                var inv = mc.player.getInventory();
                for (int i = 0; i < 36; i++) {
                  var stack = inv.getItem(i);
                  if (stack.is(Items.WATER_BUCKET)) water = true;
                  if (stack.is(Items.TRIDENT)) trident = true;
                }
                return water && trident;
              });
      if (Boolean.TRUE.equals(ready)) return true;
      Thread.sleep(2000);
    }
    mark("timed out waiting for items");
    return false;
  }
}
