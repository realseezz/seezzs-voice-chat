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
import realseezz.seezzvc.client.net.VoiceNetwork;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Personal audio & keybind settings screen.
 * Room creation, LAN discovery, and per-player volumes live in {@link VoiceRoomsScreen}.
 */
public final class VoiceSettingsScreen extends Screen {
	private final Screen parent;
	private final VoiceAudioEngine audio;

	private List<String> inputDevices = List.of();
	private List<String> outputDevices = List.of();
	private int inputIdx = 0;
	private int outputIdx = 0;

	private KeyMapping awaitingKey = null;
	private final List<KeybindEntry> keybindEntries = new ArrayList<>();

	private record KeybindEntry(String labelKey, KeyMapping mapping, Button button) {}

	private int meterY = 0;
	private int keybindHeaderY = 0;
	private int netHeaderY = 0;
	private EditBox portBox;
	private EditBox stunBox;

	public VoiceSettingsScreen(Screen parent, VoiceNetwork network, VoiceAudioEngine audio) {
		super(Component.translatable("seezzvc.settings.title"));
		this.parent = parent;
		this.audio = audio;
	}

	@Override
	protected void init() {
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
		int y = 24;

		// Input & Output devices (left-click next, right-click previous)
		addRenderableWidget(new StepButton(
			colL, y, halfW, 18,
			deviceLabel("seezzvc.device.mic", inputDevices.get(inputIdx)),
			(btn, delta) -> {
				inputIdx = Math.floorMod(inputIdx + delta, inputDevices.size());
				cfg.inputDevice = inputDevices.get(inputIdx);
				btn.setMessage(deviceLabel("seezzvc.device.mic", cfg.inputDevice));
				audio.requestInputReload();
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
				audio.requestOutputReload();
				VoiceConfig.save();
			},
			Tooltip.create(Component.translatable("seezzvc.tip.spk_device"))
		));

		y += 21;

		// Input Gain & Output Volume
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

		// Noise Gate slider + live meter bar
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

		// Mode / 3D Spatial Audio / Mute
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

		// Keybind buttons (2x2 grid)
		keybindEntries.clear();
		addKeybindButton(colL, y, halfW, "seezzvc.bind.ptt", SeezzSVoiceChatClient.getPttKey());
		addKeybindButton(colR, y, halfW, "seezzvc.bind.mute", SeezzSVoiceChatClient.getMuteKey());
		y += 20;
		addKeybindButton(colL, y, halfW, "seezzvc.bind.deafen", SeezzSVoiceChatClient.getDeafenKey());
		addKeybindButton(colR, y, halfW, "seezzvc.bind.settings", SeezzSVoiceChatClient.getSettingsKey());
		refreshKeybindLabels();

		y += 22;
		netHeaderY = y;
		y += 11;

		// Network settings (Port, UPnP, VPN/virtual adapters, custom STUN, firewall helper)
		portBox = new EditBox(this.font, colL, y, 76, 18, Component.translatable("seezzvc.net.port"));
		portBox.setMaxLength(5);
		portBox.setValue(String.valueOf(cfg.listenPort));
		portBox.setHint(Component.literal("24455"));
		portBox.setTooltip(Tooltip.create(Component.translatable("seezzvc.tip.net_port")));
		addRenderableWidget(portBox);

		addRenderableWidget(Button.builder(boolLabel("seezzvc.net.upnp", cfg.useUpnp), b -> {
			cfg.useUpnp = !cfg.useUpnp;
			b.setMessage(boolLabel("seezzvc.net.upnp", cfg.useUpnp));
			VoiceConfig.save();
		}).bounds(colL + 80, y, 132, 18).tooltip(Tooltip.create(Component.translatable("seezzvc.tip.net_upnp"))).build());

		addRenderableWidget(Button.builder(boolLabel("seezzvc.net.vpn", cfg.includeVpnInterfaces), b -> {
			cfg.includeVpnInterfaces = !cfg.includeVpnInterfaces;
			b.setMessage(boolLabel("seezzvc.net.vpn", cfg.includeVpnInterfaces));
			VoiceConfig.save();
		}).bounds(colL + 216, y, fullW - 216, 18).tooltip(Tooltip.create(Component.translatable("seezzvc.tip.net_vpn"))).build());

		y += 20;

		stunBox = new EditBox(this.font, colL, y, 240, 18, Component.translatable("seezzvc.net.stun"));
		stunBox.setMaxLength(64);
		stunBox.setValue(cfg.customStunServer);
		stunBox.setHint(Component.translatable("seezzvc.net.stun.hint"));
		stunBox.setTooltip(Tooltip.create(Component.translatable("seezzvc.tip.net_stun")));
		addRenderableWidget(stunBox);

		addRenderableWidget(Button.builder(Component.translatable("seezzvc.net.firewall"), b -> {
			int port = parsePort(portBox.getValue(), cfg.listenPort);
			String cmd = "New-NetFirewallRule -DisplayName \"seezz-voice-chat UDP " + port
				+ "\" -Direction Inbound -Protocol UDP -LocalPort " + port + " -Action Allow";
			Minecraft.getInstance().keyboardHandler.setClipboard(cmd);
		}).bounds(colL + 244, y, fullW - 244, 18)
			.tooltip(Tooltip.create(Component.translatable("seezzvc.tip.net_firewall"))).build());

		// Back / Save & Close
		addRenderableWidget(Button.builder(Component.translatable("seezzvc.done"), b -> onClose())
			.bounds(cx - 90, this.height - 24, 180, 18).build());
	}

