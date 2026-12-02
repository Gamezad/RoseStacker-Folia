package dev.rosewood.rosestacker;

import dev.rosewood.rosegarden.RosePlugin;
import dev.rosewood.rosegarden.config.SettingHolder;
import dev.rosewood.rosegarden.manager.Manager;
import dev.rosewood.rosegarden.utils.NMSUtil;
import dev.rosewood.rosestacker.api.RoseStackerAPI;
import dev.rosewood.rosestacker.config.SettingKey;
import dev.rosewood.rosestacker.hook.RoseStackerPlaceholderExpansion;
import dev.rosewood.rosestacker.hook.ShopGuiPlusHook;
import dev.rosewood.rosestacker.hook.WildChestsStackerProvider;
import dev.rosewood.rosestacker.hook.WorldGuardHook;
import dev.rosewood.rosestacker.listener.BeeListener;
import dev.rosewood.rosestacker.listener.BlockListener;
import dev.rosewood.rosestacker.listener.BreedingListener;
import dev.rosewood.rosestacker.listener.EntitiesLoadListener;
import dev.rosewood.rosestacker.listener.EntityListener;
import dev.rosewood.rosestacker.listener.FoliaListener;
import dev.rosewood.rosestacker.listener.InteractListener;
import dev.rosewood.rosestacker.listener.ItemListener;
import dev.rosewood.rosestacker.listener.SkyblockHookListener;
import dev.rosewood.rosestacker.listener.StackToolListener;
import dev.rosewood.rosestacker.listener.WorldListener;
import dev.rosewood.rosestacker.listener.zap.LegacyZapListener;
import dev.rosewood.rosestacker.listener.zap.ModernPaperZapListener;
import dev.rosewood.rosestacker.manager.CommandManager;
import dev.rosewood.rosestacker.manager.EntityCacheManager;
import dev.rosewood.rosestacker.manager.HologramManager;
import dev.rosewood.rosestacker.manager.LocaleManager;
import dev.rosewood.rosestacker.manager.PlayerCacheManager;
import dev.rosewood.rosestacker.manager.StackManager;
import dev.rosewood.rosestacker.manager.StackSettingManager;
import dev.rosewood.rosestacker.nms.NMSAdapter;
import dev.rosewood.rosestacker.utils.FoliaCompat;
import dev.rosewood.rosestacker.utils.StackerUtils;
import dev.rosewood.rosestacker.utils.ThreadUtils;
import java.util.List;
import org.bukkit.Bukkit;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.plugin.PluginManager;

/**
 * @author Esophose
 */
public class RoseStacker extends RosePlugin implements Listener {

    /**
     * The running instance of RoseStacker on the server
     */
    private static RoseStacker instance;
    private RoseStackerPlaceholderExpansion placeholderExpansion;

    public static RoseStacker getInstance() {
        return instance;
    }

    public RoseStacker() {
        super(82729, 5517, null, LocaleManager.class, CommandManager.class);

        instance = this;
    }

    @Override
    public void onEnable() {
        // PlugMan may re-enable the same JavaPlugin object without reconstructing it.
        instance = this;
        super.onEnable();
    }

    @Override
    public void onLoad() {
        super.onLoad();

        if (!NMSAdapter.isValidVersion()) {
            this.getLogger().severe(String.format("RoseStacker only supports %s through %s. The plugin has been disabled.", StackerUtils.MIN_SUPPORTED_VERSION, StackerUtils.MAX_SUPPORTED_VERSION));
            Bukkit.getPluginManager().disablePlugin(this);
            return;
        }

        WorldGuardHook.registerFlag();
    }

