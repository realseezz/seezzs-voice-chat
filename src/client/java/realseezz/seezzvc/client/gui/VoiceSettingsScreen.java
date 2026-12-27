package realseezz.seezzvc.client.gui;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import realseezz.seezzvc.client.SeezzSVoiceChatClient;
import realseezz.seezzvc.client.audio.AudioDeviceManager;
import realseezz.seezzvc.client.audio.VoiceAudioEngine;
import realseezz.seezzvc.client.config.VoiceConfig;
import realseezz.seezzvc.client.net.LanDiscovery;
import realseezz.seezzvc.client.net.PeerState;
import realseezz.seezzvc.client.net.VoiceNetwork;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * In-game settings screen for "seezz's Voice Chat".
 * Includes named/password-protected host creation, live LAN rooms list,
 * full unabbreviated labels, helpful tooltips, and built-in keybind controls.
 */
public final class VoiceSettingsScreen extends Screen {
	private final Screen parent;
	private final VoiceNetwork network;
	private final VoiceAudioEngine audio;

	private EditBox roomNameBox;
	private EditBox passwordBox;
	private EditBox roomCodeBox;

	private List<String> inputDevices = List.of();
	private List<String> outputDevices = List.of();
	private int inputIdx = 0;
	private int outputIdx = 0;

	private KeyMapping awaitingKey = null;
	private Button awaitingButton = null;
	private String awaitingLabelKey = null;
	private final List<KeybindEntry> keybindEntries = new ArrayList<>();

	private record KeybindEntry(String labelKey, KeyMapping mapping, Button button) {}

	private int meterY = 0;
	private int statusY = 0;
	private int listHeaderY = 0;
	private int keybindHeaderY = 0;

	public VoiceSettingsScreen(Screen parent, VoiceNetwork network, VoiceAudioEngine audio) {
		super(Component.literal("seezz's Voice Chat"));
		this.parent = parent;
		this.network = network;
		this.audio = audio;
	}

