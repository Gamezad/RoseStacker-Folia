package dev.rosewood.rosestacker.spawning;

import dev.rosewood.rosestacker.stack.StackedSpawner;

public interface SpawningMethod {

    void spawn(StackedSpawner stackedSpawner, boolean onlyCheckConditions);

}
