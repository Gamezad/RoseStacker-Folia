package dev.rosewood.rosestacker.manager;

import dev.rosewood.rosegarden.RosePlugin;
import dev.rosewood.rosegarden.manager.Manager;
import dev.rosewood.rosegarden.scheduler.task.ScheduledTask;
import dev.rosewood.rosegarden.utils.NMSUtil;
import dev.rosewood.rosestacker.nms.NMSAdapter;
import dev.rosewood.rosestacker.nms.NMSHandler;
import dev.rosewood.rosestacker.stack.StackingThread;
import dev.rosewood.rosestacker.utils.FoliaCompat;
import dev.rosewood.rosestacker.utils.VersionUtils;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.function.Predicate;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.util.BoundingBox;

public class EntityCacheManager extends Manager {

    private static final boolean DIRECT_GETTERS = NMSUtil.isPaper() && (NMSUtil.getVersionNumber() > 20 || (NMSUtil.getVersionNumber() == 20 && NMSUtil.getMinorVersionNumber() >= 4));

    private final Map<ChunkLocation, Collection<Entity>> entityCache;
    private ScheduledTask refreshTask;

    public EntityCacheManager(RosePlugin rosePlugin) {
        super(rosePlugin);
        this.entityCache = new ConcurrentHashMap<>();
    }

    @Override
    public void reload() {
        if (this.refreshTask != null) {
            this.refreshTask.cancel();
            this.refreshTask = null;
        }

        if (FoliaCompat.isFolia())
            return;

        this.refreshTask = this.rosePlugin.getScheduler().runTaskTimer(this::refresh, 5L, 60L);
    }

    @Override
    public void disable() {
        this.entityCache.clear();

        if (this.refreshTask != null) {
            this.refreshTask.cancel();
            this.refreshTask = null;
        }
    }

    public void removeChunk(World world, int chunkX, int chunkZ) {
        String worldName = world.getName();
        int minY = world.getMinHeight() >> 4;
        int maxY = world.getMaxHeight() >> 4;
        for (int y = minY; y <= maxY; y++)
            this.entityCache.remove(new ChunkLocation(worldName, chunkX, y, chunkZ));
    }

    public void removeWorld(World world) {
        this.entityCache.keySet().removeIf(x -> x.world().equals(world.getName()));
    }

