# Loader & Version Support

## Minecraft versions

Minecraft moved to calendar versioning (`26.1`, `26.2`, …) and, from 26.1, **ships
unobfuscated**. Two things follow from that, and they shape this whole branch:

- There are no Yarn mappings or intermediary namespace for 26.x — Yarn's last
  build is for 1.21.11. Loom compiles straight against Mojang's own names.
- Because nothing is remapped, Loom has no `remapJar` step; the `jar` task
  already produces the shippable artifact.

The mod targets Mojang names, so it builds for 1.21.11 **only** from the older
tag/branch. The `1.3.x` line is the last release for 1.21.x.

### Supported targets

| Target | Line | Covers | Fabric API | Java |
| ------ | ---- | ------ | ---------- | ---- |
| `1.21.9` | `v1_21_9` | 1.21.9 | 0.134.1+1.21.9 | 21 |
| `1.21.10` | `v1_21_10` | 1.21.10 | 0.138.4+1.21.10 | 21 |
| `1.21.11` | `v1_21` | 1.21.11 | 0.141.6+1.21.11 | 21 |
| `26.1.2` | `v26` | 26.1, 26.1.1, 26.1.2 | 0.155.3+26.1.2 | 25 |
| `26.2` | `v26` | 26.2 | 0.159.0+26.2 | 25 |
| `26.3` | `v26` | 26.3 | 0.161.0+26.3 | 25 |
| `26.4` | `v26` | 26.4 | 0.169.3+26.4 | 25 |
| `26.4-snapshot-1` | `v26` | 26.4-snapshot-1 | 0.161.1+26.4 | 25 |
| `26.4-snapshot-2` | `v26` | 26.4-snapshot-2 | 0.162.1+26.4 | 25 |
| `26.4-snapshot-3` | `v26` | 26.4-snapshot-3 | 0.162.2+26.4 | 25 |
| `26.4-snapshot-4` | `v26` | 26.4-snapshot-4 | 0.164.0+26.4 | 25 |
| `26.4-snapshot-5` | `v26` | 26.4-snapshot-5 | 0.165.0+26.4 | 25 |

There is one target per 26.4 snapshot, each built against the Fabric API made
for that snapshot, because vanilla code can move between snapshots. When a new
snapshot lands, copy the newest `versions/26.4-snapshot-N.properties`, bump its
`minecraft_version`, `fabric_api_version` and `game_versions`, and add it to the
target lists in `build.yml` and `release.yml`. They are Fabric only. Snapshots 4
and 5 and the 26.4 release set `loader_version=0.20.1`, because Fabric API's
builds for them need loader 0.20, while every other target stays on the default.

### Why each 1.21.x point release needs its own line

Minecraft's rendering API broke between every one of them, so the line cannot
be shared even within 1.21:

- **1.21.10** renamed the layer accessor: `RenderLayer.getTranslucentMovingBlock()`
  where 1.21.11 has `RenderLayers.translucentMovingBlock()`.
- **1.21.11** replaced two mixin target signatures the older releases still use:
  `AtmosphericFogModifier.applyStartEndModifier` takes a `Camera` where 1.21.9
  and 1.21.10 take an entity plus a block position, and
  `SkyRendering.updateRenderState` takes a `Camera` where they take a `Vec3d`.
  An injected method's descriptor must match its target exactly, so these cannot
  be shared even though the bodies are identical.
- **1.21.9** has no world-render event in Fabric API at all. Its
  `fabric-rendering-v1` (16.0.1) ships no `WorldRenderEvents` in any package —
  it reappears as `…rendering.v1.world.WorldRenderEvents` only from the
  16.2.x builds. So 1.21.9 draws the storm clouds, hail particles and rain wall
  from `WorldRendererMixin` instead, at the end of vanilla's
  `renderBlockDamage`: a named method in the main pass that runs every frame
  after entities, with the frame's matrix stack and the entity buffer that
  vanilla flushes straight afterwards. That is the same spot the Forge port
  hooks, which has no level-render event either. The renderers themselves are
  1.21.10's, with only their entry point changed.

