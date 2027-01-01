package net.fentbusgaming.localweather.mixin;

import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(ServerLevel.class)
public interface ServerLevelInvoker {
    @Invoker("findLightningRod")
    Optional<BlockPos> localweather$findLightningRod(BlockPos target);
}
