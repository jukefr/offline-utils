package fr.juke.auth;

import com.mojang.authlib.GameProfile;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.tree.RootCommandNode;
import fr.juke.compat.Platform;
import fr.juke.config.OfflineUtilsConfig;
import fr.juke.util.LoaderHooks;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.Connection;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.TickablePacketListener;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ServerboundClientInformationPacket;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.ServerboundKeepAlivePacket;
import net.minecraft.network.protocol.common.ServerboundPongPacket;
import net.minecraft.network.protocol.common.ServerboundResourcePackPacket;
import net.minecraft.network.protocol.configuration.ConfigurationProtocols;
import net.minecraft.network.protocol.cookie.ServerboundCookieResponsePacket;
import net.minecraft.network.protocol.game.ClientboundChunkBatchFinishedPacket;
import net.minecraft.network.protocol.game.ClientboundChunkBatchStartPacket;
import net.minecraft.network.protocol.game.ClientboundGameEventPacket;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.ClientboundPlayerAbilitiesPacket;
import net.minecraft.network.protocol.game.ClientboundSetChunkCacheCenterPacket;
import net.minecraft.network.protocol.game.ClientboundStartConfigurationPacket;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.network.protocol.game.ClientboundUpdateMobEffectPacket;
import net.minecraft.network.protocol.game.ServerGamePacketListener;
import net.minecraft.network.protocol.game.ServerboundChatCommandPacket;
import net.minecraft.network.protocol.game.ServerboundChatCommandSignedPacket;
import net.minecraft.network.protocol.game.ServerboundChatPacket;
import net.minecraft.network.protocol.game.ServerboundConfigurationAcknowledgedPacket;
import net.minecraft.network.protocol.ping.ClientboundPongResponsePacket;
import net.minecraft.network.protocol.ping.ServerPingPacketListener;
import net.minecraft.network.protocol.ping.ServerboundPingRequestPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import net.minecraft.server.network.ServerConfigurationPacketListenerImpl;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.player.Abilities;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.EmptyLevelChunk;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.BitSet;
import java.util.UUID;

/**
 * Holds unauthenticated connections in a protocol-level void limbo before any
 * {@code ServerPlayer} entity or world data is created.
 *
 * <p>The client receives an empty dark void in Spectator mode with Blindness,
 * zero flight speed, reduced debug info, and a command tree exposing only
 * {@code /login} (and {@code /register} in per-player mode). Every gameplay
 * packet is dropped. Once authenticated, the connection reconfigures via
 * {@link ClientboundStartConfigurationPacket} and spawns normally into the
 * real world.</p>
 */
public final class AuthLimbo {
    private static final Logger LOGGER = LogManager.getLogger("offline-utils");
    private static final int LIMBO_ENTITY_ID = 1;

    private AuthLimbo() {
    }

    public static void enter(
            MinecraftServer server,
            Connection connection,
            GameProfile profile,
            CommonListenerCookie cookie) {
        LimboSession session = new LimboSession(server, connection, profile, cookie);
        ServerGamePacketListener listener = session.createProxy();
        Platform.setupLimboInbound(connection, server, cookie, listener);
        session.sendInitialVoidState();
    }

    private static RootCommandNode<SharedSuggestionProvider> buildCommandTree(boolean globalPassword) {
        RootCommandNode<SharedSuggestionProvider> root = new RootCommandNode<>();
        root.addChild(LiteralArgumentBuilder.<SharedSuggestionProvider>literal("login")
                .then(RequiredArgumentBuilder.<SharedSuggestionProvider, String>argument(
                                "password", StringArgumentType.greedyString())
                        .executes(ctx -> 1))
                .build());
        if (!globalPassword) {
            root.addChild(LiteralArgumentBuilder.<SharedSuggestionProvider>literal("register")
                    .then(RequiredArgumentBuilder.<SharedSuggestionProvider, String>argument(
                                    "password", StringArgumentType.word())
                            .then(RequiredArgumentBuilder.<SharedSuggestionProvider, String>argument(
                                            "confirm", StringArgumentType.word())
                                    .executes(ctx -> 1)))
                    .build());
        }
        return root;
    }

