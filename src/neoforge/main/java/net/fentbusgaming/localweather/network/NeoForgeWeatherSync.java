package net.fentbusgaming.localweather.network;

import net.fentbusgaming.localweather.weather.StormCell;
import net.fentbusgaming.localweather.weather.WeatherSync;
import net.fentbusgaming.localweather.weather.WeatherZone;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;

/**
 * NeoForge's carrier for the payloads defined in {@link WeatherPayloads}.
 *
 * The payloads are vanilla types shared with Fabric, so the wire format is
 * identical on both loaders and only the send call differs.
 */
public final class NeoForgeWeatherSync implements WeatherSync {

    @Override
    public void sendZone(ServerPlayer player, WeatherZone zone) {
        send(player, new WeatherPayloads.WeatherUpdatePayload(
                zone.getCurrentWeather().ordinal(),
                zone.getTargetWeather().ordinal(),
                zone.getTransitionProgress(),
                zone.getZoneX(),
                zone.getZoneZ()
        ));
    }

    @Override
    public void sendWind(ServerPlayer player, double windDirX, double windDirZ) {
        send(player,
                new WeatherPayloads.WindUpdatePayload((float) windDirX, (float) windDirZ));
    }

    @Override
    public void sendStormCell(ServerPlayer player, StormCell cell) {
        send(player, new WeatherPayloads.StormCellPayload(
                cell.getId(),
                cell.getX(),
                cell.getZ(),
                (float) cell.getVelX(),
                (float) cell.getVelZ(),
                cell.getRadius(),
                cell.getIntensity()
        ));
    }

    /**
     * The payloads are registered as optional, so a player without the mod
     * can join. Their client never registered these channels, and NeoForge
     * refuses to send a payload over a channel the other side lacks, so they
     * are skipped: such a player has nothing to draw the weather with anyway.
     */
    private static void send(ServerPlayer player, CustomPacketPayload payload) {
        if (player.connection.hasChannel(payload)) {
            PacketDistributor.sendToPlayer(player, payload);
        }
    }
}
