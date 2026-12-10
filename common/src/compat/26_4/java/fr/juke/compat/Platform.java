package fr.juke.compat;

import com.google.common.collect.LinkedHashMultimap;
import com.google.common.collect.Multimap;
import com.mojang.authlib.GameProfile;
import com.mojang.authlib.properties.Property;
import com.mojang.authlib.properties.PropertyMap;
import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.tree.CommandNode;
import com.mojang.brigadier.tree.RootCommandNode;
import fr.juke.auth.AuthLimbo;
import fr.juke.util.LoaderHooks;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.StringArgument;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundCommandsPacket;
import net.minecraft.network.protocol.game.ClientboundLoginPacket;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.network.protocol.game.CommonPlayerSpawnInfo;
import net.minecraft.network.protocol.game.GameProtocols;
import net.minecraft.network.protocol.game.ServerGamePacketListener;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.permissions.PermissionCheck;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.server.players.NameAndId;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.entity.PositionMoveRotation;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.phys.Vec3;

import java.net.SocketAddress;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * Minecraft 26.4+ API shim.
 *
 * <p>26.4 removed {@code SharedSuggestionProvider}, dropped {@code suggestionId}
 * from {@code ClientboundCommandsPacket.NodeInspector}, shortened
 * {@code CommonPlayerSpawnInfo} to 8 fields (removing {@code seed} and
 * {@code isDebug}), and enforced {@code PermissionProviderCheck} on command
 * {@code requires(...)} predicates.</p>
 */
public final class Platform {
    private Platform() {
    }

    public static String username(ServerPlayer player) {
        return player.getGameProfile().name();
    }

    /** Freezes the player for as long as the login gate is pending. */
    public static void freeze(ServerPlayer player) {
        player.setPermanentlyInvulnerable(true);
    }

    public static void unfreeze(ServerPlayer player) {
        player.setPermanentlyInvulnerable(false);
    }

    /** {@code /offlineutils reload} and {@code /offlineutils status}. */
    public static boolean canUseOperatorCommands(CommandSourceStack source) {
        return source.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER);
    }

    /** {@code /offlineutils reset}. */
    public static boolean canUseAdminCommands(CommandSourceStack source) {
        return source.permissions().hasPermission(Permissions.COMMANDS_ADMIN);
    }

    public static Predicate<CommandSourceStack> operatorRequirement() {
        return Commands.hasPermission(new PermissionCheck.Require(Permissions.COMMANDS_GAMEMASTER));
    }

    public static Predicate<CommandSourceStack> adminRequirement() {
        return Commands.hasPermission(new PermissionCheck.Require(Permissions.COMMANDS_ADMIN));
    }

    public static ArgumentType<String> wordArgument() {
        return StringArgument.word();
    }

    public static ArgumentType<String> greedyStringArgument() {
        return StringArgument.greedyString();
    }

    public static String profileName(GameProfile profile) {
        return profile.name();
    }

    public static UUID profileId(GameProfile profile) {
        return profile.id();
    }

    public static Component canPlayerLogin(PlayerList playerList, SocketAddress address, GameProfile profile) {
        return playerList.canPlayerLogin(address, new NameAndId(profile));
    }

    public static void setupLimboInbound(
            Connection connection,
            MinecraftServer server,
            CommonListenerCookie cookie,
            ServerGamePacketListener listener) {
        GameProtocols.Context context = new GameProtocols.Context() {
            @Override
            public boolean hasInfiniteMaterials() {
                return false;
            }

            @Override
            public boolean canUseCommandBlocks() {
                return false;
            }
        };
        connection.setupInboundProtocol(
                GameProtocols.SERVERBOUND_TEMPLATE.bind(LoaderHooks.bufDecorator(server, cookie), context),
                listener);
    }

    public static ClientboundLoginPacket createLimboLoginPacket(int entityId, ServerLevel refLevel) {
        CommonPlayerSpawnInfo spawnInfo = new CommonPlayerSpawnInfo(
                refLevel.dimensionTypeRegistration(),
                refLevel.dimension(),
                GameType.SPECTATOR,
                Optional.empty(),
                true,
                Optional.empty(),
                0,
                refLevel.getSeaLevel());
        return new ClientboundLoginPacket(
                entityId, false, Set.of(refLevel.dimension()),
                1, 2, 2, true, false, false, spawnInfo, false, false);
    }

    public static ClientboundPlayerPositionPacket createLimboPositionPacket(
            double x, double y, double z, int teleportId) {
        return ClientboundPlayerPositionPacket.of(
                teleportId,
                new PositionMoveRotation(new Vec3(x, y, z), Vec3.ZERO, 0.0f, 0.0f),
                Set.of());
    }

    public static ClientboundCommandsPacket createLimboCommandsPacket(boolean globalPassword) {
        RootCommandNode<Object> root = AuthLimbo.buildCommandTree(globalPassword);
        return new ClientboundCommandsPacket(root, new ClientboundCommandsPacket.NodeInspector<Object>() {
            @Override
            public boolean isExecutable(CommandNode<?> node) {
                return node.getCommand() != null;
            }

            @Override
            public boolean isRestricted(CommandNode<?> node) {
                return false;
            }
        });
    }

    public static Holder<Biome> voidBiome(MinecraftServer server) {
        return server.registryAccess().lookupOrThrow(Registries.BIOME).getOrThrow(Biomes.THE_VOID);
    }

    /**
     * Returns a profile carrying the signed textures property. 26.x profiles
     * can be immutable, so build a copy and leave the original untouched.
     */
    public static GameProfile withTextures(GameProfile profile, String value, String signature) {
        Multimap<String, Property> copy = LinkedHashMultimap.create(profile.properties());
        copy.removeAll("textures");
        copy.put("textures", new Property("textures", value, signature));
        return new GameProfile(profile.id(), profile.name(), new PropertyMap(copy));
    }
}
