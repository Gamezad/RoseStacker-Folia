package dev.rosewood.rosestacker.stack;

import dev.rosewood.rosegarden.utils.StringPlaceholders;
import dev.rosewood.rosestacker.RoseStacker;
import dev.rosewood.rosestacker.config.SettingKey;
import dev.rosewood.rosestacker.event.StackGUIOpenEvent;
import dev.rosewood.rosestacker.gui.StackedSpawnerGui;
import dev.rosewood.rosestacker.manager.HologramManager;
import dev.rosewood.rosestacker.manager.LocaleManager;
import dev.rosewood.rosestacker.manager.StackSettingManager;
import dev.rosewood.rosestacker.nms.NMSAdapter;
import dev.rosewood.rosestacker.nms.spawner.SpawnerType;
import dev.rosewood.rosestacker.nms.spawner.StackedSpawnerTile;
import dev.rosewood.rosestacker.stack.settings.SpawnerStackSettings;
import dev.rosewood.rosestacker.stack.settings.conditions.spawner.ConditionTag;
import dev.rosewood.rosestacker.utils.FoliaCompat;
import dev.rosewood.rosestacker.utils.PersistentDataUtils;
import dev.rosewood.rosestacker.utils.StackerUtils;
import dev.rosewood.rosestacker.utils.ThreadUtils;
import java.util.ArrayList;
import java.util.List;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.CreatureSpawner;
import org.bukkit.entity.Player;

public class StackedSpawner extends Stack<SpawnerStackSettings> {

    private int size;
    private StackedSpawnerTile spawnerTile;
    private CreatureSpawner cachedCreatureSpawner;
    private Block block;
    private boolean placedByPlayer;
    private StackedSpawnerGui stackedSpawnerGui;
    private List<Class<? extends ConditionTag>> lastInvalidConditions;
    private SpawnerStackSettings stackSettings;
    private List<String> lastDisplayStrings;

    public StackedSpawner(int size, Block spawner, boolean placedByPlayer, boolean updateDisplay) {
        if (spawner.getType() != Material.SPAWNER)
            throw new IllegalArgumentException("Block must be a spawner");

        this.size = size;
        this.placedByPlayer = placedByPlayer;
        this.stackedSpawnerGui = null;
        this.lastInvalidConditions = new ArrayList<>();

        this.block = spawner;
        this.cachedCreatureSpawner = (CreatureSpawner) this.block.getState();
        this.spawnerTile = NMSAdapter.getHandler().injectStackedSpawnerTile(this);

        if (this.spawnerTile != null) {

            int storedSize = PersistentDataUtils.getStackedSpawnerSize(this.spawnerTile);
            if (storedSize > this.size)
                this.size = storedSize;
        }

        this.stackSettings = this.spawnerTile != null
                ? RoseStacker.getInstance().getManager(StackSettingManager.class).getSpawnerStackSettings(this.spawnerTile.getSpawnerType())
                : RoseStacker.getInstance().getManager(StackSettingManager.class).getSpawnerStackSettings(SpawnerType.empty());

        ThreadUtils.runOnPrimary(spawner.getLocation(), () -> this.updateSpawnerProperties(true));
        if (updateDisplay)
            this.updateDisplay();
    }

    public StackedSpawner(int size, Block spawner, boolean placedByPlayer) {
        this(size, spawner, placedByPlayer, true);
    }

    public StackedSpawner(int size, Location location) {
        this.size = size;
        if (location.getWorld() != null)
            this.block = location.getWorld().getBlockAt(location);
    }

    public StackedSpawnerTile getSpawnerTile() {
        return this.spawnerTile;
    }

    public CreatureSpawner getSpawner() {
        if (this.cachedCreatureSpawner == null && this.block.getType() == Material.SPAWNER)
            this.cachedCreatureSpawner = (CreatureSpawner) this.getBlock().getState();
        return this.cachedCreatureSpawner;
    }

    public Block getBlock() {
        return this.block;
    }

    public void kickOutGuiViewers() {
        if (this.stackedSpawnerGui != null) {
            this.stackedSpawnerGui.kickOutViewers();
            this.stackedSpawnerGui = null;
        }
    }

    public void increaseStackSize(int amount) {
        this.size += amount;
        this.updateSpawnerProperties(false);
        this.updateDisplay();
    }

    public void setStackSize(int size) {
        this.size = size;
        this.updateSpawnerProperties(false);
        this.updateDisplay();
    }

    public void openGui(Player player) {
        StackGUIOpenEvent event = new StackGUIOpenEvent(player, this);
        Bukkit.getPluginManager().callEvent(event);
        if (event.isCancelled())
            return;

        if (this.stackedSpawnerGui == null)
            this.stackedSpawnerGui = new StackedSpawnerGui(this);
        this.stackedSpawnerGui.openFor(player);
    }

    public List<Class<? extends ConditionTag>> getLastInvalidConditions() {
        return this.lastInvalidConditions;
    }

