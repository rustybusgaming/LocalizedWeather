package net.fentbusgaming.localweather.network;

import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fentbusgaming.localweather.LocalWeatherMod;
import net.fentbusgaming.localweather.weather.StormAltitude;
import net.fentbusgaming.localweather.weather.WeatherZone;
import net.fentbusgaming.localweather.weather.WeatherZoneManager;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.world.ClientWorld;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Handles incoming weather update packets on the client side.
 *
 * Stores weather data for multiple zones (current + neighbors) and blends
 * rain/thunder gradients based on the player's position relative to zone
 * boundaries. Also computes a "storm direction" vector so cloud/sky/fog
 * mixins can darken toward approaching storms.
 */
@Environment(EnvType.CLIENT)
public final class ClientWeatherHandler {

    /** Zone size in blocks (must match server). */
    private static final int ZONE_SIZE_BLOCKS = WeatherZoneManager.CHUNKS_PER_ZONE * 16; // 256

    /** How fast the client gradient chases its target per tick. */
    private static final float GRADIENT_SPEED = 0.03f;

    /** Zone data received from the server, keyed by packed(zoneX, zoneZ). */
    private static final Map<Long, ZoneState> ZONE_STATES = new ConcurrentHashMap<>();

    /** The blended weather type the mixin should use for precipitation type. */
    private static WeatherZone.WeatherType currentZoneWeather = WeatherZone.WeatherType.CLEAR;

    /** Smooth gradient targets computed from zone blending. */
    private static float targetRainGradient = 0f;
    private static float targetThunderGradient = 0f;

    /**
     * Normalized direction (XZ) pointing toward the nearest/strongest storm.
     * (0,0) if no storm nearby or if the player is inside the storm.
     */
    private static double stormDirX = 0;
    private static double stormDirZ = 0;

    /** Storm intensity in the storm direction (0 = no storm nearby, 1 = heavy). */
    private static float stormIntensity = 0f;

    /** Smoothed versions of the above for rendering. */
    private static double smoothStormDirX = 0;
    private static double smoothStormDirZ = 0;
    private static float smoothStormIntensity = 0f;

    /**
     * How much of the weather reaches the player's height: 1 under the storm
     * deck, 0 once they have climbed above it and the sky is clear.
     */
    private static float altitudeVisibility = 1f;

    /** Wind direction from server. */
    private static double windDirX = 1.0;
    private static double windDirZ = 0.0;

    /** The world whose zone cache is currently being rendered. */
    /**
     * Whether vanilla's cloud layer is currently hidden in favour of the storm
     * deck. Swapped with hysteresis, and only once the storm deck is dense
     * enough to have covered the sky anyway, so the changeover is not a visible
     * pop. Vanilla clouds are global, so this is all-or-nothing.
     */
    private static boolean hidingVanillaClouds = false;
    private static final float HIDE_CLOUDS_ABOVE = 0.85f;
    private static final float SHOW_CLOUDS_BELOW = 0.75f;

    private static ClientWorld activeWorld;

    private ClientWeatherHandler() {}

    // -------------------------------------------------------------------------
    // State per zone
    // -------------------------------------------------------------------------

    public static final class ZoneState {
        public final WeatherZone.WeatherType currentWeather;
        public final WeatherZone.WeatherType targetWeather;
        public float transitionProgress;
        public final int zoneX, zoneZ;

        ZoneState(WeatherZone.WeatherType currentWeather, WeatherZone.WeatherType targetWeather,
                  float transitionProgress, int zoneX, int zoneZ) {
            this.currentWeather = currentWeather;
            this.targetWeather = targetWeather;
            this.transitionProgress = transitionProgress;
            this.zoneX = zoneX;
            this.zoneZ = zoneZ;
        }

        void advanceTransition() {
            if (currentWeather != targetWeather && transitionProgress < 1.0f) {
                transitionProgress = Math.min(1.0f, transitionProgress + WeatherZone.TRANSITION_SPEED);
            }
        }

        public float getWeatherIntensity(WeatherZone.WeatherType weather) {
            float currentIntensity = currentWeather == weather ? 1.0f : 0.0f;
            float targetIntensity = targetWeather == weather ? 1.0f : 0.0f;
            return currentIntensity + (targetIntensity - currentIntensity) * transitionProgress;
        }

        public float getRainIntensity() {
            return isWet(currentWeather) * (1.0f - transitionProgress)
                    + isWet(targetWeather) * transitionProgress;
        }

        public float getThunderIntensity() {
            return getWeatherIntensity(WeatherZone.WeatherType.THUNDER);
        }