    public Collection<Entity> getNearbyEntities(Location center, double radius, Predicate<Entity> predicate) {
        Set<Entity> nearbyEntities = new HashSet<>();
        World world = center.getWorld();
        if (world == null)
            return nearbyEntities;

        BoundingBox boundingBox = new BoundingBox(
                center.getX() - radius,
                center.getY() - radius,
                center.getZ() - radius,
                center.getX() + radius,
                center.getY() + radius,
                center.getZ() + radius
        );

        int minX = (int) Math.floor(boundingBox.getMinX()) >> 4;
        int maxX = (int) Math.floor(boundingBox.getMaxX()) >> 4;
        int minY = (int) Math.floor(boundingBox.getMinY()) >> 4;
        int maxY = (int) Math.floor(boundingBox.getMaxY()) >> 4;
        int minZ = (int) Math.floor(boundingBox.getMinZ()) >> 4;
        int maxZ = (int) Math.floor(boundingBox.getMaxZ()) >> 4;

        Location location = center.clone();
        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    Collection<Entity> entities = this.entityCache.get(new ChunkLocation(world.getName(), x, y, z));
                    if (entities == null)
                        continue;

                    this.filter(location, boundingBox, entities, predicate, nearbyEntities);
                }
            }
        }

        return nearbyEntities;
    }

    private void filter(Location location, BoundingBox boundingBox, Collection<Entity> entities, Predicate<Entity> predicate, Set<Entity> collector) {
        if (DIRECT_GETTERS) {
            for (Entity entity : entities) {
                if (!FoliaCompat.canUseEntity(entity))
                    continue;

                if (boundingBox.contains(entity.getX(), entity.getY(), entity.getZ())
                        && predicate.test(entity)
                        && entity.isValid())
                    collector.add(entity);
            }
        } else {
            for (Entity entity : entities) {
                if (!FoliaCompat.canUseEntity(entity))
                    continue;

                try {
                    entity.getLocation(location);
                } catch (Exception e) {
                    continue;
                }

                if (boundingBox.contains(location.getX(), location.getY(), location.getZ())
                        && predicate.test(entity)
                        && entity.isValid())
                    collector.add(entity);
            }
        }
    }

    public Collection<Entity> getEntitiesInChunk(Location location, Predicate<Entity> predicate) {
        World world = location.getWorld();
        if (world == null)
            return new ArrayList<>();

        int x = location.getBlockX() >> 4;
        int z = location.getBlockZ() >> 4;
        int minY = world.getMinHeight() >> 4;
        int maxY = world.getMaxHeight() >> 4;

        Set<Entity> nearbyEntities = new HashSet<>();
        for (int y = minY; y <= maxY; y++) {
            Collection<Entity> chunkEntities = this.entityCache.get(new ChunkLocation(world.getName(), x, y, z));
            if (chunkEntities == null)
                continue;

            for (Entity entity : chunkEntities) {
                if (!FoliaCompat.canUseEntity(entity))
                    continue;

                if (predicate.test(entity) && entity.isValid())
                    nearbyEntities.add(entity);
            }
        }

        return nearbyEntities;
    }

    public void preCacheEntity(Entity entity) {
        if (!FoliaCompat.canUseEntity(entity) || entity.getType() == VersionUtils.ITEM)
            return;

        Location location = entity.getLocation();
        ChunkLocation chunkLocation = new ChunkLocation(entity.getWorld().getName(), (int) Math.floor(location.getX()) >> 4, (int) Math.floor(location.getY()) >> 4, (int) Math.floor(location.getZ()) >> 4);
        Collection<Entity> entities = this.entityCache.computeIfAbsent(chunkLocation, k -> this.createCollection());
        entities.add(entity);
    }

    public void refreshChunk(World world, int chunkX, int chunkZ, Collection<Entity> entities) {
        String worldName = world.getName();
        int minY = world.getMinHeight() >> 4;
        int maxY = world.getMaxHeight() >> 4;
        for (int y = minY; y <= maxY; y++)
            this.entityCache.remove(new ChunkLocation(worldName, chunkX, y, chunkZ));

        if (DIRECT_GETTERS) {
            for (Entity entity : entities) {
                EntityType type = entity.getType();
                if (type == VersionUtils.ITEM || !type.isAlive() || type == EntityType.PLAYER || type == EntityType.ARMOR_STAND)
                    continue;

                ChunkLocation chunkLocation = new ChunkLocation(worldName, (int) Math.floor(entity.getX()) >> 4, (int) Math.floor(entity.getY()) >> 4, (int) Math.floor(entity.getZ()) >> 4);
                Collection<Entity> cacheEntities = this.entityCache.computeIfAbsent(chunkLocation, k -> this.createCollection());
                cacheEntities.add(entity);
            }
        } else {
            Location location = new Location(world, 0, 0, 0);
            for (Entity entity : entities) {
                EntityType type = entity.getType();
                if (type == VersionUtils.ITEM || !type.isAlive() || type == EntityType.PLAYER || type == EntityType.ARMOR_STAND)
                    continue;

                entity.getLocation(location);
                ChunkLocation chunkLocation = new ChunkLocation(worldName, (int) Math.floor(location.getX()) >> 4, (int) Math.floor(location.getY()) >> 4, (int) Math.floor(location.getZ()) >> 4);
                Collection<Entity> cacheEntities = this.entityCache.computeIfAbsent(chunkLocation, k -> this.createCollection());
                cacheEntities.add(entity);
            }
        }
    }

    private void refresh() {
        synchronized (this.entityCache) {
            this.entityCache.clear();
            NMSHandler nmsHandler = NMSAdapter.getHandler();
            for (StackingThread stackingThread : this.rosePlugin.getManager(StackManager.class).getStackingThreads().values()) {
                World world = stackingThread.getTargetWorld();
                this.addWorldEntities(world, nmsHandler.getEntities(world));
            }
        }
    }

    private void addWorldEntities(World world, List<Entity> worldEntities) {
        if (DIRECT_GETTERS) {
            for (Entity entity : worldEntities) {
                EntityType type = entity.getType();
                if (type == VersionUtils.ITEM || !type.isAlive() || type == EntityType.PLAYER || type == EntityType.ARMOR_STAND)
                    continue;

                ChunkLocation chunkLocation = new ChunkLocation(world.getName(), (int) entity.getX() >> 4, (int) entity.getY() >> 4, (int) entity.getZ() >> 4);
                Collection<Entity> entities = this.entityCache.computeIfAbsent(chunkLocation, k -> this.createCollection());
                entities.add(entity);
            }
        } else {
            Location location = new Location(world, 0, 0, 0);
            for (Entity entity : worldEntities) {
                EntityType type = entity.getType();
                if (type == VersionUtils.ITEM || !type.isAlive() || type == EntityType.PLAYER || type == EntityType.ARMOR_STAND)
                    continue;

                entity.getLocation(location);
                ChunkLocation chunkLocation = new ChunkLocation(world.getName(), (int) Math.floor(location.getX()) >> 4, (int) Math.floor(location.getY()) >> 4, (int) Math.floor(location.getZ()) >> 4);
                Collection<Entity> entities = this.entityCache.computeIfAbsent(chunkLocation, k -> this.createCollection());
                entities.add(entity);
            }
        }
    }

    private Collection<Entity> createCollection() {
        return ConcurrentHashMap.newKeySet();
    }

    private record ChunkLocation(String world, int x, int y, int z) { }

}
