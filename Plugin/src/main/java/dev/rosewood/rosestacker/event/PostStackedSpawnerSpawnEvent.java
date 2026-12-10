package dev.rosewood.rosestacker.event;

import dev.rosewood.rosestacker.stack.StackedEntity;
import dev.rosewood.rosestacker.stack.StackedSpawner;
import java.util.List;
import java.util.Set;
import org.bukkit.event.HandlerList;
import org.jetbrains.annotations.NotNull;

public class PostStackedSpawnerSpawnEvent extends StackEvent<StackedSpawner> {

    private static final HandlerList HANDLERS = new HandlerList();

    private final Set<StackedEntity> modifiedStacks;
    private final Set<StackedEntity> spawnedStacks;
    private final int spawnAmount;

    public PostStackedSpawnerSpawnEvent(@NotNull StackedSpawner stackedSpawner, @NotNull Set<StackedEntity> modifiedStacks, @NotNull Set<StackedEntity> spawnedStacks, int spawnAmount) {
        super(stackedSpawner);
        this.modifiedStacks = modifiedStacks;
        this.spawnedStacks = spawnedStacks;
        this.spawnAmount = spawnAmount;
    }

    public Set<StackedEntity> getModifiedStacks() {
        return this.modifiedStacks;
    }

    public Set<StackedEntity> getSpawnedStacks() {
        return this.spawnedStacks;
    }

    public int getSpawnAmount() {
        return this.spawnAmount;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }

}
