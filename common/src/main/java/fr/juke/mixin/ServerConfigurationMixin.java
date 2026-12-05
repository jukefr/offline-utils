package fr.juke.mixin;

import com.mojang.authlib.GameProfile;
import fr.juke.auth.AuthLimbo;
import fr.juke.auth.AuthManager;
import fr.juke.compat.Platform;
import fr.juke.util.LoaderHooks;
import net.minecraft.network.Connection;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.configuration.ServerboundFinishConfigurationPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.network.ConfigurationTask;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import net.minecraft.server.network.ServerConfigurationPacketListenerImpl;
import net.minecraft.server.network.config.JoinWorldTask;
import net.minecraft.server.players.PlayerList;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Queue;

/**
 * Intercepts unauthenticated players at the end of Configuration phase so they
 * enter {@link AuthLimbo} instead of spawning into the world.
 */
@Mixin(ServerConfigurationPacketListenerImpl.class)
public abstract class ServerConfigurationMixin extends ServerCommonPacketListenerImpl {
    @Shadow
    @Final
    private GameProfile gameProfile;

    @Shadow
    @Final
    private Queue<ConfigurationTask> configurationTasks;

    @Shadow
    private ClientInformation clientInformation;

    @Shadow
    private void startNextTask() {
    }

    protected ServerConfigurationMixin(MinecraftServer server, Connection connection, CommonListenerCookie cookie) {
        super(server, connection, cookie);
    }

    @Inject(method = "returnToWorld", at = @At("HEAD"), cancellable = true)
    private void offlineUtils$skipWorldPrepBeforeAuth(CallbackInfo ci) {
        if (AuthManager.needsLimbo(this.connection, this.gameProfile)) {
            this.configurationTasks.add(new JoinWorldTask());
            this.startNextTask();
            ci.cancel();
        }
    }

    @Inject(
            method = "handleConfigurationFinished",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/server/players/PlayerList;getPlayer(Ljava/util/UUID;)Lnet/minecraft/server/level/ServerPlayer;"),
            cancellable = true)
    private void offlineUtils$enterLimboBeforeSpawn(ServerboundFinishConfigurationPacket packet, CallbackInfo ci) {
        if (!AuthManager.needsLimbo(this.connection, this.gameProfile)) {
            AuthManager.onEnteringWorld(this.connection, this.gameProfile);
            return;
        }

        PlayerList playerList = this.server.getPlayerList();
        if (playerList.getPlayer(Platform.profileId(this.gameProfile)) != null) {
            this.disconnect(PlayerList.DUPLICATE_LOGIN_DISCONNECT_MESSAGE);
            ci.cancel();
            return;
        }

        Component denial = Platform.canPlayerLogin(playerList, this.connection.getRemoteAddress(), this.gameProfile);
        if (denial != null) {
            this.disconnect(denial);
            ci.cancel();
            return;
        }

        CommonListenerCookie cookie = LoaderHooks.withConnectionType(
                this, this.createCookie(this.clientInformation));
        AuthLimbo.enter(this.server, this.connection, this.gameProfile, cookie);
        ci.cancel();
    }

    @Inject(method = "onDisconnect", at = @At("HEAD"))
    private void offlineUtils$clearAuthOnDisconnect(DisconnectionDetails details, CallbackInfo ci) {
        AuthManager.clearAuthenticated(this.connection);
    }
}
