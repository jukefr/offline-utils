package fr.juke.compat;

import com.google.common.collect.LinkedHashMultimap;
import com.google.common.collect.Multimap;
import com.mojang.authlib.GameProfile;
import com.mojang.authlib.properties.Property;
import com.mojang.authlib.properties.PropertyMap;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permissions;

/**
 * The only file that differs between Minecraft API eras.
 *
 * <p>Every row in {@code gradle/targets.properties} names an era in its
 * {@code compat} field, and the build adds {@code src/compat/<era>/java} to
 * that row's source set. Code in {@code src/main/java} calls this class
 * instead of the era-specific Minecraft or authlib API, so the shared code
 * compiles unchanged on every row.</p>
 *
 * <p>This copy is the 26.2+ era: record accessors on {@code GameProfile},
 * immutable profiles, {@code setPermanentlyInvulnerable}, and the
 * {@code Permissions} registry. It must behave exactly like the 26.3 branch
 * did before the matrix port.</p>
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

    public static String profileName(GameProfile profile) {
        return profile.name();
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
