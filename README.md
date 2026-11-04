![](https://imgur.com/3ADh05A.png)

## Fork Changes:
 Support Folia servers

RoseStacker is a plugin that allows you to stack mobs, items, spawners, and blocks. The purpose of the plugin is to add cool and new functionality to your server, and to alleviate common sources of server lag through minimizing the loaded entities and items in your worlds.

### Documentation
Any and all information you need for the plugin should already be included [in our Wiki](https://github.com/Rosewood-Development/RoseStacker/wiki)!

### Support
If there's anything we left out, you have a question, you want to report a bug, or anything else, please [join our Discord server](https://discord.gg/MgUsTBK).  We offer any and all support in our server.

### Server Compatibility
RoseStacker is compatible with Spigot and any forks. We recommend using [Paper](https://papermc.io/) to run your server.  CraftBukkit servers will not be compatible with the plugin.

We support Minecraft versions **1.16.5** and newer running **Java 17**.

If you wish to use this plugin on a 1.16.5 server (newer versions do not need this), you will need to use [Paper](https://papermc.io/) (or a fork of Paper), Java 17, and add the flag `-DPaper.IgnoreJavaVersion=true` to your server's startup parameters.

#### Folia
This fork also supports [Folia](https://papermc.io/folia). Folia-aware scheduling is used throughout (RegionScheduler / EntityScheduler / GlobalRegionScheduler via the RoseGarden scheduler layer), region ownership is checked before any cross-region state access, and per-chunk region-local maintenance replaces the world-wide entity rescans. On Folia, spawner spawning runs on the region that owns the spawner (vanilla already ticks spawners there), so the `spawn-async` spawner setting has no effect — its async offloading happens only on Paper/Spigot.

### Building from source

The Maven multi-module build is the canonical build. Use Maven 3.9+ and a JDK 25 installation, then run from the repository root. Legacy Gradle files are retained temporarily as a fallback until the Maven package is verified:

```shell
mvn clean package
```

The assembled plugin JAR is written to `distribution/target/RoseStacker-1.5.43-SNAPSHOT.jar`. NMS modules using Mojang mappings are remapped to the runtime Spigot namespace by SpecialSource during the package phase. The Paper API build can be overridden with `-DpaperApiVersion=...` if the configured build is unavailable.
