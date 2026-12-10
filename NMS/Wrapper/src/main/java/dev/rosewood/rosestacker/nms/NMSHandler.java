package dev.rosewood.rosestacker.nms;

import dev.rosewood.rosestacker.nms.hologram.Hologram;
import dev.rosewood.rosestacker.nms.spawner.StackedSpawnerTile;
import dev.rosewood.rosestacker.nms.storage.EntityDataEntry;
import dev.rosewood.rosestacker.nms.storage.StackedEntityDataStorage;
import dev.rosewood.rosestacker.nms.storage.StackedEntityDataStorageType;
import dev.rosewood.rosestacker.nms.storage.StorageMigrationType;
import java.util.List;
import java.util.Set;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Creeper;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Item;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

@ApiStatus.Internal
public interface NMSHandler {

    List<String> REMOVABLE_NBT_KEYS = List.of(
            "UUID", "Pos", "Rotation", "WorldUUIDMost", "WorldUUIDLeast",
            "Motion", "OnGround", "FallDistance", "Leash", "Spigot.ticksLived",
            "Paper.OriginWorld", "Paper.Origin", "Patrolling", "PatrolTarget",
            "RaidId", "Wave", "AngryAt", "AngerTime", "Pose", "LastPoseTick",

            "uuid", "pos", "rotation", "world_uuid_most", "world_uuid_least",
            "motion", "on_ground", "fall_distance", "leash", "patrolling",
            "patrol_target", "raid_id", "wave", "angry_at", "anger_time", "pose",
            "last_pose_tick",

            "last_hurt_by_player", "last_hurt_by_player_memory_time"
    );

    List<String> UNSAFE_NBT_KEYS = List.of(
            "ArmorItems", "HandItems", "Items", "ChestedHorse", "Saddle",
            "DecorItem", "Inventory", "carriedBlockState", "DeathTime", "Health",
            "Attributes", "ActiveEffects", "ArmorDropChances", "HandDropChances", "Brain",
            "LeftHanded", "Team", "SaddleItem", "CanPickUpLoot", "Equipment", "DropChances",

            "armor_items", "hand_items", "items", "chested_horse", "saddle",
            "decor_item", "inventory", "carried_block_state", "death_time", "health",
            "attributes", "active_effects", "armor_drop_chances", "hand_drop_chances", "brain",
            "left_handed", "team", "saddle_item", "can_pick_up_loot", "equipment", "drop_chances"
    );

    LivingEntity createNewEntityUnspawned(EntityType entityType, Location location, SpawnReason spawnReason);

    void spawnExistingEntity(LivingEntity entity, SpawnReason spawnReason, boolean bypassSpawnEvent);

    default LivingEntity spawnEntityWithReason(EntityType entityType, Location location, SpawnReason spawnReason, boolean bypassSpawnEvent) {
        LivingEntity entity = this.createNewEntityUnspawned(entityType, location, spawnReason);
        this.spawnExistingEntity(entity, spawnReason, bypassSpawnEvent);
        return entity;
    }

    void updateEntityNameTagForPlayer(Player player, Entity entity, String customName, boolean customNameVisible);

    void updateEntityNameTagVisibilityForPlayer(Player player, Entity entity, boolean customNameVisible);

    void unigniteCreeper(Creeper creeper);

    void removeEntityGoals(LivingEntity livingEntity);

    ItemStack setItemStackNBT(ItemStack itemStack, String key, String value);

    ItemStack setItemStackNBT(ItemStack itemStack, String key, int value);

    String getItemStackNBTString(ItemStack itemStack, String key);

    int getItemStackNBTInt(ItemStack itemStack, String key);

    String getItemStackNBTStringFromCompound(ItemStack itemStack, String compoundKey, String valueKey);

    default void setLastHurtBy(LivingEntity livingEntity, Player player) {
        if (player != null)
            livingEntity.setKiller(player);
    }

    boolean hasLineOfSight(LivingEntity entity1, Location location);

    default boolean hasLineOfSight(LivingEntity entity1, Entity entity2) {
        Location location;
        if (entity2 instanceof LivingEntity) {
            location = ((LivingEntity) entity2).getEyeLocation();
        } else {
            location = entity2.getLocation().add(0, entity2.getHeight() * 0.85, 0);
        }
        return this.hasLineOfSight(entity1, location);
    }

    boolean isActiveRaider(LivingEntity entity);

    EntityDataEntry createEntityDataEntry(LivingEntity livingEntity);

    StackedEntityDataStorage createEntityDataStorage(LivingEntity livingEntity, StackedEntityDataStorageType storageType);

    StackedEntityDataStorage deserializeEntityDataStorage(LivingEntity livingEntity, byte[] data, StackedEntityDataStorageType storageType, Set<StorageMigrationType> migrations);

    StackedSpawnerTile injectStackedSpawnerTile(Object stackedSpawner);

    Hologram createHologram(Location location, List<String> text);

    default boolean supportsEmptySpawners() {
        return false;
    }

    default void hijackRandomSource(World world) {

    }

    default void setPaperFromMobSpawner(Entity entity) {

    }

    void setCustomNameUncapped(Entity entity, String customName);

    int getItemDespawnRate(Item item);

    EntityDeathEvent createAsyncEntityDeathEvent(@NotNull LivingEntity what, @NotNull List<ItemStack> drops, int droppedExp);

    default List<Entity> getEntities(World world) {
        return world.getEntities();
    }

    void transferAngerTarget(LivingEntity source, LivingEntity target);

    default boolean isLeashed(LivingEntity entity) {
        return entity.isLeashed();
    }

}
