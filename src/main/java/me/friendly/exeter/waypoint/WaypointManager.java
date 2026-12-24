package me.friendly.exeter.waypoint;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import me.friendly.api.registry.ListRegistry;
import me.friendly.exeter.config.Config;
import me.friendly.exeter.logging.DebugLogger;
import net.minecraft.client.Minecraft;
import net.minecraft.world.level.storage.LevelResource;

/** Owns the waypoint list and persists it to waypoints.json. */
public final class WaypointManager extends ListRegistry<Waypoint> {

  private final Config config;

  public WaypointManager() {
    this.registry = new ArrayList();
    this.config =
        new Config("waypoints.json") {
          @Override
          public void load(Object... source) {
            loadWaypoints();
          }

          @Override
          public void save(Object... destination) {
            saveWaypoints();
          }
        };
  }

  public Waypoint getWaypoint(String name) {
    for (Waypoint waypoint : visibleWaypoints()) {
      if (waypoint.getName().equalsIgnoreCase(name)) {
        return waypoint;
      }
    }
    return null;
  }

  /** Identity of the world/server the player is currently in, or empty when in no world. */
  public String currentScope() {
    Minecraft mc = Minecraft.getInstance();
    if (mc == null) return "";
    var single = mc.getSingleplayerServer();
    if (single != null) {
      // The world folder path. The ROOT world path ends in a "." segment (so its file name is "."
      // for every world), hence normalize before use; the single-player UUID turned out to be
      // shared across saves, so the folder path is the distinguishing identity.
      try {
        var root = single.getWorldPath(LevelResource.ROOT);
        if (root != null) {
          return "singleplayer:" + root.toAbsolutePath().normalize();
        }
      } catch (RuntimeException ignored) {
        // Fall through to the UUID and level name below.
      }
      var uuid = single.getWorldData().getSinglePlayerUUID();
      if (uuid != null) {
        return "singleplayer:" + uuid;
      }
      String levelName = single.getWorldData().getLevelName();
      return "singleplayer:" + (levelName == null || levelName.isEmpty() ? "world" : levelName);
    }
    var server = mc.getCurrentServer();
    if (server != null && server.ip != null && !server.ip.isBlank()) {
      return (server.isRealm() ? "realm:" : "server:") + server.ip.trim().toLowerCase(Locale.ROOT);
    }
    return "";
  }

  /** Waypoints belonging to the current world/server scope. */
  public List<Waypoint> visibleWaypoints() {
    String scope = currentScope();
    if (!scope.isEmpty()) {
      adoptLegacyScope(scope);
    }
    List<Waypoint> visible = new ArrayList<>();
    for (Waypoint waypoint : getRegistry()) {
      if (waypoint.getScope().equals(scope)) {
        visible.add(waypoint);
      }
    }
    return visible;
  }

  /**
   * Moves pre-scope entries into the first scope they are viewed from, preserving the data. The
   * broken scopes written by earlier scope implementations ("singleplayer:." and the shared
   * single-player UUID) count as legacy too.
   */
  private void adoptLegacyScope(String scope) {
    boolean adopted = false;
    for (Waypoint waypoint : getRegistry()) {
      String existing = waypoint.getScope();
      if (existing.isEmpty()
          || existing.equals("singleplayer:.")
          || existing.matches("singleplayer:[0-9a-f-]{36}")) {
        waypoint.setScope(scope);
        adopted = true;
      }
    }
    if (adopted) {
      saveWaypoints();
      DebugLogger.get().logFile("Waypoints", "adopted legacy waypoints into scope " + scope);
    }
  }

  public boolean add(Waypoint waypoint) {
    if (getWaypoint(waypoint.getName()) != null) {
      return false;
    }
    if (waypoint.getScope().isEmpty()) {
      waypoint.setScope(currentScope());
    }
    getRegistry().add(waypoint);
    saveWaypoints();
    return true;
  }

  public boolean remove(String name) {
    Waypoint waypoint = getWaypoint(name);
    if (waypoint == null) {
      return false;
    }
    getRegistry().remove(waypoint);
    saveWaypoints();
    return true;
  }

