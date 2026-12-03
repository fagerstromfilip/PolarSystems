package net.polarsystems.polarbridge.mc;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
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
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permissions;
import net.polarsystems.polarbridge.core.BridgeCore;
import net.polarsystems.polarbridge.core.Commands;
import net.polarsystems.polarbridge.core.Msg;
import net.polarsystems.polarbridge.core.Platform;
import net.polarsystems.polarbridge.core.YamlLite;

/** The Minecraft-side half of PolarBridge shared by the Fabric and NeoForge mods (Mojang-named server classes). */
public abstract class McPlatform implements Platform {
    protected final Logger log = Logger.getLogger("PolarBridge");
    private final BridgeCore core = new BridgeCore(this);
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "PolarBridge-timer");
        t.setDaemon(true);
        return t;
    });
    private final Map<UUID, Set<String>> granted = new ConcurrentHashMap<>();
    private volatile MinecraftServer server;
    private volatile Config config = new YamlLite("");
    private final Path dir;

    protected McPlatform(Path configDir) {
        this.dir = configDir;
        try {
            Files.createDirectories(dir);
            if (!Files.exists(dir.resolve("config.yml"))) {
                try (var in = getClass().getResourceAsStream("/config.yml")) {
                    Files.copy(in, dir.resolve("config.yml"));
                }
            }
        } catch (IOException | RuntimeException e) {
            log.warning("cannot write config.yml: " + e.getMessage());
        }
    }

    public final void started(MinecraftServer s) {
        server = s;
        core.start();
    }

    public final void stopping() {
        core.stop();
    }

    /** Players kicked right after joining because they are banned; their leave is not reported to Discord. */
    private final Set<UUID> bannedOnJoin = ConcurrentHashMap.newKeySet();

    public final void joined(ServerPlayer p, java.util.function.Consumer<Component> disconnect) {
        var denied = core.loginDenied(p.getUUID());
        if (denied.isPresent()) {
            bannedOnJoin.add(p.getUUID());
            disconnect.accept(component(denied.get()));
        } else {
            core.joined(p.getUUID(), p.getPlainTextName());
        }
    }

    public final void left(ServerPlayer p) {
        if (bannedOnJoin.remove(p.getUUID())) {
            return;
        }
        core.left(p.getUUID(), p.getPlainTextName());
        granted.remove(p.getUUID());
    }

    public final void died(ServerPlayer p, Component message) {
        core.event("death", p.getUUID(), p.getPlainTextName(), message.getString());
    }

    /** {@code key} is the advancement id ("minecraft:story/mine_stone"); {@code title} its display title or null. */
    public final void advanced(ServerPlayer p, String key, String title) {
        String t = title != null && !title.isBlank() ? title : net.polarsystems.polarbridge.core.Events.advancementTitle(key.substring(key.indexOf(':') + 1));
        if (t != null && !key.contains("recipes/")) {
            core.event("advancement", p.getUUID(), p.getPlainTextName(), t);
        }
    }

    public final void commanded(ServerPlayer p, String command) {
        core.playerCommand(p.getUUID(), p.getPlainTextName(), command);
    }

    public final void dimension(ServerPlayer p, String from, String to) {
        core.event("dimension", p.getUUID(), p.getPlainTextName(), net.polarsystems.polarbridge.core.Events.dimension(from, to));
    }

    /** False if the chat message must be dropped (muted). */
    public final boolean chatAllowed(ServerPlayer p, String text) {
        return !core.chat(p.getUUID(), p.getPlainTextName(), text);
    }

    public final void registerCommands(CommandDispatcher<CommandSourceStack> dispatcher) {
        reloadConfig();
        if (!config.bool("allow_op", false)) {
            // No /op, also not inside /execute run: the vanilla node is replaced by one that only says no (a restart applies allow_op).
            removeVanilla(dispatcher, "op");
            var no = net.minecraft.commands.Commands.literal("op")
                    .executes(ctx -> deny(ctx.getSource()))
                    .then(net.minecraft.commands.Commands.argument("args", StringArgumentType.greedyString()).executes(ctx -> deny(ctx.getSource())));
            dispatcher.register(no);
        }
        for (Commands.Spec spec : Commands.ALL) {
            removeVanilla(dispatcher, spec.name());
            LiteralArgumentBuilder<CommandSourceStack> root = net.minecraft.commands.Commands.literal(spec.name())
                    .requires(src -> allowed(src, spec.permission()))
                    .executes(ctx -> run(ctx.getSource(), spec.name(), ""))
                    .then(net.minecraft.commands.Commands.argument("args", StringArgumentType.greedyString())
                            .executes(ctx -> run(ctx.getSource(), spec.name(),
                                    StringArgumentType.getString(ctx, "args"))));
            dispatcher.register(root);
        }
    }

    private int deny(CommandSourceStack src) {
        log.warning("blocked /op by " + src.getTextName());
        src.sendFailure(Component.literal("This server has no operators; ask for a rank with the tools you need."));
        return 0;
    }

    /** Brigadier merges same-named nodes (vanilla /ban, /kick would keep their op check and win): drop theirs. */
    private void removeVanilla(CommandDispatcher<CommandSourceStack> dispatcher, String name) {
        var root = dispatcher.getRoot();
        if (root.getChild(name) == null) {
            return;
        }
        try {
            for (String field : new String[] {"children", "literals", "arguments"}) {
                var f = com.mojang.brigadier.tree.CommandNode.class.getDeclaredField(field);
                f.setAccessible(true);
                ((Map<?, ?>) f.get(root)).remove(name);
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            log.warning("cannot replace the vanilla /" + name + " command: " + e);
        }
    }

    private boolean allowed(CommandSourceStack src, String node) {
        ServerPlayer p = src.getPlayer();
        if (node.equals(Commands.LINK)) {
            // The console and RCON too, but not a command block (level 2) or "execute as <entity>": they are not a console.
            return p != null || (src.getEntity() == null && src.permissions().hasPermission(opLevel(Commands.ADMIN)));
        }
        if (node.equals(Commands.VERIFY) || node.equals(Commands.UNVERIFY)) {
            return p != null && granted.getOrDefault(p.getUUID(), Set.of()).contains(node); // by state only, never by op level
        }
        return p != null ? has(p, node) : src.permissions().hasPermission(opLevel(node));
    }

    private static net.minecraft.server.permissions.Permission opLevel(String node) {
        return node.equals(Commands.ADMIN) ? Permissions.COMMANDS_ADMIN : Permissions.COMMANDS_MODERATOR;
    }

    private boolean has(ServerPlayer p, String node) {
        if (granted.getOrDefault(p.getUUID(), Set.of()).contains(node)) {
            return true;
        }
        return p.permissions().hasPermission(opLevel(node));
    }

    private int run(CommandSourceStack src, String name, String args) {
        ServerPlayer p = src.getPlayer();
        UUID id = p == null ? null : p.getUUID();
        core.command(new Sender() {
            @Override
            public String name() {
                return p == null ? "Console" : p.getPlainTextName();
            }

            @Override
            public UUID id() {
                return id;
            }

            @Override
            public void send(Msg msg) {
                src.sendSystemMessage(component(msg));
            }
        }, name, args.isBlank() ? new String[0] : args.split(" "));
        return 1;
    }

    static MutableComponent component(Msg msg) {
        MutableComponent out = Component.empty();
        for (Msg.Part part : msg.parts()) {
            out.append(Component.literal(part.text()).withStyle(style -> {
                var s = style.applyFormat(ChatFormatting.valueOf(part.color().name()));
                return part.copy() == null ? s : s.withClickEvent(new ClickEvent.CopyToClipboard(part.copy()));
            }));
        }
        return out;
    }

    // --- Platform ----------------------------------------------------------------------------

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
        server.execute(r);
    }

    @Override
    public Task syncLater(Runnable r, long millis) {
        var f = timer.schedule(() -> server.execute(r), millis, TimeUnit.MILLISECONDS);
        return () -> f.cancel(false);
    }

    @Override
    public Task syncRepeat(Runnable r, long delayMillis, long periodMillis) {
        var f = timer.scheduleAtFixedRate(() -> server.execute(r), delayMillis, periodMillis, TimeUnit.MILLISECONDS);
        return () -> f.cancel(false);
    }

    @Override
    public Collection<Person> online() {
        return server.getPlayerList().getPlayers().stream()
                .map(p -> new Person(p.getUUID(), p.getPlainTextName())).toList();
    }

    @Override
    public int maxPlayers() {
        return server.getMaxPlayers();
    }

    @Override
    public double[] tps() {
        // No TPS counter here: derived from the average tick time (a tick that takes 50 ms or less is a full 20 TPS).
        float ms = server.getAverageTickTimeNanos() / 1_000_000f;
        return new double[] {ms <= 50f ? 20.0 : 1000.0 / ms};
    }

    @Override
    public String gameVersion() {
        return server.getServerVersion();
    }

    @Override
    public Optional<Person> find(String arg) {
        ServerPlayer online = server.getPlayerList().getPlayerByName(arg);
        if (online != null) {
            return Optional.of(new Person(online.getUUID(), online.getPlainTextName()));
        }
        try {
            UUID id = UUID.fromString(arg);
            ServerPlayer p = server.getPlayerList().getPlayer(id);
            return Optional.of(new Person(id, p != null ? p.getPlainTextName() : id.toString()));
        } catch (IllegalArgumentException notUuid) {
            return Optional.empty(); // no offline name cache here: use the UUID
        }
    }

    @Override
    public void send(UUID id, Msg msg) {
        ServerPlayer p = server.getPlayerList().getPlayer(id);
        if (p != null) {
            p.sendSystemMessage(component(msg));
        }
    }

    @Override
    public void kick(UUID id, Msg reason) {
        ServerPlayer p = server.getPlayerList().getPlayer(id);
        if (p != null) {
            p.connection.disconnect(component(reason));
        }
    }

    @Override
    public void broadcast(Msg msg) {
        server.getPlayerList().broadcastSystemMessage(component(msg), false);
        log.info(msg.plain());
    }

    @Override
    public boolean has(UUID id, String permission) {
        ServerPlayer p = server.getPlayerList().getPlayer(id);
        return p != null && has(p, permission);
    }

    @Override
    public void setPermissions(UUID id, Collection<String> nodes) {
        if (nodes.isEmpty()) {
            granted.remove(id);
        } else {
            granted.put(id, Set.copyOf(nodes));
        }
        // The client's command tree was built from the old permissions: send it again (on the server thread).
        server.execute(() -> {
            ServerPlayer p = server.getPlayerList().getPlayer(id);
            if (p != null) {
                server.getCommands().sendCommands(p);
            }
        });
    }

    @Override
    public List<String> deopAll() {
        var list = server.getPlayerList();
        var ops = list.getOps().getEntries().stream().map(e -> e.getUser()).filter(java.util.Objects::nonNull).toList();
        ops.forEach(list::deop);
        return ops.stream().map(n -> n.name()).toList();
    }

    @Override
    public boolean console(String command, Consumer<String> out) {
        CommandSource capture = new CommandSource() {
            @Override
            public void sendSystemMessage(Component message) {
                out.accept(message.getString());
            }

            @Override
            public boolean acceptsSuccess() {
                return true;
            }

            @Override
            public boolean acceptsFailure() {
                return true;
            }

            @Override
            public boolean shouldInformAdmins() {
                return false;
            }
        };
        server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSource(capture), command);
        return true;
    }
}