### Why the 1.21 and 26 lines are separate

The two lines cannot share Minecraft-facing code, and not because of the API
changes — because of naming:

- **1.21.x must be mapped.** Fabric API's 1.21.x builds ship their access
  wideners in the `intermediary` namespace, so an unmapped build is rejected
  outright. Mojang mappings are refused too (`Cannot use Mojang mappings in a
  non-obfuscated environment`), which leaves Yarn as the only usable set.
- **26.x cannot be mapped.** No intermediary namespace exists for it, and the
  new Loom plugin has no mappings step at all.

So every Minecraft symbol is spelled differently between the lines —
`MinecraftClient`/`Minecraft`, `ServerWorld`/`ServerLevel`,
`Identifier`/`ResourceLocation` — before any real API change is considered.
Marking that up inline would put two versions of nearly every line in every
file, so each line gets its own directory instead:

```
src/shared/java     classes that touch no Minecraft API (WeatherZone,
                    StormCell, WindState) — genuinely common
src/v1_21/...       the 1.21.x line, Yarn names
src/v26/...         the 26.x line, Mojang names
```

`build.gradle` points the `main` and `client` source sets at `src/shared` plus
the active line.

### Two Loom plugins

`fabric-loom` and `net.fabricmc.fabric-loom` are different plugins that happen
to share an artifact and version. The first is the mapped, obfuscated-era one
1.21.x needs; the second is the unobfuscated-era one 26.x needs, and each
refuses the other's world. The build declares both with `apply false` and
applies whichever the target calls for.

They also differ on the Gradle daemon JVM: the classic plugin insists the
daemon itself runs Java 25 for a 26.x game, while the new one is happy with a
Java 21 daemon and a Java 25 toolchain. CI installs both JDKs for that reason.

Each target is one file in [`versions/`](../versions). Build one with:

```bash
./gradlew build            # default_target from gradle.properties
./gradlew build -Pmc=26.2  # any file name in versions/
./gradlew printTarget      # show what the current target resolves to
```

Adding a new Minecraft line is a new properties file plus an entry in the CI
matrix in `.github/workflows/`. No source changes are needed while the game's
API holds still.

### Toolchain

26.x needs **Java 25** and **Gradle 9.8+** (Loom 1.19 requires it, and 26.4
needs Loom 1.19; the wrapper is pinned to 9.8.2 — use `gradlew`, not a system
Gradle). Gradle itself must run on Java 25, because Loom 1.18 and newer refuse
an older JVM. The Foojay toolchain
resolver is applied in `settings.gradle`, so Gradle downloads a matching JDK
itself rather than failing with "Cannot find a Java installation ... matching:
{languageVersion=25}".

### Keeping one source tree across versions

26.2 moved the camera off `GameRenderer`, so the renderers read the frame's
camera position from `LevelRenderContext.levelState().cameraRenderState.pos`,
which is identical on both lines — and is the position the frame is actually
drawn from. Prefer that kind of common API over a version-conditional branch.

### Client variants inside the 26.x line

The 26.x line is one source tree, but Mojang keeps changing render-facing
signatures inside it, and a mixin's target descriptor has to match exactly. So
the handful of files that follow those changes live in a variant directory
beside the shared ones, chosen by `client_variant` in the target's properties
file:

| Directory | Applies to |
| --------- | ---------- |
| `src/v26/client26_1/java` | 26.1, 26.1.1, 26.1.2, 26.2 |
| `src/v26/client26_3/java` | 26.3, 26.4 and the 26.4 snapshots |

Each is named for the first Minecraft version whose shape it matches and covers
every later version until the next one. Everything else in the line —
the simulation, the payloads, the renderers, the sounds, `ClientWorldMixin` and
`FogMixin` — stays shared in `src/v26/common` and `src/v26/clientcommon`. The
NeoForge and Forge modules target 26.1.x, so they compile `client26_1`.

Two things moved in 26.3, and only one of them is a compile error:

- **`SkyRenderState.skyColor` became a `Vector3fc`**, where 26.1 and 26.2 had a
  packed ARGB `int`. This one the compiler catches.
