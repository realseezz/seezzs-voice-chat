package realseezz.seezzvc.client;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import realseezz.seezzvc.client.audio.VoiceAudioEngine;
import realseezz.seezzvc.client.config.VoiceConfig;
import realseezz.seezzvc.client.gui.VoiceSettingsScreen;
import realseezz.seezzvc.client.net.PeerState;
import realseezz.seezzvc.client.net.VoiceNetwork;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

public class SeezzSVoiceChatClient implements ClientModInitializer {
	public static final String MOD_ID = "seezz-voice-chat";
	public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

	private static final KeyMapping.Category CATEGORY =
		KeyMapping.Category.register(Identifier.fromNamespaceAndPath(MOD_ID, "voice"));

	private static KeyMapping pttKey;
	private static KeyMapping muteKey;
	private static KeyMapping deafenKey;
	private static KeyMapping settingsKey;

	private static VoiceNetwork network;
	private static VoiceAudioEngine audioEngine;
	private static boolean soundPhysicsLoaded = false;
	private int tickCounter = 0;

	public static VoiceNetwork getNetwork() {
		return network;
	}

	public static VoiceAudioEngine getAudioEngine() {
		return audioEngine;
	}

	public static KeyMapping getPttKey() {
		return pttKey;
	}

	public static KeyMapping getMuteKey() {
		return muteKey;
	}

	public static KeyMapping getDeafenKey() {
		return deafenKey;
	}

	public static KeyMapping getSettingsKey() {
		return settingsKey;
	}

	@Override
	public void onInitializeClient() {
		VoiceConfig.init(FabricLoader.getInstance().getConfigDir());
		soundPhysicsLoaded = FabricLoader.getInstance().isModLoaded("sound_physics_remastered");

		network = new VoiceNetwork();
		audioEngine = new VoiceAudioEngine(network);
		audioEngine.setSoundPhysicsCompat(soundPhysicsLoaded);
		if (soundPhysicsLoaded) {
			LOGGER.info("Detected Sound Physics Remastered; enabling occlusion & reverb compatibility.");
		}
		audioEngine.start();

		pttKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
			"key.seezzvc.ptt", InputConstants.Type.KEYBOARD, InputConstants.KEY_V, CATEGORY
		));
		muteKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
			"key.seezzvc.mute", InputConstants.Type.KEYBOARD, InputConstants.KEY_M, CATEGORY
		));
		deafenKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
			"key.seezzvc.deafen", InputConstants.Type.KEYBOARD, InputConstants.KEY_N, CATEGORY
		));
		settingsKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
			"key.seezzvc.settings", InputConstants.Type.KEYBOARD, InputConstants.KEY_B, CATEGORY
		));

		ClientTickEvents.END_CLIENT_TICK.register(this::onClientTick);

		ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
			audioEngine.updateListener(false, 0, 0, 0, 0, 0);
			for (PeerState p : network.getPeers()) {
				p.inWorld = false;
				p.occlusion = 0.0f;
			}
		});

		ClientLifecycleEvents.CLIENT_STOPPING.register(client -> {
			network.getLanDiscovery().stopListening();
			audioEngine.stop();
			network.disconnect();
		});
	}

	private void onClientTick(Minecraft mc) {
		VoiceConfig cfg = VoiceConfig.get();

		while (muteKey.consumeClick()) {
			cfg.muted = !cfg.muted;
			VoiceConfig.save();
		}
		while (deafenKey.consumeClick()) {
			cfg.deafened = !cfg.deafened;
			VoiceConfig.save();
		}
		while (settingsKey.consumeClick()) {
			mc.gui.setScreen(new VoiceSettingsScreen(mc.gui.screen(), network, audioEngine));
		}

		audioEngine.setPttHeld(mc.gui.screen() == null && pttKey.isDown());

		if (mc.player == null || mc.level == null) {
			audioEngine.updateListener(false, 0, 0, 0, 0, 0);
			return;
		}

		network.setIdentity(mc.player.getUUID(), mc.player.getName().getString());
		double ex = mc.player.getX();
		double ey = mc.player.getEyeY();
		double ez = mc.player.getZ();
		audioEngine.updateListener(true, ex, ey, ez, mc.player.getYRot(), mc.player.getXRot());

		boolean doOcclusion = soundPhysicsLoaded && (++tickCounter % 4 == 0);
		if (doOcclusion) {
			boolean skyVisible = mc.level.canSeeSky(mc.player.blockPosition());
			audioEngine.setRoomEnclosure(skyVisible ? 0.0f : 0.75f);
		}

		if (!network.getPeers().isEmpty()) {
			Map<UUID, AbstractClientPlayer> loaded = new HashMap<>();
			for (AbstractClientPlayer player : mc.level.players()) {
				loaded.put(player.getUUID(), player);
			}
			Vec3 listenerEye = new Vec3(ex, ey, ez);
			for (PeerState peer : network.getPeers()) {
				AbstractClientPlayer entity = loaded.get(peer.uuid);
				if (entity != null) {
					peer.inWorld = true;
					peer.posX = entity.getX();
					peer.posY = entity.getEyeY();
					peer.posZ = entity.getZ();
					peer.name = entity.getName().getString();

					if (doOcclusion) {
						Vec3 targetEye = new Vec3(peer.posX, peer.posY, peer.posZ);
						ClipContext ctx = new ClipContext(
							listenerEye, targetEye,
							ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, mc.player
						);
						HitResult hit = mc.level.clip(ctx);
						float targetOcc = hit.getType() == HitResult.Type.BLOCK ? 1.0f : 0.0f;
						peer.occlusion = peer.occlusion * 0.6f + targetOcc * 0.4f;
					}
				} else {
					peer.inWorld = false;
					peer.occlusion = 0.0f;
				}
			}
		}
	}
}