    private static final class LimboSession extends ServerCommonPacketListenerImpl
            implements TickablePacketListener, ServerPingPacketListener {
        private final GameProfile profile;
        private final String username;
        private final UUID uuid;
        private final long deadline;
        private volatile ClientInformation clientInformation;
        private volatile boolean waitingForSwitchToConfig;
        private int attempts;

        private LimboSession(
                MinecraftServer server,
                Connection connection,
                GameProfile profile,
                CommonListenerCookie cookie) {
            super(server, connection, cookie);
            this.profile = profile;
            this.username = Platform.profileName(profile);
            this.uuid = Platform.profileId(profile);
            this.clientInformation = cookie.clientInformation();
            this.deadline = Instant.now().getEpochSecond() + OfflineUtilsConfig.INSTANCE.auth.loginTimeoutSeconds;
        }

        private ServerGamePacketListener createProxy() {
            return (ServerGamePacketListener) Proxy.newProxyInstance(
                    ServerGamePacketListener.class.getClassLoader(),
                    new Class<?>[]{ ServerGamePacketListener.class, TickablePacketListener.class },
                    this::invokeProxy);
        }

        private void sendInitialVoidState() {
            ServerLevel refLevel = this.server.getLevel(Level.END);
            if (refLevel == null) {
                refLevel = this.server.overworld();
            }

            boolean globalMode = OfflineUtilsConfig.INSTANCE.auth.hasGlobalPassword();
            long timeout = OfflineUtilsConfig.INSTANCE.auth.loginTimeoutSeconds;

            Abilities abilities = new Abilities();
            abilities.invulnerable = true;
            abilities.flying = true;
            abilities.mayfly = true;
            abilities.setFlyingSpeed(0.0f);
            abilities.setWalkingSpeed(0.0f);

            EmptyLevelChunk emptyChunk = new EmptyLevelChunk(
                    refLevel, new ChunkPos(0, 0), Platform.voidBiome(this.server));

            this.suspendFlushing();
            try {
                this.send(Platform.createLimboLoginPacket(LIMBO_ENTITY_ID, refLevel));
                this.send(new ClientboundPlayerAbilitiesPacket(abilities));
                this.send(Platform.createLimboCommandsPacket(buildCommandTree(globalMode)));
                this.send(Platform.createLimboPositionPacket(0.5, 64.0, 0.5, 1));
                this.send(new ClientboundGameEventPacket(ClientboundGameEventPacket.LEVEL_CHUNKS_LOAD_START, 0.0f));
                this.send(new ClientboundSetChunkCacheCenterPacket(0, 0));
                this.send(ClientboundChunkBatchStartPacket.INSTANCE);
                this.send(new ClientboundLevelChunkWithLightPacket(
                        emptyChunk, refLevel.getLightEngine(), new BitSet(), new BitSet()));
                this.send(new ClientboundChunkBatchFinishedPacket(1));
                this.send(new ClientboundUpdateMobEffectPacket(
                        LIMBO_ENTITY_ID,
                        new MobEffectInstance(
                                MobEffects.BLINDNESS,
                                MobEffectInstance.INFINITE_DURATION,
                                0,
                                false,
                                false,
                                false),
                        false));

                sendChat(AuthManager.msg("This server uses /login authentication.", ChatFormatting.GOLD));
                if (globalMode || AuthManager.store().has(this.username)) {
                    sendChat(AuthManager.msg("Run /login <password> to continue.", ChatFormatting.YELLOW));
                } else {
                    sendChat(AuthManager.msg("Run /register <password> <password> to create your password.", ChatFormatting.YELLOW));
                }
                sendChat(AuthManager.msg("You have " + timeout + " seconds before you are disconnected.", ChatFormatting.GRAY));
            } finally {
                this.resumeFlushing();
            }
        }

        private Object invokeProxy(Object proxy, Method method, Object[] args) throws Throwable {
            Class<?> declaring = method.getDeclaringClass();
            if (declaring == Object.class) {
                return switch (method.getName()) {
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "toString" -> "AuthLimbo(" + this.username + ")";
                    default -> method.invoke(this, args);
                };
            }

            // Route inbound packets strictly by packet class (100% remap-safe across Fabric Intermediary & NeoForge).
            if (args != null && args.length == 1 && args[0] instanceof Packet<?> packet) {
                if (method.getReturnType() == boolean.class) {
                    return this.shouldHandleMessage(packet);
                }
                handleInboundPacket(packet);
                return null;
            }

            if (declaring.isAssignableFrom(LimboSession.class)) {
                try {
                    return method.invoke(this, args);
                } catch (InvocationTargetException e) {
                    throw e.getCause();
                }
            }

            if (method.isDefault()) {
                return InvocationHandler.invokeDefault(proxy, method, args);
            }

            return defaultReturnValue(method.getReturnType());
        }

        private void handleInboundPacket(Packet<?> packet) {
            if (packet instanceof ServerboundKeepAlivePacket keepAlive) {
                this.handleKeepAlive(keepAlive);
                return;
            }
            if (packet instanceof ServerboundPongPacket pong) {
                this.handlePong(pong);
                return;
            }
            if (packet instanceof ServerboundPingRequestPacket ping) {
                this.handlePingRequest(ping);
                return;
            }
            if (packet instanceof ServerboundClientInformationPacket info) {
                this.handleClientInformation(info);
                return;
            }
            if (packet instanceof ServerboundConfigurationAcknowledgedPacket) {
                onConfigurationAcknowledged();
                return;
            }
            if (this.waitingForSwitchToConfig) {
                return;
            }
            if (packet instanceof ServerboundChatCommandPacket cmd) {
                onChatCommand(cmd.command());
                return;
            }
            if (packet instanceof ServerboundChatCommandSignedPacket signedCmd) {
                onChatCommand(signedCmd.command());
                return;
            }
            if (packet instanceof ServerboundChatPacket) {
                onChat();
            }
            // All other gameplay/inventory/movement/interaction/custom packets are dropped.
        }

        private void onChat() {
            this.server.execute(() -> {
                if (!this.connection.isConnected() || this.waitingForSwitchToConfig) {
                    return;
                }
                sendChat(AuthManager.msg(AuthManager.pendingPrompt("chatting"), ChatFormatting.RED));
            });
        }

        private void onChatCommand(String rawCommand) {
            this.server.execute(() -> {
                if (!this.connection.isConnected() || this.waitingForSwitchToConfig) {
                    return;
                }
                if (rawCommand == null) {
                    return;
                }
                String trimmed = rawCommand.startsWith("/") ? rawCommand.substring(1) : rawCommand;
                if (trimmed.equals("login") || trimmed.startsWith("login ")) {
                    String password = trimmed.length() > 6 ? trimmed.substring(6) : "";
                    if (password.isEmpty()) {
                        sendChat(AuthManager.msg("Usage: /login <password>", ChatFormatting.RED));
                        return;
                    }
                    handleLoginCommand(password);
                    return;
                }
                if (trimmed.equals("register") || trimmed.startsWith("register ")) {
                    String rest = trimmed.length() > 9 ? trimmed.substring(9).trim() : "";
                    handleRegisterCommand(rest);
                    return;
                }
                sendChat(AuthManager.msg(AuthManager.pendingPrompt("running commands"), ChatFormatting.RED));
            });
        }

        private void handleLoginCommand(String password) {
            OfflineUtilsConfig.Auth auth = OfflineUtilsConfig.INSTANCE.auth;
            boolean authenticated;
            if (auth.hasGlobalPassword()) {
                authenticated = PasswordStore.verifyEncodedHash(auth.globalPassword, password);
            } else {
                if (!AuthManager.store().has(this.username)) {
                    sendChat(AuthManager.msg(
                            "No password is set. Use /register <password> <password>.", ChatFormatting.RED));
                    return;
                }
                authenticated = AuthManager.store().verify(this.username, password);
            }

            if (authenticated) {
                completeLogin("Logged in. Entering the server...");
                return;
            }

            this.attempts++;
            int left = auth.maxAttempts - this.attempts;
            if (left <= 0) {
                this.disconnect(AuthManager.msg("Too many failed login attempts.", ChatFormatting.RED));
                return;
            }
            sendChat(AuthManager.msg(
                    "Wrong password. " + left + " attempt" + (left == 1 ? "" : "s") + " left.",
                    ChatFormatting.RED));
        }

        private void handleRegisterCommand(String rest) {
            OfflineUtilsConfig.Auth auth = OfflineUtilsConfig.INSTANCE.auth;
            if (auth.hasGlobalPassword()) {
                sendChat(AuthManager.msg(
                        "Registration is disabled while a global password is set. Use /login <password>.",
                        ChatFormatting.RED));
                return;
            }
            if (AuthManager.store().has(this.username)) {
                sendChat(AuthManager.msg(
                        "This account already has a password. Use /login <password>.", ChatFormatting.RED));
                return;
            }
            String[] parts = rest.isEmpty() ? new String[0] : rest.split("\\s+");
            if (parts.length != 2) {
                sendChat(AuthManager.msg("Usage: /register <password> <password>", ChatFormatting.RED));
                return;
            }
            String password = parts[0];
            String confirm = parts[1];
            if (!AuthManager.validLength(password)) {
                sendChat(AuthManager.msg("Password must be between "
                        + auth.minPasswordLength + " and "
                        + auth.maxPasswordLength + " characters.", ChatFormatting.RED));
                return;
            }
            if (!password.equals(confirm)) {
                sendChat(AuthManager.msg("Passwords do not match.", ChatFormatting.RED));
                return;
            }

            AuthManager.store().put(this.username, this.uuid.toString(), password);
            LOGGER.info("Registered password for {}", this.username);
            completeLogin("Password created. Entering the server...");
        }

        private void completeLogin(String message) {
            this.waitingForSwitchToConfig = true;
            AuthManager.markAuthenticated(this.connection, this.username);
            sendChat(AuthManager.msg(message, ChatFormatting.GREEN));
            this.send(ClientboundStartConfigurationPacket.INSTANCE);
            this.connection.setupOutboundProtocol(ConfigurationProtocols.CLIENTBOUND);
        }

        private void onConfigurationAcknowledged() {
            if (!this.waitingForSwitchToConfig) {
                this.connection.setReadOnly();
                this.server.execute(() -> this.disconnect(Component.literal("Unexpected configuration acknowledgement.")));
                return;
            }
            CommonListenerCookie nextCookie = LoaderHooks.withConnectionType(
                    this, this.createCookie(this.clientInformation));
            ServerConfigurationPacketListenerImpl next =
                    new ServerConfigurationPacketListenerImpl(this.server, this.connection, nextCookie);
            this.connection.setupInboundProtocol(ConfigurationProtocols.SERVERBOUND, next);
            this.server.execute(() -> {
                if (this.connection.isConnected()) {
                    next.returnToWorld();
                }
            });
        }

        private void sendChat(Component component) {
            this.send(new ClientboundSystemChatPacket(component, false));
        }

        @Override
        public void tick() {
            this.keepConnectionAlive();
            if (!this.waitingForSwitchToConfig && !OfflineUtilsConfig.INSTANCE.auth.enabled) {
                completeLogin("Authentication disabled. Entering the server...");
                return;
            }
            if (!this.waitingForSwitchToConfig && Instant.now().getEpochSecond() >= this.deadline) {
                this.disconnect(AuthManager.msg("Login timed out. Reconnect and use /login.", ChatFormatting.RED));
            }
        }

        @Override
        protected GameProfile playerProfile() {
            return this.profile;
        }

        @Override
        public boolean isAcceptingMessages() {
            return this.connection.isConnected();
        }

        @Override
        public ConnectionProtocol protocol() {
            return ConnectionProtocol.PLAY;
        }

        @Override
        public void handleClientInformation(ServerboundClientInformationPacket packet) {
            this.clientInformation = packet.information();
        }

        @Override
        public void handlePingRequest(ServerboundPingRequestPacket packet) {
            this.send(new ClientboundPongResponsePacket(packet.getTime()));
        }

        @Override
        public void handleCustomPayload(ServerboundCustomPayloadPacket packet) {
            // Never process modded payloads from unauthenticated connections.
        }

        @Override
        public void handleResourcePackResponse(ServerboundResourcePackPacket packet) {
        }

        @Override
        public void handleCookieResponse(ServerboundCookieResponsePacket packet) {
        }

        @Override
        public void onDisconnect(DisconnectionDetails details) {
            LOGGER.info("{} disconnected before logging in: {}", this.username, details.reason().getString());
            AuthManager.clearAuthenticated(this.connection);
            super.onDisconnect(details);
        }

        private static Object defaultReturnValue(Class<?> returnType) {
            if (returnType == boolean.class) {
                return false;
            }
            if (returnType == int.class) {
                return 0;
            }
            if (returnType == long.class) {
                return 0L;
            }
            if (returnType == float.class) {
                return 0.0f;
            }
            if (returnType == double.class) {
                return 0.0d;
            }
            if (returnType == short.class) {
                return (short) 0;
            }
            if (returnType == byte.class) {
                return (byte) 0;
            }
            if (returnType == char.class) {
                return '\0';
            }
            return null;
        }
    }
}