- **`CloudRenderer.render` was rewritten against the new render-pass API** and
  the name is now overloaded — 26.3 has both
  `render(CloudStatus, RenderPass)` and a private
  `render(RenderPass, RenderPipeline)`, where 26.1 and 26.2 had a single
  `render(int, CloudStatus, float, int, Vec3, long, float)`. Nothing about this
  fails to compile: a mixin names its target in a string. Both copies therefore
  spell out the descriptor rather than matching on the bare name, which on 26.3
  would quietly inject into both overloads.

The second is the reason to diff every mixin target against the new game jar
when adding a version, rather than trusting a green build. `javap` on the
Minecraft jar for each supported version, compared side by side, finds the
signature changes the compiler cannot see.

### Vertex formats in custom world geometry

The three renderers emit position and colour only. `translucentMovingBlock` is a
textured block layer whose vertex format also wants UV0, UV2 and Normal, and
`BufferBuilder` throws `Missing elements in vertex` rather than defaulting them —
on 1.21.10 and 1.21.11 as well as on 26.x. Every line therefore draws on the
debug filled-box layer, which is a POSITION_COLOR / QUADS snippet with
translucent blending and culling left on: it matches this geometry exactly,
without inventing texture, lightmap or normal data.

## Shaders

The mod has no shader integration, and these are the parts that matter if you
run one.

**What follows your zone weather anyway.** The simulation drives the level's
own `rainLevel` and `thunderLevel`, which is what Iris hands a pack as
`rainStrength` and `wetness`. So a pack's wet surfaces, puddles and rain
response track the zone you are standing in, with no work on either side —
walk into a clear zone and it dries up. Precipitation type per zone goes
through `Biome.getPrecipitationAt`, also the vanilla path, so rain versus snow
per zone is what the pack draws.

**What a pack will override.** The sky tint and the storm fog are applied by
mixins on vanilla's `SkyRenderState.skyColor` and `FogData`. Packs compute
their own sky and fog, so expect those two effects to be replaced by whatever
the pack does.

**What is untested.** The storm cloud deck, the hail and the rain wall are
submitted on the debug filled-box render type, for the vertex-format reason in
the section above. That is not a layer a pack has a program for, so they will
most likely draw unlit and unfogged, and may be missing from shadow and
reflection passes. Nobody has yet sat down with a pack and checked.

Iris ships for 26.1, 26.2 and 26.3 on Fabric and NeoForge. **Forge has no
option at all** — Oculus, the Forge port of Iris, stopped at Minecraft 1.20.1
in December 2024.

## Configuration

Server-side settings live in `config/localweather.properties`, written with
the defaults on first start. `/reload` re-reads it on every loader — the hook
is on vanilla's `MinecraftServer.reloadResources`, not a loader event — so a
change needs no restart.

| Setting | Default | What it does |
| ------- | ------- | ------------ |
| `clear-minutes-min` / `-max` | 10 / 150 | how long a zone stays dry before turning over |
| `rain-minutes-min` / `-max` | 10 / 20 | how long it stays wet |
| `lightning` | `true` | lightning inside thunder zones |
| `lightning-rarity` | 1200 | one-in-N per eligible tick; larger is rarer |
| `storm-cells` | `true` | travelling single-cell storms, with their rain wall and bands |
| `storm-cells-max` | 4 | how many can exist in a world at once |
| `suppress-vanilla-weather` | `true` | off lets vanilla run its own cycle alongside the zones |
| `clear-above-clouds` | `true` | nothing above the storm clouds (y=191) is rained on; off lets rain reach any height. Players see a clear sky up there either way |

`LocalWeatherConfig` lives in `src/shared/java` and touches no Minecraft or
loader API, so one file serves every loader and every version with no
per-loader config plumbing, and the path resolves against the working
directory — which is the instance or server directory on all three loaders.

Zone size, the client's zone radius and the sync intervals are deliberately
not configurable. The client caches and the renderers are built around them, so
a server that changed one would desync every client connected to it.

## Fabric

The primary supported loader. The jar uses Fabric Loader entrypoints, Fabric API
events, Fabric networking, and Fabric level render callbacks.

