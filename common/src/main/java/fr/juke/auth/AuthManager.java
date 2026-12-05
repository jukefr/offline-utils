package fr.juke.auth;

import com.google.common.net.InetAddresses;
import com.mojang.authlib.GameProfile;
import fr.juke.compat.Platform;
import fr.juke.config.OfflineUtilsConfig;
import net.minecraft.ChatFormatting;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.time.Instant;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Coordinates password authentication for offline-mode players.
 *
 * <p>Unauthenticated connections are intercepted before the player is placed
 * into the world and held in {@link AuthLimbo} — a pitch-black void with no
 * server-side player entity, no world data, and no gameplay interaction —
 * until they pass {@code /login} or {@code /register}. Once authenticated,
 * the connection reconfigures cleanly into the real world.</p>
 */
public final class AuthManager {
    private static final Logger LOGGER = LogManager.getLogger("offline-utils");
    private static final PasswordStore STORE = new PasswordStore();
    private static final Map<UUID, PendingLogin> PENDING = new ConcurrentHashMap<>();
    private static final Map<String, Session> SESSIONS = new ConcurrentHashMap<>();
    private static final Set<Connection> AUTHENTICATED =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private static final Set<UUID> WELCOME_BACK = ConcurrentHashMap.newKeySet();

    private AuthManager() {
    }

    public static PasswordStore store() {
        return STORE;
    }

    public static boolean isPending(ServerPlayer player) {
        return player != null && PENDING.containsKey(player.getUUID());
    }

    /**
     * Returns {@code true} when a connecting client must complete password
     * authentication in {@link AuthLimbo} before spawning into the world.
     */
    public static boolean needsLimbo(Connection connection, GameProfile profile) {
        if (!OfflineUtilsConfig.INSTANCE.auth.enabled) {
            return false;
        }
        if (connection == null || connection.isMemoryConnection() || profile == null) {
            return false;
        }
        if (AUTHENTICATED.contains(connection)) {
            return false;
        }
        String name = Platform.profileName(profile);
        if (name == null || name.isEmpty()) {
            return false;
        }
        return !isSessionValid(name, remoteIp(connection));
    }

    /**
     * Marks a connection as authenticated after passing {@link AuthLimbo} and
     * records an IP session if {@code auth.sessionMinutes > 0}.
     */
    public static void markAuthenticated(Connection connection, String username) {
        if (connection != null) {
            AUTHENTICATED.add(connection);
        }
        recordSession(username, remoteIp(connection));
    }

    public static void clearAuthenticated(Connection connection) {
        if (connection != null) {
            AUTHENTICATED.remove(connection);
        }
    }

    /**
     * Called right before a connection finishes configuration and spawns into
     * the real world. Consumes the one-time limbo pass or flags session reuse
     * so {@link #onJoin(ServerPlayer)} can greet returning players.
     */
    public static void onEnteringWorld(Connection connection, GameProfile profile) {
        boolean fromLimbo = connection != null && AUTHENTICATED.remove(connection);
        if (!fromLimbo
                && OfflineUtilsConfig.INSTANCE.auth.enabled
                && connection != null
                && !connection.isMemoryConnection()
                && profile != null) {
            UUID id = Platform.profileId(profile);
            if (id != null) {
                WELCOME_BACK.add(id);
            }
        }
    }

    public static void onJoin(ServerPlayer player) {
        if (player == null) {
            return;
        }
        if (WELCOME_BACK.remove(player.getUUID())) {
            String name = Platform.username(player);
            player.sendSystemMessage(msg("Welcome back, " + name + ".", ChatFormatting.GREEN));
        }
    }

    public static void onDisconnect(ServerPlayer player) {
        if (player != null) {
            PENDING.remove(player.getUUID());
            WELCOME_BACK.remove(player.getUUID());
        }
    }

    public static void tick(MinecraftServer server) {
        if (!OfflineUtilsConfig.INSTANCE.auth.enabled || PENDING.isEmpty()) {
            return;
        }

        long now = Instant.now().getEpochSecond();
        for (Map.Entry<UUID, PendingLogin> entry : PENDING.entrySet()) {
            if (entry.getValue().deadline > now) {
                continue;
            }
            ServerPlayer player = server.getPlayerList().getPlayer(entry.getKey());
            PENDING.remove(entry.getKey());
            if (player != null) {
                player.connection.disconnect(msg("Login timed out. Reconnect and use /login.", ChatFormatting.RED));
            }
        }
    }