	@Override
	protected void init() {
		network.getLanDiscovery().startListening();
		VoiceConfig cfg = VoiceConfig.get();

		inputDevices = new ArrayList<>();
		inputDevices.add("");
		inputDevices.addAll(AudioDeviceManager.listInputDevices());
		inputIdx = Math.max(0, inputDevices.indexOf(cfg.inputDevice));

		outputDevices = new ArrayList<>();
		outputDevices.add("");
		outputDevices.addAll(AudioDeviceManager.listOutputDevices());
		outputIdx = Math.max(0, outputDevices.indexOf(cfg.outputDevice));

		int cx = this.width / 2;
		int colL = cx - 190;
		int colR = cx + 4;
		int fullW = 380;
		int halfW = 186;
		int y = 22;

		// Row 1: Room Name + Optional Password
		roomNameBox = new EditBox(this.font, colL, y, halfW, 18, Component.translatable("seezzvc.room.name"));
		roomNameBox.setMaxLength(32);
		roomNameBox.setHint(Component.translatable("seezzvc.room.name.hint"));
		roomNameBox.setValue(!network.getRoomName().isEmpty() ? network.getRoomName() : cfg.roomName);
		roomNameBox.setTooltip(Tooltip.create(Component.translatable("seezzvc.tip.room_name")));
		addRenderableWidget(roomNameBox);

		passwordBox = new EditBox(this.font, colR, y, halfW, 18, Component.translatable("seezzvc.room.password"));
		passwordBox.setMaxLength(32);
		passwordBox.setHint(Component.translatable("seezzvc.room.password.hint"));
		passwordBox.setTooltip(Tooltip.create(Component.translatable("seezzvc.tip.room_password")));
		addRenderableWidget(passwordBox);

		y += 21;

		// Row 2: Room Code box + Host / Join
		roomCodeBox = new EditBox(this.font, colL, y, 200, 18, Component.translatable("seezzvc.room.code"));
		roomCodeBox.setMaxLength(48);
		roomCodeBox.setHint(Component.translatable("seezzvc.room.hint"));
		roomCodeBox.setValue(!network.getRoomCode().isEmpty() ? network.getRoomCode() : cfg.roomCode);
		roomCodeBox.setTooltip(Tooltip.create(Component.translatable("seezzvc.tip.room_code")));
		addRenderableWidget(roomCodeBox);

		addRenderableWidget(Button.builder(Component.translatable("seezzvc.room.host"), b -> {
			network.hostRoomAsync(roomNameBox.getValue(), passwordBox.getValue());
		}).bounds(colL + 204, y, 86, 18).tooltip(Tooltip.create(Component.translatable("seezzvc.tip.host"))).build());

		addRenderableWidget(Button.builder(Component.translatable("seezzvc.room.join"), b -> {
			network.joinRoomAsync(roomCodeBox.getValue(), passwordBox.getValue());
		}).bounds(colL + 294, y, 86, 18).tooltip(Tooltip.create(Component.translatable("seezzvc.tip.join"))).build());

		y += 21;

		// Row 3: Copy / Leave / Refresh List
		addRenderableWidget(Button.builder(Component.translatable("seezzvc.room.copy"), b -> {
			String code = !network.getRoomCode().isEmpty() ? network.getRoomCode() : roomCodeBox.getValue();
			if (!code.isEmpty()) {
				Minecraft.getInstance().keyboardHandler.setClipboard(code);
			}
		}).bounds(colL, y, 124, 18).tooltip(Tooltip.create(Component.translatable("seezzvc.tip.copy"))).build());

		addRenderableWidget(Button.builder(Component.translatable("seezzvc.room.leave"), b -> {
			network.disconnect();
		}).bounds(colL + 128, y, 124, 18).tooltip(Tooltip.create(Component.translatable("seezzvc.tip.leave"))).build());

		addRenderableWidget(Button.builder(Component.translatable("seezzvc.hosts.refresh"), b -> {
			this.clearWidgets();
			this.init();
		}).bounds(colL + 256, y, 124, 18).tooltip(Tooltip.create(Component.translatable("seezzvc.tip.refresh"))).build());

		y += 21;
		statusY = y;
		y += 12;

		// Row 4: Live LAN Rooms only (saved list removed per user request)
		listHeaderY = y;
		y += 11;

		List<LanDiscovery.DiscoveredHost> lanHosts = network.getLanDiscovery().getHosts();
		if (lanHosts.isEmpty()) {
			Button emptyBtn = Button.builder(Component.translatable("seezzvc.hosts.empty"), b -> {})
				.bounds(colL, y, fullW, 18).build();
			emptyBtn.active = false;
			addRenderableWidget(emptyBtn);
			y += 21;
		} else {
			int shown = Math.min(lanHosts.size(), 2);
			for (int i = 0; i < shown; i++) {
				LanDiscovery.DiscoveredHost h = lanHosts.get(i);
				String lock = h.passwordProtected ? " [Şifreli]" : "";
				String label = "[Aynı Ağ] " + h.name + lock + " (" + h.peerCount + " kişi)";
				addRenderableWidget(Button.builder(Component.literal(label), b -> {
					roomCodeBox.setValue(h.code);
					if (!h.passwordProtected || !passwordBox.getValue().isEmpty()) {
						network.joinRoomAsync(h.code, passwordBox.getValue());
					}
				}).bounds(colL, y, fullW, 18)
					.tooltip(Tooltip.create(Component.translatable(
						h.passwordProtected ? "seezzvc.tip.host_entry_locked" : "seezzvc.tip.host_entry",
						h.code
					))).build());
				y += 20;
			}
			y += 2;
		}

		// Row 5: Input & Output devices (left-click next, right-click previous)
		addRenderableWidget(new StepButton(
			colL, y, halfW, 18,
			deviceLabel("seezzvc.device.mic", inputDevices.get(inputIdx)),
			(btn, delta) -> {
				inputIdx = Math.floorMod(inputIdx + delta, inputDevices.size());
				cfg.inputDevice = inputDevices.get(inputIdx);
				btn.setMessage(deviceLabel("seezzvc.device.mic", cfg.inputDevice));
				audio.requestDeviceReload();
				VoiceConfig.save();
			},
			Tooltip.create(Component.translatable("seezzvc.tip.mic_device"))
		));

		addRenderableWidget(new StepButton(
			colR, y, halfW, 18,
			deviceLabel("seezzvc.device.spk", outputDevices.get(outputIdx)),
			(btn, delta) -> {
				outputIdx = Math.floorMod(outputIdx + delta, outputDevices.size());
				cfg.outputDevice = outputDevices.get(outputIdx);
				btn.setMessage(deviceLabel("seezzvc.device.spk", cfg.outputDevice));
				audio.requestDeviceReload();
				VoiceConfig.save();
			},
			Tooltip.create(Component.translatable("seezzvc.tip.spk_device"))
		));

		y += 21;

		// Row 6: Input Gain & Output Volume
		FloatSlider inSlider = new FloatSlider(
			colL, y, halfW, 18, cfg.inputGain / 2.5,
			v -> Component.translatable("seezzvc.gain.in", Math.round(v * 250.0)),
			v -> cfg.inputGain = (float) (v * 2.5)
		);
		inSlider.setTooltip(Tooltip.create(Component.translatable("seezzvc.tip.input_gain")));
		addRenderableWidget(inSlider);

		FloatSlider outSlider = new FloatSlider(
			colR, y, halfW, 18, cfg.outputVolume / 2.0,
			v -> Component.translatable("seezzvc.gain.out", Math.round(v * 200.0)),
			v -> cfg.outputVolume = (float) (v * 2.0)
		);
		outSlider.setTooltip(Tooltip.create(Component.translatable("seezzvc.tip.output_volume")));
		addRenderableWidget(outSlider);

		y += 21;

		// Row 7: Noise Gate slider + live meter bar
		FloatSlider gateSlider = new FloatSlider(
			colL, y, fullW, 18, (cfg.noiseGateThreshold - 0.002) / 0.148,
			v -> Component.translatable("seezzvc.gate", Math.round((0.002 + v * 0.148) * 1000.0)),
			v -> cfg.noiseGateThreshold = (float) (0.002 + v * 0.148)
		);
		gateSlider.setTooltip(Tooltip.create(Component.translatable("seezzvc.tip.noise_gate")));
		addRenderableWidget(gateSlider);

		y += 20;
		meterY = y;
		y += 9;

		// Row 8: Mode / 3D Spatial Audio / Mute
		int thirdW = 124;
		addRenderableWidget(Button.builder(modeLabel(cfg.pushToTalk), b -> {
			cfg.pushToTalk = !cfg.pushToTalk;
			b.setMessage(modeLabel(cfg.pushToTalk));
			VoiceConfig.save();
		}).bounds(colL, y, thirdW, 18).tooltip(Tooltip.create(Component.translatable("seezzvc.tip.mode"))).build());

		addRenderableWidget(Button.builder(boolLabel("seezzvc.spatial", cfg.spatialAudio), b -> {
			cfg.spatialAudio = !cfg.spatialAudio;
			b.setMessage(boolLabel("seezzvc.spatial", cfg.spatialAudio));
			VoiceConfig.save();
		}).bounds(colL + 128, y, thirdW, 18).tooltip(Tooltip.create(Component.translatable("seezzvc.tip.spatial"))).build());

		addRenderableWidget(Button.builder(boolLabel("seezzvc.mute", cfg.muted), b -> {
			cfg.muted = !cfg.muted;
			b.setMessage(boolLabel("seezzvc.mute", cfg.muted));
			VoiceConfig.save();
		}).bounds(colL + 256, y, thirdW, 18).tooltip(Tooltip.create(Component.translatable("seezzvc.tip.mute"))).build());

		y += 22;
		keybindHeaderY = y;
		y += 11;

		// Row 9: Keybind buttons (2x2 grid)
		keybindEntries.clear();
		addKeybindButton(colL, y, halfW, "seezzvc.bind.ptt", SeezzSVoiceChatClient.getPttKey());
		addKeybindButton(colR, y, halfW, "seezzvc.bind.mute", SeezzSVoiceChatClient.getMuteKey());
		y += 20;
		addKeybindButton(colL, y, halfW, "seezzvc.bind.deafen", SeezzSVoiceChatClient.getDeafenKey());
		addKeybindButton(colR, y, halfW, "seezzvc.bind.settings", SeezzSVoiceChatClient.getSettingsKey());
		refreshKeybindLabels();
		y += 22;

		// Connected peer quick mute buttons (up to 2 rows x 2)
		int shownPeers = 0;
		for (PeerState peer : network.getPeers()) {
			if (shownPeers >= 4) break;
			String key = peer.uuid.toString();
			int px = (shownPeers % 2 == 0) ? colL : colR;
			int py = y + (shownPeers / 2) * 20;
			addRenderableWidget(Button.builder(peerButtonLabel(peer.name, cfg.isPeerMuted(key)), b -> {
				cfg.togglePeerMuted(key);
				b.setMessage(peerButtonLabel(peer.name, cfg.isPeerMuted(key)));
				VoiceConfig.save();
			}).bounds(px, py, halfW, 18)
				.tooltip(Tooltip.create(Component.translatable("seezzvc.tip.peer_mute"))).build());
			shownPeers++;
		}

		// Save & Close
		addRenderableWidget(Button.builder(Component.translatable("seezzvc.done"), b -> onClose())
			.bounds(cx - 90, this.height - 24, 180, 18).build());
	}

