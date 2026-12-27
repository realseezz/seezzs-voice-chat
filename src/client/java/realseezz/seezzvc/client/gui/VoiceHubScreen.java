package realseezz.seezzvc.client.gui;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import realseezz.seezzvc.client.audio.VoiceAudioEngine;
import realseezz.seezzvc.client.net.VoiceNetwork;

/**
 * Clean 2-option hub opened with the voice menu keybind (default: B).
 * Splits room management + player list from personal audio settings.
 */
public final class VoiceHubScreen extends Screen {
	private final Screen parent;
	private final VoiceNetwork network;
	private final VoiceAudioEngine audio;

	private int statusY = 0;

	public VoiceHubScreen(Screen parent, VoiceNetwork network, VoiceAudioEngine audio) {
		super(Component.literal("seezz's Voice Chat"));
		this.parent = parent;
		this.network = network;
		this.audio = audio;
	}

	@Override
	protected void init() {
		int cx = this.width / 2;
		int cy = this.height / 2;
		int btnW = 200;
		int btnH = 24;

		statusY = cy - 48;

		addRenderableWidget(Button.builder(Component.translatable("seezzvc.hub.rooms"), b -> {
			if (this.minecraft != null) {
				this.minecraft.gui.setScreen(new VoiceRoomsScreen(this, network, audio));
			}
		}).bounds(cx - btnW / 2, cy - 30, btnW, btnH)
			.tooltip(Tooltip.create(Component.translatable("seezzvc.tip.hub_rooms"))).build());

		addRenderableWidget(Button.builder(Component.translatable("seezzvc.hub.settings"), b -> {
			if (this.minecraft != null) {
				this.minecraft.gui.setScreen(new VoiceSettingsScreen(this, network, audio));
			}
		}).bounds(cx - btnW / 2, cy, btnW, btnH)
			.tooltip(Tooltip.create(Component.translatable("seezzvc.tip.hub_settings"))).build());

		addRenderableWidget(Button.builder(Component.translatable("seezzvc.hub.help"), b -> {
			if (this.minecraft != null) {
				this.minecraft.gui.setScreen(new VoiceHelpScreen(this));
			}
		}).bounds(cx - btnW / 2, cy + 30, btnW, btnH)
			.tooltip(Tooltip.create(Component.translatable("seezzvc.tip.hub_help"))).build());

		addRenderableWidget(Button.builder(Component.translatable("seezzvc.close"), b -> onClose())
			.bounds(cx - 70, cy + 62, 140, 20).build());
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics) {
		int cx = this.width / 2;
		int cy = this.height / 2;

		graphics.fill(cx - 125, cy - 78, cx + 125, cy + 92, 0x900B0F14);
		graphics.centeredText(this.font, this.title, cx, cy - 66, 0xFFFFFFFF);

		String st = network.getStatusText();
		int statusColor = statusColor(st);
		Component status = Component.translatable("seezzvc.status." + st, network.getPeerCount());
		graphics.centeredText(this.font, status, cx, statusY, statusColor);

		super.extractRenderState(graphics);
	}

	static int statusColor(String status) {
		return switch (status) {
			case "connected", "hosting" -> 0xFF4ADE80;
			case "hosting_symmetric", "hosting_lan" -> 0xFFFACC15;
			case "timeout", "timeout_symmetric", "wrong_password", "invalid_code", "error" -> 0xFFF87171;
			default -> 0xFF93C5FD;
		};
	}

	@Override
	public void onClose() {
		if (this.minecraft != null) {
			this.minecraft.gui.setScreen(parent);
		}
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}
}
