package dev.rosewood.rosestacker.nms.hologram;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.Supplier;
import org.bukkit.Location;
import org.bukkit.entity.Player;

public abstract class Hologram {

    private static final double LINE_OFFSET = 0.3;

    protected final List<HologramLine> hologramLines;
    protected final Map<Player, Boolean> watchers;
    protected final Location location;
    private final Supplier<Integer> entityIdSupplier;

    public Hologram(List<String> text, Location location, Supplier<Integer> entityIdSupplier) {
        this.location = location.clone();
        this.watchers = Collections.synchronizedMap(new WeakHashMap<>());
        this.entityIdSupplier = entityIdSupplier;
        this.hologramLines = new ArrayList<>();
        this.createLines(text);
    }

    public void addWatcher(Player player, boolean visible) {
        if (!this.watchers.containsKey(player)) {
            this.watchers.put(player, visible);
            this.create(player);
            this.update(List.of(player), true);
        }
    }

    public void addWatcher(Player player) {
        this.addWatcher(player, true);
    }

    public void removeWatcher(Player player) {
        if (this.watchers.containsKey(player)) {
            this.watchers.remove(player);
            this.delete(player);
        }
    }

    public Set<Player> getWatchers() {
        return this.watchers.keySet();
    }

    public Location getLocation() {
        return this.location;
    }

    public Location getDisplayLocation() {
        return this.location.clone().add(0, 1, 0);
    }

    public List<String> getText() {
        return this.hologramLines.stream().map(HologramLine::getText).toList();
    }

    public void setVisibility(Player player, boolean visible) {
        Boolean alreadyVisible = this.watchers.get(player);
        if (alreadyVisible == null)
            return;

        if (alreadyVisible ^ visible) {
            this.watchers.put(player, visible);
            this.update(List.of(player), true);
        }
    }

    public void delete() {
        for (Player player : this.currentWatchers())
            this.delete(player);
        this.watchers.clear();
    }

    public void setText(List<String> text) {
        if (text.size() != this.hologramLines.size()) {
            this.createLines(text);
            return;
        }

        for (int i = 0; i < text.size(); i++)
            this.hologramLines.get(i).setText(text.get(i));

        this.update(this.currentWatchers(), false);
    }

    private List<Player> currentWatchers() {
        synchronized (this.watchers) {
            return new ArrayList<>(this.watchers.keySet());
        }
    }

    private void createLines(List<String> text) {
        List<Player> existing = this.currentWatchers();
        for (Player player : existing)
            this.delete(player);
        this.hologramLines.clear();
        for (int i = 0; i < text.size(); i++) {
            double offset = (text.size() - i - 1) * LINE_OFFSET;
            Location lineLocation = this.location.clone().add(0, offset, 0);
            this.hologramLines.add(new HologramLine(this.entityIdSupplier.get(), lineLocation, text.get(i)));
        }
        for (Player player : existing)
            this.create(player);
        this.update(existing, true);
    }

    protected abstract void create(Player player);

    protected abstract void update(Collection<Player> players, boolean force);

    protected abstract void delete(Player player);

}
