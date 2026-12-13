package dev.s1mp1e.client.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** {@link PacketProcessorBudgetMixin}: PacketProcessor's private queued-packet record, handled one by one. */
@Mixin(targets = "net.minecraft.network.PacketProcessor$ListenerAndPacket")
public interface ListenerAndPacketInvoker {
    @Invoker("handle")
    void s1mp1e$handle();

    @Invoker("packet")
    net.minecraft.network.protocol.Packet<?> s1mp1e$packet();
}
