package dev.rosewood.rosestacker.stack;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import dev.rosewood.rosegarden.RosePlugin;
import dev.rosewood.rosegarden.compatibility.CompatibilityAdapter;
import dev.rosewood.rosegarden.scheduler.task.ScheduledTask;
import dev.rosewood.rosegarden.utils.NMSUtil;
import dev.rosewood.rosestacker.config.SettingKey;
import dev.rosewood.rosestacker.event.EntityStackClearEvent;
import dev.rosewood.rosestacker.event.EntityStackEvent;
import dev.rosewood.rosestacker.event.EntityUnstackEvent;
import dev.rosewood.rosestacker.event.ItemStackClearEvent;
import dev.rosewood.rosestacker.event.ItemStackEvent;
import dev.rosewood.rosestacker.event.PreDropStackedItemsEvent;
import dev.rosewood.rosestacker.hook.NPCsHook;
import dev.rosewood.rosestacker.hook.WorldGuardHook;
import dev.rosewood.rosestacker.manager.EntityCacheManager;
import dev.rosewood.rosestacker.manager.HologramManager;
import dev.rosewood.rosestacker.manager.PlayerCacheManager;
import dev.rosewood.rosestacker.manager.StackManager;
import dev.rosewood.rosestacker.manager.StackSettingManager;
import dev.rosewood.rosestacker.nms.NMSAdapter;
import dev.rosewood.rosestacker.nms.NMSHandler;
import dev.rosewood.rosestacker.nms.storage.EntityDataEntry;
import dev.rosewood.rosestacker.nms.storage.StackedEntityDataStorage;
import dev.rosewood.rosestacker.stack.settings.EntityStackSettings;
import dev.rosewood.rosestacker.stack.settings.ItemStackSettings;
import dev.rosewood.rosestacker.utils.DataUtils;
import dev.rosewood.rosestacker.utils.EntityUtils;
import dev.rosewood.rosestacker.utils.FoliaCompat;
import dev.rosewood.rosestacker.utils.ItemUtils;
import dev.rosewood.rosestacker.utils.PersistentDataUtils;
import dev.rosewood.rosestacker.utils.StackerUtils;
import dev.rosewood.rosestacker.utils.ThreadUtils;
import dev.rosewood.rosestacker.utils.VersionUtils;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle.DustOptions;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.CreatureSpawner;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Item;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason;
import org.bukkit.inventory.ItemStack;
import org.bukkit.metadata.FixedMetadataValue;
import org.bukkit.util.Vector;

public class StackingThread implements StackingLogic, AutoCloseable {

    private final static String NEW_METADATA = "RS_new";

    /**
     * How often (in ticks) each loaded chunk's maintenance task runs on Folia. Matches the previous
     * full-world entity cache refresh rate; the orphan rescan divides this by
     * {@link SettingKey#ENTITY_RESCAN_FREQUENCY}.
     */
    private final static long CHUNK_MAINTENANCE_INTERVAL = 60L;
    private final static double ITEM_MERGE_INDEX_BUCKET_SIZE = 4.0;
    private final static int FOLIA_ITEM_STACK_BATCH_SIZE = 2048;
    private final static int FOLIA_ITEM_STACK_TASKS_PER_TICK = 128;
    private final static int FOLIA_ITEM_NAMETAG_BATCH_SIZE = 2048;
    private final static int FOLIA_ITEM_NAMETAG_TASKS_PER_TICK = 128;
    private final static int FOLIA_ITEM_TASK_SPREAD_TICKS = 20;

    private final static Cache<UUID, Boolean> REMOVED_ENTITIES = CacheBuilder.newBuilder().expireAfterWrite(5, TimeUnit.SECONDS).build();

    private record ItemMergeKey(UUID worldId, UUID owner, ItemStack itemStack) { }
    private record ItemMergeBucket(int x, int y, int z) { }
    private record ItemMergeIndexEntry(ItemMergeKey key, ItemMergeBucket bucket) { }

    private final RosePlugin rosePlugin;
    private final StackManager stackManager;
    private final EntityCacheManager entityCacheManager;
    private final HologramManager hologramManager;
    private final World targetWorld;
    private final boolean disabled;

    private ScheduledTask entityStackTask, itemStackTask, nametagTask, hologramTask;
    private ScheduledTask entityUnstackTask, entityCleanupTask;

    private final Map<Long, ScheduledTask> chunkMaintenanceTasks;
    private final Map<Long, Integer> chunkMaintenanceCycles;

    private final Map<UUID, StackedEntity> stackedEntities;
    private final Map<UUID, StackedItem> stackedItems;
    private final Map<StackedItem, ItemMergeIndexEntry> indexedItemStacks;
    private final Map<ItemMergeKey, Map<ItemMergeBucket, Set<StackedItem>>> itemMergeIndex;
    private final Set<StackedItem> foliaItemStackTasksPending;
    private final Set<StackedItem> foliaItemNametagTasksPending;
    private final Map<Chunk, StackChunkData> stackChunkData;

    private final boolean dynamicEntityTags, dynamicItemTags;
    private final double entityDynamicViewRangeSqrd, itemDynamicViewRangeSqrd;
    private final boolean entityDynamicWallDetection, itemDynamicWallDetection;

    private volatile boolean stackingEntities;
    private volatile boolean stackingItems;
    private volatile boolean updatingNametags;
    private volatile boolean updatingHolograms;
    private volatile boolean unstackingEntities;
    private Iterator<StackedItem> foliaItemStackIterator;
    private Iterator<StackedItem> foliaItemNametagIterator;

    public StackingThread(RosePlugin rosePlugin, StackManager stackManager, World targetWorld) {
        this.rosePlugin = rosePlugin;
        this.stackManager = stackManager;
        this.entityCacheManager = this.rosePlugin.getManager(EntityCacheManager.class);
        this.hologramManager = this.rosePlugin.getManager(HologramManager.class);
        this.targetWorld = targetWorld;
        this.disabled = this.stackManager.isWorldDisabled(targetWorld);

        if (!this.disabled) {
            this.entityStackTask = rosePlugin.getScheduler().runTaskTimerAsync(this::stackEntities, 5L, SettingKey.STACK_FREQUENCY.get());
            this.itemStackTask = FoliaCompat.isFolia()
                    ? rosePlugin.getScheduler().runTaskTimer(this::stackItems, 5L, SettingKey.ITEM_STACK_FREQUENCY.get())
                    : rosePlugin.getScheduler().runTaskTimerAsync(this::stackItems, 5L, SettingKey.ITEM_STACK_FREQUENCY.get());
            this.nametagTask = rosePlugin.getScheduler().runTaskTimerAsync(this::processNametags, 5L, SettingKey.NAMETAG_UPDATE_FREQUENCY.get());
            this.hologramTask = rosePlugin.getScheduler().runTaskTimerAsync(this::updateHolograms, 5L, SettingKey.HOLOGRAM_UPDATE_FREQUENCY.get());

            long unstackFrequency = SettingKey.UNSTACK_FREQUENCY.get();
            if (unstackFrequency > 0)
                this.entityUnstackTask = rosePlugin.getScheduler().runTaskTimerAsync(this::unstackEntities, 5L, unstackFrequency);

            long cleanupFrequency = SettingKey.ENTITY_RESCAN_FREQUENCY.get();
            // On Folia the world-wide scan is replaced by region-local per-chunk maintenance tasks
            if (cleanupFrequency > 0 && !FoliaCompat.isFolia())
                this.entityCleanupTask = rosePlugin.getScheduler().runTaskTimer(this::cleanupOrphanedEntities, 5L, cleanupFrequency);
        }

        this.chunkMaintenanceTasks = new ConcurrentHashMap<>();
        this.chunkMaintenanceCycles = new ConcurrentHashMap<>();

        this.stackedEntities = new ConcurrentHashMap<>();
        this.stackedItems = new ConcurrentHashMap<>();
        this.indexedItemStacks = new ConcurrentHashMap<>();
        this.itemMergeIndex = new ConcurrentHashMap<>();
        this.foliaItemStackTasksPending = ConcurrentHashMap.newKeySet();
        this.foliaItemNametagTasksPending = ConcurrentHashMap.newKeySet();
        this.stackChunkData = new ConcurrentHashMap<>();

        this.dynamicEntityTags = SettingKey.ENTITY_DISPLAY_TAGS.get() && SettingKey.ENTITY_DYNAMIC_TAG_VIEW_RANGE_ENABLED.get();
        this.dynamicItemTags = SettingKey.ITEM_DISPLAY_TAGS.get() && SettingKey.ITEM_DYNAMIC_TAG_VIEW_RANGE_ENABLED.get();

        double entityDynamicViewRange = SettingKey.ENTITY_DYNAMIC_TAG_VIEW_RANGE.get();
        double itemDynamicViewRange = SettingKey.ITEM_DYNAMIC_TAG_VIEW_RANGE.get();

        this.entityDynamicViewRangeSqrd = entityDynamicViewRange * entityDynamicViewRange;
        this.itemDynamicViewRangeSqrd = itemDynamicViewRange * itemDynamicViewRange;

        this.entityDynamicWallDetection = SettingKey.ENTITY_DYNAMIC_TAG_VIEW_RANGE_WALL_DETECTION_ENABLED.get();
        this.itemDynamicWallDetection = SettingKey.ITEM_DYNAMIC_TAG_VIEW_RANGE_WALL_DETECTION_ENABLED.get();

        if (this.disabled)
            return;

        NMSAdapter.getHandler().hijackRandomSource(targetWorld);

        // Load chunk data for all stacks in the world and start per-chunk maintenance.
        // On Folia, world-wide entity access is only safe before region threads begin ticking (plugin
        // startup). If regions are already ticking (e.g. a world loaded at runtime), the scan is skipped
        // and chunk load events plus StackManager#backfillChunkMaintenance cover every chunk instead.
        if (FoliaCompat.isFolia() && FoliaCompat.isRegionsTicking()) {
            this.rosePlugin.getLogger().info("Folia: initial scan of world '" + targetWorld.getName() + "' deferred to chunk load events");
        } else {
            try {
                for (Chunk chunk : this.targetWorld.getLoadedChunks()) {
                    this.loadChunkEntities(Arrays.asList(chunk.getEntities()));
                    this.loadChunkBlocks(chunk);

                    if (FoliaCompat.isFolia())
                        this.onChunkLoaded(chunk);
                }

                this.targetWorld.getLivingEntities().forEach(PersistentDataUtils::applyDisabledAi);
            } catch (Exception e) {
                // Folia rejected cross-region world access; chunk events will cover the world instead
                this.rosePlugin.getLogger().warning("Folia: could not fully scan world '" + targetWorld.getName() + "' (" + e.getMessage() + "), falling back to chunk load events");
            }
        }
    }

    private void stackEntities() {
        if (FoliaCompat.isFolia()) {
            this.stackEntitiesFolia();
            return;
        }

        if (this.stackingEntities)
            return;

        boolean entityStackingEnabled = this.stackManager.isEntityStackingEnabled();
        if (!entityStackingEnabled || this.stackManager.isEntityStackingTemporarilyDisabled())
            return;

        this.stackingEntities = true;
        try {
            for (StackedEntity stackedEntity : this.stackedEntities.values()) {
                LivingEntity livingEntity = stackedEntity.getEntity();
                if (this.isRemoved(livingEntity)) {
                    this.removeEntityStack(stackedEntity);
                    continue;
                }

                this.tryStackEntity(stackedEntity);
            }
        } finally {
            this.stackingEntities = false;
        }
    }

