package dev.rosewood.rosestacker.utils;

import dev.rosewood.rosegarden.RosePlugin;
import dev.rosewood.rosegarden.scheduler.RoseScheduler;
import dev.rosewood.rosegarden.scheduler.task.ScheduledTask;
import dev.rosewood.rosestacker.RoseStacker;
import java.util.ArrayList;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Entity;

public final class ThreadUtils {

    private static final RosePlugin PLUGIN = RoseStacker.getInstance();
    private static final RoseScheduler SCHEDULER = PLUGIN.getScheduler();
    private static final Set<TrackedScheduledTask> REGION_TASKS = ConcurrentHashMap.newKeySet();

    private interface TaskScheduler {
        ScheduledTask schedule(Runnable runnable);
    }

    private static final class TrackedScheduledTask implements ScheduledTask {

        private final ScheduledTask delegate;

        private TrackedScheduledTask(ScheduledTask delegate) {
            this.delegate = delegate;
        }

        @Override
        public void cancel() {
            try {
                this.delegate.cancel();
            } finally {
                REGION_TASKS.remove(this);
            }
        }

        @Override
        public boolean isCancelled() {
            return this.delegate.isCancelled();
        }

        @Override
        public RosePlugin getOwningPlugin() {
            return this.delegate.getOwningPlugin();
        }

        @Override
        public boolean isRunning() {
            return this.delegate.isRunning();
        }

        @Override
        public boolean isRepeating() {
            return this.delegate.isRepeating();
        }
    }

    private ThreadUtils() {

    }

    public static ScheduledTask runTaskAtEntity(Entity entity, Runnable runnable) {
        return scheduleRegionTask(task -> SCHEDULER.runTaskAtEntity(entity, task), runnable, false);
    }

    public static ScheduledTask runTaskAtEntityLater(Entity entity, Runnable runnable, long delay) {
        return scheduleRegionTask(task -> SCHEDULER.runTaskAtEntityLater(entity, task, delay), runnable, false);
    }

    public static ScheduledTask runTaskTimerAtEntity(Entity entity, Runnable runnable, long delay, long period) {
        return scheduleRegionTask(task -> SCHEDULER.runTaskTimerAtEntity(entity, task, delay, period), runnable, true);
    }

    public static ScheduledTask runTaskAtLocation(Location location, Runnable runnable) {
        return scheduleRegionTask(task -> SCHEDULER.runTaskAtLocation(location, task), runnable, false);
    }

    public static ScheduledTask runTaskAtLocationLater(Location location, Runnable runnable, long delay) {
        return scheduleRegionTask(task -> SCHEDULER.runTaskAtLocationLater(location, task, delay), runnable, false);
    }

    public static ScheduledTask runTaskTimerAtLocation(Location location, Runnable runnable, long delay, long period) {
        return scheduleRegionTask(task -> SCHEDULER.runTaskTimerAtLocation(location, task, delay, period), runnable, true);
    }

    private static ScheduledTask scheduleRegionTask(TaskScheduler scheduler, Runnable runnable, boolean repeating) {
        if (!FoliaCompat.isFolia())
            return scheduler.schedule(runnable);

        AtomicReference<TrackedScheduledTask> taskReference = new AtomicReference<>();
        AtomicBoolean completed = new AtomicBoolean();
        Runnable trackedRunnable = () -> {
            if (!checkEnabled()) {
                completed.set(true);
                TrackedScheduledTask trackedTask = taskReference.get();
                if (trackedTask != null) {
                    if (repeating) {
                        try {
                            trackedTask.cancel();
                        } catch (Throwable ignored) {

                        }
                    } else {
                        REGION_TASKS.remove(trackedTask);
                    }
                }
                return;
            }

            try {
                runnable.run();
            } catch (RuntimeException | Error e) {
                if (repeating) {
                    completed.set(true);
                    TrackedScheduledTask trackedTask = taskReference.get();
                    if (trackedTask != null) {
                        try {
                            trackedTask.cancel();
                        } catch (Throwable ignored) {

                        }
                    }
                }
                throw e;
            } finally {
                if (!repeating) {
                    completed.set(true);
                    TrackedScheduledTask trackedTask = taskReference.get();
                    if (trackedTask != null)
                        REGION_TASKS.remove(trackedTask);
                }
            }
        };

        ScheduledTask scheduledTask = scheduler.schedule(trackedRunnable);
        if (scheduledTask == null)
            return null;

        TrackedScheduledTask trackedTask = new TrackedScheduledTask(scheduledTask);
        taskReference.set(trackedTask);
        if (completed.get()) {
            if (repeating) {
                try {
                    trackedTask.cancel();
                } catch (Throwable ignored) {

                }
            }
        } else {
            REGION_TASKS.add(trackedTask);
            if (completed.get())
                REGION_TASKS.remove(trackedTask);
        }

        return trackedTask;
    }

