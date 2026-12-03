package net.polarsystems.polarbridge.neoforge;

import net.minecraft.server.level.ServerPlayer;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.CommandEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.player.AdvancementEvent;
import net.neoforged.neoforge.event.ServerChatEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.polarsystems.polarbridge.mc.McPlatform;

/** PolarBridge as a NeoForge server mod; the logic is in McPlatform and the core. */
@Mod(value = "polarbridge", dist = Dist.DEDICATED_SERVER)
public final class PolarBridgeNeoForge extends McPlatform {
    public PolarBridgeNeoForge() {
        super(FMLPaths.CONFIGDIR.get().resolve("polarbridge"));
        NeoForge.EVENT_BUS.addListener((ServerStartedEvent e) -> started(e.getServer()));
        NeoForge.EVENT_BUS.addListener((ServerStoppingEvent e) -> stopping());
        NeoForge.EVENT_BUS.addListener((PlayerEvent.PlayerLoggedInEvent e) -> {
            if (e.getEntity() instanceof ServerPlayer p) {
                joined(p, p.connection::disconnect);
            }
        });
        NeoForge.EVENT_BUS.addListener((PlayerEvent.PlayerLoggedOutEvent e) -> {
            if (e.getEntity() instanceof ServerPlayer p) {
                left(p);
            }
        });
        NeoForge.EVENT_BUS.addListener((ServerChatEvent e) -> {
            if (!chatAllowed(e.getPlayer(), e.getRawText())) {
                e.setCanceled(true);
            }
        });
        NeoForge.EVENT_BUS.addListener((LivingDeathEvent e) -> {
            if (e.getEntity() instanceof ServerPlayer p) {
                died(p, e.getSource().getLocalizedDeathMessage(p));
            }
        });
        NeoForge.EVENT_BUS.addListener((AdvancementEvent.AdvancementEarnEvent e) -> {
            if (e.getEntity() instanceof ServerPlayer p) {
                var adv = e.getAdvancement();
                advanced(p, adv.id().toString(), adv.value().display().map(d -> d.title().getString()).orElse(null));
            }
        });
        NeoForge.EVENT_BUS.addListener((CommandEvent e) -> {
            if (e.getParseResults().getContext().getSource().getEntity() instanceof ServerPlayer p) {
                commanded(p, e.getParseResults().getReader().getString());
            }
        });
        NeoForge.EVENT_BUS.addListener((PlayerEvent.PlayerChangedDimensionEvent e) -> {
            if (e.getEntity() instanceof ServerPlayer p) {
                dimension(p, e.getFrom().identifier().toString(), e.getTo().identifier().toString());
            }
        });
        NeoForge.EVENT_BUS.addListener((RegisterCommandsEvent e) -> registerCommands(e.getDispatcher()));
    }

    @Override
    public String name() {
        return "neoforge";
    }

    @Override
    public String version() {
        return ModList.get().getModContainerById("polarbridge")
                .map(c -> c.getModInfo().getVersion().toString()).orElse("?");
    }
}