    @Override
    public void enable() {
        // Register listeners
        PluginManager pluginManager = Bukkit.getPluginManager();
        pluginManager.registerEvents(this, this);
        pluginManager.registerEvents(new BlockListener(this), this);
        pluginManager.registerEvents(new WorldListener(this), this);
        EntityListener entityListener = new EntityListener(this);
        pluginManager.registerEvents(entityListener, this);
        pluginManager.registerEvents(new InteractListener(this), this);
        pluginManager.registerEvents(new ItemListener(this), this);
        pluginManager.registerEvents(new StackToolListener(this), this);
        pluginManager.registerEvents(new BreedingListener(this), this);
        pluginManager.registerEvents(new BeeListener(this), this);

        if (NMSUtil.isPaper() && (NMSUtil.getVersionNumber() > 26 || (NMSUtil.getVersionNumber() == 26 && NMSUtil.getMinorVersionNumber() >= 2))) {
            pluginManager.registerEvents(new ModernPaperZapListener(entityListener), this);
        } else {
            pluginManager.registerEvents(new LegacyZapListener(entityListener), this);
        }

        if (NMSUtil.getVersionNumber() >= 17) {
            try {
                Class.forName("org.bukkit.event.world.EntitiesLoadEvent");
                pluginManager.registerEvents(new EntitiesLoadListener(this), this);
            } catch (ClassNotFoundException e) {
                this.getLogger().severe("Your version of 1.17 is VERY OUTDATED! Stacked entities and items WILL NOT LOAD until you update!");
            }
        }

        // Try to hook with PlaceholderAPI
        if (Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI")) {
            RoseStackerPlaceholderExpansion expansion = new RoseStackerPlaceholderExpansion(this);
            if (expansion.register()) {
                this.placeholderExpansion = expansion;
            } else {
                this.getLogger().warning("Could not register the PlaceholderAPI expansion");
            }
        }

        // Try to hook with ShopGuiPlus and skyblock plugins
        ThreadUtils.runSync(() -> {
            if (Bukkit.getPluginManager().isPluginEnabled("ShopGUIPlus"))
                ShopGuiPlusHook.setupSpawners(this);

            SkyblockHookListener skyblockHookListener = new SkyblockHookListener();
            if (skyblockHookListener.isEnabled())
                pluginManager.registerEvents(skyblockHookListener, this);
        });

        // Try to hook with WildChests
        if (Bukkit.getPluginManager().isPluginEnabled("WildChests"))
            WildChestsStackerProvider.register();

        // Folia: listen for the point where region threads start ticking in parallel so startup-time
        // world scans can be distinguished from runtime reloads, and backfill chunk maintenance tasks
        // for chunks that were loaded before this plugin was listening
        try {
            Class.forName("io.papermc.paper.threadedregions.RegionizedServerInitEvent");
            pluginManager.registerEvents(new FoliaListener(this), this);

            if (FoliaCompat.isFolia()) {
                StackManager stackManager = this.getManager(StackManager.class);
                if (stackManager != null)
                    stackManager.backfillChunkMaintenance();
            }
        } catch (ClassNotFoundException e) {
            // Not running a server with Folia API classes, nothing to do
        }
    }

    @Override
    public void reload() {
        super.reload();
        StackerUtils.clearCache();
    }

    @EventHandler
    public void onPluginDisable(PluginDisableEvent event) {
        if (event.getPlugin() != this)
            return;

        // Stop callbacks while Bukkit/Paper still considers the plugin enabled. Folia region tasks
        // can still be scheduled below to persist each region's world data safely.
        this.getScheduler().cancelAllTasks();
        ThreadUtils.cancelRegionTasks();
        HandlerList.unregisterAll((org.bukkit.plugin.Plugin) this);

        StackManager stackManager = this.getManager(StackManager.class);
        if (stackManager != null)
            stackManager.prepareForPluginDisable();
    }

    @Override
    public void disable() {
        this.getScheduler().cancelAllTasks();
        ThreadUtils.cancelRegionTasks();

        if (this.placeholderExpansion != null) {
            try {
                this.placeholderExpansion.unregister();
            } catch (Throwable e) {
                this.getLogger().warning("Could not unregister the PlaceholderAPI expansion: " + e.getMessage());
            } finally {
                this.placeholderExpansion = null;
            }
        }

        PluginManager pluginManager = Bukkit.getPluginManager();
        if (pluginManager.getPlugin("ShopGUIPlus") != null) {
            try {
                ShopGuiPlusHook.teardown(this);
            } catch (Throwable e) {
                this.getLogger().warning("Could not unregister the ShopGUI+ spawner provider: " + e.getMessage());
            }
        }

        if (pluginManager.getPlugin("WildChests") != null) {
            try {
                WildChestsStackerProvider.unregister(this.getLogger());
            } catch (Throwable e) {
                this.getLogger().warning("Could not unregister the WildChests stacker provider: " + e.getMessage());
            }
        }

        // Remove plugin listeners explicitly as well as relying on PluginManager.disablePlugin. This
        // keeps re-enable/unload paths clean for plugin managers that call lifecycle methods directly.
        HandlerList.unregisterAll((org.bukkit.plugin.Plugin) this);
    }

    @Override
    public void onDisable() {
        try {
            super.onDisable();
        } finally {
            ThreadUtils.cancelRegionTasks();
            RoseStackerAPI.reset();
            WorldGuardHook.reset();
            if (instance == this)
                instance = null;
        }
    }

    @Override
    protected List<Class<? extends Manager>> getManagerLoadPriority() {
        return List.of(
                HologramManager.class,
                StackSettingManager.class,
                CommandManager.class,
                EntityCacheManager.class,
                PlayerCacheManager.class,
                StackManager.class
        );
    }

    @Override
    protected SettingHolder getRoseConfigSettingHolder() {
        return SettingKey.INSTANCE;
    }

    @Override
    protected String[] getRoseConfigHeader() {
        return new String[]{
                "     __________                      _________ __                 __                 ",
                "     \\______   \\ ____  ______ ____  /   _____//  |______    ____ |  | __ ___________ ",
                "      |       _//  _ \\/  ___// __ \\ \\_____  \\\\   __\\__  \\ _/ ___\\|  |/ // __ \\_  __ \\",
                "      |    |   (  <_> )___ \\\\  ___/ /        \\|  |  / __ \\\\  \\___|    <\\  ___/|  | \\/",
                "      |____|_  /\\____/____  >\\___  >_______  /|__| (____  /\\___  >__|_ \\\\___  >__|   ",
                "             \\/           \\/     \\/        \\/           \\/     \\/     \\/    \\/       "
        };
    }

}
