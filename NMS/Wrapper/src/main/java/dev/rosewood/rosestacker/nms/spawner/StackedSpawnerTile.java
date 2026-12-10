package dev.rosewood.rosestacker.nms.spawner;

import org.bukkit.entity.EntityType;
import org.bukkit.persistence.PersistentDataContainer;
import org.jetbrains.annotations.ApiStatus;

public interface StackedSpawnerTile {

    @ApiStatus.Experimental
    SpawnerType getSpawnerType();

    @ApiStatus.Experimental
    void setSpawnerType(SpawnerType spawnerType);

    @ApiStatus.Obsolete
    default EntityType getSpawnedType() {
        return this.getSpawnerType().get().orElse(EntityType.PIG);
    }

    @ApiStatus.Obsolete
    default void setSpawnedType(EntityType entityType) {
        this.setSpawnerType(SpawnerType.of(entityType));
    }

    int getDelay();

    void setDelay(int delay);

    int getMinSpawnDelay();

    void setMinSpawnDelay(int delay);

    int getMaxSpawnDelay();

    void setMaxSpawnDelay(int delay);

    int getSpawnCount();

    void setSpawnCount(int spawnCount);

    int getMaxNearbyEntities();

    void setMaxNearbyEntities(int maxNearbyEntities);

    int getRequiredPlayerRange();

    void setRequiredPlayerRange(int requiredPlayerRange);

    int getSpawnRange();

    void setSpawnRange(int spawnRange);

    PersistentDataContainer getPersistentDataContainer();

}