    public static void cancelRegionTasks() {
        for (TrackedScheduledTask task : new ArrayList<>(REGION_TASKS)) {
            try {
                task.cancel();
            } catch (Throwable ignored) {

            }
        }
        REGION_TASKS.clear();
    }

    public static void runOnPrimary(Runnable runnable) {
        if (Bukkit.isPrimaryThread()) {
            runnable.run();
        } else {
            runSync(runnable);
        }
    }

    public static void runOnPrimary(Entity entity, Runnable runnable) {
        if (isStartupPhase()) {

            runnable.run();
            return;
        }

        if (!checkEnabled())
            return;

        if (FoliaCompat.isFolia()) {
            if (FoliaCompat.canUseEntity(entity)) {
                runnable.run();
            } else {
                runTaskAtEntity(entity, runnable);
            }
        } else {
            runOnPrimary(runnable);
        }
    }

    public static void runOnPrimary(Location location, Runnable runnable) {
        if (isStartupPhase()) {

            runnable.run();
            return;
        }

        if (!checkEnabled())
            return;

        if (FoliaCompat.isFolia()) {
            if (FoliaCompat.canUseLocation(location)) {
                runnable.run();
            } else {
                runTaskAtLocation(location, runnable);
            }
        } else {
            runOnPrimary(runnable);
        }
    }

    private static boolean isStartupPhase() {
        return FoliaCompat.isFolia() && !FoliaCompat.isRegionsTicking();
    }

    public static void runOffPrimary(Runnable runnable) {
        if (!Bukkit.isPrimaryThread()) {
            runnable.run();
        } else {
            runAsync(runnable);
        }
    }

    public static void runSync(Runnable runnable) {
        if (checkEnabled())
            SCHEDULER.runTask(runnable);
    }

    public static void runSync(Entity entity, Runnable runnable) {
        if (!checkEnabled())
            return;

        if (FoliaCompat.isFolia()) {
            runTaskAtEntity(entity, runnable);
        } else {
            SCHEDULER.runTask(runnable);
        }
    }

    public static void runSync(Location location, Runnable runnable) {
        if (!checkEnabled())
            return;

        if (FoliaCompat.isFolia()) {
            runTaskAtLocation(location, runnable);
        } else {
            SCHEDULER.runTask(runnable);
        }
    }

    public static void runSyncDelayed(Runnable runnable, long delay) {
        if (checkEnabled())
            SCHEDULER.runTaskLater(runnable, delay);
    }

    public static void runSyncDelayed(Entity entity, Runnable runnable, long delay) {
        if (!checkEnabled())
            return;

        if (FoliaCompat.isFolia()) {
            runTaskAtEntityLater(entity, runnable, delay);
        } else {
            SCHEDULER.runTaskLater(runnable, delay);
        }
    }

    public static void runSyncDelayed(Location location, Runnable runnable, long delay) {
        if (!checkEnabled())
            return;

        if (FoliaCompat.isFolia()) {
            runTaskAtLocationLater(location, runnable, delay);
        } else {
            SCHEDULER.runTaskLater(runnable, delay);
        }
    }

    public static void runAsync(Runnable runnable) {
        if (checkEnabled())
            SCHEDULER.runTaskAsync(runnable);
    }

    public static void runAsyncDelayed(Runnable runnable, long delay) {
        if (checkEnabled())
            SCHEDULER.runTaskLaterAsync(runnable, delay);
    }

    public static int getActiveThreads() {
        return SCHEDULER.getRunningTaskCount();
    }

    private static boolean checkEnabled() {
        return PLUGIN.isEnabled();
    }

}
