package me.friendly.exeter.core;

import java.io.*;
import java.io.File;
import me.friendly.api.event.basic.BasicEventManager;
import me.friendly.exeter.BuildInfo;
import me.friendly.exeter.account.AccountManager;
import me.friendly.exeter.command.CommandManager;
import me.friendly.exeter.config.ConfigManager;
import me.friendly.exeter.config.ExeterConfig;
import me.friendly.exeter.friend.FriendManager;
import me.friendly.exeter.keybind.KeybindManager;
import me.friendly.exeter.logging.Logger;
import me.friendly.exeter.macro.MacroManager;
import me.friendly.exeter.module.ModuleManager;
import me.friendly.exeter.plugin.PluginManager;
import me.friendly.exeter.proxy.ProxyManager;
import me.friendly.exeter.waypoint.WaypointManager;

/**
 * Exeter client for Fabric 26.2
 *
 * <p>Exeter client. A client created by Friendly, for Minecraft version 1.8. It has been released
 * or leaked on that version. Gopro336 has obtained that version, and here, has reconstructed the
 * original source code. In this process, Gopro has also ported the client to his preferred version
 * and platform, Minecraft 26.2 Fabric. Furthermore, Gopro has done work to clean up the decompiled
 * code, and javadoc it.
 *
 * @author Friendly
 * @author Gopro336
 * @version b24
 */
public final class Exeter {
  private static Exeter instance = null;
  public static final String TITLE = "Exeter";
  public static final String HASH = BuildInfo.HASH;
  public static final String BUILD = BuildInfo.BUILD;
  public static final int COMMITS_SINCE_TAG = BuildInfo.COMMITS_SINCE_TAG;
  public static final boolean AT_TAG = COMMITS_SINCE_TAG == 0;
  public static final boolean DIRTY = BuildInfo.DIRTY;
  public final long startTime = System.nanoTime() / 1000000L;
  private BasicEventManager eventManager;
  private KeybindManager keybindManager;
  private ModuleManager moduleManager;
  private CommandManager commandManager;
  private FriendManager friendManager;
  private MacroManager macroManager;
  private ProxyManager proxyManager;
  private WaypointManager waypointManager;
  private ConfigManager configManager;
  private ExeterConfig exeterConfig;
  private AccountManager accountManager;
  private PluginManager pluginManager;
  private File directory;

  public Exeter() {

    Logger.getLogger().print("Initializing...");
    instance = this;

    // In exeter 1.8, the config file is named clarinet for whatever reason. I changed that to be
    // exeter
    this.directory = new File("config/exeter");

    if (!this.directory.exists()) {
      Logger.getLogger()
          .print(
              String.format(
                  "%s client directory.",
                  this.directory.mkdirs() ? "Created" : "Failed to create"));
    }
    this.eventManager = new BasicEventManager();
    this.configManager = new ConfigManager();
    this.friendManager = new FriendManager();
    this.proxyManager = new ProxyManager();
    this.waypointManager = new WaypointManager();
    this.keybindManager = new KeybindManager();
    this.commandManager = new CommandManager();
    this.macroManager = new MacroManager();
    this.exeterConfig = new ExeterConfig();
    this.moduleManager = new ModuleManager();
    this.accountManager = new AccountManager();
    this.pluginManager = new PluginManager();
    try {
      this.pluginManager.onLoad();
      System.out.println("Plugin manager started.");
      System.out.println(this.pluginManager.getList() + "has been loaded.");
    } catch (IOException e) {
      e.printStackTrace();
    }
    me.friendly.exeter.util.TotemPopTracker.getInstance();
    this.getConfigManager().getRegistry().forEach(config -> config.load(new Object[0]));
    Runtime.getRuntime()
        .addShutdownHook(
            new Thread("Shutdown Hook Thread") {

              @Override
              public void run() {
                Logger.getLogger().print("Shutting down...");
                getConfigManager().getRegistry().forEach(config -> config.save(new Object[0]));
                Logger.getLogger().print("Shutdown.");
              }
            });
    Logger.getLogger()
        .print(
            String.format(
                "Initialized, took %s milliseconds.",
                System.nanoTime() / 1000000L - this.startTime));
    me.friendly.exeter.test.SmokeTest.maybeStart();
  }

  public static Exeter getInstance() {
    return instance;
  }

  public ModuleManager getModuleManager() {
    return this.moduleManager;
  }

  public CommandManager getCommandManager() {
    return this.commandManager;
  }

  public KeybindManager getKeybindManager() {
    return this.keybindManager;
  }

  public FriendManager getFriendManager() {
    return this.friendManager;
  }

  public MacroManager getMacroManager() {
    return this.macroManager;
  }

  public ProxyManager getProxyManager() {
    return this.proxyManager;
  }

  public WaypointManager getWaypointManager() {
    return this.waypointManager;
  }

  public BasicEventManager getEventManager() {
    return this.eventManager;
  }

  public ConfigManager getConfigManager() {
    return this.configManager;
  }

  public ExeterConfig getExeterConfig() {
    return this.exeterConfig;
  }

  public AccountManager getAccountManager() {
    return this.accountManager;
  }

  public PluginManager getPluginManager() {
    return this.pluginManager;
  }

  public File getDirectory() {
    return this.directory;
  }
}
