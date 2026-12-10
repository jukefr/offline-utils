package fr.juke.compat;

import com.mojang.authlib.GameProfile;
import com.mojang.authlib.properties.Property;
import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.tree.RootCommandNode;
import fr.juke.auth.AuthLimbo;
import fr.juke.util.LoaderHooks;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.SharedSuggestionProvider;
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
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;

import java.net.SocketAddress;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * The only file that differs between Minecraft API eras.
 *
 * <p>Every row in {@code gradle/targets.properties} names an era in its
 * {@code compat} field, and the build adds {@code src/compat/<era>/java} to
 * that row's source set. Code in {@code src/main/java} calls this class
 * instead of the era-specific Minecraft or authlib API, so the shared code
 * compiles unchanged on every row.</p>
 *
 * <p>This copy is the 1.21.1 era: authlib only has the JavaBean getters
 * ({@code getName}, {@code getProperties}), the profile is mutable, permission
 * checks use {@code hasPermission(int)}, and there is no
 * {@code setPermanentlyInvulnerable}. It must behave exactly like the 1.21.1
 * branch did before the matrix port, including mutating the profile in place.</p>
 */
public final class Platform {
    private Platform() {
    }

    public static String username(ServerPlayer player) {
        return player.getGameProfile().getName();
    }

    /** Freezes the player for as long as the login gate is pending. */
    public static void freeze(ServerPlayer player) {
        player.setInvulnerable(true);
    }

    public static void unfreeze(ServerPlayer player) {
        player.setInvulnerable(false);
    }

    /** {@code /offlineutils reload} and {@code /offlineutils status}: gamemaster. */
    public static boolean canUseOperatorCommands(CommandSourceStack source) {
        return source.hasPermission(2);
    }

    /** {@code /offlineutils reset}: admin. */
    public static boolean canUseAdminCommands(CommandSourceStack source) {
        return source.hasPermission(3);
    }

    public static Predicate<CommandSourceStack> operatorRequirement() {
        return Platform::canUseOperatorCommands;
    }

    public static Predicate<CommandSourceStack> adminRequirement() {
        return Platform::canUseAdminCommands;
    }

    public static ArgumentType<String> wordArgument() {
        return StringArgumentType.word();
    }

    public static ArgumentType<String> greedyStringArgument() {
        return StringArgumentType.greedyString();
    }

    public static String profileName(GameProfile profile) {
        return profile.getName();
    }

    public static UUID profileId(GameProfile profile) {
        return profile.getId();
    }

    public static Component canPlayerLogin(PlayerList playerList, SocketAddress address, GameProfile profile) {
        return playerList.canPlayerLogin(address, profile);
    }

    public static void setupLimboInbound(
            Connection connection,
            MinecraftServer server,
            CommonListenerCookie cookie,
            ServerGamePacketListener listener) {
        connection.setupInboundProtocol(
                GameProtocols.SERVERBOUND_TEMPLATE.bind(LoaderHooks.bufDecorator(server, cookie)),
                listener);
    }

    public static ClientboundLoginPacket createLimboLoginPacket(int entityId, ServerLevel refLevel) {
        CommonPlayerSpawnInfo spawnInfo = new CommonPlayerSpawnInfo(
                refLevel.dimensionTypeRegistration(),
                refLevel.dimension(),
                0L,
                GameType.SPECTATOR,
                null,
                false,
                true,
                Optional.empty(),
                0);
        return new ClientboundLoginPacket(
                entityId, false, Set.of(refLevel.dimension()),
                1, 2, 2, true, false, false, spawnInfo, false);
    }

    public static ClientboundPlayerPositionPacket createLimboPositionPacket(
            double x, double y, double z, int teleportId) {
        return new ClientboundPlayerPositionPacket(x, y, z, 0.0f, 0.0f, Set.of(), teleportId);
    }

    public static ClientboundCommandsPacket createLimboCommandsPacket(boolean globalPassword) {
        RootCommandNode<SharedSuggestionProvider> root = AuthLimbo.buildCommandTree(globalPassword);
        return new ClientboundCommandsPacket(root);
    }

    public static Holder<Biome> voidBiome(MinecraftServer server) {
        return server.registryAccess().registryOrThrow(Registries.BIOME).getHolderOrThrow(Biomes.THE_VOID);
    }

    /**
     * Returns a profile carrying the signed textures property. The 1.21.1
     * profile hands out a mutable {@code PropertyMap}, and that is the
     * behaviour this era shipped with.
     */
    public static GameProfile withTextures(GameProfile profile, String value, String signature) {
        profile.getProperties().removeAll("textures");
        profile.getProperties().put("textures", new Property("textures", value, signature));
        return profile;
    }
}