    /**
     * Folia variant of {@link #stackEntities()}. The driver stays async (it only walks plugin-side
     * maps), but every per-stack operation is executed on the region that owns the stack's entity so
     * entity state is only ever touched by its owning region.
     */
    private void stackEntitiesFolia() {
        if (this.stackingEntities)
            return;

        boolean entityStackingEnabled = this.stackManager.isEntityStackingEnabled();
        if (!entityStackingEnabled || this.stackManager.isEntityStackingTemporarilyDisabled())
            return;

        this.stackingEntities = true;
        try {
            for (StackedEntity stackedEntity : this.stackedEntities.values()) {
                LivingEntity livingEntity = stackedEntity.getEntity();
                if (livingEntity == null)
                    continue;

                this.runOnEntityRegion(livingEntity, () -> {
                    if (this.isRemoved(livingEntity)) {
                        this.removeEntityStack(stackedEntity);
                        return;
                    }

                    this.tryStackEntity(stackedEntity);
                });
            }
        } finally {
            this.stackingEntities = false;
        }
    }

    /**
     * Runs the task immediately when the current thread already owns the entity's region, otherwise
     * schedules it onto the owning region. Folia only.
     *
     * @param entity the entity the task will touch
     * @param task   the task to run
     */
    private void runOnEntityRegion(Entity entity, Runnable task) {
        if (FoliaCompat.canUseEntity(entity)) {
            task.run();
        } else {
            ThreadUtils.runTaskAtEntity(entity, task);
        }
    }

    /**
     * Runs a Folia entity task after a small delay, so a large batch is distributed over multiple region ticks.
     */
    private void runOnEntityRegionLater(Entity entity, Runnable task, long delay) {
        if (FoliaCompat.canUseEntity(entity)) {
            task.run();
        } else {
            ThreadUtils.runTaskAtEntityLater(entity, task, delay);
        }
    }

    /**
     * Line of sight check that survives cross-region raycasts on Folia. If the raycast crosses into a
     * region this thread does not own the world read fails, in which case the entities are conservatively
     * treated as not being in line of sight. Never throws.
     *
     * @param entity      the entity looking
     * @param otherEntity the entity being looked at
     * @return true if there is line of sight (or the check is unavailable, falling back to false)
     */
    private boolean hasLineOfSightSafe(LivingEntity entity, Entity otherEntity) {
        try {
            return EntityUtils.hasLineOfSight(entity, otherEntity, 0.75, false);
        } catch (Throwable e) {
            return false;
        }
    }

    private void unstackEntities() {
        if (FoliaCompat.isFolia()) {
            this.unstackEntitiesFolia();
            return;
        }

        if (this.unstackingEntities)
            return;

        boolean entityStackingEnabled = this.stackManager.isEntityStackingEnabled();
        if (!entityStackingEnabled || this.stackManager.isEntityUnstackingTemporarilyDisabled())
            return;

        this.unstackingEntities = true;
        try {
            for (StackedEntity stackedEntity : this.stackedEntities.values())
                this.tryUnstackEntity(stackedEntity);
        } finally {
            this.unstackingEntities = false;
        }
    }

    /**
     * Folia variant of {@link #unstackEntities()}, deferring each stack to its owning region
     */
    private void unstackEntitiesFolia() {
        if (this.unstackingEntities)
            return;

        boolean entityStackingEnabled = this.stackManager.isEntityStackingEnabled();
        if (!entityStackingEnabled || this.stackManager.isEntityUnstackingTemporarilyDisabled())
            return;

        this.unstackingEntities = true;
        try {
            for (StackedEntity stackedEntity : this.stackedEntities.values()) {
                LivingEntity livingEntity = stackedEntity.getEntity();
                if (livingEntity == null)
                    continue;

                this.runOnEntityRegion(livingEntity, () -> this.tryUnstackEntity(stackedEntity));
            }
        } finally {
            this.unstackingEntities = false;
        }
    }

    @Override
    public void tryUnstackEntity(StackedEntity stackedEntity) {
        LivingEntity entity = stackedEntity.getEntity();
        if (entity == null)
            return;

        if (!FoliaCompat.canUseEntity(entity)) {
            // Folia: entity state may only be touched by the owning region
            this.runOnEntityRegion(entity, () -> this.tryUnstackEntity(stackedEntity));
            return;
        }

        if (stackedEntity.getStackSize() <= 1 || !entity.isValid())
            return;

        if (!stackedEntity.shouldStayStacked()) {
            ThreadUtils.runSync(entity, () -> {
                if (stackedEntity.getStackSize() > 1)
                    this.splitEntityStack(stackedEntity);
            });
        } else if (SettingKey.ENTITY_MIN_SPLIT_IF_LOWER.get() && stackedEntity.getStackSize() < stackedEntity.getStackSettings().getMinStackSize()) {
            this.splitEntireStack(stackedEntity);
        }
    }

    private void splitEntireStack(StackedEntity stackedEntity) {
        LivingEntity entity = stackedEntity.getEntity();
        NMSHandler nmsHandler = NMSAdapter.getHandler();
        StackedEntityDataStorage nbt = stackedEntity.getDataStorage();
        stackedEntity.setDataStorage(nmsHandler.createEntityDataStorage(entity, this.stackManager.getEntityDataStorageType(entity.getType())));
        ThreadUtils.runSync(entity, () -> {
            for (EntityDataEntry entityDataEntry : nbt.getAll())
                entityDataEntry.createEntity(stackedEntity.getLocation(), true, entity.getType());
        });
    }

    private void cleanupOrphanedEntities() {
        for (Entity entity : this.targetWorld.getEntities())
            this.processOrphanedEntity(entity);
    }

    /**
     * Applies the orphaned-entity rescan logic to a single entity. On Folia this must run on the region
     * that owns the entity (see the per-chunk maintenance task), elsewhere it runs from the world-wide scan.
     *
     * @param entity the entity to check
     */
    private void processOrphanedEntity(Entity entity) {
        if (this.isRemoved(entity))
            return;

        if (entity instanceof LivingEntity livingEntity && entity.getType() != EntityType.ARMOR_STAND && entity.getType() != EntityType.PLAYER && !this.isEntityStacked(livingEntity)) {
            if (!this.stackManager.isAreaDisabled(entity.getLocation()))
                this.createEntityStack(livingEntity, false);
        } else if (entity.getType() == VersionUtils.ITEM) {
            Item item = (Item) entity;
            if (!this.isItemStacked(item) && !this.stackManager.isAreaDisabled(entity.getLocation()))
                this.createItemStack(item, false);
        }
    }

    private void stackItems() {
        if (FoliaCompat.isFolia()) {
            this.stackItemsFolia();
            return;
        }

        if (this.stackingItems)
            return;

        boolean itemStackingEnabled = this.stackManager.isItemStackingEnabled();
        if (!itemStackingEnabled)
            return;

        boolean updateItemNametags = SettingKey.ITEM_DISPLAY_DESPAWN_TIMER_PLACEHOLDER.get();

        this.stackingItems = true;
        try {
            for (StackedItem stackedItem : this.stackedItems.values()) {
                Item item = stackedItem.getItem();
                if (item == null || this.isRemoved(item)) {
                    this.removeItemStack(stackedItem);
                    continue;
                }

                if (updateItemNametags)
                    stackedItem.updateDisplay();

                this.tryStackItem(stackedItem);
            }
        } finally {
            this.stackingItems = false;
        }
    }

    /**
     * Folia variant of {@link #stackItems()}, deferring each item stack to its owning region
     */
    private void stackItemsFolia() {
        if (this.stackingItems)
            return;

        boolean itemStackingEnabled = this.stackManager.isItemStackingEnabled();
        if (!itemStackingEnabled)
            return;

        boolean updateItemNametags = SettingKey.ITEM_DISPLAY_DESPAWN_TIMER_PLACEHOLDER.get();
        int spreadTicks = (int) Math.max(1L, Math.min(FOLIA_ITEM_TASK_SPREAD_TICKS, SettingKey.ITEM_STACK_FREQUENCY.get()));
        int batchLimit = Math.min(FOLIA_ITEM_STACK_BATCH_SIZE, FOLIA_ITEM_STACK_TASKS_PER_TICK * spreadTicks);
        int inFlightCapacity = FOLIA_ITEM_STACK_BATCH_SIZE - this.foliaItemStackTasksPending.size();
        if (inFlightCapacity <= 0)
            return;

        int count = Math.min(batchLimit, Math.min(inFlightCapacity, this.stackedItems.size()));
        if (count == 0) {
            this.foliaItemStackIterator = null;
            return;
        }

        // Walk the live concurrent map over multiple passes instead of copying/scanning all entries on
        // every pass. Stagger region tasks over the configured interval and keep each stack marked in-flight
        // until its callback completes, preventing duplicate batches from building up on a slow region.
        Iterator<StackedItem> iterator = this.foliaItemStackIterator;
        if (iterator == null || !iterator.hasNext())
            iterator = this.stackedItems.values().iterator();

        this.stackingItems = true;
        try {
            for (int i = 0; i < count && iterator.hasNext(); i++) {
                StackedItem stackedItem = iterator.next();
                Item item = stackedItem.getItem();
                if (item == null) {
                    this.removeItemStack(stackedItem);
                    continue;
                }
                if (!this.foliaItemStackTasksPending.add(stackedItem))
                    continue;

                long delay = 1L + (i % spreadTicks);
                try {
                    this.runOnEntityRegionLater(item, () -> {
                        try {
                            if (this.isRemoved(item)) {
                                this.removeItemStack(stackedItem);
                                return;
                            }

                            if (updateItemNametags)
                                stackedItem.updateDisplay();

                            this.tryStackItem(stackedItem);
                        } finally {
                            this.foliaItemStackTasksPending.remove(stackedItem);
                        }
                    }, delay);
                } catch (RuntimeException e) {
                    this.foliaItemStackTasksPending.remove(stackedItem);
                    throw e;
                }
            }
        } finally {
            this.foliaItemStackIterator = iterator.hasNext() ? iterator : null;
            this.stackingItems = false;
        }
    }

    public void processNametags() {
        if (FoliaCompat.isFolia()) {
            this.processNametagsFolia();
            return;
        }

        if (this.updatingNametags)
            return;

        if (!this.dynamicEntityTags && !this.dynamicItemTags)
            return;

        List<Player> players = this.targetWorld.getPlayers();
        if (players.isEmpty())
            return;

        // Handle dynamic stack tags
        NMSHandler nmsHandler = NMSAdapter.getHandler();

        this.updatingNametags = true;
        try {
            List<LivingEntity> entities = null;
            if (this.dynamicEntityTags) {
                entities = this.stackedEntities.values().stream()
                        .map(StackedEntity::getEntity)
                        .filter(Objects::nonNull)
                        .toList();
            }

            List<Item> items = null;
            if (this.dynamicItemTags) {
                items = this.stackedItems.values().stream()
                        .map(StackedItem::getItem)
                        .toList();
            }

            for (Player player : players) {
                if (!player.getWorld().equals(this.targetWorld))
                    continue;

                ItemStack itemStack = player.getInventory().getItemInMainHand();
                boolean displayStackingToolParticles = ItemUtils.isStackingTool(itemStack);

                if (this.dynamicEntityTags) {
                    for (LivingEntity entity : entities) {
                        double distanceSqrd;
                        try { // The locations can end up comparing cross-world if the player/entity switches worlds mid-loop due to being async
                            distanceSqrd = player.getLocation().distanceSquared(entity.getLocation());
                        } catch (Exception e) {
                            continue;
                        }

                        if (distanceSqrd > StackerUtils.ASSUMED_ENTITY_VISIBILITY_RANGE)
                            continue;

                        boolean visible = distanceSqrd < this.entityDynamicViewRangeSqrd;
                        if (this.entityDynamicWallDetection)
                            visible &= EntityUtils.hasLineOfSight(player, entity, 0.75, true);

                        StackedEntity stackedEntity = this.getStackedEntity(entity);
                        if (stackedEntity != null)
                            nmsHandler.updateEntityNameTagForPlayer(player, entity, stackedEntity.getDisplayName(), stackedEntity.isDisplayNameVisible() && visible);

                        // Spawn particles for holding the stacking tool
                        if (visible && displayStackingToolParticles) {
                            Location location = entity.getLocation().add(0, entity.getEyeHeight(true) + 0.75, 0);
                            DustOptions dustOptions;
                            if (PersistentDataUtils.isUnstackable(entity)) {
                                dustOptions = StackerUtils.UNSTACKABLE_DUST_OPTIONS;
                            } else {
                                dustOptions = StackerUtils.STACKABLE_DUST_OPTIONS;
                            }
                            player.spawnParticle(VersionUtils.DUST, location, 1, 0.0, 0.0, 0.0, 0.0, dustOptions);
                        }
                    }
                }

                if (this.dynamicItemTags) {
                    for (Item item : items) {
                        if (!item.isCustomNameVisible())
                            continue;

                        double distanceSqrd;
                        try { // The locations can end up comparing cross-world if the player/entity switches worlds mid-loop due to being async
                            distanceSqrd = player.getLocation().distanceSquared(item.getLocation());
                        } catch (Exception e) {
                            continue;
                        }

                        if (distanceSqrd > StackerUtils.ASSUMED_ENTITY_VISIBILITY_RANGE)
                            continue;

                        boolean visible = distanceSqrd < this.itemDynamicViewRangeSqrd;
                        if (this.itemDynamicWallDetection)
                            visible &= EntityUtils.hasLineOfSight(player, item, 0.75, true);

                        nmsHandler.updateEntityNameTagVisibilityForPlayer(player, item, visible);
                    }
                }
            }
        } finally {
            this.updatingNametags = false;
        }
    }