	private void addKeybindButton(int x, int y, int w, String labelKey, KeyMapping mapping) {
		Button[] ref = new Button[1];
		ref[0] = Button.builder(keybindLabel(labelKey, mapping, false, false), b -> {
			cancelAwaiting();
			awaitingKey = mapping;
			awaitingButton = ref[0];
			awaitingLabelKey = labelKey;
			refreshKeybindLabels();
		}).bounds(x, y, w, 18)
			.tooltip(Tooltip.create(Component.translatable("seezzvc.tip.keybind"))).build();
		keybindEntries.add(new KeybindEntry(labelKey, mapping, ref[0]));
		addRenderableWidget(ref[0]);
	}

	private void refreshKeybindLabels() {
		for (KeybindEntry entry : keybindEntries) {
			boolean waiting = entry.mapping == awaitingKey;
			List<String> conflicts = getConflictingNames(entry.mapping);
			entry.button.setMessage(keybindLabel(entry.labelKey, entry.mapping, waiting, !conflicts.isEmpty()));
			if (!conflicts.isEmpty()) {
				String list = String.join(", ", conflicts);
				entry.button.setTooltip(Tooltip.create(
					Component.translatable("seezzvc.tip.keybind_conflict", list)
				));
			} else {
				entry.button.setTooltip(Tooltip.create(Component.translatable("seezzvc.tip.keybind")));
			}
		}
	}

