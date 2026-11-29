package fr.juke.compat;

import com.mojang.authlib.GameProfile;
import com.mojang.authlib.properties.Property;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.level.ServerPlayer;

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

    public static String profileName(GameProfile profile) {
        return profile.getName();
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
