package dev.rosewood.rosestacker.event;

import dev.rosewood.rosestacker.stack.Stack;
import java.util.List;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.jetbrains.annotations.NotNull;

public abstract class StackClearEvent<T extends Stack<?>> extends Event implements Cancellable {

    private boolean cancelled;
    private final World world;
    private final List<T> cleared;

    public StackClearEvent(@NotNull World world, @NotNull List<T> cleared) {
        super(!Bukkit.isPrimaryThread());

        this.world = world;
        this.cleared = cleared;
        this.cancelled = false;
    }

    @NotNull
    public World getWorld() {
        return this.world;
    }

    @NotNull
    public List<T> getStacks() {
        return this.cleared;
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
