package fr.juke.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import fr.juke.auth.AuthManager;
import fr.juke.auth.PasswordStore;
import fr.juke.compat.Platform;
import fr.juke.config.OfflineUtilsConfig;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.server.level.ServerPlayer;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.util.Objects;

import static fr.juke.auth.AuthManager.msg;

public final class AuthCommands {
    private static final Logger LOGGER = LogManager.getLogger("offline-utils");

    private AuthCommands() {
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("login")
                .then(Commands.argument("password", StringArgumentType.greedyString())
                        .executes(ctx -> {
                            ServerPlayer player = ctx.getSource().getPlayerOrException();
                            AuthManager.login(player, StringArgumentType.getString(ctx, "password"));
                            return 1;
                        })));

        dispatcher.register(Commands.literal("register")
                .then(Commands.argument("password", StringArgumentType.word())
                        .then(Commands.argument("confirm", StringArgumentType.word())
                                .executes(ctx -> {
                                    ServerPlayer player = ctx.getSource().getPlayerOrException();
                                    AuthManager.register(player,
                                            StringArgumentType.getString(ctx, "password"),
                                            StringArgumentType.getString(ctx, "confirm"));
                                    return 1;
                                }))));

        dispatcher.register(Commands.literal("offlineutils")
                .then(Commands.literal("reload")
                        .requires(Platform::canUseOperatorCommands)
                        .executes(ctx -> {
                            String previousGlobal = OfflineUtilsConfig.INSTANCE.auth.globalPassword;
                            OfflineUtilsConfig.INSTANCE.load();
                            if (!Objects.equals(previousGlobal, OfflineUtilsConfig.INSTANCE.auth.globalPassword)) {
                                AuthManager.clearSessions();
                            }
                            ctx.getSource().sendSystemMessage(msg("offline-utils config reloaded.", ChatFormatting.GREEN));
                            return 1;
                        }))
                .then(Commands.literal("status")
                        .requires(Platform::canUseOperatorCommands)
                        .executes(ctx -> {
                            OfflineUtilsConfig cfg = OfflineUtilsConfig.INSTANCE;
                            String mode = cfg.auth.hasGlobalPassword() ? "global" : "per-player";
                            ctx.getSource().sendSystemMessage(msg("offline-utils 1.2.0", ChatFormatting.AQUA));
                            ctx.getSource().sendSystemMessage(msg("auth: " + cfg.auth.enabled
                                    + " (" + mode + "), skins: " + cfg.skins.enabled
                                    + ", accounts: " + AuthManager.store().size(), ChatFormatting.GRAY));
                            return 1;
                        }))
                .then(Commands.literal("reset")
                        .requires(Platform::canUseAdminCommands)
                        .then(Commands.argument("player", StringArgumentType.word())
                                .executes(ctx -> {
                                    String name = StringArgumentType.getString(ctx, "player");
                                    boolean removed = AuthManager.store().remove(name);
                                    if (removed) {
                                        AuthManager.clearSession(name);
                                    }
                                    ctx.getSource().sendSystemMessage(msg(removed
                                            ? "Removed the password for " + name + "."
                                            : "No password found for " + name + ".",
                                            removed ? ChatFormatting.GREEN : ChatFormatting.RED));
                                    return removed ? 1 : 0;
                                })))
                .then(Commands.literal("globalpassword")
                        .requires(Platform::canUseAdminCommands)
                        .then(Commands.literal("set")
                                .then(Commands.argument("password", StringArgumentType.greedyString())
                                        .executes(ctx -> {
                                            String password = StringArgumentType.getString(ctx, "password");
                                            if (!AuthManager.validLength(password)) {
                                                OfflineUtilsConfig.Auth auth = OfflineUtilsConfig.INSTANCE.auth;
                                                ctx.getSource().sendSystemMessage(msg("Password must be between "
                                                        + auth.minPasswordLength + " and "
                                                        + auth.maxPasswordLength + " characters.", ChatFormatting.RED));
                                                return 0;
                                            }
                                            try {
                                                OfflineUtilsConfig.INSTANCE.setGlobalPasswordHash(PasswordStore.encodeHash(password));
                                            } catch (IOException e) {
                                                LOGGER.error("Could not save global password", e);
                                                ctx.getSource().sendSystemMessage(msg(
                                                        "Could not save config/offline-utils.json.", ChatFormatting.RED));
                                                return 0;
                                            }
                                            AuthManager.clearSessions();
                                            LOGGER.info("Global password updated by {}", ctx.getSource().getTextName());
                                            ctx.getSource().sendSystemMessage(msg(
                                                    "Global password updated. All players will now log in with it.",
                                                    ChatFormatting.GREEN));
                                            if (!OfflineUtilsConfig.INSTANCE.auth.enabled) {
                                                ctx.getSource().sendSystemMessage(msg(
                                                        "Note: auth.enabled is currently false in config/offline-utils.json.",
                                                        ChatFormatting.YELLOW));
                                            }
                                            return 1;
                                        })))
                        .then(Commands.literal("clear")
                                .executes(ctx -> {
                                    if (!OfflineUtilsConfig.INSTANCE.auth.hasGlobalPassword()) {
                                        ctx.getSource().sendSystemMessage(msg(
                                                "No global password is set.", ChatFormatting.GRAY));
                                        return 0;
                                    }
                                    try {
                                        OfflineUtilsConfig.INSTANCE.setGlobalPasswordHash("");
                                    } catch (IOException e) {
                                        LOGGER.error("Could not clear global password", e);
                                        ctx.getSource().sendSystemMessage(msg(
                                                "Could not save config/offline-utils.json.", ChatFormatting.RED));
                                        return 0;
                                    }
                                    AuthManager.clearSessions();
                                    LOGGER.info("Global password cleared by {}", ctx.getSource().getTextName());
                                    ctx.getSource().sendSystemMessage(msg(
                                            "Global password cleared. Per-player authentication is active again.",
                                            ChatFormatting.GREEN));
                                    return 1;
                                }))));
    }
}
