package dev.rosewood.rosestacker.stack;

import dev.rosewood.rosestacker.manager.StackManager;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Item;
import org.bukkit.entity.LivingEntity;
import org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public interface StackingLogic {

    @NotNull
    Map<UUID, StackedEntity> getStackedEntities();

    @NotNull
    Map<UUID, StackedItem> getStackedItems();

    @NotNull
    Map<Block, StackedBlock> getStackedBlocks();

    @NotNull
    Map<Block, StackedSpawner> getStackedSpawners();

    @Nullable
    StackedEntity getStackedEntity(LivingEntity livingEntity);

    @Nullable
    StackedItem getStackedItem(Item item);

    @Nullable
    StackedBlock getStackedBlock(Block block);

    @Nullable
    StackedSpawner getStackedSpawner(Block block);

    boolean isEntityStacked(LivingEntity livingEntity);

    boolean isItemStacked(Item item);

    boolean isBlockStacked(Block block);

    boolean isSpawnerStacked(Block block);

    void removeEntityStack(StackedEntity stackedEntity);

    void removeItemStack(StackedItem stackedItem);

    void removeBlockStack(StackedBlock stackedBlock);

    void removeSpawnerStack(StackedSpawner stackedSpawner);

    int removeAllEntityStacks();

    int removeAllItemStacks();

    void updateStackedEntityKey(LivingEntity oldKey, StackedEntity stackedEntity);

    @Nullable
    StackedEntity splitEntityStack(StackedEntity stackedEntity);

    @Nullable
    StackedItem splitItemStack(StackedItem stackedItem, int newSize);

    @Nullable
    StackedEntity createEntityStack(LivingEntity livingEntity, boolean tryStack);

    @Nullable
    StackedItem createItemStack(Item item, boolean tryStack);

    @Nullable
    StackedBlock createBlockStack(Block block, int amount);

    @Nullable
    StackedSpawner createSpawnerStack(Block block, int amount, boolean placedByPlayer);

    void addEntityStack(StackedEntity stackedEntity);

    void addItemStack(StackedItem stackedItem);

    void preStackEntities(EntityType entityType, int amount, Location location, SpawnReason spawnReason);

    void preStackEntities(EntityType entityType, int amount, Location location);

    default void preStackItems(Collection<ItemStack> items, Location location) {
        this.preStackItems(items, location, true);
    }

    void preStackItems(Collection<ItemStack> items, Location location, boolean dropNaturally);

    @Nullable
    StackedItem dropItemStack(ItemStack itemStack, int amount, Location location, boolean dropNaturally);

    void loadChunkBlocks(Chunk chunk);

    void loadChunkEntities(List<Entity> entities);

    void saveChunkBlocks(Chunk chunk, boolean clearStored);

    void saveChunkEntities(List<Entity> entities, boolean clearStored);

    <T extends Stack<?>> void saveChunkEntityStacks(List<T> stacks, boolean clearStored);

    void saveAllData(boolean clearStored);

    void tryStackEntity(StackedEntity stackedEntity);

    void tryStackItem(StackedItem stackedItem);

    void tryUnstackEntity(StackedEntity stackedEntity);

}
