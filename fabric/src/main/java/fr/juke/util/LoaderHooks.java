package fr.juke.util;

import io.netty.buffer.ByteBuf;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;

import java.util.function.Function;

/**
 * Tiny loader-specific hooks for Fabric where {@link CommonListenerCookie}
 * and {@link RegistryFriendlyByteBuf#decorator} do not carry a NeoForge
 * connection type.
 */
public final class LoaderHooks {
    private LoaderHooks() {
    }

    public static CommonListenerCookie withConnectionType(
            ServerCommonPacketListenerImpl listener, CommonListenerCookie cookie) {
        return cookie;
    }

    public static Function<ByteBuf, RegistryFriendlyByteBuf> bufDecorator(
            MinecraftServer server, CommonListenerCookie cookie) {
        return RegistryFriendlyByteBuf.decorator(server.registryAccess());
    }
}
