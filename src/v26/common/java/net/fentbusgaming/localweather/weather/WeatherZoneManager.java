package net.fentbusgaming.localweather.weather;

import net.minecraft.world.level.storage.LevelResource;
import net.fentbusgaming.localweather.config.LocalWeatherConfig;
import net.fentbusgaming.localweather.mixin.ServerLevelInvoker;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LightningBolt;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;

import java.lang.ref.WeakReference;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Manages all WeatherZone instances across all server worlds.
 *
 * Zone grid: each zone covers a 16×16 chunk area (256×256 blocks).
 * Zone coordinates are derived by >> 4 from chunk coordinates.
 */
public class WeatherZoneManager {

    /** Chunks per zone side (16 chunks = 256 blocks). */
    public static final int CHUNKS_PER_ZONE = 16;
    private static final int BIOME_SAMPLES_PER_SIDE = 5;

    // How long a zone stays dry or wet is set in config/localweather.properties
    // and read through LocalWeatherConfig. The defaults mirror vanilla's weather
    // durations, applied per zone rather than per world.

    /**
     * Zones indexed by world key → zone key (packed long of zoneX,zoneZ).
     */
    private static final Map<ResourceKey<Level>, Map<Long, WeatherZone>> WORLD_ZONES =
            new ConcurrentHashMap<>();

    /** Tracks which zones changed this tick and need network sync. */
    private static final Map<ResourceKey<Level>, Set<Long>> DIRTY_ZONES =
            new ConcurrentHashMap<>();

    /**
     * The simulation is shared between loaders, so it logs under its own name
     * rather than through either platform's entry point.
     */
    private static final Logger LOGGER = LoggerFactory.getLogger("localweather");

    private static final Random RANDOM = new Random();

    /**
     * Odds per player per tick of a lightning strike while standing in a thunder
     * zone — roughly one strike a minute nearby. Vanilla drives lightning from
     * its global thunder state, which this mod suppresses, so thunderstorms
     * struck nothing at all until now.
     */
    /** Horizontal spread of strikes around the player, in blocks. */
    private static final int LIGHTNING_SPREAD = 48;

    /**
     * Looked up from the registry rather than named directly: 26.1 holds the
     * constant on EntityType and 26.2 moved it to EntityTypes, so neither name
     * compiles against both targets. The registry and this accessor are the
     * same on each.
     */
    private static final EntityType<?> LIGHTNING_TYPE = BuiltInRegistries.ENTITY_TYPE
            .getValue(Identifier.fromNamespaceAndPath("minecraft", "lightning_bolt"));

    // How often (in ticks) we re-evaluate zone weather (besides duration expiry).
    // This controls how often we broadcast changed zone weather to nearby players.
    private static final int SYNC_INTERVAL = 20; // every 1 second
    private static final int WIND_SYNC_INTERVAL = 100; // every 5 seconds
    public static final int CLIENT_ZONE_RADIUS = 2;
    private static int syncTimer = 0;
    private static int windSyncTimer = 0;

    /** Last zone sent to each player, used to avoid re-sending an unchanged view. */
    private static final Map<UUID, PlayerZonePosition> PLAYER_ZONE_POSITIONS = new ConcurrentHashMap<>();

    /**
     * The server the state above belongs to. Weak, so a server that has stopped
     * is not kept alive by it. All of this state is static, so without the check
     * in {@link #ensureSession} a second world opened in the same game would
     * inherit the first one's zones, storm cells and wind.
     */
    private static WeakReference<MinecraftServer> sessionServer = new WeakReference<>(null);

    /** Zones read from this world's save that no dimension has asked for yet. */
    private static Map<String, Map<Long, WeatherZone>> restoredZones = new HashMap<>();

    /** Where zone updates are sent. Set by whichever loader is running us. */
    private static WeatherSync sync = WeatherSync.NONE;

    /**
     * Hand the simulation its networking. The loader is responsible for calling
     * {@link #tick(MinecraftServer)} from its own server tick event — Fabric and
     * NeoForge spell that event differently, and it is the only part of this
     * class either of them has to supply.
     */
    static WeatherSync sync() {
        return sync;
    }