  /**
   * Pins the player's current position under the first free "Waypoint N" name. Returns the created
   * waypoint, or null when there is no player to pin.
   */
  public Waypoint addHere() {
    Minecraft mc = Minecraft.getInstance();
    if (mc.player == null || mc.level == null) {
      return null;
    }
    int n = getRegistry().size() + 1;
    while (getWaypoint("Waypoint " + n) != null) {
      n++;
    }
    Waypoint waypoint =
        new Waypoint(
            "Waypoint " + n,
            mc.player.getX(),
            mc.player.getY(),
            mc.player.getZ(),
            mc.level.dimension().identifier().toString(),
            true);
    waypoint.setScope(currentScope());
    getRegistry().add(waypoint);
    saveWaypoints();
    return waypoint;
  }

  /**
   * Parses {@code name [x y z]} from the window and commands. A bare name pins the player's current
   * position. Returns null on success, an error message otherwise.
   */
  public String addWaypoint(String[] parts) {
    String name = parts[0];
    double x;
    double y;
    double z;
    Minecraft mc = Minecraft.getInstance();
    if (parts.length == 1) {
      if (mc.player == null || mc.level == null) {
        return "No position: join a world or give x y z.";
      }
      x = mc.player.getX();
      y = mc.player.getY();
      z = mc.player.getZ();
    } else if (parts.length == 4) {
      try {
        x = Double.parseDouble(parts[1]);
        y = Double.parseDouble(parts[2]);
        z = Double.parseDouble(parts[3]);
      } catch (NumberFormatException e) {
        return "Coords must be numbers.";
      }
    } else {
      return "Usage: name [x y z].";
    }
    String dimension =
        mc.level != null ? mc.level.dimension().identifier().toString() : "minecraft:overworld";
    if (!add(new Waypoint(name, x, y, z, dimension, true))) {
      return "Waypoint '" + name + "' already exists.";
    }
    return null;
  }

  public void saveWaypoints() {
    JsonArray array = new JsonArray();
    for (Waypoint waypoint : getRegistry()) {
      JsonObject entry = new JsonObject();
      entry.addProperty("name", waypoint.getName());
      entry.addProperty("x", waypoint.getX());
      entry.addProperty("y", waypoint.getY());
      entry.addProperty("z", waypoint.getZ());
      entry.addProperty("dimension", waypoint.getDimension());
      entry.addProperty("scope", waypoint.getScope());
      entry.addProperty("enabled", waypoint.isEnabled());
      entry.addProperty("color", waypoint.getColor());
      array.add(entry);
    }
    try {
      if (config.getFile().getParentFile() != null) {
        config.getFile().getParentFile().mkdirs();
      }
      try (FileWriter writer = new FileWriter(config.getFile())) {
        writer.write(new GsonBuilder().setPrettyPrinting().create().toJson(array));
      }
    } catch (IOException e) {
      e.printStackTrace();
    }
  }

  private void loadWaypoints() {
    if (!config.getFile().exists()) {
      return;
    }
    try (FileReader reader = new FileReader(config.getFile())) {
      JsonElement root = new JsonParser().parse(reader);
      if (!(root instanceof JsonArray array)) {
        return;
      }
      for (JsonElement node : array) {
        if (!(node instanceof JsonObject entry)) {
          continue;
        }
        try {
          getRegistry()
              .add(
                  new Waypoint(
                      entry.get("name").getAsString(),
                      entry.get("x").getAsDouble(),
                      entry.get("y").getAsDouble(),
                      entry.get("z").getAsDouble(),
                      entry.has("dimension")
                          ? entry.get("dimension").getAsString()
                          : "minecraft:overworld",
                      entry.has("scope") ? entry.get("scope").getAsString() : "",
                      !entry.has("enabled") || entry.get("enabled").getAsBoolean(),
                      entry.has("color") ? entry.get("color").getAsInt() : 0x55FFFF));
        } catch (RuntimeException e) {
          e.printStackTrace();
        }
      }
    } catch (IOException e) {
      e.printStackTrace();
    }
  }
}