Note that 26.x replaced immediate-mode world rendering with a submit-node
pipeline: `WorldRenderEvents`/`WorldRenderContext` became
`LevelRenderEvents`/`LevelRenderContext`, and geometry is handed to
`submitNodeCollector().submitCustomGeometry(...)` rather than written into a
`MultiBufferSource` during the event.

## Quilt

Quilt is shipped **for the 1.21.x line only**, as the Fabric jar minus
`fabric.mod.json` plus native `quilt.mod.json` metadata.

It is not shipped for 26.x. Quilt resolves mods through an intermediate
namespace, and it publishes none for that line — `meta.quiltmc.org` serves
hashed mappings for 1.21.11 and returns 404 for 26.1.2 and 26.2, and
`org.quiltmc:hashed` on Quilt's Maven ends at 1.21.11. A 26.x Quilt jar could
only declare a namespace that does not exist for that game, so the build skips
the Quilt jar when the target is unmapped and `quilt.mod.json` lives in
`src/v1_21/`.

On the 1.21.x line, satisfy the mod's Fabric API dependency with **Fabric API
itself**, which Quilt Loader loads, rather than Quilted Fabric API: QFAPI's
newest build is `11.0.0-alpha.3` for Minecraft 1.21, from August 2024, so there
is none for 1.21.9, 1.21.10 or 1.21.11.

## NeoForge

The module in [`neoforge/`](../neoforge) builds **two targets**, and runs both
halves of the mod on each: the simulation server-side and the full client
presentation.

| Target | Build with | Minecraft | Java | Source tree |
| ------ | ---------- | --------- | ---- | ----------- |
| `26.1.2` (default) | `./gradlew -p neoforge build` | 26.1, 26.1.1, 26.1.2 | 25 | `src/v26/*` + `src/neoforge/*` |
| `1.21.1` | `./gradlew -p neoforge build -Pmc=1.21.1` | 1.21.1 | 21 | `src/v1_21_neoforge/*` |

The two share nothing Minecraft-facing. 26.x is compiled against Mojang's own
names and 1.21.1 against the obfuscated-era API that NeoForge remaps for it, so
every Minecraft symbol is spelled differently between them — the same reason the
Fabric build keeps separate lines. `neoforge/build.gradle` therefore picks one
tree per target rather than merging them, and that includes the resources: each
carries its own `neoforge.mods.toml` and mixin configs under the same names, and
1.21.1's sit at mixin compatibility `JAVA_21` with no `FogMixin`, which 26.x
needs and 1.21.1 has no target for.

Only `src/shared/java` is common to both — `WeatherZone`, `StormCell` and
`WindState` touch no Minecraft API at all.

The rest of this section describes the 26.1.x target.

Because 26.x is compiled against Mojang's names on every loader, almost none of
it is duplicated. The module compiles `src/shared/java`, `src/v26/common/java`
and `src/v26/clientcommon/java` directly out of the Fabric tree and adds only
its own glue in `src/neoforge/main/java` and `src/neoforge/client/java`.

Three things keep that tree loader-free:

- **`WeatherSync`** — the simulation pushes zone, wind and storm-cell updates
  into it; each loader supplies an implementation and calls
  `WeatherZoneManager.tick(server)` from its own tick event.
- **`WeatherPayloads`** — the three clientbound payloads are vanilla
  `CustomPacketPayload` records with vanilla stream codecs, so the wire format
  is the same code on both loaders. Fabric registers them through
  `PayloadTypeRegistry` and sends with `ServerPlayNetworking`; NeoForge
  registers through `RegisterPayloadHandlersEvent` and sends with
  `PacketDistributor`.
- **The renderers take vanilla types.** A 26.x submit-collect callback carries a
  `LevelRenderState`, a `SubmitNodeCollector` and a `PoseStack` on either
  loader, so the renderers take those three directly rather than a
  loader-specific context. Fabric passes them from
  `LevelRenderEvents.COLLECT_SUBMITS`, NeoForge from
  `SubmitCustomGeometryEvent`.

