<div align="center">

<img src="src/main/resources/assets/localweather/icon.png" alt="Localized Weather" width="128">

# Localized Weather

**Weather stops being a switch and starts being a place.**

Rain, snow, hail and thunderstorms happen independently across the world — you can stand in sunshine and watch a storm roll in over the hills.

[![Build](https://github.com/rustybusgaming/LocalizedWeather/actions/workflows/build.yml/badge.svg)](https://github.com/rustybusgaming/LocalizedWeather/actions/workflows/build.yml)
[![Minecraft](https://img.shields.io/badge/Minecraft-1.21.9%20%E2%80%93%2026.4-brightgreen)](https://www.minecraft.net/)
[![Loader](https://img.shields.io/badge/loader-Fabric%20%7C%20Quilt%20%7C%20NeoForge%20%7C%20Forge-dbd0b4)](https://fabricmc.net/)
[![Java](https://img.shields.io/badge/Java-21%20%7C%2025-orange)](https://adoptium.net/)
[![License](https://img.shields.io/badge/license-MIT-blue)](LICENSE)

</div>

---

## What it does

Vanilla Minecraft has one weather state for the entire world. Localized Weather replaces it with a grid of **256×256 block zones**, each rolling its own weather on its own schedule — then blends the seams so you never see a hard edge.

The result is weather with geography. Storms have a place they *are*, a direction they came from, and a direction they are going.

## Features

|     | Feature | What you actually see |
| :-: | ------- | --------------------- |
| 🗺️ | **Localized zones** | Every 256×256 block zone runs its own weather independently |
| ⛈️ | **Moving thunderstorm cells** | Single-cell storms drift along the wind, grow, and dissipate on their own life span |
| 🌧️ | **Rain wall & rain bands** | A leaning curtain of rain hangs under each storm core, with trailing bands arcing behind it — and it stays drawn when the storm is far away |
| 🌾 | **Biome-aware rules** | Biomes without precipitation stay dry, cold biomes turn rain into snow, and each zone is decided from a 5×5 surface sample so one desert patch doesn't dry out a whole zone |
| 🧊 | **Hailstorms** | Occasional icy squalls with custom falling hail particles |
| 🌬️ | **Wind-driven fronts** | A global wind direction slowly rotates; weather propagates from upwind neighbours |
| 🎚️ | **Seamless transitions** | Rain, fog and sky colour blend bilinearly across zone boundaries over 20 seconds |
| ☁️ | **Storm clouds** | Blocky, Minecraft-style cloud layers over stormy zones, visible from far off |
| 🌑 | **Directional darkening** | Sky, fog and clouds darken *toward* the approaching storm, not uniformly |
| 🔊 | **Directional thunder** | Thunder plays from the bearing of the storm, with proximity-based volume |
| 🧩 | **Renderer-friendly** | Drives Minecraft's own cloud renderer instead of replacing it, so mods like VulkanMod still work |
| ⚙️ | **Configurable** | Weather lengths, lightning, storm-cell count, and whether vanilla weather runs alongside — one properties file, same on every loader |
| 💾 | **Saved with the world** | Zone weather and the wind are saved alongside the world, so a restart picks up the storm where it left off |

## How it works

Weather happens automatically, with no commands to learn. The durations below
are the defaults; a server can change them in the [config file](#configuration).
`/localweather` shows the weather where you stand, how long it has left, which
way the wind is blowing from and the nearest storm cell. Any player can run it.
`/gamerule doWeatherCycle false` (`advance_weather` on 1.21.11 and 26.x) holds
every zone's weather where it is, as it does vanilla's.
Thunder in your zone lets you sleep through the day, as a vanilla thunderstorm
does, and sleeping through the night clears the weather around you.

| Phase | Duration | Notes |
| ----- | -------- | ----- |
| Clear skies | 10 min – 2.5 h | Then a chance of weather rolls |
| Rain / hail / storm | 10 – 20 min | Before the zone clears again |
| Zone transitions | 20 s | Blended across the boundary, never a hard cut |
| Wind shift | every 2.5 – 10 min | Slowly rotates; fronts follow it |

A zone that turns thundery spawns a **storm cell** — a travelling core 70–130 blocks across that lives for 4–10 minutes, moves at roughly 3–6 blocks per second, and carries its rain wall and rain bands with it. When the core passes over you, the rain arrives with the wall and leaves once it has gone by.

Zones remember their weather. Walk away from a storm and it keeps its place;
come back later and it is either still raining or has blown over in the time
you were gone — never quietly re-rolled because nobody was watching.

They are also saved with the world, in `localweather_zones.dat` next to
`level.dat`, on every autosave, `/save-all` and shutdown. Minecraft's clock
stops while the server is off, and so does the weather: a storm with five
minutes left when the server stopped has five minutes left when it comes back.

Storms further away than the fog horizon are not culled. Their geometry is projected onto the horizon at unchanged apparent size, so a thunderstorm several zones out is still visible as a rain wall on the skyline.

## Requirements

- Minecraft **1.21.9 – 1.21.11**, or **26.1 – 26.4** (see the version table below)
- **Fabric Loader 0.19.2+** on 1.21.x, **0.19.5+** on 26.1 – 26.3, **0.20+** on 26.4
- **Fabric API**
- Java 21 on 1.21.x, Java 25 on 26.x

## Installation

1. Install [Fabric Loader](https://fabricmc.net/use/installer/) and [Fabric API](https://modrinth.com/mod/fabric-api) — or NeoForge, which needs neither
2. Drop the jar matching your Minecraft version and loader into your `mods` folder
3. Launch the game — the weather takes it from there

Jars are named `localweather-<mod version>+<Minecraft version>[-loader].jar`.
A plain name is the Fabric build; `-quilt`, `-neoforge` and `-forge` are the others.
For example, on Minecraft 26.1.2: `localweather-1.5.0+26.1.2.jar` for Fabric,
`localweather-1.5.0+26.1.2-neoforge.jar` for NeoForge.

**Optional:** [Mod Menu](https://modrinth.com/mod/modmenu) for in-game mod info.

### On a server: do players need it?

Install it on the server. Players can choose whether to install it too: anyone
can join without it, on Fabric, NeoForge and Forge alike.

| | With the mod | Without the mod |
| --- | :-: | :-: |
| Can join the server | ✅ | ✅ |
| Sees rain, snow, hail, storm clouds and the darker sky | ✅ | ❌ clear sky |
| Sees and hears lightning in thunderstorms | ✅ | ✅ |
| Weather affects the world (fires go out, cauldrons fill, snow settles) | ✅ | ✅ |
| `/localweather` shows the weather where you stand | ✅ | ✅ |

The weather itself runs on the server, so it is the same for everyone. What a
player without the mod is missing is the drawing of it: the mod replaces
Minecraft's world-wide weather with its zones, and only the mod can show them.
So they get a clear sky even in a storm, while the rain still does everything
rain does around them. Install it on both sides to see the weather.

## Versions & loaders

| Minecraft | Build target | Fabric API | Java |
| --------- | ------------ | ---------- | ---- |
| 1.21.9 | `-Pmc=1.21.9` | 0.134.1+1.21.9 | 21 |
| 1.21.10 | `-Pmc=1.21.10` | 0.138.4+1.21.10 | 21 |
| 1.21.11 | `-Pmc=1.21.11` | 0.141.6+1.21.11 | 21 |
| 26.1, 26.1.1, 26.1.2 | `-Pmc=26.1.2` (default) | 0.155.3+26.1.2 | 25 |
| 26.2 | `-Pmc=26.2` | 0.159.0+26.2 | 25 |
| 26.3 | `-Pmc=26.3` | 0.161.0+26.3 | 25 |
| 26.4 | `-Pmc=26.4` | 0.169.3+26.4 | 25 |
| 26.4-snapshot-1 | `-Pmc=26.4-snapshot-1` | 0.161.1+26.4 | 25 |
| 26.4-snapshot-2 | `-Pmc=26.4-snapshot-2` | 0.162.1+26.4 | 25 |
| 26.4-snapshot-3 | `-Pmc=26.4-snapshot-3` | 0.162.2+26.4 | 25 |
| 26.4-snapshot-4 | `-Pmc=26.4-snapshot-4` | 0.164.0+26.4 | 25 |
| 26.4-snapshot-5 | `-Pmc=26.4-snapshot-5` | 0.165.0+26.4 | 25 |

26.4 needs Fabric Loader 0.20 or newer.

Each 26.4 snapshot has its own jar, built against the Fabric API made for that
snapshot. They are Fabric only. Snapshots 4 and 5 need Fabric Loader 0.20 or
newer. A snapshot can break anything from one week to the next, so these jars
are published to Modrinth as alphas.

One repository builds every target; each is a file in [`versions/`](versions).
The 1.21.x and 26.x lines keep separate source directories because Minecraft is
named differently between them — see [docs/loader-support.md](docs/loader-support.md).

| Loader | Status |
| ------ | ------ |
| **Fabric** | ✅ Primary supported loader |
| **Quilt** | ✅ 1.21.x only — Quilt publishes no intermediate namespace for 26.x, so no Quilt jar is built there. Pair it with Fabric API, not Quilted Fabric API, which stops at Minecraft 1.21 |
| **NeoForge** | ✅ [`neoforge/`](neoforge/README.md) on 26.1.x and 1.21.1 — the simulation, the full client presentation and the server-side mixins on both |
| **Forge** | ✅ [`forge/`](forge/README.md) on 26.1.x — the simulation, the full client presentation and the server-side mixins, all from the same shared code as Fabric |

See [docs/loader-support.md](docs/loader-support.md) for the full breakdown.

## Configuration

`config/localweather.properties` is written with the defaults on first start.
After editing it, run `/reload` (or restart). Zones already partway through
their weather keep the length they drew; the new values apply from each zone's
next change.

```properties
clear-minutes-min = 10          # how long a zone stays dry
clear-minutes-max = 150
rain-minutes-min = 10           # how long it stays wet
rain-minutes-max = 20

lightning = true                # lightning inside thunder zones
lightning-rarity = 1200         # one-in-N per tick; larger is rarer

storm-cells = true              # travelling storms, with rain wall and bands
storm-cells-max = 4

suppress-vanilla-weather = true # off lets vanilla weather run alongside zones

clear-above-clouds = true       # off lets rain reach above the storm clouds
```

Delete the file to get the defaults back. Zone size and the sync intervals are
not configurable — the client is built around them, so changing one would
desync every player on the server.

## Shaders

Zone weather drives the level's `rainLevel`, which is what Iris gives a pack as
`rainStrength` — so a pack's wet surfaces and puddles follow the zone you are
standing in with no setup. The sky tint and storm fog will be overridden by the
pack's own sky and fog. The storm clouds, hail and rain wall are drawn on a
debug render type and have not been tested under a pack; expect them unlit.

Iris covers 26.1, 26.2 and 26.3 on Fabric and NeoForge. Forge has no option —
Oculus stopped at Minecraft 1.20.1.

## For mod developers

`LocalWeatherAPI` lets other mods query localized weather at any position.

```java
import net.fentbusgaming.localweather.api.LocalWeatherAPI;

// What is the weather right here?
WeatherZone.WeatherType weather = LocalWeatherAPI.getWeatherAt(world, pos);

if (LocalWeatherAPI.isThunderingAt(world, pos)) {
    // lightning-rod logic, mob spawning, crop growth...
}

// Is this position under a moving storm core?
if (LocalWeatherAPI.isInStormCell(world, pos)) {
    // heavy rain, reduced visibility...
}

// Where is the weather coming from?
double windX = LocalWeatherAPI.getWindDirectionX();
double windZ = LocalWeatherAPI.getWindDirectionZ();
```

Also available: `getWeatherInZone`, `getTargetWeatherInZone`, `getTransitionProgress`, `isRainingAt`, `isHailingAt`, `getStormCells`, `getStormCellAt`, `toZoneCoords` and `getZoneSizeBlocks`.

## Building from source

```bash
git clone https://github.com/rustybusgaming/LocalizedWeather.git
cd LocalizedWeather
./gradlew build            # default target (26.1.2)
./gradlew build -Pmc=26.2  # any target in versions/
./gradlew printTarget      # show the resolved target
```

Needs **JDK 21** for the 1.21.x targets and **JDK 25** for 26.x. You do not have
to install either: Gradle fetches a matching JDK on first build if your machine
has none. Jars land in `build/libs/` as
`localweather-<mod version>+<minecraft version>.jar`.

## Credits

Idea by **Mr. Random** on Discord.

## License

[MIT](LICENSE)