    public static void init(WeatherSync weatherSync) {
        sync = weatherSync;
        LOGGER.info("[LocalWeather] WeatherZoneManager registered. Config: {}", LocalWeatherConfig.summary());
    }

    // -------------------------------------------------------------------------
    // Tick Handler
    // -------------------------------------------------------------------------

    public static void tick(MinecraftServer server) {
        ensureSession(server);
        WindState.tick();

        for (ServerLevel world : server.getAllLevels()) {
            tickWorld(world);
        }

        // Moving single-cell thunderstorms drift on top of the zone grid.
        StormCellManager.tick(server);

        for (ServerLevel world : server.getAllLevels()) {
            tickLightning(world);
        }

        syncTimer++;
        windSyncTimer++;
        if (syncTimer >= SYNC_INTERVAL) {
            syncTimer = 0;
            boolean sendWind = windSyncTimer >= WIND_SYNC_INTERVAL;
            if (sendWind) {
                windSyncTimer = 0;
            }
            broadcastAllDirtyZones(server, sendWind);
            StormCellManager.syncToPlayers(server);
        }
    }

    private static void tickWorld(ServerLevel world) {
        ResourceKey<Level> key = world.dimension();
        Map<Long, WeatherZone> zones = zonesFor(key);
        Set<Long> activeZoneKeys = getActiveZoneKeys(world);

        // A zone nobody is near goes dormant rather than being thrown away, and
        // is caught up on the time it missed when someone comes back — so a
        // storm you walk out of is still there, or has blown over, when you
        // turn around. Only zones in range are ticked below.
        // With the weather-cycle gamerule off, vanilla holds its weather where it
        // is; zones do the same. Transitions already under way still finish, and
        // /weather still works.
        boolean advance = weatherAdvances(world);
        ZoneRetention.reconcile(zones, activeZoneKeys, world.getGameTime(), advance);

        for (long zoneKey : activeZoneKeys) {
            WeatherZone zone = zones.get(zoneKey);
            if (zone == null) continue;

            boolean transitionDone = zone.tickTransition();
            boolean durationExpired = advance && zone.tickDuration();

            if (transitionDone || durationExpired) {
                if (durationExpired) {
                    // Pick new weather for this zone
                    int zoneX = unpackX(zoneKey);
                    int zoneZ = unpackZ(zoneKey);
                    WeatherZone.WeatherType next = pickNewWeather(world, zone, zoneX, zoneZ);
                    int duration = randomDuration(next);
                    zone.setTargetWeather(next);
                    zone.setWeatherDuration(duration);
                }
                markDirty(world.dimension(), zoneKey);
            }
        }
    }

    /** The world's weather-cycle gamerule ({@code doWeatherCycle}, later {@code advance_weather}). */
    private static boolean weatherAdvances(ServerLevel world) {
        return Boolean.TRUE.equals(world.getGameRules().get(net.minecraft.world.level.gamerules.GameRules.ADVANCE_WEATHER));
    }