    /**
     * Folia variant of {@link #processNametags()}. Each stack's nametag work is executed on the region
     * that owns its entity, and player positions/inventories are read from {@link PlayerCacheManager}
     * snapshots (which are updated on each player's own region) so no other region's state is ever read.
     * Line-of-sight raycasts may cross regions and fall back to "visible" if the world can't be read.
     */
    private void processNametagsFolia() {
        if (this.updatingNametags)
            return;

        if (!this.dynamicEntityTags && !this.dynamicItemTags)
            return;

        PlayerCacheManager playerCacheManager = this.rosePlugin.getManager(PlayerCacheManager.class);
        if (playerCacheManager == null)
            return;

        List<PlayerCacheManager.PlayerSnapshot> snapshots = playerCacheManager.getWorldSnapshots(this.targetWorld.getName());
        if (snapshots.isEmpty())
            return;

        this.updatingNametags = true;
        try {
            if (this.dynamicEntityTags) {
                for (StackedEntity stackedEntity : this.stackedEntities.values()) {
                    LivingEntity livingEntity = stackedEntity.getEntity();
                    if (livingEntity == null)
                        continue;

                    this.runOnEntityRegion(livingEntity, () -> this.updateStackedEntityNametag(stackedEntity, snapshots));
                }
            }

            if (this.dynamicItemTags)
                this.processItemNametagBatch(snapshots);
        } finally {
            this.updatingNametags = false;
        }
    }

    private void processItemNametagBatch(List<PlayerCacheManager.PlayerSnapshot> snapshots) {
        int maximumToExamine = this.stackedItems.size();
        if (maximumToExamine == 0) {
            this.foliaItemNametagIterator = null;
            return;
        }

        int spreadTicks = (int) Math.max(1L, Math.min(FOLIA_ITEM_TASK_SPREAD_TICKS, SettingKey.NAMETAG_UPDATE_FREQUENCY.get()));
        int batchLimit = Math.min(FOLIA_ITEM_NAMETAG_BATCH_SIZE, FOLIA_ITEM_NAMETAG_TASKS_PER_TICK * spreadTicks);
        int inFlightCapacity = FOLIA_ITEM_NAMETAG_BATCH_SIZE - this.foliaItemNametagTasksPending.size();
        if (inFlightCapacity <= 0)
            return;
        batchLimit = Math.min(batchLimit, inFlightCapacity);

        Iterator<StackedItem> iterator = this.foliaItemNametagIterator;
        if (iterator == null || !iterator.hasNext())
            iterator = this.stackedItems.values().iterator();

        int examined = 0;
        int scheduled = 0;
        while (examined < maximumToExamine && scheduled < batchLimit && iterator.hasNext()) {
            StackedItem stackedItem = iterator.next();
            examined++;
            if (!this.isNearAnyPlayer(stackedItem, snapshots))
                continue;

            Item item = stackedItem.getItem();
            if (item == null) {
                this.removeItemStack(stackedItem);
                continue;
            }
            if (!this.foliaItemNametagTasksPending.add(stackedItem))
                continue;

            long delay = 1L + (scheduled % spreadTicks);
            try {
                this.runOnEntityRegionLater(item, () -> {
                    try {
                        this.updateStackedItemNametag(stackedItem, snapshots);
                    } finally {
                        this.foliaItemNametagTasksPending.remove(stackedItem);
                    }
                }, delay);
                scheduled++;
            } catch (RuntimeException e) {
                this.foliaItemNametagTasksPending.remove(stackedItem);
                throw e;
            }
        }

        this.foliaItemNametagIterator = iterator.hasNext() ? iterator : null;
    }

    private boolean isNearAnyPlayer(StackedItem stackedItem, List<PlayerCacheManager.PlayerSnapshot> snapshots) {
        String worldName = stackedItem.getLastKnownWorldName();
        double x = stackedItem.getLastKnownX();
        double y = stackedItem.getLastKnownY();
        double z = stackedItem.getLastKnownZ();
        if (worldName == null || !Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z))
            return false;