	private List<String> getConflictingNames(KeyMapping mapping) {
		List<String> names = new ArrayList<>();
		if (mapping == null || mapping.isUnbound() || this.minecraft == null) return names;
		for (KeyMapping other : this.minecraft.options.keyMappings) {
			if (other != mapping && mapping.same(other)) {
				names.add(Component.translatable(other.getName()).getString());
			}
		}
		return names;
	}

	private void cancelAwaiting() {
		awaitingKey = null;
		awaitingButton = null;
		awaitingLabelKey = null;
		refreshKeybindLabels();
	}

	@Override
	public boolean keyPressed(KeyEvent event) {
		if (awaitingKey != null) {
			if (event.key() == InputConstants.KEY_ESCAPE) {
				cancelAwaiting();
				return true;
			}
			awaitingKey.setKey(InputConstants.Type.KEYBOARD.getOrCreate(event.key()));
			KeyMapping.resetMapping();
			if (this.minecraft != null) {
				this.minecraft.options.save();
			}
			cancelAwaiting();
			return true;
		}
		return super.keyPressed(event);
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics) {
		int cx = this.width / 2;
		int colL = cx - 190;
		int fullW = 380;

		graphics.fill(colL - 10, 4, colL + fullW + 10, this.height - 4, 0x800B0F14);

		String liveCode = network.getRoomCode();
		if (network.isHost() && !liveCode.isEmpty() && !liveCode.equals(roomCodeBox.getValue())) {
			roomCodeBox.setValue(liveCode);
		}

		graphics.centeredText(this.font, this.title, cx, 8, 0xFFFFFFFF);

		Component status = Component.translatable("seezzvc.status." + network.getStatusText(), network.getPeerCount());
		graphics.text(this.font, status, colL, statusY, 0xFF93C5FD, true);

		graphics.text(this.font, Component.translatable("seezzvc.hosts.header"), colL, listHeaderY, 0xFFD1D5DB, true);
		graphics.text(this.font, Component.translatable("seezzvc.bind.header"), colL, keybindHeaderY, 0xFFD1D5DB, true);

		// Live microphone input level meter with noise gate marker
		graphics.fill(colL, meterY, colL + fullW, meterY + 5, 0xFF1F2937);
		float level = Math.min(1.0f, audio.getMicLevel() * 6.0f);
		int fillW = Math.round(level * fullW);
		int barColor = audio.isSelfSpeaking() ? 0xFF22C55E : 0xFF6B7280;
		if (fillW > 0) {
			graphics.fill(colL, meterY, colL + fillW, meterY + 5, barColor);
		}
		float gatePos = Math.min(1.0f, VoiceConfig.get().noiseGateThreshold * 6.0f);
		int gx = colL + Math.round(gatePos * fullW);
		graphics.fill(gx, meterY - 1, gx + 1, meterY + 6, 0xFFFACC15);

		super.extractRenderState(graphics);
	}

