package dev.rosewood.rosestacker.utils;

import dev.rosewood.rosegarden.RosePlugin;
import dev.rosewood.rosestacker.RoseStacker;
import dev.rosewood.rosestacker.config.SettingKey;
import dev.rosewood.rosestacker.manager.StackSettingManager;
import dev.rosewood.rosestacker.nms.NMSAdapter;
import dev.rosewood.rosestacker.nms.NMSHandler;
import dev.rosewood.rosestacker.nms.spawner.StackedSpawnerTile;
import dev.rosewood.rosestacker.stack.settings.EntityStackSettings;
import java.util.ConcurrentModificationException;
import org.bukkit.NamespacedKey;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Hoglin;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.PiglinAbstract;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

public final class PersistentDataUtils {

    private static final String UNSTACKABLE_METADATA_NAME = "unstackable";
    private static final String NO_AI_METADATA_NAME = "no_ai";
    private static final String SPAWNED_FROM_SPAWNER_METADATA_NAME = "spawner_spawned";
    private static final String SPAWNED_FROM_TRIAL_SPAWNER_METADATA_NAME = "trial_spawner_spawned";
    private static final String TOTAL_SPAWNS_METADATA_NAME = "total_spawns";
    private static final String STACK_SIZE_METADATA_NAME = "stack_size";

    private static final NamespacedKey UNSTACKABLE_KEY = new NamespacedKey("rosestacker", UNSTACKABLE_METADATA_NAME);
    private static final NamespacedKey NO_AI_KEY = new NamespacedKey("rosestacker", NO_AI_METADATA_NAME);
    private static final NamespacedKey SPAWNED_FROM_SPAWNER_KEY = new NamespacedKey("rosestacker", SPAWNED_FROM_SPAWNER_METADATA_NAME);
    private static final NamespacedKey SPAWNED_FROM_TRIAL_SPAWNER_KEY = new NamespacedKey("rosestacker", SPAWNED_FROM_TRIAL_SPAWNER_METADATA_NAME);
    private static final NamespacedKey TOTAL_SPAWNS_KEY = new NamespacedKey("rosestacker", TOTAL_SPAWNS_METADATA_NAME);
    private static final NamespacedKey STACK_SIZE_KEY = new NamespacedKey("rosestacker", STACK_SIZE_METADATA_NAME);

    private static boolean mobAiDisabledLogged;

    public static void setUnstackable(Entity entity, boolean unstackable) {
        if (unstackable) {
            entity.getPersistentDataContainer().set(UNSTACKABLE_KEY, PersistentDataType.INTEGER, 1);
        } else {
            entity.getPersistentDataContainer().remove(UNSTACKABLE_KEY);
        }
    }

    public static boolean isUnstackable(Entity entity) {
        return entity.getPersistentDataContainer().has(UNSTACKABLE_KEY, PersistentDataType.INTEGER);
    }

    public static void removeEntityAi(LivingEntity entity) {
        PersistentDataContainer dataContainer = entity.getPersistentDataContainer();
        if (!dataContainer.has(NO_AI_KEY, PersistentDataType.INTEGER))
            dataContainer.set(NO_AI_KEY, PersistentDataType.INTEGER, 1);

        logAiDisabledSource(entity);

        applyDisabledAi(entity);
    }

    private static void logAiDisabledSource(LivingEntity entity) {
        if (mobAiDisabledLogged)
            return;

        mobAiDisabledLogged = true;
        RosePlugin rosePlugin = RoseStacker.getInstance();
        EntityStackSettings entityStackSettings = rosePlugin.getManager(StackSettingManager.class).getEntityStackSettings(entity.getType());
        String source;
        if (entityStackSettings != null && entityStackSettings.isMobAIDisabled()) {
            source = "the 'disable-all-mob-ai' entity setting for " + entity.getType();
        } else if (SettingKey.SPAWNER_DISABLE_MOB_AI.get()) {
            source = "global-spawner-settings.disable-mob-ai in config.yml";
        } else {
            source = "a per-spawner 'disable-mob-ai' setting";
        }

        rosePlugin.getLogger().info("Mob AI is being disabled because of " + source
                + ". Mobs with disabled AI will not move, cannot be knocked back and are silent. "
                + "Set it to false and restart if they should keep their AI.");
    }

    public static void reenableEntityAi(LivingEntity entity) {
        entity.getPersistentDataContainer().remove(NO_AI_KEY);

        applyDisabledAi(entity, false);
    }

    public static void applyDisabledAi(LivingEntity entity) {
        applyDisabledAi(entity, true);
    }