        public WeatherZone.WeatherType getRenderableWeather() {
            if (targetWeather != WeatherZone.WeatherType.CLEAR
                    && (currentWeather == WeatherZone.WeatherType.CLEAR || transitionProgress >= 0.5f)) {
                return targetWeather;
            }
            return currentWeather != WeatherZone.WeatherType.CLEAR ? currentWeather : targetWeather;
        }
    }

    // -------------------------------------------------------------------------
    // Registration
    // -------------------------------------------------------------------------

    public static void register() {
        ClientPlayNetworking.registerGlobalReceiver(
                WeatherPackets.WeatherUpdatePayload.ID,
                (payload, context) -> {
                    followWorld(MinecraftClient.getInstance().world);
                    WeatherZone.WeatherType[] values = WeatherZone.WeatherType.values();
                    int currentOrdinal = payload.currentWeatherOrdinal();
                    int targetOrdinal = payload.targetWeatherOrdinal();
                    if (currentOrdinal < 0 || currentOrdinal >= values.length
                            || targetOrdinal < 0 || targetOrdinal >= values.length) {
                        LocalWeatherMod.LOGGER.warn("[LocalWeather] Invalid weather update: {} -> {}", currentOrdinal, targetOrdinal);
                        return;
                    }
                    WeatherZone.WeatherType currentWeather = values[currentOrdinal];
                    WeatherZone.WeatherType targetWeather = values[targetOrdinal];
                    float progress = Math.clamp(payload.transitionProgress(), 0.0f, 1.0f);
                    int zx = payload.zoneX();
                    int zz = payload.zoneZ();

                    long key = pack(zx, zz);
                    ZONE_STATES.put(key, new ZoneState(currentWeather, targetWeather, progress, zx, zz));
                }
        );

        ClientPlayNetworking.registerGlobalReceiver(
                WeatherPackets.WindUpdatePayload.ID,
                (payload, context) -> {
                    windDirX = payload.windDirX();
                    windDirZ = payload.windDirZ();
                }
        );

        ClientTickEvents.END_CLIENT_TICK.register(ClientWeatherHandler::onClientTick);
        LocalWeatherMod.LOGGER.info("[LocalWeather] Client weather handler registered.");
    }

    /**
     * Drop the zone cache when the player is in a different world from the
     * one it was filled for: a join, a dimension change, a respawn into a new
     * level. Called from the update handler as well as the tick, because the
     * packet that creates the new level and the first zone updates for it can
     * be handled in the same frame, before any tick runs. Clearing only from
     * the tick then threw those updates away, and an unchanged zone is not
     * sent again until the player crosses into another zone.
     */
    private static void followWorld(ClientWorld world) {
        if (world == activeWorld) return;
        activeWorld = world;
        ZONE_STATES.clear();
        hidingVanillaClouds = false;
        currentZoneWeather = WeatherZone.WeatherType.CLEAR;
        targetRainGradient = 0.0f;
        targetThunderGradient = 0.0f;
    }

    // -------------------------------------------------------------------------
    // Per-tick smooth blending
    // -------------------------------------------------------------------------