    @Override
    public int getStackSize() {
        return this.size;
    }

    @Override
    public Location getLocation() {
        return this.block.getLocation();
    }

    @Override
    public void updateDisplay() {
        if (!SettingKey.SPAWNER_DISPLAY_TAGS.get() || this.stackSettings == null)
            return;

        if (!FoliaCompat.canUseBlock(this.block)) {

            if (this.block != null)
                ThreadUtils.runSync(this.block.getLocation(), this::updateDisplay);
            return;
        }

        HologramManager hologramManager = RoseStacker.getInstance().getManager(HologramManager.class);
        LocaleManager localeManager = RoseStacker.getInstance().getManager(LocaleManager.class);

        Location location = this.getHologramLocation();

        int sizeForHologram = SettingKey.SPAWNER_DISPLAY_TAGS_SINGLE.get() ? 0 : 1;
        if (this.size <= sizeForHologram) {
            hologramManager.deleteHologram(location);
            this.lastDisplayStrings = null;
            return;
        }

        List<String> displayStrings;
        if (this.size == 1 && !SettingKey.SPAWNER_DISPLAY_TAGS_SINGLE_AMOUNT.get()) {
            displayStrings = localeManager.getLocaleMessages("spawner-hologram-display" + (this.spawnerTile.getSpawnerType().isEmpty() ? "-empty" : "") + "-single", this.getPlaceholders());
        } else {
            displayStrings = localeManager.getLocaleMessages("spawner-hologram-display" + (this.spawnerTile.getSpawnerType().isEmpty() ? "-empty" : ""), this.getPlaceholders());
        }

        if (hologramManager.hasHologram(location) && displayStrings.equals(this.lastDisplayStrings))
            return;

        this.lastDisplayStrings = displayStrings;
        hologramManager.createOrUpdateHologram(location, displayStrings);
    }

    private StringPlaceholders getPlaceholders() {
        int delay = this.spawnerTile.getDelay();
        return StringPlaceholders.builder("name", this.stackSettings.getDisplayName())
                .add("amount", StackerUtils.formatNumber(this.getStackSize()))
                .add("max_amount", StackerUtils.formatNumber(this.getStackSettings().getMaxStackSize()))
                .add("time_remaining", StackerUtils.formatTicksAsTime(delay))
                .add("ticks_remaining", StackerUtils.formatNumber(delay))
                .add("total_spawned", StackerUtils.formatNumber(PersistentDataUtils.getTotalSpawnCount(this.spawnerTile)))
                .build();
    }

    public Location getHologramLocation() {
        return this.block.getLocation().add(0.5, SettingKey.SPAWNER_DISPLAY_TAGS_HEIGHT_OFFSET.get(), 0.5);
    }

    @Override
    public SpawnerStackSettings getStackSettings() {
        return this.stackSettings;
    }

    public boolean isPlacedByPlayer() {
        return this.placedByPlayer;
    }

    public void updateSpawnerProperties(boolean resetDelay) {
        if (!FoliaCompat.canUseBlock(this.block)) {

            if (this.block != null)
                ThreadUtils.runSync(this.block.getLocation(), () -> this.updateSpawnerProperties(resetDelay));
            return;
        }

        SpawnerType spawnerType = this.spawnerTile.getSpawnerType();
        PersistentDataUtils.setStackedSpawnerSize(this.spawnerTile, this.size);

        this.stackSettings = RoseStacker.getInstance().getManager(StackSettingManager.class).getSpawnerStackSettings(spawnerType);
        if (this.stackSettings == null)
            return;

        if (!spawnerType.isEmpty()) {
            if (this.stackSettings.getSpawnCountStackSizeMultiplier() != -1) this.spawnerTile.setSpawnCount(this.size * this.stackSettings.getSpawnCountStackSizeMultiplier());
            if (this.stackSettings.getMaxSpawnDelay() != -1) this.spawnerTile.setMaxSpawnDelay(this.stackSettings.getMaxSpawnDelay());
            if (this.stackSettings.getMinSpawnDelay() != -1) this.spawnerTile.setMinSpawnDelay(this.stackSettings.getMinSpawnDelay());
            if (this.stackSettings.getPlayerActivationRange() != -1) this.spawnerTile.setRequiredPlayerRange(this.stackSettings.getPlayerActivationRange());
            if (this.stackSettings.getSpawnRange() != -1) this.spawnerTile.setSpawnRange(this.stackSettings.getSpawnRange());

            int delay;
            if (resetDelay) {
                delay = StackerUtils.randomInRange(this.spawnerTile.getMinSpawnDelay(), this.spawnerTile.getMaxSpawnDelay());
            } else {
                delay = this.spawnerTile.getDelay();
            }

            this.spawnerTile.setDelay(delay);
        }

        if (this.block.getState() instanceof CreatureSpawner creatureSpawner)
            this.cachedCreatureSpawner = creatureSpawner;
    }

}