    public static void applyDisabledAi(LivingEntity entity, boolean disable) {
        if (isAiDisabled(entity) || !disable) {
            if (disable)
                logAiDisabledSource(entity);

            if (SettingKey.SPAWNER_DISABLE_MOB_AI_OPTIONS_REMOVE_GOALS.get() && disable) {
                NMSHandler nmsHandler = NMSAdapter.getHandler();
                nmsHandler.removeEntityGoals(entity);
            }

            if (SettingKey.SPAWNER_DISABLE_MOB_AI_OPTIONS_DISABLE_ITEM_PICKUP.get())
                entity.setCanPickupItems(!disable);

            if (SettingKey.SPAWNER_DISABLE_MOB_AI_OPTIONS_SET_UNAWARE.get() && entity instanceof Mob mob)
                mob.setAware(!disable);

            if (SettingKey.SPAWNER_DISABLE_MOB_AI_OPTIONS_SILENCE.get())
                entity.setSilent(disable);

            AttributeInstance knockbackAttribute = entity.getAttribute(VersionUtils.KNOCKBACK_RESISTANCE);
            if (knockbackAttribute != null) {
                if (SettingKey.SPAWNER_DISABLE_MOB_AI_OPTIONS_NO_KNOCKBACK.get()) {

                    knockbackAttribute.setBaseValue(disable ? Double.MAX_VALUE : knockbackAttribute.getDefaultValue());
                } else if (knockbackAttribute.getBaseValue() == Double.MAX_VALUE) {

                    knockbackAttribute.setBaseValue(knockbackAttribute.getDefaultValue());
                }
            }

            if (SettingKey.SPAWNER_DISABLE_MOB_AI_OPTIONS_DISABLE_ZOMBIFICATION.get()) {
                if (entity instanceof PiglinAbstract piglin) {
                    piglin.setImmuneToZombification(disable);
                } else if (entity instanceof Hoglin hoglin) {
                    hoglin.setImmuneToZombification(disable);
                }
            }

            if (SettingKey.SPAWNER_DISABLE_MOB_AI_OPTIONS_DISABLE_COLLISION.get())
                entity.setCollidable(!disable);
        }
    }

    public static boolean isAiDisabled(LivingEntity entity) {
        EntityStackSettings entityStackSettings = RoseStacker.getInstance().getManager(StackSettingManager.class).getEntityStackSettings(entity.getType());
        if (entityStackSettings != null && entityStackSettings.isMobAIDisabled())
            return true;

        return entity.getPersistentDataContainer().has(NO_AI_KEY, PersistentDataType.INTEGER);
    }

    public static void tagSpawnedFromSpawner(Entity entity) {
        entity.getPersistentDataContainer().set(SPAWNED_FROM_SPAWNER_KEY, PersistentDataType.INTEGER, 1);
    }

    public static boolean isTaggedSpawnedFromSpawner(Entity entity) {
        return entity.getPersistentDataContainer().has(SPAWNED_FROM_SPAWNER_KEY, PersistentDataType.INTEGER);
    }

    public static void setStackedSpawnerSize(StackedSpawnerTile spawner, int size) {
        if (spawner == null)
            return;

        PersistentDataContainer dataContainer = spawner.getPersistentDataContainer();
        if (dataContainer == null)
            return;

        if (size > 0) {
            dataContainer.set(STACK_SIZE_KEY, PersistentDataType.INTEGER, size);
        } else {
            dataContainer.remove(STACK_SIZE_KEY);
        }
    }

    public static int getStackedSpawnerSize(StackedSpawnerTile spawner) {
        if (spawner == null)
            return 0;

        try {
            PersistentDataContainer dataContainer = spawner.getPersistentDataContainer();
            if (dataContainer == null)
                return 0;

            Integer size = dataContainer.get(STACK_SIZE_KEY, PersistentDataType.INTEGER);
            return size != null ? Math.max(size, 0) : 0;
        } catch (Exception e) {
            return 0;
        }
    }

    public static boolean isSpawnedFromSpawner(Entity entity) {
        return entity.getPersistentDataContainer().has(SPAWNED_FROM_SPAWNER_KEY, PersistentDataType.INTEGER)
                || EntityUtils.hasSpawnerSpawnReason(entity);
    }

    public static void tagSpawnedFromTrialSpawner(Entity entity) {
        entity.getPersistentDataContainer().set(SPAWNED_FROM_TRIAL_SPAWNER_KEY, PersistentDataType.INTEGER, 1);
    }

    public static boolean isSpawnedFromTrialSpawner(Entity entity) {
        return entity.getPersistentDataContainer().has(SPAWNED_FROM_TRIAL_SPAWNER_KEY, PersistentDataType.INTEGER)
                || EntityUtils.hasTrialSpawnerSpawnReason(entity);
    }

    public static void increaseSpawnCount(StackedSpawnerTile spawner, long amount) {
        PersistentDataContainer dataContainer = spawner.getPersistentDataContainer();
        if (dataContainer != null) {
            if (!dataContainer.has(TOTAL_SPAWNS_KEY, PersistentDataType.LONG)) {
                dataContainer.set(TOTAL_SPAWNS_KEY, PersistentDataType.LONG, amount);
            } else {
                dataContainer.set(TOTAL_SPAWNS_KEY, PersistentDataType.LONG, getTotalSpawnCount(spawner) + amount);
            }
        }
    }

    public static long getTotalSpawnCount(StackedSpawnerTile spawner) {
        try {
            PersistentDataContainer persistentDataContainer = spawner.getPersistentDataContainer();
            if (persistentDataContainer == null)
                return 0;

            Long amount = persistentDataContainer.get(TOTAL_SPAWNS_KEY, PersistentDataType.LONG);
            return amount != null ? amount : 0;
        } catch (ConcurrentModificationException e) {
            return 0;
        }
    }

}