    private static void onClientTick(MinecraftClient client) {
        ClientWorld world = client.world;
        followWorld(world);
        if (world == null || client.player == null) return;

        ZONE_STATES.values().forEach(ZoneState::advanceTransition);

        double playerX = client.player.getX();
        double playerZ = client.player.getZ();

        int playerZoneX = floorDiv((int) Math.floor(playerX), ZONE_SIZE_BLOCKS);
        int playerZoneZ = floorDiv((int) Math.floor(playerZ), ZONE_SIZE_BLOCKS);

        float fracX = (float) ((playerX - (double) playerZoneX * ZONE_SIZE_BLOCKS) / ZONE_SIZE_BLOCKS);
        float fracZ = (float) ((playerZ - (double) playerZoneZ * ZONE_SIZE_BLOCKS) / ZONE_SIZE_BLOCKS);

        // Bilinear blend for rain/thunder gradients (immediate zone + neighbors)
        int baseX = (fracX < 0.5f) ? playerZoneX - 1 : playerZoneX;
        int baseZ = (fracZ < 0.5f) ? playerZoneZ - 1 : playerZoneZ;
        float tx = (fracX < 0.5f) ? fracX + 0.5f : fracX - 0.5f;
        float tz = (fracZ < 0.5f) ? fracZ + 0.5f : fracZ - 0.5f;

        targetRainGradient = bilerp(
                zoneRainLevel(baseX, baseZ), zoneRainLevel(baseX + 1, baseZ),
                zoneRainLevel(baseX, baseZ + 1), zoneRainLevel(baseX + 1, baseZ + 1), tx, tz);
        targetThunderGradient = bilerp(
                zoneThunderLevel(baseX, baseZ), zoneThunderLevel(baseX + 1, baseZ),
                zoneThunderLevel(baseX, baseZ + 1), zoneThunderLevel(baseX + 1, baseZ + 1), tx, tz);

        // A moving single-cell thunderstorm carries its own rain: while its core
        // is overhead it drives the gradient regardless of the zone underneath.
        float cellRain = ClientStormCellHandler.getCoreIntensityAt(playerX, playerZ);
        if (cellRain > 0.0f) {
            targetRainGradient = Math.max(targetRainGradient, cellRain);
            targetThunderGradient = Math.max(targetThunderGradient, cellRain);
        }

        // Update current zone weather type for precipitation mixin
        ZoneState center = ZONE_STATES.get(pack(playerZoneX, playerZoneZ));
        currentZoneWeather = (center != null) ? center.getRenderableWeather() : WeatherZone.WeatherType.CLEAR;

        ZONE_STATES.values().removeIf(state -> Math.abs(state.zoneX - playerZoneX) > 3
            || Math.abs(state.zoneZ - playerZoneZ) > 3);

        // Compute storm direction: weighted average direction toward all nearby stormy zones
        computeStormDirection(playerX, playerZ, playerZoneX, playerZoneZ);

        // Above the storm deck the weather is underneath the player: no rain
        // falls on them and the sky overhead is clear. Thunder can still be
        // heard from below; only what the player sees and is rained on fades.
        altitudeVisibility = StormAltitude.weatherVisibility(client.player.getY());
        targetRainGradient *= altitudeVisibility;
        targetThunderGradient *= altitudeVisibility;
        if (altitudeVisibility <= 0.0f) currentZoneWeather = WeatherZone.WeatherType.CLEAR;

        if (hidingVanillaClouds) {
            if (targetRainGradient < SHOW_CLOUDS_BELOW) hidingVanillaClouds = false;
        } else if (targetRainGradient > HIDE_CLOUDS_ABOVE) {
            hidingVanillaClouds = true;
        }

        // Smoothly chase gradients
        float currentRain = world.getRainGradient(1.0f);
        float currentThunder = world.getThunderGradient(1.0f);
        world.setRainGradient(smoothStep(currentRain, targetRainGradient, GRADIENT_SPEED));
        world.setThunderGradient(smoothStep(currentThunder, targetThunderGradient, GRADIENT_SPEED));
    }

    /**
     * Scan all known zones in a radius and compute a weighted direction
     * vector pointing toward storms. Closer/stronger storms have more weight.
     */
    private static void computeStormDirection(double playerX, double playerZ,
                                               int playerZoneX, int playerZoneZ) {
        double dirX = 0, dirZ = 0;
        float totalWeight = 0;
        float maxIntensity = 0;

        // Scan all known zones (server sends up to 5x5 = 25 zones)
        for (ZoneState state : ZONE_STATES.values()) {
            float rain = zoneRainLevelRaw(state);
            if (rain <= 0) continue;

            // Center of this zone in world coords
            double zoneCenterX = (state.zoneX + 0.5) * ZONE_SIZE_BLOCKS;
            double zoneCenterZ = (state.zoneZ + 0.5) * ZONE_SIZE_BLOCKS;

            double dx = zoneCenterX - playerX;
            double dz = zoneCenterZ - playerZ;
            double dist = Math.sqrt(dx * dx + dz * dz);

            if (dist < 1.0) {
                // Player is inside this storm zone
                maxIntensity = Math.max(maxIntensity, rain);
                continue;
            }

            // Weight: stronger and closer storms pull harder.
            // Falls off with distance, maxes out at ~2 zones away.
            float weight = rain / (float) (1.0 + dist / ZONE_SIZE_BLOCKS);
            dirX += (dx / dist) * weight;
            dirZ += (dz / dist) * weight;
            totalWeight += weight;
            maxIntensity = Math.max(maxIntensity, rain * Math.max(0f, 1f - (float)(dist / (ZONE_SIZE_BLOCKS * 3.0))));
        }

        // Normalize direction
        double len = Math.sqrt(dirX * dirX + dirZ * dirZ);
        if (len > 0.001 && totalWeight > 0) {
            stormDirX = dirX / len;
            stormDirZ = dirZ / len;
            stormIntensity = Math.min(1f, maxIntensity);
        } else {
            stormDirX = 0;
            stormDirZ = 0;
            stormIntensity = maxIntensity; // inside storm, no direction
        }

        // Smooth the direction and intensity
        smoothStormDirX += (stormDirX - smoothStormDirX) * 0.05;
        smoothStormDirZ += (stormDirZ - smoothStormDirZ) * 0.05;
        smoothStormIntensity += (stormIntensity - smoothStormIntensity) * 0.04f;
    }