    public static void register(ServerPlayer player, String password, String confirm) {
        PendingLogin pending = pending(player);
        if (pending == null) {
            player.sendSystemMessage(msg("You are already logged in.", ChatFormatting.GRAY));
            return;
        }
        if (OfflineUtilsConfig.INSTANCE.auth.hasGlobalPassword()) {
            player.sendSystemMessage(msg("Registration is disabled while a global password is set. Use /login <password>.", ChatFormatting.RED));
            return;
        }
        if (STORE.has(pending.username)) {
            player.sendSystemMessage(msg("This account already has a password. Use /login <password>.", ChatFormatting.RED));
            return;
        }
        if (!validLength(password)) {
            player.sendSystemMessage(msg("Password must be between "
                    + OfflineUtilsConfig.INSTANCE.auth.minPasswordLength + " and "
                    + OfflineUtilsConfig.INSTANCE.auth.maxPasswordLength + " characters.", ChatFormatting.RED));
            return;
        }
        if (!password.equals(confirm)) {
            player.sendSystemMessage(msg("Passwords do not match.", ChatFormatting.RED));
            return;
        }

        STORE.put(pending.username, player.getUUID().toString(), password);
        complete(player, pending);
        player.sendSystemMessage(msg("Password created. Welcome to the server!", ChatFormatting.GREEN));
        LOGGER.info("Registered password for {}", pending.username);
    }

    public static void login(ServerPlayer player, String password) {
        PendingLogin pending = pending(player);
        if (pending == null) {
            player.sendSystemMessage(msg("You are already logged in.", ChatFormatting.GRAY));
            return;
        }

        OfflineUtilsConfig.Auth auth = OfflineUtilsConfig.INSTANCE.auth;
        boolean authenticated;
        if (auth.hasGlobalPassword()) {
            authenticated = PasswordStore.verifyEncodedHash(auth.globalPassword, password);
        } else {
            if (!STORE.has(pending.username)) {
                player.sendSystemMessage(msg("No password is set. Use /register <password> <password>.", ChatFormatting.RED));
                return;
            }
            authenticated = STORE.verify(pending.username, password);
        }

        if (authenticated) {
            complete(player, pending);
            player.sendSystemMessage(msg("Logged in. Welcome back!", ChatFormatting.GREEN));
            return;
        }

        pending.attempts++;
        int left = auth.maxAttempts - pending.attempts;
        if (left <= 0) {
            PENDING.remove(player.getUUID());
            player.connection.disconnect(msg("Too many failed login attempts.", ChatFormatting.RED));
            return;
        }
        player.sendSystemMessage(msg("Wrong password. " + left + " attempt" + (left == 1 ? "" : "s") + " left.", ChatFormatting.RED));
    }

    private static void complete(ServerPlayer player, PendingLogin pending) {
        PENDING.remove(player.getUUID());
        Platform.unfreeze(player);
        recordSession(pending.username, player.getIpAddress());
    }

    private static void recordSession(String username, String ip) {
        int minutes = OfflineUtilsConfig.INSTANCE.auth.sessionMinutes;
        if (minutes > 0 && username != null && ip != null) {
            SESSIONS.put(username.toLowerCase(),
                    new Session(ip, Instant.now().getEpochSecond() + minutes * 60L));
        }
    }

    private static boolean isSessionValid(String username, String ip) {
        if (username == null || ip == null) {
            return false;
        }
        Session session = SESSIONS.get(username.toLowerCase());
        if (session == null) {
            return false;
        }
        if (session.expiresAt <= Instant.now().getEpochSecond()) {
            SESSIONS.remove(username.toLowerCase());
            return false;
        }
        return session.ip.equals(ip);
    }

    public static String remoteIp(Connection connection) {
        if (connection == null) {
            return "<unknown>";
        }
        SocketAddress address = connection.getRemoteAddress();
        if (address instanceof InetSocketAddress inet && inet.getAddress() != null) {
            return InetAddresses.toAddrString(inet.getAddress());
        }
        return "<unknown>";
    }

    private static PendingLogin pending(ServerPlayer player) {
        if (!OfflineUtilsConfig.INSTANCE.auth.enabled) {
            return null;
        }
        return PENDING.get(player.getUUID());
    }

    public static void clearSessions() {
        SESSIONS.clear();
    }

    public static void clearSession(String username) {
        if (username != null) {
            SESSIONS.remove(username.toLowerCase());
        }
    }

    public static boolean validLength(String password) {
        OfflineUtilsConfig.Auth auth = OfflineUtilsConfig.INSTANCE.auth;
        return password != null
                && password.length() >= auth.minPasswordLength
                && password.length() <= auth.maxPasswordLength;
    }

    public static String pendingPrompt(String action) {
        return OfflineUtilsConfig.INSTANCE.auth.hasGlobalPassword()
                ? "Use /login before " + action + "."
                : "Use /login or /register before " + action + ".";
    }

    public static Component msg(String text, ChatFormatting color) {
        return Component.literal(text).withStyle(color);
    }

    /**
     * Commands that stay usable while the login gate is pending. The two
     * packet mixins share this predicate so every era blocks the same set.
     */
    public static boolean allowsWhilePending(String command) {
        String normalized = command.startsWith("/") ? command.substring(1) : command;
        return normalized.equals("login") || normalized.startsWith("login ")
                || normalized.equals("register") || normalized.startsWith("register ");
    }

    private static final class PendingLogin {
        private final String username;
        private final long deadline;
        private int attempts;

        private PendingLogin(String username, long deadline) {
            this.username = username;
            this.deadline = deadline;
        }
    }

    private record Session(String ip, long expiresAt) {
    }
}
