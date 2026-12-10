package fr.juke.util;

import io.netty.buffer.ByteBuf;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;

import java.util.function.Function;

/**
 * Tiny loader-specific hooks for NeoForge 26.4+ so protocol switches retain the
 * negotiated {@code ConnectionType} alongside 26.4's {@code ClientDebugInfo}.
 */
public final class LoaderHooks {
    private LoaderHooks() {
    }

    public static CommonListenerCookie withConnectionType(
            ServerCommonPacketListenerImpl listener, CommonListenerCookie cookie) {
        return new CommonListenerCookie(
                cookie.gameProfile(),
                cookie.latency(),
                cookie.clientInformation(),
                cookie.transferred(),
                cookie.debugInfo(),
                listener.getConnectionType());
    }

    public static Function<ByteBuf, RegistryFriendlyByteBuf> bufDecorator(
            MinecraftServer server, CommonListenerCookie cookie) {
        return RegistryFriendlyByteBuf.decorator(server.registryAccess(), cookie.connectionType());
    }
}