    /**
     * Strike lightning inside thundery zones and under storm-cell cores.
     * Positions are filtered through isRainingAt, so a strike only lands where
     * the rain actually reaches.
     */
    private static void tickLightning(ServerLevel world) {
        for (ServerPlayer player : world.players()) {
            ChunkPos chunkPos = player.chunkPosition();
            WeatherZone zone = getZone(world, chunkPos.x() >> 4, chunkPos.z() >> 4);
            boolean thunderZone = zone != null && zone.getCurrentWeather() == WeatherZone.WeatherType.THUNDER;
            // A storm cell is a thunderstorm: its core strikes even where the zone
            // underneath is not thundery.
            if (!thunderZone && StormCellManager.getCellAt(world, player.getX(), player.getZ()) == null) continue;
            if (!LocalWeatherConfig.lightningEnabled()) continue;
            if (RANDOM.nextInt(LocalWeatherConfig.lightningRarity()) != 0) continue;

            BlockPos around = player.blockPosition().offset(
                    RANDOM.nextInt(LIGHTNING_SPREAD * 2 + 1) - LIGHTNING_SPREAD,
                    0,
                    RANDOM.nextInt(LIGHTNING_SPREAD * 2 + 1) - LIGHTNING_SPREAD);
            BlockPos target = world.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING, around);
            if (!world.isLoaded(target) || !world.isRainingAt(target)) continue;

            if (!(LIGHTNING_TYPE.create(world, EntitySpawnReason.EVENT) instanceof LightningBolt bolt)) continue;
            // Vanilla returns the position above the rod. Keep the zone's target if none qualifies.
            BlockPos strike = ((ServerLevelInvoker) world).localweather$findLightningRod(target).orElse(target);
            bolt.snapTo(Vec3.atBottomCenterOf(strike));
            world.addFreshEntity(bolt);
        }
    }

    private static Set<Long> getActiveZoneKeys(ServerLevel world) {
        Set<Long> activeZoneKeys = new HashSet<>();
        for (ServerPlayer player : world.players()) {
            ChunkPos chunkPos = player.chunkPosition();
            int centerZoneX = chunkPos.x() >> 4;
            int centerZoneZ = chunkPos.z() >> 4;
            for (int dx = -CLIENT_ZONE_RADIUS; dx <= CLIENT_ZONE_RADIUS; dx++) {
                for (int dz = -CLIENT_ZONE_RADIUS; dz <= CLIENT_ZONE_RADIUS; dz++) {
                    activeZoneKeys.add(pack(centerZoneX + dx, centerZoneZ + dz));
                }
            }
        }
        return activeZoneKeys;
    }

    // -------------------------------------------------------------------------
    // Zone Access
    // -------------------------------------------------------------------------

    /**
     * Get (or lazily create) the weather zone for the chunk a player is standing in.
     */
    public static WeatherZone getOrCreateZoneForPlayer(ServerLevel world, ServerPlayer player) {
        ChunkPos chunkPos = player.chunkPosition();
        int zoneX = chunkPos.x() >> 4;
        int zoneZ = chunkPos.z() >> 4;
        return getOrCreateZone(world, zoneX, zoneZ);
    }

    public static WeatherZone getOrCreateZone(ServerLevel world, int zoneX, int zoneZ) {
        ensureSession(world.getServer());
        ResourceKey<Level> key = world.dimension();
        Map<Long, WeatherZone> zones = zonesFor(key);
        long packed = pack(zoneX, zoneZ);
        return zones.computeIfAbsent(packed, k -> createZone(world, zoneX, zoneZ));
    }

    /**
     * Get an existing zone without creating it. Returns null if the zone hasn't been loaded.
     */
    public static WeatherZone getZone(ServerLevel world, int zoneX, int zoneZ) {
        ensureSession(world.getServer());
        ResourceKey<Level> key = world.dimension();
        Map<Long, WeatherZone> zones = zonesFor(key);
        if (zones == null) return null;
        WeatherZone zone = zones.get(pack(zoneX, zoneZ));
        // A dormant zone is memory, not weather: nobody is near it, so nothing —
        // isRainingAt, the API, storm-cell spawning — should read it as live
        // until a player brings it back into range and it is caught up.
        return zone == null || zone.isDormant() ? null : zone;
    }

    private static WeatherZone createZone(ServerLevel world, int zoneX, int zoneZ) {
        WeatherZone.WeatherType initial = pickInitialWeather(world, zoneX, zoneZ);
        int duration = randomDuration(initial);
        return new WeatherZone(zoneX, zoneZ, initial, duration);
    }

    // -------------------------------------------------------------------------
    // Weather Selection
    // -------------------------------------------------------------------------

    private static WeatherZone.WeatherType pickInitialWeather(ServerLevel world, int zoneX, int zoneZ) {
        // ~70% clear on first load to avoid a rainy world on first join
        if (RANDOM.nextFloat() < 0.70f) {
            return WeatherZone.WeatherType.CLEAR;
        }
        return applyBiomeRules(world, zoneX, zoneZ, randomWetWeather(0.15f, 0.12f));
    }

    private static WeatherZone.WeatherType pickNewWeather(
            ServerLevel world, WeatherZone zone, int zoneX, int zoneZ) {

        WeatherZone.WeatherType current = zone.getCurrentWeather();

        // Check the upwind neighbor — weather fronts drift with the wind
        int[] upwind = WindState.getUpwindZone(zoneX, zoneZ);
        ResourceKey<Level> key = world.dimension();
        Map<Long, WeatherZone> zones = zonesFor(key);
        WeatherZone upwindZone = (zones != null) ? zones.get(pack(upwind[0], upwind[1])) : null;
        // A dormant neighbour's weather is frozen at the moment everyone left,
        // so it is not a front to inherit from.
        if (upwindZone != null && upwindZone.isDormant()) upwindZone = null;

        // 45% chance to inherit upwind neighbor's weather (creates drifting fronts)
        if (upwindZone != null && RANDOM.nextFloat() < 0.45f) {
            WeatherZone.WeatherType upwindWeather = upwindZone.getCurrentWeather();
            if (upwindWeather != WeatherZone.WeatherType.CLEAR) {
                return applyBiomeRules(world, zoneX, zoneZ, upwindWeather);
            }
            // Upwind is clear — higher chance of clearing
            if (current != WeatherZone.WeatherType.CLEAR) {
                return WeatherZone.WeatherType.CLEAR;
            }
        }

        if (current == WeatherZone.WeatherType.CLEAR) {
            // Was clear — chance of rain/thunder
            float roll = RANDOM.nextFloat();
            if (roll < 0.20f) {
                return applyBiomeRules(world, zoneX, zoneZ, randomWetWeather(0.20f, 0.10f));
            }
            return WeatherZone.WeatherType.CLEAR;
        } else {
            // Was wet — high chance of clearing
            if (RANDOM.nextFloat() < 0.75f) {
                return WeatherZone.WeatherType.CLEAR;
            }
            // Stay wet or escalate to thunder
            return applyBiomeRules(world, zoneX, zoneZ, randomWetWeather(0.20f, 0.15f));
        }
    }

    private static WeatherZone.WeatherType randomWetWeather(float thunderChance, float hailChance) {
        float roll = RANDOM.nextFloat();
        if (roll < thunderChance) {
            return WeatherZone.WeatherType.THUNDER;
        }
        if (roll < thunderChance + hailChance) {
            return WeatherZone.WeatherType.HAIL;
        }
        return WeatherZone.WeatherType.RAIN;
    }

    /**
     * Resolve weather from an evenly distributed surface sample of the whole zone.
     * This prevents a small desert, mountain, or snowy patch at the centre from
     * determining weather for all 256 by 256 blocks.
     */
    private static WeatherZone.WeatherType applyBiomeRules(
            ServerLevel world, int zoneX, int zoneZ, WeatherZone.WeatherType requested) {

        if (requested == WeatherZone.WeatherType.CLEAR) {
            return WeatherZone.WeatherType.CLEAR;
        }

        int zoneSize = CHUNKS_PER_ZONE * 16;
        int zoneStartX = zoneX * zoneSize;
        int zoneStartZ = zoneZ * zoneSize;
        Map<WeatherZone.WeatherType, Integer> weatherCounts = new EnumMap<>(WeatherZone.WeatherType.class);

        for (int sampleX = 0; sampleX < BIOME_SAMPLES_PER_SIDE; sampleX++) {
            for (int sampleZ = 0; sampleZ < BIOME_SAMPLES_PER_SIDE; sampleZ++) {
                int blockX = zoneStartX + ((sampleX * 2 + 1) * zoneSize) / (BIOME_SAMPLES_PER_SIDE * 2);
                int blockZ = zoneStartZ + ((sampleZ * 2 + 1) * zoneSize) / (BIOME_SAMPLES_PER_SIDE * 2);
                int surfaceY = world.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, blockX, blockZ) - 1;
                BlockPos samplePos = new BlockPos(blockX, Math.max(world.getMinY(), surfaceY), blockZ);
                WeatherZone.WeatherType resolved = BiomeWeatherRules.resolveWeather(world.getBiome(samplePos), requested);
                weatherCounts.merge(resolved, 1, Integer::sum);
            }
        }

        return weatherCounts.entrySet().stream()
                .max(Comparator.<Map.Entry<WeatherZone.WeatherType, Integer>>comparingInt(Map.Entry::getValue)
                        .thenComparing(entry -> entry.getKey() == requested))
                .map(Map.Entry::getKey)
                .orElse(requested);
    }

    private static int randomDuration(WeatherZone.WeatherType type) {
        if (type == WeatherZone.WeatherType.CLEAR) {
            return spread(LocalWeatherConfig.clearTicksMin(), LocalWeatherConfig.clearTicksMax());
        }
        return spread(LocalWeatherConfig.wetTicksMin(), LocalWeatherConfig.wetTicksMax());
    }

    /**
     * A tick count somewhere in [min, max).
     *
     * The bounds come from the config, where a max equal to its min is a
     * legitimate way to ask for a fixed span — and {@code Random.nextInt}
     * rejects a bound of zero, so that case returns the minimum instead.
     */
    private static int spread(int min, int max) {
        return max > min ? min + RANDOM.nextInt(max - min) : min;
    }

    // -------------------------------------------------------------------------
    // Network Sync
    // -------------------------------------------------------------------------

    public static void markDirty(ResourceKey<Level> worldKey, long zoneKey) {
        DIRTY_ZONES.computeIfAbsent(worldKey, k -> Collections.synchronizedSet(new HashSet<>()))
                .add(zoneKey);
    }

    private static void broadcastAllDirtyZones(MinecraftServer server, boolean sendWind) {
        for (ServerLevel world : server.getAllLevels()) {
            ResourceKey<Level> worldKey = world.dimension();
            Set<Long> dirty = DIRTY_ZONES.remove(worldKey);
            Map<Long, WeatherZone> zones = WORLD_ZONES.get(worldKey);
            if (dirty == null || zones == null) continue;

            for (long zoneKey : dirty) {
                WeatherZone zone = zones.get(zoneKey);
                if (zone == null) continue;
                sendZoneToNearbyPlayers(world, zone);
            }
        }

        syncPlayersZones(server, sendWind);
    }

    /**
     * Send zone weather update to all players whose current zone matches this zone.
     */
    private static void sendZoneToNearbyPlayers(ServerLevel world, WeatherZone zone) {
        for (ServerPlayer player : world.players()) {
            ChunkPos chunkPos = player.chunkPosition();
            int pZoneX = chunkPos.x() >> 4;
            int pZoneZ = chunkPos.z() >> 4;

            // Match the radius the client is sent on arrival and keeps cached. At
            // radius 1 a zone further out that changed weather was never pushed,
            // so distant storms stayed stale until the player crossed a zone
            // boundary — audible and lit, but with no clouds drawn.
            if (Math.abs(pZoneX - zone.getZoneX()) <= CLIENT_ZONE_RADIUS
                    && Math.abs(pZoneZ - zone.getZoneZ()) <= CLIENT_ZONE_RADIUS) {
                sync.sendZone(player, zone);
            }
        }
    }

    /**
     * Every sync interval, push each player their current zone and all nearby zones.
     * Sends a 5×5 grid (2 zones out) so the client can detect distant storms
     * and render approaching cloud/sky/fog effects.
     */
    private static void syncPlayersZones(MinecraftServer server, boolean sendWind) {
        double windX = WindState.getWindDirX();
        double windZ = WindState.getWindDirZ();
        Set<UUID> onlinePlayers = new HashSet<>();

        for (ServerLevel world : server.getAllLevels()) {
            for (ServerPlayer player : world.players()) {
                UUID playerId = player.getUUID();
                onlinePlayers.add(playerId);
                ChunkPos chunkPos = player.chunkPosition();
                int centerZoneX = chunkPos.x() >> 4;
                int centerZoneZ = chunkPos.z() >> 4;
                PlayerZonePosition position = new PlayerZonePosition(world.dimension(), centerZoneX, centerZoneZ);
                boolean enteredNewZone = !position.equals(PLAYER_ZONE_POSITIONS.put(playerId, position));

                if (sendWind || enteredNewZone) {
                    sync.sendWind(player, windX, windZ);
                }

                if (enteredNewZone) {
                    sendNearbyZones(player, world, centerZoneX, centerZoneZ);
                }
            }
        }

        PLAYER_ZONE_POSITIONS.keySet().retainAll(onlinePlayers);
    }

    private static void sendNearbyZones(ServerPlayer player, ServerLevel world, int centerZoneX, int centerZoneZ) {
        for (int dx = -CLIENT_ZONE_RADIUS; dx <= CLIENT_ZONE_RADIUS; dx++) {
            for (int dz = -CLIENT_ZONE_RADIUS; dz <= CLIENT_ZONE_RADIUS; dz++) {
                WeatherZone zone = getOrCreateZone(world, centerZoneX + dx, centerZoneZ + dz);
                sync.sendZone(player, zone);
            }
        }
    }

    /**
     * Whether anything is falling at a column: the zone has wet weather, snow
     * included, or a storm cell's core is overhead. This answers for vanilla's
     * own weather checks — snow layering, cauldrons, the {@code weather_check}
     * condition — which otherwise read the one world-wide rain flag this mod
     * keeps off.
     */
    public static boolean isPrecipitatingAt(ServerLevel world, double x, double z) {
        WeatherZone zone = getZone(world, zoneOf(x), zoneOf(z));
        if (zone != null && zone.getCurrentWeather() != WeatherZone.WeatherType.CLEAR) return true;
        return StormCellManager.getCellAt(world, x, z) != null;
    }

    /** As {@link #isPrecipitatingAt}, for thunder: a thundery zone, or under a storm cell's core. */
    public static boolean isThunderingAt(ServerLevel world, double x, double z) {
        WeatherZone zone = getZone(world, zoneOf(x), zoneOf(z));
        if (zone != null && zone.getCurrentWeather() == WeatherZone.WeatherType.THUNDER) return true;
        return StormCellManager.getCellAt(world, x, z) != null;
    }

    /** Block coordinate to zone coordinate: block, then chunk, then zone. */
    private static int zoneOf(double blockCoord) {
        return ((int) Math.floor(blockCoord) >> 4) >> 4;
    }

    /**
     * Vanilla clears its weather when a night is slept through. The zones are
     * the weather now, so do the same around everyone who slept: every wet zone
     * in their view turns clear, and the storm cells over it go. Held back,
     * like vanilla's, by the weather-cycle gamerule. Called while the sleepers
     * are still in bed, just before vanilla wakes them.
     */
    public static void clearWeatherAfterSleep(ServerLevel world) {
        if (!weatherAdvances(world)) return;
        for (ServerPlayer player : world.players()) {
            if (!player.isSleeping()) continue;
            ChunkPos c = player.chunkPosition();
            int centerX = c.x() >> 4;
            int centerZ = c.z() >> 4;
            for (int dx = -CLIENT_ZONE_RADIUS; dx <= CLIENT_ZONE_RADIUS; dx++) {
                for (int dz = -CLIENT_ZONE_RADIUS; dz <= CLIENT_ZONE_RADIUS; dz++) {
                    WeatherZone zone = getZone(world, centerX + dx, centerZ + dz);
                    if (zone != null && zone.getTargetWeather() != WeatherZone.WeatherType.CLEAR) {
                        WeatherZone.WeatherType clear = WeatherZone.WeatherType.CLEAR;
                        forceWeatherAt(world, centerX + dx, centerZ + dz, clear, randomDuration(clear));
                    }
                }
            }
            StormCellManager.clearNear(world, player.getX(), player.getZ(),
                    (CLIENT_ZONE_RADIUS + 1) * CHUNKS_PER_ZONE * 16.0);
        }
    }

    /** Zones held for a dimension, and how many of them are dormant. For {@code /localweather}. */
    public static int[] zoneCounts(ServerLevel world) {
        Map<Long, WeatherZone> zones = zonesFor(world.dimension());
        int idle = 0;
        for (WeatherZone zone : zones.values()) {
            if (zone.isDormant()) idle++;
        }
        return new int[]{zones.size(), idle};
    }

    // -------------------------------------------------------------------------
    // Session & persistence
    // -------------------------------------------------------------------------

    /**
     * Make sure the static state belongs to {@code server}, starting a new
     * session from that world's save if it does not. A new server instance is a
     * new world: a dedicated server starting, or a different save opened in
     * singleplayer.
     */
    private static void ensureSession(MinecraftServer server) {
        if (server == null || sessionServer.get() == server) return;

        WORLD_ZONES.clear();
        DIRTY_ZONES.clear();
        PLAYER_ZONE_POSITIONS.clear();
        StormCellManager.clearAll();
        WindState.reset();
        syncTimer = 0;
        windSyncTimer = 0;

        ZoneStore.Snapshot saved = ZoneStore.load(worldDir(server));
        restoredZones = new HashMap<>(saved.zones);
        if (saved.hasWind) {
            WindState.restore(saved.windAngle, saved.windTarget, saved.windTicksUntilShift);
        }
        sessionServer = new WeakReference<>(server);

        if (saved.zoneCount() > 0) {
            LOGGER.info("[LocalWeather] Restored {} zones across {} dimension(s) from {}",
                    saved.zoneCount(), saved.zones.size(), ZoneStore.FILE_NAME);
        }
    }

    /**
     * A dimension's zones, picking up whatever was saved for it the first time
     * it is asked for.
     */
    private static Map<Long, WeatherZone> zonesFor(ResourceKey<Level> key) {
        return WORLD_ZONES.computeIfAbsent(key, k -> {
            Map<Long, WeatherZone> restored = restoredZones.remove(dimensionId(k));
            return restored != null ? new ConcurrentHashMap<>(restored) : new ConcurrentHashMap<>();
        });
    }

    /**
     * Write every zone to the world folder. Called from inside vanilla's own
     * world save, so it runs on autosave, {@code /save-all} and shutdown, and
     * the file is always consistent with the game time saved beside it.
     */
    public static void save(MinecraftServer server) {
        if (server == null || sessionServer.get() != server) return;

        Map<String, Map<Long, WeatherZone>> out = new HashMap<>();
        for (Map.Entry<ResourceKey<Level>, Map<Long, WeatherZone>> e : WORLD_ZONES.entrySet()) {
            out.put(dimensionId(e.getKey()), e.getValue());
        }
        // A dimension nobody has visited this session still holds what was
        // loaded for it; leaving it out would erase it on the next save.
        for (Map.Entry<String, Map<Long, WeatherZone>> e : restoredZones.entrySet()) {
            out.putIfAbsent(e.getKey(), e.getValue());
        }
        ZoneStore.save(worldDir(server), out, server.overworld().getGameTime());
    }

    private static String dimensionId(ResourceKey<Level> key) {
        return key.identifier().toString();
    }

    private static Path worldDir(MinecraftServer server) {
        return server.getWorldPath(LevelResource.ROOT);
    }

    // -------------------------------------------------------------------------
    // Utility
    // -------------------------------------------------------------------------

    private static long pack(int x, int z) {
        return ((long) x << 32) | (z & 0xFFFFFFFFL);
    }

    private static int unpackX(long packed) {
        return (int) (packed >> 32);
    }

    private static int unpackZ(long packed) {
        return (int) (packed & 0xFFFFFFFFL);
    }

    /** Clear all zones for a world (e.g. on world unload). */
    public static void clearWorld(ResourceKey<Level> worldKey) {
        WORLD_ZONES.remove(worldKey);
        DIRTY_ZONES.remove(worldKey);
        StormCellManager.clearWorld(worldKey);
        PLAYER_ZONE_POSITIONS.entrySet().removeIf(entry -> entry.getValue().worldKey().equals(worldKey));
    }

    /**
     * Force a zone to a specific weather state immediately.
     */
    public static void forceWeatherAt(ServerLevel world, int zoneX, int zoneZ, WeatherZone.WeatherType weather, int duration) {
        WeatherZone zone = getOrCreateZone(world, zoneX, zoneZ);
        zone.forceWeather(weather, duration);
        // Forced from a console or command block with no player near: the zone is
        // dormant, and the new duration should run from now rather than from
        // whenever everyone left, or it is spent before anyone arrives.
        if (zone.isDormant()) zone.markDormant(world.getGameTime());
        long zoneKey = pack(zoneX, zoneZ);
        markDirty(world.dimension(), zoneKey);

        for (ServerPlayer player : world.players()) {
            ChunkPos chunkPos = player.chunkPosition();
            int pZoneX = chunkPos.x() >> 4;
            int pZoneZ = chunkPos.z() >> 4;
            if (Math.abs(pZoneX - zoneX) <= CLIENT_ZONE_RADIUS
                    && Math.abs(pZoneZ - zoneZ) <= CLIENT_ZONE_RADIUS) {
                sync.sendZone(player, zone);
            }
        }
    }

    private record PlayerZonePosition(ResourceKey<Level> worldKey, int zoneX, int zoneZ) {}
}