    // -------------------------------------------------------------------------
    // Zone weather → gradient values
    // -------------------------------------------------------------------------

    private static float zoneRainLevelRaw(ZoneState state) {
        return state != null ? state.getRainIntensity() : 0.0f;
    }

    private static float zoneRainLevel(int zoneX, int zoneZ) {
        return zoneRainLevelRaw(ZONE_STATES.get(pack(zoneX, zoneZ)));
    }

    private static float zoneThunderLevel(int zoneX, int zoneZ) {
        ZoneState state = ZONE_STATES.get(pack(zoneX, zoneZ));
        return state != null ? state.getThunderIntensity() : 0.0f;
    }

    private static float isWet(WeatherZone.WeatherType weather) {
        return weather == WeatherZone.WeatherType.RAIN
                || weather == WeatherZone.WeatherType.THUNDER
                || weather == WeatherZone.WeatherType.SNOW
                || weather == WeatherZone.WeatherType.HAIL ? 1.0f : 0.0f;
    }

    // -------------------------------------------------------------------------
    // Directional darkening for cloud/sky/fog mixins
    // -------------------------------------------------------------------------

    /**
     * Returns a darkening factor (0.0 = no darkening, up to ~0.6 = very dark)
     * for a given view direction, based on how much that direction faces toward
     * the approaching storm. Used by cloud/sky/fog mixins.
     *
     * @param viewDirX normalized X component of view direction (in world XZ plane)
     * @param viewDirZ normalized Z component of view direction
     */
    public static float getDirectionalDarkening(double viewDirX, double viewDirZ) {
        if (smoothStormIntensity < 0.01f) return 0f;

        // Dot product: how much the view direction faces the storm
        double dot = viewDirX * smoothStormDirX + viewDirZ * smoothStormDirZ;

        // Only darken when looking toward the storm (dot > 0)
        // Use a wide cone: (dot+0.3) so some darkening even at 90 degrees
        float facing = Math.max(0f, (float) (dot + 0.3) / 1.3f);

        return facing * smoothStormIntensity * altitudeVisibility * 0.55f;
    }

    /**
     * Returns an overall storm proximity darkening factor (non-directional)
     * for when the player is near or inside a storm. Used for ambient sky tint.
     */
    public static float getStormProximityDarkening() {
        return smoothStormIntensity * altitudeVisibility * 0.3f;
    }

    /**
     * Returns how dark the sky/clouds should be based on the actual rain the
     * player is experiencing (blended across zone boundaries). 0 = clear, 1 = full storm.
     * This drives the primary sky override — much stronger than proximity darkening.
     */
    public static float getRainDarkening() {
        return targetRainGradient;
    }

    /**
     * Returns the thunder level for extra-dark sky during thunderstorms.
     */
    public static float getThunderDarkening() {
        return targetThunderGradient;
    }

    // -------------------------------------------------------------------------
    // Math helpers
    // -------------------------------------------------------------------------

    private static float bilerp(float v00, float v10, float v01, float v11, float tx, float tz) {
        float top    = v00 + (v10 - v00) * tx;
        float bottom = v01 + (v11 - v01) * tx;
        return top + (bottom - top) * tz;
    }

    private static float smoothStep(float current, float target, float speed) {
        float diff = target - current;
        if (Math.abs(diff) < speed) return target;
        return current + Math.signum(diff) * speed;
    }

    private static int floorDiv(int a, int b) {
        return Math.floorDiv(a, b);
    }

    static long pack(int x, int z) {
        return ((long) x << 32) | (z & 0xFFFFFFFFL);
    }

    // -------------------------------------------------------------------------
    // Public accessors
    // -------------------------------------------------------------------------

    public static Map<Long, ZoneState> getZoneStates() {
        return ZONE_STATES;
    }

    public static WeatherZone.WeatherType getCurrentZoneWeather() {
        return currentZoneWeather;
    }

    public static float getTargetRainGradient() {
        return targetRainGradient;
    }

    public static float getTargetThunderGradient() {
        return targetThunderGradient;
    }

    public static double getSmoothedStormDirX() {
        return smoothStormDirX;
    }

    public static double getSmoothedStormDirZ() {
        return smoothStormDirZ;
    }

    public static float getSmoothedStormIntensity() {
        return smoothStormIntensity;
    }

    /** True while vanilla's cloud layer should be skipped for the storm deck. */
    public static boolean isHidingVanillaClouds() {
        return hidingVanillaClouds;
    }

    public static double getWindDirX() {
        return windDirX;
    }

    public static double getWindDirZ() {
        return windDirZ;
    }
}