	@Override
	public void onClose() {
		cancelAwaiting();
		network.getLanDiscovery().stopListening();
		VoiceConfig.get().roomName = roomNameBox.getValue().trim();
		VoiceConfig.save();
		if (this.minecraft != null) {
			this.minecraft.gui.setScreen(parent);
		}
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}

	private Component keybindLabel(String key, KeyMapping mapping, boolean waiting, boolean conflict) {
		if (waiting) {
			return Component.translatable(key, "§e...");
		}
		String raw = mapping.getTranslatedKeyMessage().getString();
		String val = conflict ? ("§e" + raw) : raw;
		return Component.translatable(key, val);
	}

	private Component deviceLabel(String key, String dev) {
		String shortName = (dev == null || dev.isEmpty())
			? Component.translatable("seezzvc.default").getString()
			: trimName(dev, 18);
		return Component.translatable(key, shortName);
	}

	private Component modeLabel(boolean ptt) {
		return Component.translatable(ptt ? "seezzvc.mode.ptt" : "seezzvc.mode.auto");
	}

	private Component boolLabel(String key, boolean enabled) {
		return Component.translatable(key, Component.translatable(enabled ? "seezzvc.on" : "seezzvc.off"));
	}

	private Component peerButtonLabel(String name, boolean muted) {
		return Component.literal((muted ? "§c[Susturuldu] " : "§a[Açık] ") + trimName(name, 18));
	}

	private static String trimName(String s, int max) {
		return s.length() <= max ? s : s.substring(0, max - 1) + "…";
	}

	private static final class StepButton extends Button.Plain {
		private final java.util.function.BiConsumer<Button, Integer> onStep;

		StepButton(int x, int y, int w, int h, Component message,
		           java.util.function.BiConsumer<Button, Integer> onStep,
		           Tooltip tooltip) {
			super(x, y, w, h, message, b -> {}, DEFAULT_NARRATION);
			this.onStep = onStep;
			this.setTooltip(tooltip);
		}

		@Override
		public void onPress(net.minecraft.client.input.InputWithModifiers input) {
			onStep.accept(this, 1);
		}

		@Override
		public boolean mouseClicked(MouseButtonEvent event, boolean doubled) {
			if (!this.active || !this.visible || !this.isMouseOver(event.x(), event.y())) {
				return false;
			}
			if (event.isRightMouse()) {
				this.playDownSound(Minecraft.getInstance().getSoundManager());
				onStep.accept(this, -1);
				return true;
			}
			return super.mouseClicked(event, doubled);
		}
	}

	private static final class FloatSlider extends AbstractSliderButton {
		private final Function<Double, Component> labelFn;
		private final Consumer<Double> applyFn;

		FloatSlider(int x, int y, int w, int h, double initial,
		            Function<Double, Component> labelFn,
		            Consumer<Double> applyFn) {
			super(x, y, w, h, labelFn.apply(clamp01(initial)), clamp01(initial));
			this.labelFn = labelFn;
			this.applyFn = applyFn;
		}

		@Override
		protected void updateMessage() {
			this.setMessage(labelFn.apply(this.value));
		}

		@Override
		protected void applyValue() {
			applyFn.accept(this.value);
			VoiceConfig.save();
		}

		private static double clamp01(double v) {
			return Math.max(0.0, Math.min(1.0, v));
		}
	}
}
