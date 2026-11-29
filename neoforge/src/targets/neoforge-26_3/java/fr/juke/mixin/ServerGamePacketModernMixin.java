package fr.juke.mixin;

import fr.juke.auth.AuthManager;
import net.minecraft.ChatFormatting;
import net.minecraft.network.protocol.game.ServerboundChatCommandSignedPacket;
import net.minecraft.network.protocol.game.ServerboundSpectatorActionPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The two packet handlers that only exist from 26.2 on:
 * {@code ServerboundSpectatorActionPacket} and the signed chat command
 * packet. They live in their own mixin class and their own mixin config
 * because the packet types do not exist on 1.21.x or 26.1, so a class that
 * mentions them cannot even be loaded there.
 *
 * <p>Only the 26.3 rows include {@code src/targets/<row>/java} and
 * {@code src/targets/<row>/resources}, which is what puts this mixin and its
 * config in exactly those JARs. Behaviour is the same as the 26.3 branch:
 * spectator actions are frozen like any other gameplay packet, and a signed
 * chat command is blocked unless it is {@code /login} or {@code /register}.</p>
 */
@Mixin(ServerGamePacketListenerImpl.class)
public abstract class ServerGamePacketModernMixin {
    @Shadow
    public ServerPlayer player;

    @Inject(method = "handleSpectatorAction", at = @At("HEAD"), cancellable = true)
    private void offlineUtils$blockSpectator(ServerboundSpectatorActionPacket packet, CallbackInfo ci) {
        if (AuthManager.isPending(this.player)) {
            ci.cancel();
        }
    }

    @Inject(method = "handleSignedChatCommand", at = @At("HEAD"), cancellable = true)
    private void offlineUtils$blockSignedCommand(ServerboundChatCommandSignedPacket packet, CallbackInfo ci) {
        if (AuthManager.isPending(this.player) && !AuthManager.allowsWhilePending(packet.command())) {
            this.player.sendSystemMessage(AuthManager.msg(
                    "Use /login or /register before running commands.", ChatFormatting.RED));
            ci.cancel();
        }
    }
}