        for (PlayerCacheManager.PlayerSnapshot snapshot : snapshots) {
            if (!worldName.equals(snapshot.getWorldName()))
                continue;

            double dx = snapshot.getX() - x;
            double dy = snapshot.getY() - y;
            double dz = snapshot.getZ() - z;
            if (dx * dx + dy * dy + dz * dz <= StackerUtils.ASSUMED_ENTITY_VISIBILITY_RANGE)
                return true;
        }
        return false;
    }

    private void updateStackedEntityNametag(StackedEntity stackedEntity, List<PlayerCacheManager.PlayerSnapshot> snapshots) {
        LivingEntity entity = stackedEntity.getEntity();
        if (entity == null || this.isRemoved(entity) || !FoliaCompat.canUseEntity(entity))
            return;

        NMSHandler nmsHandler = NMSAdapter.getHandler();
        String displayName = stackedEntity.getDisplayName();
        boolean displayNameVisible = stackedEntity.isDisplayNameVisible();

        Location entityLocation = entity.getLocation();
        double particleHeight = entity.getEyeHeight(true) + 0.75;

        for (PlayerCacheManager.PlayerSnapshot snapshot : snapshots) {
            if (!snapshot.isValid() || !this.targetWorld.getName().equals(snapshot.getWorldName()))
                continue;

            double dx = snapshot.getX() - entityLocation.getX();
            double dy = snapshot.getY() - entityLocation.getY();
            double dz = snapshot.getZ() - entityLocation.getZ();
            double distanceSqrd = dx * dx + dy * dy + dz * dz;
            if (distanceSqrd > StackerUtils.ASSUMED_ENTITY_VISIBILITY_RANGE)
                continue;

            Player player = snapshot.getPlayer();
            if (player == null)
                continue;

            boolean visible = distanceSqrd < this.entityDynamicViewRangeSqrd;
            if (visible && this.entityDynamicWallDetection && FoliaCompat.canUseEntity(player)) {
                try {
                    visible &= EntityUtils.hasLineOfSight(player, entity, 0.75, true);
                } catch (Throwable e) {
                    // The raycast crossed into a region we don't own; keep the distance-based visibility.
                }
            }

            // NMSHandler reads the entity id on this region and routes the packet to the player's region.
            nmsHandler.updateEntityNameTagForPlayer(player, entity, displayName, displayNameVisible && visible);

            if (visible && snapshot.isStackingTool()) {
                Location particleLocation = entityLocation.clone().add(0, particleHeight, 0);
                DustOptions dustOptions = PersistentDataUtils.isUnstackable(entity)
                        ? StackerUtils.UNSTACKABLE_DUST_OPTIONS
                        : StackerUtils.STACKABLE_DUST_OPTIONS;
                ThreadUtils.runOnPrimary(player, () -> {
                    if (!FoliaCompat.canUseEntity(player) || !player.isOnline() || !FoliaCompat.canUseLocation(particleLocation))
                        return;

                    try {
                        player.spawnParticle(VersionUtils.DUST, particleLocation, 1, 0.0, 0.0, 0.0, 0.0, dustOptions);
                    } catch (Throwable ignored) {
                        // The target location may have changed regions between the snapshot and this task.
                    }
                });
            }
        }
    }

    private void updateStackedItemNametag(StackedItem stackedItem, List<PlayerCacheManager.PlayerSnapshot> snapshots) {
        Item item = stackedItem.getItem();
        if (item == null || !FoliaCompat.canUseEntity(item) || this.isRemoved(item) || !item.isCustomNameVisible())
            return;

        NMSHandler nmsHandler = NMSAdapter.getHandler();
        Location itemLocation = item.getLocation();

        for (PlayerCacheManager.PlayerSnapshot snapshot : snapshots) {
            if (!snapshot.isValid() || !this.targetWorld.getName().equals(snapshot.getWorldName()))
                continue;

            double dx = snapshot.getX() - itemLocation.getX();
            double dy = snapshot.getY() - itemLocation.getY();
            double dz = snapshot.getZ() - itemLocation.getZ();
            double distanceSqrd = dx * dx + dy * dy + dz * dz;
            if (distanceSqrd > StackerUtils.ASSUMED_ENTITY_VISIBILITY_RANGE)
                continue;

            Player player = snapshot.getPlayer();
            if (player == null)
                continue;

            boolean visible = distanceSqrd < this.itemDynamicViewRangeSqrd;
            if (visible && this.itemDynamicWallDetection && FoliaCompat.canUseEntity(player)) {
                try {
                    visible &= EntityUtils.hasLineOfSight(player, item, 0.75, true);
                } catch (Throwable e) {
                    // The raycast crossed into a region we don't own; keep the distance-based visibility.
                }
            }

            nmsHandler.updateEntityNameTagVisibilityForPlayer(player, item, visible);
        }
    }

    private void updateHolograms() {
        if (this.updatingHolograms)
            return;

        this.updatingHolograms = true;
        try {
            this.stackChunkData.values().stream().flatMap(x -> x.getSpawners().values().stream()).forEach(StackedSpawner::updateDisplay);
        } finally {
            this.updatingHolograms = false;
        }
    }

    public void cancelTasks() {
        // Cancel the world-level tasks before the stack state is persisted.
        if (this.entityStackTask != null)
            this.entityStackTask.cancel();

        if (this.itemStackTask != null)
            this.itemStackTask.cancel();

        if (this.nametagTask != null)
            this.nametagTask.cancel();

        if (this.hologramTask != null)
            this.hologramTask.cancel();

        if (this.entityUnstackTask != null)
            this.entityUnstackTask.cancel();

        if (this.entityCleanupTask != null)
            this.entityCleanupTask.cancel();

        // Cancel per-chunk maintenance tasks (Folia)
        for (ScheduledTask chunkTask : this.chunkMaintenanceTasks.values()) {
            try {
                chunkTask.cancel();
            } catch (Throwable e) {
                // Ignore, task handles may already be retired
            }
        }
        this.chunkMaintenanceTasks.clear();
        this.chunkMaintenanceCycles.clear();
    }

    @Override
    public void close() {
        this.cancelTasks();

        // StackManager persists data before closing, routing Folia saves to each owning region.
        this.clearInMemoryData();
    }

    private void clearInMemoryData() {
        this.stackChunkData.clear();
        this.stackedEntities.clear();
        this.stackedItems.clear();
        this.indexedItemStacks.clear();
        this.itemMergeIndex.clear();
        this.foliaItemStackTasksPending.clear();
        this.foliaItemNametagTasksPending.clear();
        this.foliaItemStackIterator = null;
        this.foliaItemNametagIterator = null;
    }

    /**
     * Schedules the per-chunk maintenance task for a loaded chunk if it doesn't have one yet.
     * Folia only; must be called from the region that owns the chunk (chunk load events) or while
     * region ticking has not started (plugin startup backfill).
     *
     * @param chunk the chunk that was loaded
     */
    public void onChunkLoaded(Chunk chunk) {
        if (this.disabled || !FoliaCompat.isFolia())
            return;

        long key = chunkKey(chunk.getX(), chunk.getZ());
        if (this.chunkMaintenanceTasks.containsKey(key))
            return;

        // Region tasks are keyed by chunk coordinates; they run on whichever region owns the chunk
        Location center = new Location(this.targetWorld, (chunk.getX() << 4) + 8, (this.targetWorld.getMinHeight() + this.targetWorld.getMaxHeight()) / 2, (chunk.getZ() << 4) + 8);
        ScheduledTask task = ThreadUtils.runTaskTimerAtLocation(center, () -> this.runChunkMaintenance(chunk.getX(), chunk.getZ()), 5L, CHUNK_MAINTENANCE_INTERVAL);
        this.chunkMaintenanceTasks.put(key, task);
    }

    /**
     * Cancels the per-chunk maintenance task for an unloaded chunk
     *
     * @param chunk the chunk that was unloaded
     */
    public void onChunkUnloaded(Chunk chunk) {
        if (!FoliaCompat.isFolia())
            return;

        long key = chunkKey(chunk.getX(), chunk.getZ());
        this.chunkMaintenanceCycles.remove(key);
        ScheduledTask task = this.chunkMaintenanceTasks.remove(key);
        if (task != null) {
            try {
                task.cancel();
            } catch (Throwable e) {
                // Ignore, task handles may already be retired
            }
        }
    }

    /**
     * Rebuilds the entity cache for a single chunk and periodically rescans it for entities the plugin
     * may have missed. Runs as a repeating task on the region that owns the chunk, replacing Folia's
     * unsupported full-world scans with cheap region-local work.
     *
     * @param chunkX the chunk x coordinate
     * @param chunkZ the chunk z coordinate
     */
    private void runChunkMaintenance(int chunkX, int chunkZ) {
        if (this.disabled || !FoliaCompat.isFolia())
            return;

        if (!this.targetWorld.isChunkLoaded(chunkX, chunkZ))
            return;

        Chunk chunk = this.targetWorld.getChunkAt(chunkX, chunkZ);
        Entity[] entities;
        try {
            entities = chunk.getEntities(); // Owning region only
        } catch (Exception e) {
            return;
        }

        // Refresh cache membership for this chunk (entity reads are safe, we own the chunk)
        this.entityCacheManager.refreshChunk(this.targetWorld, chunkX, chunkZ, Arrays.asList(entities));

        // Periodically rescan for missed entities
        long rescanFrequency = SettingKey.ENTITY_RESCAN_FREQUENCY.get();
        if (rescanFrequency <= 0)
            return;

        long intervalCycles = Math.max(1, rescanFrequency / CHUNK_MAINTENANCE_INTERVAL);
        long key = chunkKey(chunkX, chunkZ);
        int cycle = this.chunkMaintenanceCycles.merge(key, 1, Integer::sum);
        if (cycle >= intervalCycles) {
            this.chunkMaintenanceCycles.put(key, 1);
            for (Entity entity : entities)
                this.processOrphanedEntity(entity);
        }
    }

    /**
     * Schedules per-chunk maintenance for every loaded chunk that doesn't have a task yet, and loads
     * stack data for chunks the plugin never processed. Idempotent. See
     * {@link dev.rosewood.rosestacker.manager.StackManager#backfillChunkMaintenance()}.
     */
    public void backfillChunkMaintenance() {
        if (this.disabled || !FoliaCompat.isFolia())
            return;

        try {
            boolean regionsTicking = FoliaCompat.isRegionsTicking();
            for (Chunk chunk : this.targetWorld.getLoadedChunks()) {
                int chunkX = chunk.getX();
                int chunkZ = chunk.getZ();
                if (this.chunkMaintenanceTasks.containsKey(chunkKey(chunkX, chunkZ)))
                    continue; // Already covered by the startup scan or chunk load events

                if (regionsTicking) {
                    // PlugMan may enable RoseStacker after Folia's one-time init event. The chunk list
                    // can be enumerated globally, but chunk contents must be loaded on each chunk's region.
                    Location location = new Location(this.targetWorld, (chunkX << 4) + 8, 0, (chunkZ << 4) + 8);
                    ThreadUtils.runOnPrimary(location, () -> this.backfillChunkMaintenance(chunkX, chunkZ));
                } else {
                    this.backfillChunkMaintenance(chunkX, chunkZ);
                }
            }
        } catch (Exception e) {
            this.rosePlugin.getLogger().warning("Folia: could not backfill chunk maintenance for world '" + this.targetWorld.getName() + "' (" + e.getMessage() + ")");
        }
    }

    private void backfillChunkMaintenance(int chunkX, int chunkZ) {
        if (this.disabled || !FoliaCompat.isFolia())
            return;

        long key = chunkKey(chunkX, chunkZ);
        Location location = new Location(this.targetWorld, (chunkX << 4) + 8, 0, (chunkZ << 4) + 8);
        if (!FoliaCompat.canUseLocation(location)
                || this.chunkMaintenanceTasks.containsKey(key)
                || !this.targetWorld.isChunkLoaded(chunkX, chunkZ))
            return;

        Chunk chunk = this.targetWorld.getChunkAt(chunkX, chunkZ);
        this.loadChunkEntities(Arrays.asList(chunk.getEntities()));
        this.loadChunkBlocks(chunk);
        this.onChunkLoaded(chunk);
    }

    private static long chunkKey(int chunkX, int chunkZ) {
        return ((long) chunkX << 32) | (chunkZ & 0xFFFFFFFFL);
    }

    @Override
    public Map<UUID, StackedEntity> getStackedEntities() {
        return this.stackedEntities;
    }

    @Override
    public Map<UUID, StackedItem> getStackedItems() {
        return this.stackedItems;
    }

    @Override
    public Map<Block, StackedBlock> getStackedBlocks() {
        Map<Block, StackedBlock> stackedBlocks = new HashMap<>();
        for (StackChunkData stackChunkData : this.stackChunkData.values())
            stackedBlocks.putAll(stackChunkData.getBlocks());
        return stackedBlocks;
    }

    @Override
    public Map<Block, StackedSpawner> getStackedSpawners() {
        Map<Block, StackedSpawner> stackedSpawners = new HashMap<>();
        for (StackChunkData stackChunkData : this.stackChunkData.values())
            stackedSpawners.putAll(stackChunkData.getSpawners());
        return stackedSpawners;
    }

    @Override
    public StackedEntity getStackedEntity(LivingEntity livingEntity) {
        return this.stackedEntities.get(livingEntity.getUniqueId());
    }

    @Override
    public StackedItem getStackedItem(Item item) {
        return this.stackedItems.get(item.getUniqueId());
    }

    @Override
    public StackedBlock getStackedBlock(Block block) {
        StackChunkData stackChunkData = this.stackChunkData.get(block.getChunk());
        if (stackChunkData == null)
            return null;
        return stackChunkData.getBlock(block);
    }

    @Override
    public StackedSpawner getStackedSpawner(Block block) {
        StackChunkData stackChunkData = this.stackChunkData.get(block.getChunk());
        if (stackChunkData == null)
            return null;
        return stackChunkData.getSpawner(block);
    }

    @Override
    public boolean isEntityStacked(LivingEntity livingEntity) {
        return this.getStackedEntity(livingEntity) != null;
    }

    @Override
    public boolean isItemStacked(Item item) {
        return this.getStackedItem(item) != null;
    }

    @Override
    public boolean isBlockStacked(Block block) {
        return this.getStackedBlock(block) != null;
    }

    @Override
    public boolean isSpawnerStacked(Block block) {
        return this.getStackedSpawner(block) != null;
    }

    @Override
    public void removeEntityStack(StackedEntity stackedEntity) {
        LivingEntity entity = stackedEntity.getEntity();
        if (entity != null) {
            UUID key = stackedEntity.getEntity().getUniqueId();
            this.stackedEntities.remove(key);
            this.setRemoved(entity);
        } else {
            // Entity is null so we have to remove by value instead
            for (Entry<UUID, StackedEntity> entry : this.stackedEntities.entrySet()) {
                if (entry.getValue() == stackedEntity) {
                    this.stackedEntities.remove(entry.getKey());
                    break;
                }
            }
        }
    }

    @Override
    public void removeItemStack(StackedItem stackedItem) {
        this.removeItemMergeIndex(stackedItem);
        this.clearPendingItemTasks(stackedItem);
        Item item = stackedItem.getItem();
        if (item != null) {
            UUID key = stackedItem.getItem().getUniqueId();
            this.stackedItems.remove(key);
            this.setRemoved(item);
        } else {
            // Item is null so we have to remove by value instead
            for (Entry<UUID, StackedItem> entry : this.stackedItems.entrySet()) {
                if (entry.getValue() == stackedItem) {
                    this.stackedItems.remove(entry.getKey());
                    break;
                }
            }
        }
    }

    @Override
    public void removeBlockStack(StackedBlock stackedBlock) {
        Block key = stackedBlock.getBlock();
        stackedBlock.kickOutGuiViewers();

        StackChunkData stackChunkData = this.stackChunkData.get(key.getChunk());
        if (stackChunkData != null)
            stackChunkData.removeBlock(stackedBlock);
    }

    @Override
    public void removeSpawnerStack(StackedSpawner stackedSpawner) {
        Block key = stackedSpawner.getBlock();
        stackedSpawner.kickOutGuiViewers();

        StackChunkData stackChunkData = this.stackChunkData.get(key.getChunk());
        if (stackChunkData != null)
            stackChunkData.removeSpawner(stackedSpawner);
    }

    @Override
    public int removeAllEntityStacks() {
        List<StackedEntity> toRemove = this.stackedEntities.values().stream()
                .filter(x -> x.getEntity() != null && x.getEntity().getType() != EntityType.PLAYER)
                .filter(x -> x.getStackSize() != 1 || SettingKey.MISC_CLEARALL_REMOVE_SINGLE.get())
                .toList();

        EntityStackClearEvent entityStackClearEvent = new EntityStackClearEvent(this.targetWorld, toRemove);
        Bukkit.getPluginManager().callEvent(entityStackClearEvent);
        if (entityStackClearEvent.isCancelled())
            return 0;

        if (FoliaCompat.isFolia()) {
            // Each entity removal is routed to its owning region
            for (StackedEntity stackedEntity : toRemove) {
                LivingEntity entity = stackedEntity.getEntity();
                this.setRemoved(entity);
                ThreadUtils.runTaskAtEntity(entity, () -> entity.remove());
            }
        } else {
            toRemove.stream().map(StackedEntity::getEntity).forEach(this::setRemoved);
            toRemove.stream().map(StackedEntity::getEntity).forEach(LivingEntity::remove);
        }
        this.stackedEntities.values().removeIf(toRemove::contains);

        return toRemove.size();
    }

    @Override
    public int removeAllItemStacks() {
        List<StackedItem> toRemove = new ArrayList<>(this.stackedItems.values());

        ItemStackClearEvent itemStackClearEvent = new ItemStackClearEvent(this.targetWorld, toRemove);
        Bukkit.getPluginManager().callEvent(itemStackClearEvent);
        if (itemStackClearEvent.isCancelled())
            return 0;

        for (StackedItem stackedItem : toRemove) {
            this.removeItemMergeIndex(stackedItem);
            this.clearPendingItemTasks(stackedItem);
        }

        if (FoliaCompat.isFolia()) {
            // Each entity removal is routed to its owning region
            for (StackedItem stackedItem : toRemove) {
                Item item = stackedItem.getItem();
                this.setRemoved(item);
                ThreadUtils.runTaskAtEntity(item, () -> item.remove());
            }
        } else {
            toRemove.stream().map(StackedItem::getItem).forEach(this::setRemoved);
            toRemove.stream().map(StackedItem::getItem).forEach(Item::remove);
        }
        this.stackedItems.values().removeIf(toRemove::contains);

        return toRemove.size();
    }

    @Override
    public void updateStackedEntityKey(LivingEntity oldKey, StackedEntity stackedEntity) {
        this.stackedEntities.remove(oldKey.getUniqueId());
        this.stackedEntities.put(stackedEntity.getEntity().getUniqueId(), stackedEntity);
    }

    @Override
    public StackedEntity splitEntityStack(StackedEntity stackedEntity) {
        if (!FoliaCompat.canUseEntity(stackedEntity.getEntity())) {
            // Folia: defer to the owning region, the caller receives null and the split completes asynchronously
            this.runOnEntityRegion(stackedEntity.getEntity(), () -> this.splitEntityStack(stackedEntity));
            return null;
        }

        EntityUnstackEvent entityUnstackEvent = new EntityUnstackEvent(stackedEntity, new StackedEntity(stackedEntity.getEntity()));
        Bukkit.getPluginManager().callEvent(entityUnstackEvent);
        if (entityUnstackEvent.isCancelled())
            return null;

        LivingEntity oldEntity = stackedEntity.getEntity();
        if (SettingKey.SPAWNER_DISABLE_MOB_AI_OPTIONS_REENABLE_AI_ON_SPLIT.get())
            PersistentDataUtils.reenableEntityAi(oldEntity);

        StackedEntity newlySplit = stackedEntity.decreaseStackSize();
        this.stackedEntities.put(newlySplit.getEntity().getUniqueId(), newlySplit);
        this.tryStackEntity(newlySplit);
        return newlySplit;
    }

    @Override
    public StackedItem splitItemStack(StackedItem stackedItem, int newSize) {
        World world = stackedItem.getLocation().getWorld();
        if (world == null)
            return null;

        int splitSize = stackedItem.getStackSize() - newSize;
        stackedItem.setStackSize(newSize);
        stackedItem.getItem().setPickupDelay(60);

        ItemStack newItemStack = stackedItem.getItem().getItemStack().clone();
        return this.dropItemStack(newItemStack, splitSize, stackedItem.getLocation(), true);
    }

    @Override
    public StackedEntity createEntityStack(LivingEntity livingEntity, boolean tryStack) {
        if (!this.stackManager.isEntityStackingEnabled())
            return null;

        if (!FoliaCompat.canUseEntity(livingEntity)) {
            // Folia: entity state may only be touched by the owning region, the stack appears asynchronously
            this.runOnEntityRegion(livingEntity, () -> this.createEntityStack(livingEntity, tryStack));
            return null;
        }

        if (livingEntity instanceof Player || livingEntity instanceof ArmorStand || NPCsHook.isNPC(livingEntity))
            return null;

        StackedEntity newStackedEntity = new StackedEntity(livingEntity);
        this.stackedEntities.put(livingEntity.getUniqueId(), newStackedEntity);

        if (tryStack && this.canEntityInstantStack()) {
            livingEntity.setMetadata(NEW_METADATA, new FixedMetadataValue(this.rosePlugin, true));
            this.tryStackEntity(newStackedEntity);
            livingEntity.removeMetadata(NEW_METADATA, this.rosePlugin);
        }

        return newStackedEntity;
    }

    private boolean canEntityInstantStack() {
        return SettingKey.ENTITY_INSTANT_STACK.get() && (!NPCsHook.mythicMobsEnabled() || SettingKey.MISC_MYTHICMOBS_ALLOW_STACKING.get());
    }

    @Override
    public StackedItem createItemStack(Item item, boolean tryStack) {
        if (!this.stackManager.isItemStackingEnabled())
            return null;

        if (!FoliaCompat.canUseEntity(item)) {
            // Folia: entity state may only be touched by the owning region, the stack appears asynchronously
            this.runOnEntityRegion(item, () -> this.createItemStack(item, tryStack));
            return null;
        }

        ItemStackSettings itemStackSettings = this.rosePlugin.getManager(StackSettingManager.class).getItemStackSettings(item);
        if (itemStackSettings != null && !itemStackSettings.isStackingEnabled())
            return null;

        StackedItem newStackedItem = new StackedItem(item.getItemStack().getAmount(), item, false);
        this.stackedItems.put(item.getUniqueId(), newStackedItem);

        if (tryStack && SettingKey.ITEM_INSTANT_STACK.get()) {
            item.setMetadata(NEW_METADATA, new FixedMetadataValue(this.rosePlugin, true));
            this.tryStackItem(newStackedItem);
            item.removeMetadata(NEW_METADATA, this.rosePlugin);
        }

        // Coalesce updates during large spawn bursts; thousands of merges into one stack should only
        // rebuild its name once per tick, not once per spawned item.
        if (newStackedItem.getStackSize() > 0) {
            if (tryStack)
                newStackedItem.updateDisplayLater();
            else
                newStackedItem.updateDisplay();
        }

        return newStackedItem;
    }

    @Override
    public StackedBlock createBlockStack(Block block, int amount) {
        if (!FoliaCompat.canUseBlock(block)) {
            // Folia: block state may only be touched by the owning region, the stack appears asynchronously
            ThreadUtils.runTaskAtLocation(block.getLocation(), () -> this.createBlockStack(block, amount));
            return null;
        }

        if (!this.stackManager.isBlockStackingEnabled() || !this.stackManager.isBlockTypeStackable(block))
            return null;

        StackChunkData stackChunkData = this.stackChunkData.computeIfAbsent(block.getChunk(), x -> new StackChunkData());
        StackedBlock newStackedBlock = new StackedBlock(amount, block);
        stackChunkData.addBlock(newStackedBlock);
        return newStackedBlock;
    }

    @Override
    public StackedSpawner createSpawnerStack(Block block, int amount, boolean placedByPlayer) {
        if (!FoliaCompat.canUseBlock(block)) {
            // Folia: block state may only be touched by the owning region, the stack appears asynchronously
            ThreadUtils.runTaskAtLocation(block.getLocation(), () -> this.createSpawnerStack(block, amount, placedByPlayer));
            return null;
        }

        if (block.getType() != Material.SPAWNER)
            return null;

        CreatureSpawner creatureSpawner = (CreatureSpawner) block.getState();
        EntityType spawnedType = CompatibilityAdapter.getCreatureSpawnerHandler().getSpawnedType(creatureSpawner);
        if (!this.stackManager.isSpawnerStackingEnabled() || !this.stackManager.isSpawnerTypeStackable(spawnedType))
            return null;

        StackChunkData stackChunkData = this.stackChunkData.computeIfAbsent(block.getChunk(), x -> new StackChunkData());
        StackedSpawner newStackedSpawner = new StackedSpawner(amount, block, placedByPlayer);
        stackChunkData.addSpawner(newStackedSpawner);
        return newStackedSpawner;
    }

    @Override
    public void addEntityStack(StackedEntity stackedEntity) {
        if (!this.stackManager.isEntityStackingEnabled() || NPCsHook.isNPC(stackedEntity.getEntity()))
            return;

        this.stackedEntities.put(stackedEntity.getEntity().getUniqueId(), stackedEntity);

        if (this.canEntityInstantStack())
            this.tryStackEntity(stackedEntity);
    }

    @Override
    public void addItemStack(StackedItem stackedItem) {
        if (!this.stackManager.isItemStackingEnabled())
            return;

        this.stackedItems.put(stackedItem.getItem().getUniqueId(), stackedItem);
        this.tryStackItem(stackedItem);
    }

    @Override
    public void preStackEntities(EntityType entityType, int amount, Location location, SpawnReason spawnReason) {
        World world = location.getWorld();
        if (world == null)
            return;

        if (!FoliaCompat.canUseLocation(location)) {
            // Folia: defer to the region that owns the spawn location, the stack appears asynchronously
            ThreadUtils.runTaskAtLocation(location, () -> this.preStackEntities(entityType, amount, location, spawnReason));
            return;
        }

        Runnable preStackTask = () -> {
            EntityStackSettings stackSettings = this.rosePlugin.getManager(StackSettingManager.class).getEntityStackSettings(entityType);
            NMSHandler nmsHandler = NMSAdapter.getHandler();
            boolean removeAi = stackSettings.isMobAIDisabled();

            Collection<Entity> nearbyEntities = this.entityCacheManager.getNearbyEntities(location, stackSettings.getMergeRadius(), x -> x.getType() == entityType);
            Set<StackedEntity> nearbyStackedEntities = new HashSet<>();
            for (Entity entity : nearbyEntities) {
                StackedEntity stackedEntity = this.stackManager.getStackedEntity((LivingEntity) entity);
                if (stackedEntity != null)
                    nearbyStackedEntities.add(stackedEntity);
            }

            Set<StackedEntity> updatedEntities = new HashSet<>();
            Set<StackedEntity> newStackedEntities = new HashSet<>();
            switch (this.stackManager.getEntityDataStorageType(entityType)) {
                case NBT -> {
                    for (int i = 0; i < amount; i++) {
                        StackedEntity newStack = this.createNewEntity(nmsHandler, entityType, location, spawnReason, removeAi);
                        Optional<StackedEntity> matchingEntity = nearbyStackedEntities.stream().filter(x ->
                                stackSettings.testCanStackWith(x, newStack, false, true)).findFirst();
                        if (matchingEntity.isPresent()) {
                            matchingEntity.get().increaseStackSize(newStack.getEntity(), false);
                            updatedEntities.add(matchingEntity.get());
                        } else {
                            nearbyStackedEntities.add(newStack);
                            newStackedEntities.add(newStack);
                        }
                    }
                }

                case SIMPLE -> {
                    for (int i = amount; i > 0; i--) {
                        Optional<StackedEntity> matchingEntity = nearbyStackedEntities.stream().filter(x -> stackSettings.testCanStackWith(x, x, false, true)).findFirst();
                        if (matchingEntity.isPresent()) {
                            // Increase stack size by as much as we can
                            int amountToIncrease = Math.min(i, stackSettings.getMaxStackSize() - matchingEntity.get().getStackSize());
                            matchingEntity.get().increaseStackSize(amountToIncrease, false);
                            updatedEntities.add(matchingEntity.get());
                            i -= amountToIncrease;
                        } else {
                            StackedEntity newStack = this.createNewEntity(nmsHandler, entityType, location, spawnReason, removeAi);
                            nearbyStackedEntities.add(newStack);
                            newStackedEntities.add(newStack);
                        }
                    }
                }
            }

            updatedEntities.forEach(StackedEntity::updateDisplay);

            ThreadUtils.runSync(location, () -> {
                this.stackManager.setEntityStackingTemporarilyDisabled(true);
                for (StackedEntity stackedEntity : newStackedEntities) {
                    LivingEntity entity = stackedEntity.getEntity();
                    this.entityCacheManager.preCacheEntity(entity);
                    nmsHandler.spawnExistingEntity(stackedEntity.getEntity(), spawnReason, SettingKey.SPAWNER_BYPASS_REGION_SPAWNING_RULES.get());
                    if (removeAi)
                        PersistentDataUtils.removeEntityAi(entity);
                    entity.setVelocity(Vector.getRandom().multiply(0.01));
                    this.addEntityStack(stackedEntity);
                    stackedEntity.updateDisplay();
                }
                this.stackManager.setEntityStackingTemporarilyDisabled(false);
            });
        };

        if (FoliaCompat.isFolia()) {
            // Folia: nearby entity queries and NMS entity creation require the owning region thread
            preStackTask.run();
        } else {
            ThreadUtils.runAsync(preStackTask);
        }
    }

    private StackedEntity createNewEntity(NMSHandler nmsHandler, EntityType entityType, Location location, SpawnReason spawnReason, boolean removeAi) {
        LivingEntity entity = nmsHandler.createNewEntityUnspawned(entityType, location, spawnReason);
        if (removeAi)
            PersistentDataUtils.removeEntityAi(entity);

        return new StackedEntity(entity);
    }

    @Override
    public void preStackEntities(EntityType entityType, int amount, Location location) {
        this.preStackEntities(entityType, amount, location, SpawnReason.CUSTOM);
    }

    @Override
    public void preStackItems(Collection<ItemStack> items, Location location, boolean dropNaturally) {
        if (location.getWorld() == null)
            return;

        if (!FoliaCompat.canUseLocation(location)) {
            // Folia: defer to the region that owns the drop location; the items appear asynchronously
            ThreadUtils.runTaskAtLocation(location, () -> this.preStackItems(items, location, dropNaturally));
            return;
        }

        // Merge items and store their amounts
        Map<ItemStack, Integer> itemStackAmounts = ItemUtils.reduceItemsByCounts(items);

        // Fire the event to allow other plugins to manipulate the items before we stack and drop them
        PreDropStackedItemsEvent event = new PreDropStackedItemsEvent(itemStackAmounts, location);
        Bukkit.getPluginManager().callEvent(event);
        if (event.isCancelled())
            return;

        if (itemStackAmounts.isEmpty())
            return;

        // If stacking is disabled, drop the items separated by their max stack size
        if (!this.stackManager.isItemStackingEnabled()) {
            for (Map.Entry<ItemStack, Integer> entry : itemStackAmounts.entrySet()) {
                ItemStack itemStack = entry.getKey();
                int amount = entry.getValue();
                while (amount > 0) {
                    int maxStackSize = itemStack.getMaxStackSize();
                    int stackSize = Math.min(amount, maxStackSize);
                    amount -= stackSize;
                    ItemStack toDrop = itemStack.clone();
                    toDrop.setAmount(stackSize);
                    if (dropNaturally) {
                        location.getWorld().dropItemNaturally(location, toDrop);
                    } else {
                        location.getWorld().dropItem(location, toDrop);
                    }
                }
            }
            return;
        }

        // Drop all the items stacked with the correct amounts
        this.stackManager.setEntityStackingTemporarilyDisabled(true);

        for (Map.Entry<ItemStack, Integer> entry : itemStackAmounts.entrySet()) {
            if (entry.getValue() <= 0)
                continue;

            Item item;
            if (dropNaturally) {
                item = location.getWorld().dropItemNaturally(location, entry.getKey());
            } else {
                item = location.getWorld().dropItem(location, entry.getKey());
            }

            StackedItem stackedItem = new StackedItem(entry.getValue(), item);
            this.addItemStack(stackedItem);
            stackedItem.updateDisplay();
        }

        this.stackManager.setEntityStackingTemporarilyDisabled(false);
    }

    @Override
    public StackedItem dropItemStack(ItemStack itemStack, int amount, Location location, boolean dropNaturally) {
        if (location.getWorld() == null)
            return null;

        if (!FoliaCompat.canUseLocation(location)) {
            // Folia: defer to the region that owns the drop location; the stack appears asynchronously
            ThreadUtils.runTaskAtLocation(location, () -> this.dropItemStack(itemStack, amount, location, dropNaturally));
            return null;
        }

        if (!this.stackManager.isItemStackingEnabled()) {
            ItemStack clone = itemStack.clone();
            clone.setAmount(amount);
            this.preStackItems(List.of(clone), location, dropNaturally);
            return null;
        }

        this.stackManager.setEntityStackingTemporarilyDisabled(true);

        Item item;
        if (dropNaturally) {
            item = location.getWorld().dropItemNaturally(location, itemStack);
        } else {
            item = location.getWorld().dropItem(location, itemStack);
        }

        StackedItem stackedItem = this.createItemStack(item, false);
        if (stackedItem != null)
            stackedItem.setStackSize(amount);

        this.stackManager.setEntityStackingTemporarilyDisabled(false);

        return stackedItem;
    }

    @Override
    public void loadChunkBlocks(Chunk chunk) {
        if (!chunk.isLoaded())
            return;

        // Stacks that are still tracked in memory are always at least as up to date as the stored data
        StackChunkData existingData = this.stackChunkData.get(chunk);

        Map<Block, StackedSpawner> stackedSpawners = new ConcurrentHashMap<>();
        if (this.stackManager.isSpawnerStackingEnabled()) {
            if (existingData != null)
                stackedSpawners.putAll(existingData.getSpawners());

            for (StackedSpawner stackedSpawner : DataUtils.readStackedSpawners(chunk, stackedSpawners::containsKey))
                stackedSpawners.put(stackedSpawner.getBlock(), stackedSpawner);

            // Spawners without any stored stack data would otherwise stay untracked forever: they keep
            // spawning with the spawn count their old stack left behind while the plugin sees a single
            // spawner, so their displayed amount and the amount they drop no longer match what they spawn
            for (BlockState blockState : chunk.getTileEntities()) {
                if (!(blockState instanceof CreatureSpawner))
                    continue;

                Block block = blockState.getBlock();
                if (stackedSpawners.containsKey(block))
                    continue;

                StackedSpawner restoredSpawner = this.createMissingSpawnerStack(block);
                if (restoredSpawner != null)
                    stackedSpawners.put(block, restoredSpawner);
            }
        }

        Map<Block, StackedBlock> stackedBlocks = new ConcurrentHashMap<>();
        if (this.stackManager.isBlockStackingEnabled())
            for (StackedBlock stackedBlock : DataUtils.readStackedBlocks(chunk))
                stackedBlocks.put(stackedBlock.getBlock(), stackedBlock);

        if (!stackedSpawners.isEmpty() || !stackedBlocks.isEmpty()) {
            this.stackChunkData.put(chunk, new StackChunkData(stackedSpawners, stackedBlocks));

            // During startup the region threads aren't ticking yet and the displays are created by the
            // hologram task once they are, scheduling them now would only add work to the first tick
            if (!FoliaCompat.isFolia() || FoliaCompat.isRegionsTicking()) {
                ThreadUtils.runAsync(() -> {
                    stackedSpawners.values().forEach(StackedSpawner::updateDisplay);
                    stackedBlocks.values().forEach(StackedBlock::updateDisplay);
                });
            }
        }
    }

    /**
     * Creates a spawner stack for a spawner block that has no stack data at all. Unlike
     * {@link #createSpawnerStack(Block, int, boolean)} this never hands the work to another region: it is
     * only called from {@link #loadChunkBlocks(Chunk)}, which already runs on the thread that owns the
     * chunk (chunk load events and the startup scan) and already touches the chunk's block entities.
     *
     * @param block the spawner block to create a stack for
     * @return the created stack, or null if the block can't hold a stack
     */
    private StackedSpawner createMissingSpawnerStack(Block block) {
        if (block.getType() != Material.SPAWNER)
            return null;

        CreatureSpawner creatureSpawner = (CreatureSpawner) block.getState();
        EntityType spawnedType = CompatibilityAdapter.getCreatureSpawnerHandler().getSpawnedType(creatureSpawner);
        if (!this.stackManager.isSpawnerStackingEnabled() || !this.stackManager.isSpawnerTypeStackable(spawnedType))
            return null;

        // The stack restores its own size from the spawner block, the caller re-creates the displays
        return new StackedSpawner(1, block, false, false);
    }

    @Override
    public void loadChunkEntities(List<Entity> entities) {
        if (entities.isEmpty())
            return;

        List<StackedEntity> stackedEntities = new ArrayList<>();
        if (this.stackManager.isEntityStackingEnabled()) {
            for (Entity entity : entities) {
                if (!(entity instanceof LivingEntity livingEntity) || entity.getType() == EntityType.ARMOR_STAND || entity.getType() == EntityType.PLAYER)
                    continue;

                StackedEntity stackedEntity = DataUtils.readStackedEntity(livingEntity, this.stackManager.getEntityDataStorageType(entity.getType()));
                if (stackedEntity != null) {
                    this.stackedEntities.put(stackedEntity.getEntity().getUniqueId(), stackedEntity);
                    stackedEntities.add(stackedEntity);
                } else {
                    this.createEntityStack(livingEntity, true);
                }
            }
        }

        List<StackedItem> stackedItems = new ArrayList<>();
        if (this.stackManager.isItemStackingEnabled()) {
            for (Entity entity : entities) {
                if (entity.getType() != VersionUtils.ITEM)
                    continue;

                Item item = (Item) entity;
                StackedItem stackedItem = DataUtils.readStackedItem(item);
                if (stackedItem != null) {
                    this.stackedItems.put(stackedItem.getItem().getUniqueId(), stackedItem);
                    stackedItems.add(stackedItem);
                } else {
                    this.createItemStack(item, true);
                }
            }
        }

        if (!stackedEntities.isEmpty() || !stackedItems.isEmpty()) {
            ThreadUtils.runAsync(() -> {
                stackedEntities.forEach(StackedEntity::updateDisplay);
                stackedItems.forEach(StackedItem::updateDisplay);
            });
        }
    }

    @Override
    public void saveChunkBlocks(Chunk chunk, boolean clearStored) {
        StackChunkData stackChunkData = this.stackChunkData.get(chunk);
        if (stackChunkData == null)
            return;

        boolean storedEverything = true;

        if (this.stackManager.isSpawnerStackingEnabled()) {
            if (clearStored) {
                stackChunkData.getSpawners().values().forEach(stack -> {
                    this.hologramManager.deleteHologram(stack.getHologramLocation());
                    stack.kickOutGuiViewers();
                });
            }
            if (!DataUtils.writeStackedSpawners(stackChunkData.getSpawners().values(), chunk))
                storedEverything = false;
        }

        if (this.stackManager.isBlockStackingEnabled()) {
            if (clearStored) {
                stackChunkData.getBlocks().values().forEach(stack -> {
                    this.hologramManager.deleteHologram(stack.getHologramLocation());
                    stack.kickOutGuiViewers();
                });
            }
            if (!DataUtils.writeStackedBlocks(stackChunkData.getBlocks().values(), chunk))
                storedEverything = false;
        }

        // Only forget the stacks if they were actually stored, otherwise they would come back as single
        // spawners (or not at all) while the spawners keep spawning with the spawn count of their old stacks
        if (clearStored && storedEverything)
            this.stackChunkData.remove(chunk);
    }

    @Override
    public void saveChunkEntities(List<Entity> entities, boolean clearStored) {
        List<Stack<?>> stacks = new ArrayList<>(entities.size());
        if (this.stackManager.isEntityStackingEnabled()) {
            stacks.addAll(entities.stream()
                    .filter(x -> x instanceof LivingEntity && x.getType() != EntityType.ARMOR_STAND && x.getType() != EntityType.PLAYER)
                    .map(x -> this.stackedEntities.get(x.getUniqueId()))
                    .filter(Objects::nonNull)
                    .toList());
        }

        if (this.stackManager.isItemStackingEnabled()) {
            stacks.addAll(entities.stream()
                    .filter(x -> x.getType() == VersionUtils.ITEM)
                    .map(x -> this.stackedItems.get(x.getUniqueId()))
                    .filter(Objects::nonNull)
                    .toList());
        }

        this.saveChunkEntityStacks(stacks, clearStored);
    }

    @Override
    public <T extends Stack<?>> void saveChunkEntityStacks(List<T> stacks, boolean clearStored) {
        if (this.stackManager.isEntityStackingEnabled()) {
            List<StackedEntity> stackedEntities = stacks.stream()
                    .filter(x -> x instanceof StackedEntity)
                    .map(x -> (StackedEntity) x)
                    .toList();

            stackedEntities.forEach(DataUtils::writeStackedEntity);

            if (clearStored)
                stackedEntities.stream().map(StackedEntity::getEntity).map(Entity::getUniqueId).forEach(this.stackedEntities::remove);
        }

        if (this.stackManager.isItemStackingEnabled()) {
            List<StackedItem> stackedItems = stacks.stream()
                    .filter(x -> x instanceof StackedItem)
                    .map(x -> (StackedItem) x)
                    .toList();

            stackedItems.forEach(DataUtils::writeStackedItem);

            if (clearStored) {
                for (StackedItem stackedItem : stackedItems) {
                    this.removeItemMergeIndex(stackedItem);
                    this.clearPendingItemTasks(stackedItem);
                    Item item = stackedItem.getItem();
                    if (item != null)
                        this.stackedItems.remove(item.getUniqueId(), stackedItem);
                }
            }
        }
    }

    /**
     * Saves all stack metadata from the region that owns its chunk or entity. This is used during a
     * live PlugMan unload on Folia, where a plugin-disable callback may run on the global region and
     * cannot directly read every world region.
     *
     * @return a future that completes when all region-local saves finish
     */
    public CompletableFuture<Void> saveAllDataOnOwningRegions() {
        if (!FoliaCompat.isFolia() || !FoliaCompat.isRegionsTicking()) {
            this.saveAllData(false);
            return CompletableFuture.completedFuture(null);
        }

        List<CompletableFuture<Void>> saves = new ArrayList<>();
        for (Chunk chunk : new ArrayList<>(this.stackChunkData.keySet())) {
            int chunkX = chunk.getX();
            int chunkZ = chunk.getZ();
            Location location = new Location(this.targetWorld, (chunkX << 4) + 8, 0, (chunkZ << 4) + 8);
            saves.add(this.runSaveOnLocation(location, () -> this.saveChunkBlocks(chunk, false)));
        }

        if (this.stackManager.isEntityStackingEnabled()) {
            for (StackedEntity stackedEntity : new ArrayList<>(this.stackedEntities.values())) {
                LivingEntity entity = stackedEntity.getEntity();
                if (entity != null)
                    saves.add(this.runSaveOnEntity(entity, () -> DataUtils.writeStackedEntity(stackedEntity)));
            }
        }

        if (this.stackManager.isItemStackingEnabled()) {
            for (StackedItem stackedItem : new ArrayList<>(this.stackedItems.values())) {
                Item item = stackedItem.getItem();
                if (item != null)
                    saves.add(this.runSaveOnEntity(item, () -> DataUtils.writeStackedItem(stackedItem)));
            }
        }

        return CompletableFuture.allOf(saves.toArray(CompletableFuture[]::new));
    }

    private CompletableFuture<Void> runSaveOnLocation(Location location, Runnable save) {
        CompletableFuture<Void> future = new CompletableFuture<>();
        Runnable task = () -> {
            try {
                if (!FoliaCompat.canUseLocation(location))
                    throw new IllegalStateException("Folia save ran outside the chunk's owning region");
                save.run();
                future.complete(null);
            } catch (Throwable e) {
                future.completeExceptionally(e);
            }
        };

        if (FoliaCompat.canUseLocation(location)) {
            task.run();
        } else {
            try {
                ScheduledTask scheduledTask = ThreadUtils.runTaskAtLocation(location, task);
                future.whenComplete((ignored, throwable) -> {
                    if (future.isCancelled()) {
                        try {
                            scheduledTask.cancel();
                        } catch (Throwable ignoredCancel) {
                            // The task may have already retired.
                        }
                    }
                });
            } catch (Throwable e) {
                future.completeExceptionally(e);
            }
        }

        return future;
    }

    private CompletableFuture<Void> runSaveOnEntity(Entity entity, Runnable save) {
        CompletableFuture<Void> future = new CompletableFuture<>();
        Runnable task = () -> {
            try {
                if (!FoliaCompat.canUseEntity(entity))
                    throw new IllegalStateException("Folia save ran outside the entity's owning region");
                save.run();
                future.complete(null);
            } catch (Throwable e) {
                future.completeExceptionally(e);
            }
        };

        if (FoliaCompat.canUseEntity(entity)) {
            task.run();
        } else {
            try {
                ScheduledTask scheduledTask = ThreadUtils.runTaskAtEntity(entity, task);
                future.whenComplete((ignored, throwable) -> {
                    if (future.isCancelled()) {
                        try {
                            scheduledTask.cancel();
                        } catch (Throwable ignoredCancel) {
                            // The task may have already retired.
                        }
                    }
                });
            } catch (Throwable e) {
                future.completeExceptionally(e);
            }
        }

        return future;
    }

    @Override
    public void saveAllData(boolean clearStored) {
        // Save stacked blocks and spawners
        for (Chunk chunk : this.stackChunkData.keySet())
            this.saveChunkBlocks(chunk, false);

        // Save stacked entities and items
        List<Stack<?>> stacks = new ArrayList<>(this.stackedEntities.size() + this.stackedItems.size());
        stacks.addAll(this.stackedEntities.values());
        stacks.addAll(this.stackedItems.values());
        this.saveChunkEntityStacks(stacks, false);

        if (clearStored)
            this.clearInMemoryData();
    }

    /**
     * Autosave entry point. On Folia each save is routed to the region that owns the data so no other
     * region's state is touched; on other platforms this behaves exactly like {@link #saveAllData(boolean)}
     * with {@code clearStored} false.
     */
    public void autosave() {
        if (!FoliaCompat.isFolia()) {
            this.saveAllData(false);
            return;
        }

        // Blocks and spawners: save each chunk's data from the region that owns the chunk
        for (Map.Entry<Chunk, StackChunkData> entry : this.stackChunkData.entrySet()) {
            StackChunkData stackChunkData = entry.getValue();
            Block anchor = stackChunkData.getSpawners().keySet().stream().findFirst().orElse(null);
            if (anchor == null)
                anchor = stackChunkData.getBlocks().keySet().stream().findFirst().orElse(null);
            if (anchor == null)
                continue;

            Chunk chunk = entry.getKey();
            ThreadUtils.runTaskAtLocation(anchor.getLocation(), () -> this.saveChunkBlocks(chunk, false));
        }

        // Entities and items: save each stack's data from the region that owns its entity
        for (StackedEntity stackedEntity : this.stackedEntities.values()) {
            LivingEntity entity = stackedEntity.getEntity();
            if (entity == null)
                continue;

            ThreadUtils.runTaskAtEntity(entity, () -> DataUtils.writeStackedEntity(stackedEntity));
        }

        for (StackedItem stackedItem : this.stackedItems.values()) {
            Item item = stackedItem.getItem();
            if (item == null)
                continue;

            ThreadUtils.runTaskAtEntity(item, () -> DataUtils.writeStackedItem(stackedItem));
        }
    }

    /**
     * Tries to stack a StackedEntity with all other StackedEntities
     *
     * @param stackedEntity the StackedEntity to try to stack
     */
    @Override
    public void tryStackEntity(StackedEntity stackedEntity) {
        if (this.disabled)
            return;

        if (!FoliaCompat.canUseEntity(stackedEntity.getEntity())) {
            // Folia: entity state may only be touched by the owning region
            this.runOnEntityRegion(stackedEntity.getEntity(), () -> this.tryStackEntity(stackedEntity));
            return;
        }

        EntityStackSettings stackSettings = stackedEntity.getStackSettings();
        if (stackSettings == null)
            return;

        if (stackedEntity.checkNPC())
            return;

        LivingEntity entity = stackedEntity.getEntity();
        if (this.isRemoved(entity) || !stackedEntity.hasMoved())
            return;

        if (!WorldGuardHook.testLocation(entity.getLocation()))
            return;

        Collection<Entity> nearbyEntities;
        Predicate<Entity> predicate = x -> x.getType() == entity.getType();
        if (!SettingKey.ENTITY_MERGE_ENTIRE_CHUNK.get()) {
            nearbyEntities = this.entityCacheManager.getNearbyEntities(entity.getLocation(), stackSettings.getMergeRadius(), predicate);
        } else {
            nearbyEntities = this.entityCacheManager.getEntitiesInChunk(entity.getLocation(), predicate);
        }

        Set<StackedEntity> targetEntities = new HashSet<>();
        targetEntities.add(stackedEntity);

        for (Entity otherEntity : nearbyEntities) {
            if (entity == otherEntity || this.isRemoved(otherEntity))
                continue;

            StackedEntity other = this.stackedEntities.get(otherEntity.getUniqueId());
            if (other == null)
                continue;

            if (stackSettings.testCanStackWith(stackedEntity, other, false)
                    && (!SettingKey.ENTITY_REQUIRE_LINE_OF_SIGHT.get() || this.hasLineOfSightSafe(entity, otherEntity))
                    && WorldGuardHook.testLocation(otherEntity.getLocation()))
                targetEntities.add(other);
        }

        StackedEntity increased;
        int totalSize;
        List<StackedEntity> removable = new ArrayList<>(targetEntities.size());
        if (!SettingKey.ENTITY_MIN_STACK_COUNT_ONLY_INDIVIDUALS.get()) {
            increased = targetEntities.stream().max(StackedEntity::compareTo).orElse(stackedEntity);
            targetEntities.remove(increased);
            totalSize = increased.getStackSize();
            for (StackedEntity target : targetEntities) {
                if (totalSize + target.getStackSize() <= stackSettings.getMaxStackSize()) {
                    totalSize += target.getStackSize();
                    removable.add(target);
                }
            }
        } else {
            increased = stackedEntity;
            targetEntities.remove(increased);
            totalSize = 1;
            int totalStackSize = increased.getStackSize();
            for (StackedEntity target : targetEntities) {
                if (totalStackSize + target.getStackSize() <= stackSettings.getMaxStackSize()) {
                    totalSize++;
                    totalStackSize += target.getStackSize();
                    removable.add(target);
                }
            }
        }

        if (removable.isEmpty() || totalSize < stackSettings.getMinStackSize())
            return;

        EntityStackEvent entityStackEvent = new EntityStackEvent(removable, increased);
        Bukkit.getPluginManager().callEvent(entityStackEvent);
        if (entityStackEvent.isCancelled())
            return;

        for (StackedEntity toStack : removable) {
            stackSettings.applyStackProperties(toStack.getEntity(), increased.getEntity());
            increased.increaseStackSize(toStack.getEntity());
            increased.increaseStackSize(toStack.getDataStorage());
            this.removeEntityStack(toStack);
        }

        if (FoliaCompat.isFolia()) {
            // Candidates are guaranteed to be owned by this region (cache filter), so removals can run inline
            for (StackedEntity toRemove : removable) {
                LivingEntity removeEntity = toRemove.getEntity();
                if (removeEntity != null)
                    ThreadUtils.runOnPrimary(removeEntity, removeEntity::remove);
            }
        } else {
            ThreadUtils.runOnPrimary(() -> removable.stream().map(StackedEntity::getEntity).forEach(Entity::remove));
        }
    }

    @Override
    public void tryStackItem(StackedItem stackedItem) {
        if (this.disabled)
            return;

        Item item = stackedItem.getItem();
        if (item == null) {
            this.removeItemMergeIndex(stackedItem);
            return;
        }

        if (!FoliaCompat.canUseEntity(item)) {
            // Folia: entity state may only be touched by the owning region
            this.runOnEntityRegion(item, () -> this.tryStackItem(stackedItem));
            return;
        }

        ItemStackSettings stackSettings = stackedItem.getStackSettings();
        if (stackSettings == null || !stackSettings.isStackingEnabled() || this.isRemoved(item)) {
            this.removeItemMergeIndex(stackedItem);
            return;
        }

        if (item.getPickupDelay() > 40 || PersistentDataUtils.isUnstackable(item)) {
            this.removeItemMergeIndex(stackedItem);
            return;
        }

        // Keep the stack in a small spatial index even when it hasn't moved. Looking up the 16x16x16
        // entity-cache section for every new item makes a pile of N items take O(N^2) work.
        boolean moved = stackedItem.hasMoved();
        this.updateItemMergeIndex(stackedItem);
        if (!moved || stackedItem.getStackSize() >= stackSettings.getMaxStackSize())
            return;

        double mergeRadius = SettingKey.ITEM_MERGE_RADIUS.get();
        if (mergeRadius < 0 || !Double.isFinite(mergeRadius))
            return;

        Set<StackedItem> targetItems = this.getNearbyStackedItems(stackedItem, mergeRadius);
        if (targetItems.isEmpty())
            return;

        int totalSize = stackedItem.getStackSize();
        Set<StackedItem> removable = new HashSet<>();
        for (StackedItem target : targetItems) {
            if (totalSize + target.getStackSize() <= stackSettings.getMaxStackSize()) {
                totalSize += target.getStackSize();
                removable.add(target);
            }
        }

        StackedItem headStack = stackedItem;
        for (StackedItem other : removable) {
            StackedItem increased = headStack.compareTo(other) > 0 ? headStack : other;
            StackedItem removed = increased == headStack ? other : headStack;

            headStack = increased;

            ItemStackEvent itemStackEvent = new ItemStackEvent(removed, increased);
            Bukkit.getPluginManager().callEvent(itemStackEvent);
            if (itemStackEvent.isCancelled())
                continue;

            increased.increaseStackSize(removed.getStackSize(), false);
            removed.increaseStackSize(-removed.getStackSize(), false);
            if (SettingKey.ITEM_RESET_DESPAWN_TIMER_ON_MERGE.get())
                increased.getItem().setTicksLived(1); // Reset the 5 minute pickup timer

            increased.getItem().setPickupDelay(Math.max(increased.getItem().getPickupDelay(), removed.getItem().getPickupDelay()));
            removed.getItem().setPickupDelay(100); // Don't allow the item we just merged to get picked up or stacked

            if (FoliaCompat.isFolia()) {
                Item removedItem = removed.getItem();
                if (removedItem != null)
                    ThreadUtils.runOnPrimary(removedItem, removedItem::remove);
            } else {
                ThreadUtils.runOnPrimary(() -> removed.getItem().remove());
            }
            this.removeItemStack(removed);
        }

        this.updateItemMergeIndex(headStack);
        headStack.updateDisplayLater();
    }

    private Set<StackedItem> getNearbyStackedItems(StackedItem stackedItem, double radius) {
        Set<StackedItem> nearbyItems = new HashSet<>();
        Item item = stackedItem.getItem();
        if (item == null)
            return nearbyItems;

        Location location = item.getLocation();
        ItemMergeIndexEntry currentEntry = this.indexedItemStacks.get(stackedItem);
        if (currentEntry == null)
            return nearbyItems;

        ItemMergeKey key = currentEntry.key();
        ItemStack itemStack = key.itemStack();
        Map<ItemMergeBucket, Set<StackedItem>> buckets = this.itemMergeIndex.get(key);
        if (buckets == null)
            return nearbyItems;

        int minX = (int) Math.floor((location.getX() - radius) / ITEM_MERGE_INDEX_BUCKET_SIZE);
        int maxX = (int) Math.floor((location.getX() + radius) / ITEM_MERGE_INDEX_BUCKET_SIZE);
        int minY = (int) Math.floor((location.getY() - radius) / ITEM_MERGE_INDEX_BUCKET_SIZE);
        int maxY = (int) Math.floor((location.getY() + radius) / ITEM_MERGE_INDEX_BUCKET_SIZE);
        int minZ = (int) Math.floor((location.getZ() - radius) / ITEM_MERGE_INDEX_BUCKET_SIZE);
        int maxZ = (int) Math.floor((location.getZ() + radius) / ITEM_MERGE_INDEX_BUCKET_SIZE);
        double x = location.getX();
        double y = location.getY();
        double z = location.getZ();
        UUID owner = key.owner();

        for (int bucketX = minX; bucketX <= maxX; bucketX++) {
            for (int bucketY = minY; bucketY <= maxY; bucketY++) {
                for (int bucketZ = minZ; bucketZ <= maxZ; bucketZ++) {
                    Set<StackedItem> candidates = buckets.get(new ItemMergeBucket(bucketX, bucketY, bucketZ));
                    if (candidates == null)
                        continue;

                    for (StackedItem candidate : candidates) {
                        if (candidate == stackedItem)
                            continue;

                        Item otherItem = candidate.getItem();
                        if (otherItem == null || !FoliaCompat.canUseEntity(otherItem))
                            continue; // Another region owns it; it will be considered by its own region.

                        if (this.stackedItems.get(otherItem.getUniqueId()) != candidate) {
                            this.removeItemMergeIndex(candidate);
                            continue;
                        }

                        ItemStackSettings otherSettings = candidate.getStackSettings();
                        if (otherSettings == null || candidate.getStackSize() >= otherSettings.getMaxStackSize()
                                || otherItem.getPickupDelay() > 40 || PersistentDataUtils.isUnstackable(otherItem)
                                || this.isRemoved(otherItem)) {
                            this.removeItemMergeIndex(candidate);
                            continue;
                        }

                        if (!Objects.equals(owner, otherItem.getOwner()) || !itemStack.isSimilar(otherItem.getItemStack())) {
                            this.updateItemMergeIndex(candidate);
                            continue;
                        }

                        Location otherLocation = otherItem.getLocation();
                        if (Math.abs(otherLocation.getX() - x) <= radius
                                && Math.abs(otherLocation.getY() - y) <= radius
                                && Math.abs(otherLocation.getZ() - z) <= radius)
                            nearbyItems.add(candidate);
                    }
                }
            }
        }

        return nearbyItems;
    }

    private void updateItemMergeIndex(StackedItem stackedItem) {
        synchronized (stackedItem) {
            Item item = stackedItem.getItem();
            if (item == null || !FoliaCompat.canUseEntity(item))
                return;

            if (this.stackedItems.get(item.getUniqueId()) != stackedItem) {
                this.removeItemMergeIndex(stackedItem);
                return;
            }

            if (!item.getWorld().getUID().equals(this.targetWorld.getUID())) {
                this.removeItemMergeIndex(stackedItem);
                return;
            }

            ItemStackSettings stackSettings = stackedItem.getStackSettings();
            if (stackSettings == null || !stackSettings.isStackingEnabled() || this.isRemoved(item)
                    || item.getPickupDelay() > 40 || PersistentDataUtils.isUnstackable(item)
                    || stackedItem.getStackSize() >= stackSettings.getMaxStackSize()) {
                this.removeItemMergeIndex(stackedItem);
                return;
            }

            Location location = item.getLocation();
            ItemMergeBucket bucket = new ItemMergeBucket(
                    (int) Math.floor(location.getX() / ITEM_MERGE_INDEX_BUCKET_SIZE),
                    (int) Math.floor(location.getY() / ITEM_MERGE_INDEX_BUCKET_SIZE),
                    (int) Math.floor(location.getZ() / ITEM_MERGE_INDEX_BUCKET_SIZE));
            UUID owner = item.getOwner();
            ItemStack currentItemStack = item.getItemStack();
            ItemMergeIndexEntry previous = this.indexedItemStacks.get(stackedItem);
            if (previous != null
                    && previous.key().worldId().equals(this.targetWorld.getUID())
                    && bucket.equals(previous.bucket())
                    && Objects.equals(owner, previous.key().owner())
                    && currentItemStack.isSimilar(previous.key().itemStack()))
                return;

            ItemStack itemStack = currentItemStack.clone();
            itemStack.setAmount(1);
            ItemMergeKey key = new ItemMergeKey(this.targetWorld.getUID(), owner, itemStack);
            ItemMergeIndexEntry newEntry = new ItemMergeIndexEntry(key, bucket);

            previous = this.indexedItemStacks.put(stackedItem, newEntry);
            if (newEntry.equals(previous))
                return;

            if (previous != null)
                this.removeItemMergeIndexEntry(stackedItem, previous);

            this.itemMergeIndex.compute(key, (ignored, buckets) -> {
                if (buckets == null)
                    buckets = new ConcurrentHashMap<>();
                buckets.computeIfAbsent(bucket, ignoredBucket -> ConcurrentHashMap.newKeySet()).add(stackedItem);
                return buckets;
            });
        }
    }

    private void clearPendingItemTasks(StackedItem stackedItem) {
        this.foliaItemStackTasksPending.remove(stackedItem);
        this.foliaItemNametagTasksPending.remove(stackedItem);
    }

    private void removeItemMergeIndex(StackedItem stackedItem) {
        synchronized (stackedItem) {
            ItemMergeIndexEntry entry = this.indexedItemStacks.remove(stackedItem);
            if (entry != null)
                this.removeItemMergeIndexEntry(stackedItem, entry);
        }
    }

    private void removeItemMergeIndexEntry(StackedItem stackedItem, ItemMergeIndexEntry entry) {
        this.itemMergeIndex.computeIfPresent(entry.key(), (ignored, buckets) -> {
            buckets.computeIfPresent(entry.bucket(), (ignoredBucket, stacks) -> {
                stacks.remove(stackedItem);
                return stacks.isEmpty() ? null : stacks;
            });
            return buckets.isEmpty() ? null : buckets;
        });
    }

    public void transferExistingEntityStack(UUID entityUUID, StackedEntity stackedEntity, StackingThread toThread) {
        this.stackedEntities.remove(entityUUID);
        toThread.loadExistingEntityStack(entityUUID, stackedEntity);
    }

    public void transferExistingItemStack(UUID entityUUID, StackedItem stackedItem, StackingThread toThread) {
        this.stackedItems.remove(entityUUID, stackedItem);
        this.removeItemMergeIndex(stackedItem);
        this.clearPendingItemTasks(stackedItem);
        toThread.loadExistingItemStack(entityUUID, stackedItem);
    }

    private void loadExistingEntityStack(UUID entityUUID, StackedEntity stackedEntity) {
        stackedEntity.updateEntity();
        this.stackedEntities.put(entityUUID, stackedEntity);
    }

    private void loadExistingItemStack(UUID entityUUID, StackedItem stackedItem) {
        stackedItem.updateItem();
        this.stackedItems.put(entityUUID, stackedItem);
        this.updateItemMergeIndex(stackedItem);
    }

    private boolean isRemoved(Entity entity) {
        return entity == null || (!entity.hasMetadata(NEW_METADATA) && !entity.isValid()) || REMOVED_ENTITIES.getIfPresent(entity.getUniqueId()) != null;
    }

    private void setRemoved(Entity entity) {
        REMOVED_ENTITIES.put(entity.getUniqueId(), true);
    }

    /**
     * @return the world that this StackingThread is acting on
     */
    public World getTargetWorld() {
        return this.targetWorld;
    }

}
