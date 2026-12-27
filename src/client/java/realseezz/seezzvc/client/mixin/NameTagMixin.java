package realseezz.seezzvc.client.mixin;

import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import realseezz.seezzvc.client.SeezzSVoiceChatClient;
import realseezz.seezzvc.client.net.PeerState;
import realseezz.seezzvc.client.net.VoiceNetwork;

/**
 * Adds a small square next to connected players' physical name tags:
 * green while speaking, gray while silent.
 */
@Mixin(EntityRenderer.class)
public abstract class NameTagMixin<T extends Entity> {
	@Inject(method = "getNameTag", at = @At("RETURN"), cancellable = true)
	private void seezzvc$appendSpeakingSquare(T entity, CallbackInfoReturnable<Component> cir) {
		if (!(entity instanceof AbstractClientPlayer player)) return;
		Component original = cir.getReturnValue();
		if (original == null) return;

		VoiceNetwork net = SeezzSVoiceChatClient.getNetwork();
		if (net == null || !net.isActive()) return;

		PeerState peer = net.getPeer(player.getUUID());
		if (peer == null) return;

		int color = peer.isSpeaking() ? 0x22C55E : 0x9CA3AF;
		Component square = Component.literal(" ■").withStyle(style -> style.withColor(color));
		cir.setReturnValue(original.copy().append(square));
	}
}