The four client mixins are shared verbatim — they touch no loader API, so each
platform just declares the same config.

NeoForge ships as a release artifact alongside the Fabric jars, built by its own
job in the release workflow — it is a separate Gradle build with its own jar and
no Fabric API dependency, so it cannot ride the root `-Pmc` matrix. Both of its
targets are published, and both are built on every push and pull request: a
module built only on its default target is a module whose other targets nothing
compiles, which is how the 1.21.1 target first landed broken.

The three server-side mixins are shared too, so localized weather is physically
real on NeoForge rather than only drawn: vanilla's global weather is
suppressed, `isRainingAt` is answered from the zone, and `/weather` applies to
the player's zone. See [`neoforge/README.md`](../neoforge/README.md).

`@Mod(value = MOD_ID, dist = Dist.CLIENT)` keeps the client entry point, and
everything it reaches, off a dedicated server. Payload handlers are registered
on both distributions — the server needs the types to send them — but are
written as lambda bodies so the client-only classes they name link on first
delivery, which never happens server-side.

## Forge

The module in [`forge/`](../forge) targets **26.1.x** and runs the same two
halves the NeoForge one does: it compiles `src/shared/java`,
`src/v26/common/java` and `src/v26/clientcommon/java` straight out of the
Fabric tree, adds its glue in `src/forge/main/java` and `src/forge/client/java`,
and ships as a release artifact alongside the NeoForge jar.

Four things differ from NeoForge in more than spelling:

- **Tick events lost their phase field.** Forge 26.x split `TickEvent` into
  per-phase record events, each carrying its own static `EventBus`, so the glue
  subscribes to `TickEvent.LevelTickEvent.Post.BUS` rather than annotating a
  handler and testing `event.phase`. Listeners are added to that bus directly —
  `MinecraftForge.EVENT_BUS.register(this)` refuses a class holding a single
  listener outright (`IllegalArgumentException: Only a single listener found in
  class …`).
- **There is no level-render event.** Fabric has
  `LevelRenderEvents.COLLECT_SUBMITS` and NeoForge has
  `SubmitCustomGeometryEvent`; Forge has no equivalent, so the submit phase is
  reached by a mixin on `LevelRenderer.submitBlockDestroyAnimation` — a named
  method, called unconditionally just before the custom-geometry pass, whose
  parameters are exactly the `PoseStack`, `SubmitNodeCollector` and
  `LevelRenderState` the renderers take. That is a deliberately different
  anchor from Fabric API's own, which injects into a synthetic
  `lambda$addMainPass$0` at a `popPush("renderSolidFeatures")` profiler call and
  so depends on both a compiler-generated lambda name and a string literal in a
  class Forge patches.
- **Mixin configs come from the jar manifest.** Forge reads the `MixinConfigs`
  manifest attribute; the `[[mixins]]` block NeoForge takes from `mods.toml` is
  ignored, without a warning, so a config declared only there never loads and
  its mixins are silently inert. Forge also bundles stock Mixin 0.8.7, whose
  highest compatibility level is `JAVA_21` — Fabric and NeoForge ship forks that
  know `JAVA_25`, and stock Mixin fails initialisation on it. Java 25 class
  files load fine at `JAVA_21`.
- **Dev runs need the mod's resources beside its classes.** FML's classpath
  locator builds a dev-mode mod file from the one directory holding
  `META-INF/mods.toml`; under Gradle's default layout that is
  `build/resources/main`, which contains no classes, so the run reports the
  declared mod as missing. `forge/build.gradle` points the source set's
  resources output at the classes directory to put both halves where the
  locator looks. The packaged jar is unaffected.

See [`forge/README.md`](../forge/README.md).

## Saved weather

Zones and the wind are saved to `localweather_zones.dat` in the world folder,
beside `level.dat`. The save is a mixin on vanilla's `MinecraftServer`
world-save method (`saveAllChunks` in Mojang's names, `save` in Yarn's), which
is what autosave, `/save-all` and shutdown all call, so every loader saves the
same way without a server-stopping event of its own. The format is plain text,
versioned on its first line; delete the file and the world simply starts with
fresh weather.
