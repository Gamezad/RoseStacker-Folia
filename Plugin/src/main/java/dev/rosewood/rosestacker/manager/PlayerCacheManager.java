package dev.rosewood.rosestacker.manager;

import dev.rosewood.rosegarden.RosePlugin;
import dev.rosewood.rosegarden.manager.Manager;
import dev.rosewood.rosegarden.scheduler.task.ScheduledTask;
import dev.rosewood.rosestacker.config.SettingKey;
import dev.rosewood.rosestacker.utils.FoliaCompat;
import dev.rosewood.rosestacker.utils.ItemUtils;
import dev.rosewood.rosestacker.utils.ThreadUtils;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;

public class PlayerCacheManager extends Manager implements Listener, AutoCloseable {

    public static final class PlayerSnapshot {

        private final UUID playerId;
        private volatile String worldName;
        private volatile double x, y, z;
        private volatile boolean stackingTool;
        private volatile boolean valid;
        private volatile Player player;

        private PlayerSnapshot(UUID playerId) {
            this.playerId = playerId;
            this.valid = false;
        }

        public UUID getPlayerId() {
            return this.playerId;
        }

        public String getWorldName() {
            return this.worldName;
        }

        public double getX() {
            return this.x;
        }

        public double getY() {
            return this.y;
        }

        public double getZ() {
            return this.z;
        }

        public boolean isStackingTool() {
            return this.stackingTool;
        }

        public boolean isValid() {
            return this.valid;
        }

        public Player getPlayer() {
            return this.player;
        }

    }

    private final Map<UUID, PlayerSnapshot> snapshots;
    private final Map<UUID, ScheduledTask> updateTasks;
    private long updateFrequency;
    private volatile boolean trackingEnabled;

    public PlayerCacheManager(RosePlugin rosePlugin) {
        super(rosePlugin);

        this.snapshots = new ConcurrentHashMap<>();
        this.updateTasks = new ConcurrentHashMap<>();

    }

    @Override
    public void reload() {
        if (!FoliaCompat.isFolia())
            return;

        this.trackingEnabled = true;
        HandlerList.unregisterAll(this);
        Bukkit.getPluginManager().registerEvents(this, this.rosePlugin);

        long nametagFrequency = SettingKey.NAMETAG_UPDATE_FREQUENCY.get();
        long hologramFrequency = SettingKey.HOLOGRAM_UPDATE_FREQUENCY.get();
        this.updateFrequency = Math.max(5L, Math.min(nametagFrequency, hologramFrequency));

        for (Player player : Bukkit.getOnlinePlayers())
            this.startTracking(player);
    }

    @Override
    public synchronized void disable() {
        this.trackingEnabled = false;
        HandlerList.unregisterAll(this);

        for (ScheduledTask task : this.updateTasks.values())
            this.cancelQuietly(task);

        this.updateTasks.clear();
        this.snapshots.clear();
    }

    @Override
    public void close() {
        this.disable();
    }

    public PlayerSnapshot getSnapshot(UUID playerId) {
        return this.snapshots.get(playerId);
    }

    public List<PlayerSnapshot> getWorldSnapshots(String worldName) {
        List<PlayerSnapshot> snapshots = new ArrayList<>();
        for (PlayerSnapshot snapshot : this.snapshots.values()) {
            if (snapshot.isValid() && worldName.equals(snapshot.getWorldName()))
                snapshots.add(snapshot);
        }
        return snapshots;
    }

    @EventHandler
    public void onPlayerJoin(PlayerJoinEvent event) {
        this.startTracking(event.getPlayer());
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        UUID playerId = event.getPlayer().getUniqueId();
        PlayerSnapshot snapshot = this.snapshots.remove(playerId);
        if (snapshot != null) {
            snapshot.valid = false;
            snapshot.player = null;
        }

        ScheduledTask task = this.updateTasks.remove(playerId);
        this.cancelQuietly(task);
    }

    private void startTracking(Player player) {
        if (!FoliaCompat.isFolia() || !this.trackingEnabled)
            return;

        ThreadUtils.runOnPrimary(player, () -> this.startTrackingOnRegion(player));
    }

    private synchronized void startTrackingOnRegion(Player player) {
        if (!this.trackingEnabled || !FoliaCompat.canUseEntity(player) || !player.isOnline())
            return;

        UUID playerId = player.getUniqueId();

        this.cancelQuietly(this.updateTasks.remove(playerId));

        PlayerSnapshot snapshot = this.snapshots.computeIfAbsent(playerId, PlayerSnapshot::new);
        this.updateSnapshot(player, snapshot);

        ScheduledTask task = ThreadUtils.runTaskTimerAtEntity(player, () -> this.updateSnapshot(player, snapshot), 1L, this.updateFrequency);
        if (!this.trackingEnabled || this.snapshots.get(playerId) != snapshot) {
            this.cancelQuietly(task);
            return;
        }

        this.updateTasks.put(playerId, task);
    }

    private void updateSnapshot(Player player, PlayerSnapshot snapshot) {
        if (!this.trackingEnabled || this.snapshots.get(snapshot.getPlayerId()) != snapshot)
            return;

        if (!player.isOnline()) {
            snapshot.valid = false;
            snapshot.player = null;
            return;
        }

        snapshot.player = player;
        Location location = player.getLocation();
        snapshot.worldName = location.getWorld() != null ? location.getWorld().getName() : null;
        snapshot.x = location.getX();
        snapshot.y = location.getY();
        snapshot.z = location.getZ();

        ItemStack mainHand = player.getInventory().getItemInMainHand();
        snapshot.stackingTool = ItemUtils.isStackingTool(mainHand);
        snapshot.valid = true;
    }

    private void cancelQuietly(ScheduledTask task) {
        if (task == null)
            return;

        try {
            task.cancel();
        } catch (Throwable e) {

        }
    }

    public Collection<PlayerSnapshot> getSnapshots() {
        return new ArrayList<>(this.snapshots.values());
    }

}
