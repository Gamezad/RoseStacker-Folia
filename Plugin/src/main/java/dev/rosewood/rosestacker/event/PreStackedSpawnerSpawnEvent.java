package dev.rosewood.rosestacker.event;

import dev.rosewood.rosestacker.stack.StackedSpawner;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;
import org.jetbrains.annotations.NotNull;

public class PreStackedSpawnerSpawnEvent extends StackEvent<StackedSpawner> implements Cancellable {

    private static final HandlerList HANDLERS = new HandlerList();

    private int spawnAmount;
    private boolean cancelled;

    public PreStackedSpawnerSpawnEvent(@NotNull StackedSpawner stackedSpawner, int spawnAmount) {
        super(stackedSpawner);
        this.spawnAmount = spawnAmount;
    }

    public int getSpawnAmount() {
        return this.spawnAmount;
    }

    public void setSpawnAmount(int spawnAmount) {
        this.spawnAmount = spawnAmount;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }

    @Override
    public boolean isCancelled() {
        return this.cancelled;
    }

    @Override
    public void setCancelled(boolean cancelled) {
        this.cancelled = cancelled;
    }

}