	private void addKeybindButton(int x, int y, int w, String labelKey, KeyMapping mapping) {
		Button[] ref = new Button[1];
		ref[0] = Button.builder(keybindLabel(labelKey, mapping, false, false), b -> {
			cancelAwaiting();
			awaitingKey = mapping;
			refreshKeybindLabels();
		}).bounds(x, y, w, 20)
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
		graphics.centeredText(this.font, this.title, cx, 10, 0xFFFFFFFF);

		graphics.text(this.font, Component.translatable("seezzvc.bind.header"), colL, keybindHeaderY, 0xFFD1D5DB, true);
		graphics.text(this.font, Component.translatable("seezzvc.net.header"), colL, netHeaderY, 0xFFD1D5DB, true);

		// Live microphone input level meter with noise gate marker
		graphics.fill(colL, meterY, colL + fullW, meterY + 6, 0xFF1F2937);
		float level = Math.min(1.0f, audio.getMicLevel() * 6.0f);
		int fillW = Math.round(level * fullW);
		int barColor = audio.isSelfSpeaking() ? 0xFF22C55E : 0xFF6B7280;
		if (fillW > 0) {
			graphics.fill(colL, meterY, colL + fillW, meterY + 6, barColor);
		}
		float gatePos = Math.min(1.0f, VoiceConfig.get().noiseGateThreshold * 6.0f);
		int gx = colL + Math.round(gatePos * fullW);
		graphics.fill(gx, meterY - 1, gx + 1, meterY + 7, 0xFFFACC15);

		super.extractRenderState(graphics);
	}

	@Override
	public void onClose() {
		cancelAwaiting();
		VoiceConfig cfg = VoiceConfig.get();
		if (portBox != null) {
			cfg.listenPort = parsePort(portBox.getValue(), cfg.listenPort);
		}
		if (stunBox != null) {
			cfg.customStunServer = stunBox.getValue().trim();
		}
		VoiceConfig.save();
		if (this.minecraft != null) {
			this.minecraft.gui.setScreen(parent);
		}
	}

	private static int parsePort(String raw, int fallback) {
		try {
			int p = Integer.parseInt(raw.trim());
			return (p > 0 && p <= 65535) ? p : fallback;
		} catch (Exception e) {
			return fallback;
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
