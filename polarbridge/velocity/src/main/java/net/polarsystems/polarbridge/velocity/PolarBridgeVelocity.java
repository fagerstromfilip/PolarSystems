package net.polarsystems.polarbridge.velocity;

import com.google.inject.Inject;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.event.PostOrder;
import com.velocitypowered.api.event.ResultedEvent;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.connection.LoginEvent;
import com.velocitypowered.api.event.connection.PostLoginEvent;
import com.velocitypowered.api.event.permission.PermissionsSetupEvent;
import com.velocitypowered.api.event.player.PlayerChatEvent;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.permission.PermissionFunction;
import com.velocitypowered.api.permission.Tristate;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.polarsystems.polarbridge.core.BridgeCore;
import net.polarsystems.polarbridge.core.Commands;
import net.polarsystems.polarbridge.core.Msg;
import net.polarsystems.polarbridge.core.Platform;
import net.polarsystems.polarbridge.core.YamlLite;

/** PolarBridge on a Velocity proxy: chat, moderation at login/chat, ranks, link codes, console host. */
@SuppressWarnings("deprecation") // Subscribe.order/PlayerChatEvent.setResult: the replacements do not cover our needs
public final class PolarBridgeVelocity implements Platform {
    private static final String VERSION = "0.6.0";
    private final ProxyServer server;
    private final Path dir;
    private final Logger log = Logger.getLogger("PolarBridge");
    /** One thread for everything the core schedules, so Discord actions apply in the order they arrive. */
    private final ScheduledExecutorService single = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "PolarBridge");
        t.setDaemon(true);
        return t;
    });
    private final BridgeCore core = new BridgeCore(this);
    private final Map<UUID, Set<String>> granted = new ConcurrentHashMap<>();
    private volatile Config config = new YamlLite("");

    @Inject
    public PolarBridgeVelocity(ProxyServer server, @DataDirectory Path dir) {
        this.server = server;
        this.dir = dir;
    }

    @Subscribe
    public void onInit(ProxyInitializeEvent e) {
        try {
            Files.createDirectories(dir);
            Path cfg = dir.resolve("config.yml");
            if (!Files.exists(cfg)) {
                try (var in = getClass().getResourceAsStream("/config.yml")) {
                    Files.copy(in, cfg);
                }
            }
        } catch (IOException | RuntimeException ex) {
            log.warning("cannot write config.yml: " + ex.getMessage());
        }
        for (Commands.Spec spec : Commands.ALL) {
            server.getCommandManager().register(
                    server.getCommandManager().metaBuilder(spec.name()).plugin(this).build(), new SimpleCommand() {
                        @Override
                        public void execute(Invocation i) {
                            core.command(sender(i.source()), spec.name(), i.arguments());
                        }

                        @Override
                        public boolean hasPermission(Invocation i) {
                            return i.source().hasPermission(spec.permission());
                        }

                        @Override
                        public List<String> suggest(Invocation i) {
                            if (!spec.players() || i.arguments().length > 1) {
                                return List.of();
                            }
                            String prefix = i.arguments().length == 0 ? "" : i.arguments()[0].toLowerCase();
                            return server.getAllPlayers().stream().map(Player::getUsername)
                                    .filter(n -> n.toLowerCase().startsWith(prefix)).toList();
                        }
                    });
        }
        core.start();
    }

    @Subscribe
    public void onShutdown(ProxyShutdownEvent e) {
        core.stop();
        single.shutdown();
    }

    /** Our staff nodes come from Discord ranks (or the permission plugin); /link is open unless explicitly denied. */
    @Subscribe(order = PostOrder.LAST)
    public void onPermissions(PermissionsSetupEvent e) {
        var previous = e.createFunction(e.getSubject());
        e.setProvider(subject -> {
            if (!(subject instanceof Player p)) {
                return previous;
            }
            return node -> {
                if (granted.getOrDefault(p.getUniqueId(), Set.of()).contains(node)) {
                    return Tristate.TRUE;
                }
                Tristate v = previous.getPermissionValue(node);
                return node.equals(Commands.LINK) && v != Tristate.FALSE ? Tristate.TRUE : v;
            };
        });
    }

    @Subscribe
    public void onLogin(LoginEvent e) {
        core.loginDenied(e.getPlayer().getUniqueId()).ifPresent(m ->
                e.setResult(ResultedEvent.ComponentResult.denied(component(m))));
    }

    @Subscribe
    public void onJoin(PostLoginEvent e) {
        core.joined(e.getPlayer().getUniqueId(), e.getPlayer().getUsername());
    }

    @Subscribe
    public void onQuit(DisconnectEvent e) {
        core.left(e.getPlayer().getUniqueId(), e.getPlayer().getUsername());
        granted.remove(e.getPlayer().getUniqueId());
    }

    @Subscribe
    public void onCommandExecuted(com.velocitypowered.api.event.command.CommandExecuteEvent e) {
        if (e.getCommandSource() instanceof Player p && e.getResult().isAllowed()) {
            core.playerCommand(p.getUniqueId(), p.getUsername(), e.getCommand());
        }
    }

    @Subscribe
    public void onKicked(com.velocitypowered.api.event.player.KickedFromServerEvent e) {
        String reason = e.getServerKickReason().map(net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText()::serialize).orElse("");
        core.event("kick", e.getPlayer().getUniqueId(), e.getPlayer().getUsername(), e.getServer().getServerInfo().getName() + ": " + reason);
    }

    @Subscribe
    public void onServerSwitch(com.velocitypowered.api.event.player.ServerConnectedEvent e) {
        e.getPreviousServer().ifPresent(prev -> core.event("server_switch", e.getPlayer().getUniqueId(), e.getPlayer().getUsername(),
                prev.getServerInfo().getName() + " -> " + e.getServer().getServerInfo().getName()));
    }

    @Subscribe
    public void onChat(PlayerChatEvent e) {
        if (core.chat(e.getPlayer().getUniqueId(), e.getPlayer().getUsername(), e.getMessage())) {
            e.setResult(PlayerChatEvent.ChatResult.denied());
        }
    }

    private Sender sender(CommandSource s) {
        UUID id = s instanceof Player p ? p.getUniqueId() : null;
        return new Sender() {
            @Override
            public String name() {
                return s instanceof Player p ? p.getUsername() : "Console";
            }

            @Override
            public UUID id() {
                return id;
            }

            @Override
            public void send(Msg msg) {
                s.sendMessage(component(msg));
            }
        };
    }

    static Component component(Msg msg) {
        Component out = Component.empty();
        for (Msg.Part part : msg.parts()) {
            Component c = Component.text(part.text(), NamedTextColor.NAMES.value(part.color().name().toLowerCase()));
            out = out.append(part.copy() == null ? c : c.clickEvent(ClickEvent.copyToClipboard(part.copy())));
        }
        return out;
    }

    // --- Platform ----------------------------------------------------------------------------

    @Override
    public String name() {
        return "velocity";
    }

    @Override
    public String version() {
        return VERSION;
    }

    @Override
    public Logger log() {
        return log;
    }

    @Override
    public Path dataDir() {
        return dir;
    }

    @Override
    public Config config() {
        return config;
    }

    @Override
    public void reloadConfig() {
        try {
            config = YamlLite.load(dir.resolve("config.yml"));
        } catch (IOException e) {
            log.warning("cannot read config.yml, using defaults: " + e.getMessage());
        }
    }

    @Override
    public void sync(Runnable r) {
        single.execute(r);
    }

    @Override
    public Task syncLater(Runnable r, long millis) {
        var f = single.schedule(r, millis, TimeUnit.MILLISECONDS);
        return () -> f.cancel(false);
    }

    @Override
    public Task syncRepeat(Runnable r, long delayMillis, long periodMillis) {
        var f = single.scheduleAtFixedRate(r, delayMillis, periodMillis, TimeUnit.MILLISECONDS);
        return () -> f.cancel(false);
    }

    @Override
    public Collection<Person> online() {
        return server.getAllPlayers().stream().map(p -> new Person(p.getUniqueId(), p.getUsername())).toList();
    }

    @Override
    public int maxPlayers() {
        return server.getConfiguration().getShowMaxPlayers();
    }

    @Override
    public Optional<Person> find(String arg) {
        Optional<Player> online = server.getPlayer(arg);
        if (online.isPresent()) {
            return online.map(p -> new Person(p.getUniqueId(), p.getUsername()));
        }
        try {
            UUID id = UUID.fromString(arg);
            return Optional.of(new Person(id, server.getPlayer(id).map(Player::getUsername).orElse(id.toString())));
        } catch (IllegalArgumentException notUuid) {
            return Optional.empty(); // a proxy has no cache of offline names: use the UUID
        }
    }

    @Override
    public void send(UUID id, Msg msg) {
        server.getPlayer(id).ifPresent(p -> p.sendMessage(component(msg)));
    }

    @Override
    public void kick(UUID id, Msg reason) {
        server.getPlayer(id).ifPresent(p -> p.disconnect(component(reason)));
    }

    @Override
    public void broadcast(Msg msg) {
        server.getAllPlayers().forEach(p -> p.sendMessage(component(msg)));
        log.info(msg.plain());
    }

    @Override
    public boolean has(UUID id, String permission) {
        return server.getPlayer(id).map(p -> p.hasPermission(permission)).orElse(false);
    }

    @Override
    public void setPermissions(UUID id, Collection<String> nodes) {
        if (nodes.isEmpty()) {
            granted.remove(id);
        } else {
            granted.put(id, Set.copyOf(nodes));
        }
    }

    @Override
    public boolean console(String command, Consumer<String> out) {
        CommandSource capture = new CommandSource() {
            @Override
            public void sendMessage(Component message) {
                out.accept(PlainTextComponentSerializer.plainText().serialize(message));
            }

            @Override
            public Tristate getPermissionValue(String permission) {
                return Tristate.TRUE;
            }
        };
        return Boolean.TRUE.equals(server.getCommandManager().executeAsync(capture, command).join());
    }
}
