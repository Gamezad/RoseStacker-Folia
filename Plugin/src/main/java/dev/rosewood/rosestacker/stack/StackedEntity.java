package dev.rosewood.rosestacker.stack;

import com.google.common.collect.ListMultimap;
import com.google.common.collect.Multimap;
import com.google.common.collect.MultimapBuilder;
import dev.rosewood.rosegarden.utils.EntitySpawnUtil;
import dev.rosewood.rosegarden.utils.NMSUtil;
import dev.rosewood.rosegarden.utils.StringPlaceholders;
import dev.rosewood.rosestacker.RoseStacker;
import dev.rosewood.rosestacker.api.RoseStackerAPI;
import dev.rosewood.rosestacker.config.SettingKey;
import dev.rosewood.rosestacker.event.EntityStackMultipleDeathEvent;
import dev.rosewood.rosestacker.event.EntityStackMultipleDeathEvent.EntityDrops;
import dev.rosewood.rosestacker.hook.NPCsHook;
import dev.rosewood.rosestacker.hook.SpawnerFlagPersistenceHook;
import dev.rosewood.rosestacker.hook.WorldGuardHook;
import dev.rosewood.rosestacker.manager.EntityCacheManager;
import dev.rosewood.rosestacker.manager.LocaleManager;
import dev.rosewood.rosestacker.manager.StackManager;
import dev.rosewood.rosestacker.manager.StackSettingManager;
import dev.rosewood.rosestacker.nms.NMSAdapter;
import dev.rosewood.rosestacker.nms.NMSHandler;
import dev.rosewood.rosestacker.nms.storage.EntityDataEntry;
import dev.rosewood.rosestacker.nms.storage.StackedEntityDataStorage;
import dev.rosewood.rosestacker.stack.settings.EntityStackSettings;
import dev.rosewood.rosestacker.stack.settings.MultikillBound;
import dev.rosewood.rosestacker.utils.DataUtils;
import dev.rosewood.rosestacker.utils.EntityUtils;
import dev.rosewood.rosestacker.utils.FoliaCompat;
import dev.rosewood.rosestacker.utils.ItemUtils;
import dev.rosewood.rosestacker.utils.PersistentDataUtils;
import dev.rosewood.rosestacker.utils.StackerUtils;
import dev.rosewood.rosestacker.utils.ThreadUtils;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Iterator;
import java.util.List;
import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Statistic;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Ageable;
import org.bukkit.entity.Animals;
import org.bukkit.entity.EnderDragon;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.ExperienceOrb;
import org.bukkit.entity.Frog;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.MagmaCube;
import org.bukkit.entity.Player;
import org.bukkit.entity.Slime;
import org.bukkit.entity.SulfurCube;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.Vector;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public class StackedEntity extends Stack<EntityStackSettings> implements Comparable<StackedEntity> {

    private static boolean killerPropagationErrorLogged;
    private static volatile CachedMultikillEnchantment multikillEnchantment;

    private volatile LivingEntity entity;
    private StackedEntityDataStorage stackedEntityDataStorage;
    private int npcCheckCounter;
    private boolean npc;

    private String displayName;
    private boolean displayNameVisible;
    private volatile double x, y, z;

    private EntityStackSettings stackSettings;

    public StackedEntity(LivingEntity entity, StackedEntityDataStorage stackedEntityDataStorage, boolean updateDisplay) {
        this.entity = entity;
        this.stackedEntityDataStorage = stackedEntityDataStorage;
        this.npcCheckCounter = NPCsHook.anyEnabled() ? 5 : 0;

        this.displayName = null;
        this.displayNameVisible = false;

        if (this.entity != null) {
            this.stackSettings = RoseStacker.getInstance().getManager(StackSettingManager.class).getEntityStackSettings(this.entity);
            if (updateDisplay)
                this.updateDisplay();
        }
    }

    public StackedEntity(LivingEntity entity, StackedEntityDataStorage stackedEntityDataStorage) {
        this(entity, stackedEntityDataStorage, true);
    }

    public StackedEntity(LivingEntity entity) {
        this(entity, NMSAdapter.getHandler().createEntityDataStorage(entity, RoseStacker.getInstance().getManager(StackManager.class).getEntityDataStorageType(entity.getType())), true);
    }

    public boolean checkNPC() {
        if (!this.npc && this.npcCheckCounter > 0) {
            if (NPCsHook.isNPC(this.entity))
                this.npc = true;
            this.npcCheckCounter--;
        }
        return this.npc;
    }

    public LivingEntity getEntity() {
        return this.entity;
    }

    public void updateEntity() {
        LivingEntity entity = (LivingEntity) Bukkit.getEntity(this.entity.getUniqueId());
        if (entity == null || entity == this.entity)
            return;

        if (!FoliaCompat.canUseEntity(entity)) {

            ThreadUtils.runSync(entity, this::updateEntity);
            return;
        }

        this.entity = entity;
        this.stackedEntityDataStorage.updateEntity(entity);
        this.resetHasMoved();
        this.updateDisplay();
    }

    public void increaseStackSize(LivingEntity entity) {
        this.increaseStackSize(entity, true);
    }

    public void increaseStackSize(LivingEntity entity, boolean updateDisplay) {
        Runnable task = () -> {
            this.stackedEntityDataStorage.add(entity);
            if (updateDisplay)
                this.updateDisplay();
        };

        if (entity instanceof EnderDragon && (!Bukkit.isPrimaryThread() || !FoliaCompat.canUseEntity(entity))) {
            ThreadUtils.runSync(entity, task);
        } else {
            task.run();
        }
    }

    public void increaseStackSize(int amount, boolean updateDisplay) {
        this.stackedEntityDataStorage.addClones(amount);

        if (updateDisplay)
            this.updateDisplay();
    }

    public void increaseStackSize(StackedEntityDataStorage serializedStackedEntities) {
        this.stackedEntityDataStorage.addAll(serializedStackedEntities);
        this.updateDisplay();
    }

    public StackedEntity decreaseStackSize() {
        if (this.stackedEntityDataStorage.isEmpty())
            return null;

        StackManager stackManager = RoseStacker.getInstance().getManager(StackManager.class);
        EntityCacheManager entityCacheManager = RoseStacker.getInstance().getManager(EntityCacheManager.class);
        LivingEntity oldEntity = this.entity;

        stackManager.setEntityStackingTemporarilyDisabled(true);
        LivingEntity poppedEntity;
        try {
            poppedEntity = this.stackedEntityDataStorage.pop().createEntity(oldEntity.getLocation(), true, oldEntity.getType());
        } finally {
            stackManager.setEntityStackingTemporarilyDisabled(false);
        }
        if (poppedEntity == null)
            return null;
        this.entity = poppedEntity;
        this.stackSettings.applyUnstackProperties(this.entity, oldEntity);
        stackManager.updateStackedEntityKey(oldEntity, this);
        entityCacheManager.preCacheEntity(this.entity);
        this.entity.setVelocity(this.entity.getVelocity().add(Vector.getRandom().subtract(new Vector(0.5, 0.5, 0.5)).multiply(0.01)));

        if (oldEntity instanceof Ageable ageable1 && this.entity instanceof Ageable ageable2 && !ageable1.isAdult() && ageable2.isAdult()) {
            Location centered = ageable1.getLocation();
            centered.setX(centered.getBlockX() + 0.5);
            centered.setZ(centered.getBlockZ() + 0.5);
            ageable2.teleport(centered);
        }

        this.stackedEntityDataStorage.updateEntity(this.entity);
        this.updateDisplay();
        PersistentDataUtils.applyDisabledAi(this.entity);

        DataUtils.clearStackedEntityData(oldEntity);
        return new StackedEntity(oldEntity, NMSAdapter.getHandler().createEntityDataStorage(oldEntity, RoseStacker.getInstance().getManager(StackManager.class).getEntityDataStorageType(oldEntity.getType())));
    }

    @Deprecated(forRemoval = true)
    public StackedEntityDataStorage getStackedEntityNBT() {
        return this.getDataStorage();
    }

    public StackedEntityDataStorage getDataStorage() {
        return this.stackedEntityDataStorage;
    }

    @Deprecated(forRemoval = true)
    public void setStackedEntityNBT(StackedEntityDataStorage stackedEntityDataStorage) {
        this.setDataStorage(stackedEntityDataStorage);
    }

    public void setDataStorage(StackedEntityDataStorage stackedEntityDataStorage) {
        stackedEntityDataStorage.updateEntity(this.entity);
        this.stackedEntityDataStorage = stackedEntityDataStorage;
        this.updateDisplay();
    }

    public void dropStackLoot(Collection<ItemStack> existingLoot, int droppedExp) {
        this.dropPartialStackLoot(this.getStackSize(), existingLoot, droppedExp);
    }

    public void dropPartialStackLoot(int count, Collection<ItemStack> existingLoot, int droppedExp) {
        int originalStackSize = this.getStackSize();
        this.calculateAndDropPartialStackLoot(() -> this.calculateEntityDrops(count - 1, false, droppedExp, null, null, new EntityDrops(new ArrayList<>(existingLoot), droppedExp), originalStackSize, count));
    }

    @Deprecated
    public void dropPartialStackLoot(Collection<LivingEntity> internalEntities) {
        int killedEntities = internalEntities.size();
        int originalStackSize = this.getStackSize() + killedEntities;
        this.calculateAndDropPartialStackLoot(() -> {
            List<EntityDataEntry> entityDataEntries = internalEntities.stream().map(EntityDataEntry::createFromEntity).toList();
            return this.calculateEntityDrops(entityDataEntries, EntityUtils.getApproximateExperience(this.entity), null, null, null, originalStackSize, killedEntities);
        });
    }

    @Deprecated
    public void dropPartialStackLoot(Collection<EntityDataEntry> internalEntityData, Collection<ItemStack> existingLoot, int droppedExp) {
        LivingEntity thisEntity = this.entity;
        int killedEntities = internalEntityData.size() + 1;
        int originalStackSize = this.getStackSize() + internalEntityData.size() + 1;
        this.calculateAndDropPartialStackLoot(() ->
                this.calculateEntityDrops(internalEntityData, droppedExp, null, thisEntity, new EntityDrops(new ArrayList<>(existingLoot), droppedExp), originalStackSize, killedEntities));
    }

    private void calculateAndDropPartialStackLoot(Supplier<EntityDrops> calculator) {

        if (NMSUtil.isFolia() && !FoliaCompat.canUseEntity(this.entity)) {
            ThreadUtils.runSync(this.entity, () -> this.calculateAndDropPartialStackLoot(calculator));
            return;
        }

        Player killer = this.entity.getKiller();
        boolean async = SettingKey.ENTITY_DEATH_EVENT_RUN_ASYNC.get();
        Runnable mainTask = () -> {
            EntityDrops drops = calculator.get();

            Runnable finishTask = () -> {
                Location location = this.entity.getLocation();
                RoseStacker.getInstance().getManager(StackManager.class).preStackItems(drops.getDrops(), location, false);
                int finalDroppedExp = drops.getExperience();
                if (SettingKey.ENTITY_DROP_ACCURATE_EXP.get() && finalDroppedExp > 0 && WorldGuardHook.testCanDropExperience(killer, location))
                    StackerUtils.dropExperience(location, finalDroppedExp, finalDroppedExp, finalDroppedExp / 2);
            };

            if (!Bukkit.isPrimaryThread()) {
                ThreadUtils.runSync(finishTask);
            } else {
                finishTask.run();
            }
        };

        if (NMSUtil.isFolia()) {

            mainTask.run();
        } else if (async && Bukkit.isPrimaryThread()) {
            ThreadUtils.runAsync(mainTask);
        } else if (!async && !Bukkit.isPrimaryThread()) {
            ThreadUtils.runSync(mainTask);
        } else {
            mainTask.run();
        }
    }

    @ApiStatus.Internal
    public EntityDrops calculateEntityDrops(int count, boolean includeMainEntity, int entityExpValue) {
        return this.calculateEntityDrops(count, includeMainEntity, entityExpValue, null);
    }

    @ApiStatus.Internal
    public EntityDrops calculateEntityDrops(int count, boolean includeMainEntity, int entityExpValue, Integer lootingModifier) {
        return this.calculateEntityDrops(count, includeMainEntity, entityExpValue, lootingModifier, null, null, null, null);
    }

    @ApiStatus.Internal
    public EntityDrops calculateEntityDrops(Collection<EntityDataEntry> internalEntities, int entityExpValue, Integer lootingModifier,
                                            LivingEntity mainEntity, EntityDrops mainEntityDrops,
                                            Integer originalStackSize, Integer entityKillCount) {

        if (mainEntity == null)
            mainEntity = this.entity;

        int count = internalEntities.size();
        Location location = this.entity.getLocation();
        EntityType type = this.entity.getType();
        List<LivingEntity> finalEntities = new ArrayList<>();
        double multiplier = 1;
        int threshold = SettingKey.ENTITY_LOOT_APPROXIMATION_THRESHOLD.get();
        int approximationAmount = SettingKey.ENTITY_LOOT_APPROXIMATION_AMOUNT.get();
        if (SettingKey.ENTITY_LOOT_APPROXIMATION_ENABLED.get() && count > threshold) {
            Iterator<EntityDataEntry> entryIterator = internalEntities.iterator();
            int offset = mainEntityDrops != null ? 1 : 0;
            while (entryIterator.hasNext() && finalEntities.size() < approximationAmount - offset)
                finalEntities.add(entryIterator.next().createEntity(location, false, type));
            multiplier = (internalEntities.size() + offset) / (double) approximationAmount;
        } else {
            finalEntities.addAll(internalEntities.stream().map(x -> x.createEntity(location, false, type)).toList());
        }

        return this.calculateEntityDrops(finalEntities, multiplier, entityExpValue, lootingModifier, mainEntity, mainEntityDrops, originalStackSize, entityKillCount);
    }

    @ApiStatus.Internal
    public EntityDrops calculateEntityDrops(int count, boolean includeMainEntity, int entityExpValue, Integer lootingModifier,
                                            LivingEntity mainEntity, EntityDrops mainEntityDrops,
                                            Integer originalStackSize, Integer entityKillCount) {

        if (mainEntity == null)
            mainEntity = this.entity;

        count = Math.min(count, this.getStackSize() - 1);

        List<LivingEntity> finalEntities = new ArrayList<>();
        if (includeMainEntity && mainEntityDrops == null) {
            finalEntities.add(mainEntity);
            count++;
        }

        double multiplier = 1;
        int threshold = SettingKey.ENTITY_LOOT_APPROXIMATION_THRESHOLD.get();
        int approximationAmount = SettingKey.ENTITY_LOOT_APPROXIMATION_AMOUNT.get();
        if (SettingKey.ENTITY_LOOT_APPROXIMATION_ENABLED.get() && count > threshold) {
            int offset = mainEntityDrops != null ? 1 : 0;
            this.stackedEntityDataStorage.forEachCapped(approximationAmount - offset, finalEntities::add);
            multiplier = (count + offset) / (double) approximationAmount;
        } else {
            this.stackedEntityDataStorage.forEachCapped(count, finalEntities::add);
        }

        return this.calculateEntityDrops(finalEntities, multiplier, entityExpValue, lootingModifier, mainEntity, mainEntityDrops, originalStackSize, entityKillCount);
    }

    private EntityDrops calculateEntityDrops(List<LivingEntity> stackEntities, double multiplier, int entityExpValue, Integer lootingModifier,
                                             LivingEntity mainEntity, EntityDrops mainEntityDrops, Integer originalStackSize, Integer entityKillCount) {
        if (originalStackSize == null)
            originalStackSize = this.getStackSize();

        if (entityKillCount == null)
            entityKillCount = stackEntities.size() + (mainEntityDrops != null ? 1 : 0);

        boolean propagateKiller = SettingKey.ENTITY_LOOT_PROPAGATE_KILLER.get();
        boolean fromSpawner = PersistentDataUtils.isSpawnedFromSpawner(this.entity);
        Location location = mainEntity.getLocation();
        Player killer = propagateKiller ? mainEntity.getKiller() : null;
        Entity froglightKiller = NMSUtil.getVersionNumber() >= 19 && mainEntity.getType() == EntityType.MAGMA_CUBE && mainEntity.getLastDamageCause() instanceof EntityDamageByEntityEvent damageEvent && damageEvent.getDamager().getType() == EntityType.FROG ? damageEvent.getDamager() : null;
        boolean callEvents = !RoseStackerAPI.getInstance().isEntityStackMultipleDeathEventCalled();
        boolean isAnimal = mainEntity instanceof Animals;
        boolean isWither = mainEntity.getType() == EntityType.WITHER;
        boolean killedByWither = mainEntity.getLastDamageCause() instanceof EntityDamageByEntityEvent damageEvent
                && (damageEvent.getDamager().getType() == EntityType.WITHER || damageEvent.getDamager().getType() == EntityType.WITHER_SKULL);
        boolean isSlime = mainEntity.getType() == EntityType.SLIME || mainEntity.getType() == EntityType.MAGMA_CUBE;
        boolean isAccurateSlime = isSlime && this.stackSettings.getSettingValue(EntityStackSettings.SLIME_ACCURATE_DROPS_WITH_KILL_ENTIRE_STACK_ON_DEATH).getBoolean();

        ListMultimap<LivingEntity, EntityDrops> entityDrops = MultimapBuilder.linkedHashKeys().arrayListValues().build();
        if (mainEntityDrops != null)
            entityDrops.put(mainEntity, mainEntityDrops);

        NMSHandler nmsHandler = NMSAdapter.getHandler();
        for (LivingEntity entity : stackEntities) {

            try {

                entity.setFireTicks(mainEntity.getFireTicks());
                if (fromSpawner)
                    SpawnerFlagPersistenceHook.flagSpawnerSpawned(entity);
                nmsHandler.setLastHurtBy(entity, killer);
                entity.setLastDamageCause(propagateKiller ? mainEntity.getLastDamageCause() : null);
            } catch (Exception | LinkageError e) {
                if (!killerPropagationErrorLogged) {
                    killerPropagationErrorLogged = true;
                    RoseStacker.getInstance().getLogger().warning("Failed to copy killer/last damage cause onto simulated stack entities, loot will still be dropped: " + e);
                }
            }

            int iterations = 1;
            if (isSlime) {
                int size = switch (entity.getType()) {
                    case SLIME -> ((Slime) entity).getSize();
                    case MAGMA_CUBE -> ((MagmaCube) entity).getSize();
                    default -> throw new IllegalStateException("Invalid slime type");
                };
                if (isAccurateSlime) {
                    int totalSlimes = 1;
                    while (size > 1) {
                        size /= 2;
                        int currentSlimes = totalSlimes;
                        totalSlimes = StackerUtils.randomInRange(currentSlimes * 2, currentSlimes * 4);
                    }
                    iterations = totalSlimes;
                }
                switch (entity.getType()) {
                    case SLIME -> ((Slime) entity).setSize(1);
                    case MAGMA_CUBE -> ((MagmaCube) entity).setSize(2);
                }
            }

            boolean isBaby = isAnimal && !((Animals) entity).isAdult();
            int desiredExp = isBaby ? 0 : entityExpValue;
            for (int i = 0; i < iterations; i++) {
                List<ItemStack> entityItems;
                if (isBaby) {
                    entityItems = new ArrayList<>();
                } else {
                    if (lootingModifier != null) {
                        entityItems = new ArrayList<>(EntityUtils.getEntityLoot(entity, killer, location, lootingModifier));
                    } else {
                        entityItems = new ArrayList<>(EntityUtils.getEntityLoot(entity, killer, location));
                    }
                }

                if (isWither)
                    entityItems.add(new ItemStack(Material.NETHER_STAR));
                if (killedByWither)
                    entityItems.add(new ItemStack(Material.WITHER_ROSE));
                if (froglightKiller != null) {
                    Frog frog = (Frog) froglightKiller;
                    Material froglightType = switch (frog.getVariant().getKey().getKey()) {
                        case "cold" -> Material.VERDANT_FROGLIGHT;
                        case "temperate" -> Material.OCHRE_FROGLIGHT;
                        case "warm" -> Material.PEARLESCENT_FROGLIGHT;
                        default -> {
                            RoseStacker.getInstance().getLogger().warning("Unhandled frog type: " + frog.getVariant().getKey());
                            yield null;
                        }
                    };
                    if (froglightType != null)
                        entityItems.add(new ItemStack(froglightType));
                }

                int entityExperience;
                if (callEvents) {
                    EntityDeathEvent deathEvent = nmsHandler.createAsyncEntityDeathEvent(entity, entityItems, desiredExp);
                    Bukkit.getPluginManager().callEvent(deathEvent);
                    entityExperience = deathEvent.getDroppedExp();
                } else {
                    entityExperience = desiredExp;
                }

                entityDrops.put(entity, new EntityDrops(entityItems, entityExperience));
            }

            if (isSlime && entity.getType() == EntityType.MAGMA_CUBE)
                ((MagmaCube) entity).setSize(1);

            if (fromSpawner)
                SpawnerFlagPersistenceHook.unflagSpawnerSpawned(entity);
        }

        if (!callEvents) {
            EntityStackMultipleDeathEvent event = new EntityStackMultipleDeathEvent(this, entityDrops, originalStackSize, entityKillCount, multiplier, mainEntity, killer, this::calculateFinalEntityDrops);
            Bukkit.getPluginManager().callEvent(event);
        }

        return this.calculateFinalEntityDrops(entityDrops, multiplier);
    }

    private EntityDrops calculateFinalEntityDrops(Multimap<LivingEntity, EntityDrops> entityDrops, double multiplier) {
        List<ItemStack> finalItems = new ArrayList<>();
        int finalExp = 0;
        for (EntityDrops drops : entityDrops.values()) {
            finalItems.addAll(drops.getDrops());
            finalExp += drops.getExperience();
        }

        if (multiplier > 1) {
            finalItems = ItemUtils.getMultipliedItemStacks(finalItems, multiplier, true);
            finalExp = (int) Math.min(Math.round(finalExp * multiplier), Integer.MAX_VALUE);
        }

        return new EntityDrops(finalItems, finalExp);
    }

    public boolean shouldStayStacked() {
        if (this.entity == null || this.stackSettings == null || this.stackedEntityDataStorage.isEmpty())
            return true;

        if (this.entity instanceof EnderDragon)
            return true;

        NMSHandler nmsHandler = NMSAdapter.getHandler();
        LivingEntity entity = this.stackedEntityDataStorage.peek().createEntity(this.entity.getLocation(), false, this.entity.getType());
        StackedEntity stackedEntity = new StackedEntity(entity, nmsHandler.createEntityDataStorage(entity, RoseStacker.getInstance().getManager(StackManager.class).getEntityDataStorageType(entity.getType())), false);
        return this.stackSettings.testCanStackWith(this, stackedEntity, true);
    }

    @Override
    public int getStackSize() {
        return this.stackedEntityDataStorage.size() + 1;
    }

    @Override
    public Location getLocation() {
        return this.entity.getLocation();
    }

    public String getDisplayName() {
        if (this.displayName != null)
            return this.displayName;

        if (!SettingKey.ENTITY_DISPLAY_TAGS.get() || this.stackSettings == null || this.entity == null) {
            this.displayNameVisible = false;
            return this.displayName = this.entity == null ? null : this.entity.getCustomName();
        }

        if (this.entity.isDead()) {
            this.displayNameVisible = false;
            return null;
        }

        String customName = this.entity.getCustomName();
        if (this.getStackSize() > 1 || SettingKey.ENTITY_DISPLAY_TAGS_SINGLE.get()) {
            String displayString;
            StringPlaceholders.Builder placeholders = StringPlaceholders.builder("amount", StackerUtils.formatNumber(this.getStackSize()));
            NPCsHook.addCustomPlaceholders(this.entity, placeholders);

            if (customName != null && SettingKey.ENTITY_DISPLAY_TAGS_CUSTOM_NAME.get()) {
                placeholders.add("name", customName);
                displayString = RoseStacker.getInstance().getManager(LocaleManager.class).getLocaleMessage("entity-stack-display-custom-name", placeholders.build());
            } else {
                placeholders.add("name", this.stackSettings.getDisplayName());
                displayString = RoseStacker.getInstance().getManager(LocaleManager.class).getLocaleMessage("entity-stack-display", placeholders.build());
            }

            this.displayNameVisible = !SettingKey.ENTITY_DISPLAY_TAGS_HOVER.get();
            return this.displayName = displayString;
        } else if (this.getStackSize() == 1 && customName != null) {
            this.displayNameVisible = this.entity.isCustomNameVisible();
            return this.displayName = customName;
        }

        this.displayNameVisible = false;
        return null;
    }

    public boolean isDisplayNameVisible() {
        return this.displayNameVisible;
    }

    @Override
    public void updateDisplay() {
        if (this.entity == null)
            return;

        if (!FoliaCompat.canUseEntity(this.entity)) {

            ThreadUtils.runSync(this.entity, this::updateDisplay);
            return;
        }

        this.displayName = null;
        String displayName = this.getDisplayName();
        NMSHandler nmsHandler = NMSAdapter.getHandler();
        for (Player player : this.getPlayersInVisibleRange())
            nmsHandler.updateEntityNameTagForPlayer(player, this.entity, displayName, this.displayNameVisible);
    }

    @Override
    public EntityStackSettings getStackSettings() {
        return this.stackSettings;
    }

    @Override
    public int compareTo(StackedEntity stack2) {
        Entity entity1 = this.getEntity();
        Entity entity2 = stack2.getEntity();

        if (this == stack2)
            return 0;

        if (SettingKey.ENTITY_STACK_FLYING_DOWNWARDS.get() && this.stackSettings.getEntityTypeData().flyingMob())
            return entity1.getY() < entity2.getY() ? 3 : -3;

        if (this.getStackSize() == stack2.getStackSize())
            return entity1.getTicksLived() > entity2.getTicksLived() ? 2 : -2;

        return this.getStackSize() > stack2.getStackSize() ? 1 : -1;
    }

    public boolean isEntireStackKilledOnDeath(@Nullable Player overrideKiller) {
        EntityDamageEvent lastDamageCause = this.entity.getLastDamageCause();
        if (overrideKiller == null)
            overrideKiller = this.entity.getKiller();

        return this.stackSettings.shouldKillEntireStackOnDeath()
                || (SettingKey.SPAWNER_DISABLE_MOB_AI_OPTIONS_KILL_ENTIRE_STACK_ON_DEATH.get() && PersistentDataUtils.isAiDisabled(this.entity))
                || (lastDamageCause != null && SettingKey.ENTITY_KILL_ENTIRE_STACK_CONDITIONS.get().stream().anyMatch(x -> x.equalsIgnoreCase(lastDamageCause.getCause().name())))
                || (overrideKiller != null && SettingKey.ENTITY_KILL_ENTIRE_STACK_ON_DEATH_PERMISSION.get() && overrideKiller.hasPermission("rosestacker.killentirestack"));
    }

    public boolean isEntireStackKilledOnDeath() {
        return this.isEntireStackKilledOnDeath(null);
    }

    public void killEntireStack(@Nullable EntityDeathEvent event) {
        int amount = this.getStackSize();
        int experience = event != null ? event.getDroppedExp() : EntityUtils.getApproximateExperience(this.entity);
        if (SettingKey.ENTITY_DROP_ACCURATE_ITEMS.get()) {

            if (this.entity.getType() == EntityType.SLIME) {
                ((Slime) this.entity).setSize(1);
            } else if (this.entity.getType() == EntityType.MAGMA_CUBE) {
                ((MagmaCube) this.entity).setSize(2);
            }

            if (event == null) {
                this.dropStackLoot(new ArrayList<>(), experience);
            } else {
                this.dropStackLoot(new ArrayList<>(event.getDrops()), experience);
                event.getDrops().clear();
            }

            if (this.entity.getType() == EntityType.MAGMA_CUBE)
                ((MagmaCube) this.entity).setSize(1);
            if (this.entity.getType().name().equals("SULFUR_CUBE"))
                ((SulfurCube) this.entity).setSize(1);
        } else if (SettingKey.ENTITY_DROP_ACCURATE_EXP.get()) {
            if (event == null) {
                EntitySpawnUtil.spawn(this.entity.getLocation(), ExperienceOrb.class, x -> x.setExperience(experience));
            } else {
                event.setDroppedExp(experience * amount);
            }
        }

        Player killer = this.entity.getKiller();
        if (killer != null && amount - 1 > 0 && SettingKey.MISC_STACK_STATISTICS.get())
            killer.incrementStatistic(Statistic.KILL_ENTITY, this.entity.getType(), amount - 1);

        RoseStacker.getInstance().getManager(StackManager.class).removeEntityStack(this);

        if (!this.entity.isDead())
            this.entity.remove();
    }

    public void killEntireStack() {
        this.killEntireStack(null);
    }

    public void killPartialStack(@Nullable EntityDeathEvent event, int amount) {
        if (amount == 1) {
            if (this.getStackSize() == 1) {
                RoseStacker.getInstance().getManager(StackManager.class).removeEntityStack(this);
            } else {
                this.decreaseStackSize();
            }
            return;
        }

        List<EntityDataEntry> killedEntities = this.stackedEntityDataStorage.pop(amount - 1);
        if (SettingKey.ENTITY_DROP_ACCURATE_ITEMS.get()) {
            if (event == null) {
                this.dropPartialStackLoot(killedEntities, new ArrayList<>(), EntityUtils.getApproximateExperience(this.entity));
            } else {
                this.dropPartialStackLoot(killedEntities, new ArrayList<>(event.getDrops()), event.getDroppedExp());
                event.getDrops().clear();
                event.setDroppedExp(0);
            }
        } else if (SettingKey.ENTITY_DROP_ACCURATE_EXP.get()) {
            if (event == null) {
                EntitySpawnUtil.spawn(this.entity.getLocation(), ExperienceOrb.class, x -> x.setExperience(EntityUtils.getApproximateExperience(this.entity)));
            } else {
                event.setDroppedExp(event.getDroppedExp() * (killedEntities.size() + 1));
            }
        }

        LivingEntity originalEntity = this.entity;

        this.decreaseStackSize();

        switch (originalEntity.getType()) {
            case SLIME -> ((Slime) originalEntity).setSize(1);
            case MAGMA_CUBE -> ((MagmaCube) originalEntity).setSize(1);
        }

        Player killer = originalEntity.getKiller();
        if (killer != null && amount - 1 > 0 && SettingKey.MISC_STACK_STATISTICS.get())
            killer.incrementStatistic(Statistic.KILL_ENTITY, this.entity.getType(), amount - 1);
    }

    public static int getNextMultikillAmount(LivingEntity entity, int stackSize) {
        int enchantmentMultiplier = 1;
        Player killer = entity.getKiller();
        if (!SettingKey.ENTITY_MULTIKILL_PLAYER_ONLY.get() || killer != null) {
            if (SettingKey.ENTITY_MULTIKILL_ENCHANTMENT_ENABLED.get()) {
                String enchantmentType = SettingKey.ENTITY_MULTIKILL_ENCHANTMENT_TYPE.get();
                CachedMultikillEnchantment cache = multikillEnchantment;
                Enchantment requiredEnchantment;
                if (cache != null && cache.configValue().equals(enchantmentType)) {
                    requiredEnchantment = cache.enchantment();
                } else {
                    requiredEnchantment = Enchantment.getByKey(NamespacedKey.fromString(enchantmentType));
                    if (requiredEnchantment != null)
                        multikillEnchantment = new CachedMultikillEnchantment(enchantmentType, requiredEnchantment);
                }

                if (requiredEnchantment == null) {
                    RoseStacker.getInstance().getLogger().warning("Invalid multikill enchantment type: " + enchantmentType);
                    enchantmentMultiplier = 0;
                } else if (killer != null) {
                    enchantmentMultiplier = killer.getInventory().getItemInMainHand().getEnchantmentLevel(requiredEnchantment);
                } else {
                    enchantmentMultiplier = 0;
                }
            }
        }

        MultikillBound lowerBound = StackManager.getLowerMultikillBound();
        MultikillBound upperBound = StackManager.getUpperMultikillBound();

        int lowerValue = lowerBound.getValue(stackSize);
        int upperValue = upperBound.getValue(stackSize);
        if (upperValue < lowerValue)
            upperValue = lowerValue;

        long seed = entity.getUniqueId().getMostSignificantBits();
        int targetAmount = StackerUtils.seededRandomInRange(seed, lowerValue, upperValue);
        return Math.max(1, targetAmount * enchantmentMultiplier);
    }

    public boolean areMultipleEntitiesDying(@NotNull EntityDeathEvent event) {

        if (SettingKey.ENTITY_TRIGGER_DEATH_EVENT_FOR_ENTIRE_STACK_KILL.get()
                || !SettingKey.ENTITY_DROP_ACCURATE_ITEMS.get()
                || this.getStackSize() == 1)
            return false;

        if (this.isEntireStackKilledOnDeath())
            return true;

        Player killer = event.getEntity().getKiller();
        if (!SettingKey.ENTITY_MULTIKILL_ENABLED.get())
            return false;

        if (SettingKey.ENTITY_MULTIKILL_PLAYER_ONLY.get() && killer == null)
            return false;

        return getNextMultikillAmount(event.getEntity(), this.getStackSize()) > 1;
    }

    public boolean hasMoved() {
        Location location = this.entity.getLocation();
        boolean moved = location.getX() != this.x || location.getY() != this.y || location.getZ() != this.z;
        if (moved) {
            this.x = location.getX();
            this.y = location.getY();
            this.z = location.getZ();
        }
        return moved;
    }

    public void resetHasMoved() {
        this.x = this.y = this.z = 0;
    }

    public double getLastKnownX() {
        return this.x;
    }

    public double getLastKnownY() {
        return this.y;
    }

    public double getLastKnownZ() {
        return this.z;
    }

    private record CachedMultikillEnchantment(String configValue, Enchantment enchantment) { }

}
