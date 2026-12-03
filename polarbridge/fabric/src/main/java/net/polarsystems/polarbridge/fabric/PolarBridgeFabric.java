package net.polarsystems.polarbridge.fabric;

import net.fabricmc.api.DedicatedServerModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.entity.event.v1.ServerEntityLevelChangeEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.minecraft.server.level.ServerPlayer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.polarsystems.polarbridge.mc.McPlatform;

/** PolarBridge as a server-side Fabric mod (needs Fabric API); the logic is in McPlatform and the core. */
public final class PolarBridgeFabric extends McPlatform implements DedicatedServerModInitializer {
    public PolarBridgeFabric() {
        super(FabricLoader.getInstance().getConfigDir().resolve("polarbridge"));
    }

    @Override
    public String name() {
        return "fabric";
    }

    @Override
    public String version() {
        return FabricLoader.getInstance().getModContainer("polarbridge")
                .map(c -> c.getMetadata().getVersion().getFriendlyString()).orElse("?");
    }

    @Override
    public void onInitializeServer() {
        ServerLifecycleEvents.SERVER_STARTED.register(this::started);
        ServerLifecycleEvents.SERVER_STOPPING.register(s -> stopping());
        ServerPlayConnectionEvents.JOIN.register((handler, sender, s) -> joined(handler.getPlayer(), handler::disconnect));
        ServerPlayConnectionEvents.DISCONNECT.register((handler, s) -> left(handler.getPlayer()));
        ServerMessageEvents.ALLOW_CHAT_MESSAGE.register((message, sender, bound) -> chatAllowed(sender, message.signedContent()));
        ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> {
            if (entity instanceof ServerPlayer p) {
                died(p, source.getLocalizedDeathMessage(p));
            }
        });
        ServerEntityLevelChangeEvents.AFTER_PLAYER_CHANGE_LEVEL.register((p, from, to) ->
                dimension(p, from.dimension().identifier().toString(), to.dimension().identifier().toString()));
        CommandRegistrationCallback.EVENT.register((dispatcher, context, selection) -> registerCommands(dispatcher));
    }
}
