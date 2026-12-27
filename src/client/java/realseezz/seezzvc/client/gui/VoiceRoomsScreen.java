package realseezz.seezzvc.client.gui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import realseezz.seezzvc.client.audio.VoiceAudioEngine;
import realseezz.seezzvc.client.config.VoiceConfig;
import realseezz.seezzvc.client.net.LanDiscovery;
import realseezz.seezzvc.client.net.PeerState;
import realseezz.seezzvc.client.net.VoiceNetwork;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Room management screen: create/join/copy/leave rooms, live LAN rooms list,
 * and connected player list with per-player volume sliders, mute toggles,
 * live speaking indicators, and pagination.
 */
public final class VoiceRoomsScreen extends Screen {
	private static final int PEERS_PER_PAGE = 4;

	private final Screen parent;
	private final VoiceNetwork network;
	private final VoiceAudioEngine audio;

	private EditBox roomNameBox;
	private EditBox passwordBox;
	private EditBox roomCodeBox;
	private EditBox peerPunchBox;

	private String feedbackText = "";
	private int feedbackColor = 0xFF4ADE80;
	private long feedbackUntilMs = 0L;

	private int statusY = 0;
	private int lanHeaderY = 0;
	private int playersHeaderY = 0;
	private int selfRowY = 0;

	private int page = 0;
	private Set<UUID> lastPeerIds = Set.of();
	private boolean lastInRoom = false;
	private boolean lastHostActive = false;
	private boolean lastHasJoinerCode = false;
	private final List<PeerRow> peerRows = new ArrayList<>();

	private record PeerRow(PeerState peer, int indicatorX, int indicatorY, int nameX, int nameY) {}

	public VoiceRoomsScreen(Screen parent, VoiceNetwork network, VoiceAudioEngine audio) {
		super(Component.translatable("seezzvc.rooms.title"));
		this.parent = parent;
		this.network = network;
		this.audio = audio;
	}

	@Override
	protected void init() {
		network.getLanDiscovery().startListening();
		VoiceConfig cfg = VoiceConfig.get();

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

		// Row 2: Room Code + Host / Join
		roomCodeBox = new EditBox(this.font, colL, y, 200, 18, Component.translatable("seezzvc.room.code"));
		roomCodeBox.setMaxLength(48);
		roomCodeBox.setHint(Component.translatable("seezzvc.room.hint"));
		String initialCode = !network.getRoomCode().isEmpty()
			? network.getRoomCode()
			: (!cfg.lastJoinedRoomCode.isEmpty() ? cfg.lastJoinedRoomCode : cfg.roomCode);
		roomCodeBox.setValue(initialCode);
		roomCodeBox.setTooltip(Tooltip.create(Component.translatable("seezzvc.tip.room_code")));
		addRenderableWidget(roomCodeBox);

		addRenderableWidget(Button.builder(Component.translatable("seezzvc.room.host"), b -> {
			roomCodeBox.setValue("");
			network.hostRoomAsync(roomNameBox.getValue(), passwordBox.getValue());
		}).bounds(colL + 204, y, 86, 18).tooltip(Tooltip.create(Component.translatable("seezzvc.tip.host"))).build());

		addRenderableWidget(Button.builder(Component.translatable("seezzvc.room.join"), b -> {
			network.joinRoomAsync(roomCodeBox.getValue(), passwordBox.getValue());
		}).bounds(colL + 294, y, 86, 18).tooltip(Tooltip.create(Component.translatable("seezzvc.tip.join"))).build());

		y += 21;

		// Row 3: Copy / Leave / Refresh
		addRenderableWidget(Button.builder(Component.translatable("seezzvc.room.copy"), b -> {
			if ("stun".equals(network.getStatusText())) {
				return;
			}
			String code = !network.getRoomCode().isEmpty() ? network.getRoomCode() : roomCodeBox.getValue();
			if (!code.isEmpty()) {
				Minecraft.getInstance().keyboardHandler.setClipboard(code);
			}
		}).bounds(colL, y, 124, 18).tooltip(Tooltip.create(Component.translatable("seezzvc.tip.copy"))).build());

		addRenderableWidget(Button.builder(Component.translatable("seezzvc.room.leave"), b -> {
			network.disconnect();
			rebuild();
		}).bounds(colL + 128, y, 124, 18).tooltip(Tooltip.create(Component.translatable("seezzvc.tip.leave"))).build());

		addRenderableWidget(Button.builder(Component.translatable("seezzvc.hosts.refresh"), b -> rebuild())
			.bounds(colL + 256, y, 124, 18).tooltip(Tooltip.create(Component.translatable("seezzvc.tip.refresh"))).build());

		y += 21;
		statusY = y;
		y += 12;

		// Optional NAT hole-punch row (compact, only when active or host/joining)
		peerPunchBox = null;
		if (network.isHost() && network.isActive()) {
			peerPunchBox = new EditBox(this.font, colL, y, 260, 18, Component.translatable("seezzvc.punch.hint"));
			peerPunchBox.setMaxLength(48);
			peerPunchBox.setHint(Component.translatable("seezzvc.punch.hint"));
			peerPunchBox.setTooltip(Tooltip.create(Component.translatable("seezzvc.tip.punch_input")));
			addRenderableWidget(peerPunchBox);

			addRenderableWidget(Button.builder(Component.translatable("seezzvc.punch.btn"), b -> {
				String code = peerPunchBox.getValue().trim();
				if (network.punchPeerCode(code)) {
					peerPunchBox.setValue("");
					showFeedback(Component.translatable("seezzvc.punch.ok").getString(), 0xFF4ADE80);
				} else {
					showFeedback(Component.translatable("seezzvc.punch.invalid").getString(), 0xFFF87171);
				}
			}).bounds(colL + 264, y, fullW - 264, 18)
				.tooltip(Tooltip.create(Component.translatable("seezzvc.tip.punch_btn"))).build());
			y += 21;
		} else if (!network.isHost() && network.hasJoinerCode()) {
			addRenderableWidget(Button.builder(Component.translatable("seezzvc.punch.copy_self"), b -> {
				String jc = network.getJoinerCode();
				if (!jc.isEmpty()) {
					Minecraft.getInstance().keyboardHandler.setClipboard(jc);
					showFeedback(Component.translatable("seezzvc.punch.copied").getString(), 0xFF4ADE80);
				}
			}).bounds(colL, y, fullW, 18)
				.tooltip(Tooltip.create(Component.translatable("seezzvc.tip.punch_copy_self"))).build());
			y += 21;
		}

		// Row 4: Same-LAN rooms list
		lanHeaderY = y;
		y += 11;

		List<LanDiscovery.DiscoveredHost> lanHosts = network.getLanDiscovery().getHosts();
		if (lanHosts.isEmpty()) {
			Button emptyBtn = Button.builder(Component.translatable("seezzvc.hosts.empty"), b -> {})
				.bounds(colL, y, fullW, 18).build();
			emptyBtn.active = false;
			addRenderableWidget(emptyBtn);
			y += 22;
		} else {
			int shown = Math.min(lanHosts.size(), 2);
			for (int i = 0; i < shown; i++) {
				LanDiscovery.DiscoveredHost h = lanHosts.get(i);
				String lock = h.passwordProtected ? " " + Component.translatable("seezzvc.lan.locked").getString() : "";
				Component label = Component.translatable("seezzvc.lan.entry", h.name, lock, h.peerCount);
				addRenderableWidget(Button.builder(label, b -> {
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

		// Row 5: Room players list (self + connected peers with volume sliders & mute buttons)
		playersHeaderY = y;
		y += 12;

		peerRows.clear();
		List<PeerState> peers = new ArrayList<>(network.getPeers());
		peers.sort(Comparator.comparing(p -> p.name == null ? "" : p.name.toLowerCase()));

		Set<UUID> currentIds = new HashSet<>();
		for (PeerState p : peers) {
			currentIds.add(p.uuid);
		}
		lastPeerIds = currentIds;
		lastInRoom = network.isInRoom();
		lastHostActive = network.isHost() && network.isActive();
		lastHasJoinerCode = !network.isHost() && network.hasJoinerCode();

		if (lastInRoom) {
			selfRowY = y;
			y += 14;
		} else {
			selfRowY = -1;
		}

		int totalPages = Math.max(1, (peers.size() + PEERS_PER_PAGE - 1) / PEERS_PER_PAGE);
		if (page >= totalPages) page = totalPages - 1;
		if (page < 0) page = 0;

		if (peers.isEmpty()) {
			Button noPeers = Button.builder(
				Component.translatable(lastInRoom ? "seezzvc.players.waiting" : "seezzvc.players.not_in_room"),
				b -> {}
			).bounds(colL, y, fullW, 18).build();
			noPeers.active = false;
			addRenderableWidget(noPeers);
		} else {
			int start = page * PEERS_PER_PAGE;
			int end = Math.min(peers.size(), start + PEERS_PER_PAGE);
			for (int i = start; i < end; i++) {
				PeerState peer = peers.get(i);
				String key = peer.uuid.toString();
				float initialVol = cfg.getPeerVolume(key);

				peerRows.add(new PeerRow(peer, colL + 2, y + 6, colL + 12, y + 5));

				// Volume slider (0% - 200%)
				int sliderX = colL + 130;
				int sliderW = 166;
				FloatSlider volSlider = new FloatSlider(
					sliderX, y, sliderW, 18, initialVol / 2.0,
					v -> Component.translatable("seezzvc.players.vol", Math.round(v * 200.0)),
					v -> cfg.setPeerVolume(key, (float) (v * 2.0))
				);
				volSlider.setTooltip(Tooltip.create(Component.translatable("seezzvc.tip.peer_volume")));
				addRenderableWidget(volSlider);

				// Per-player mute toggle
				int muteX = sliderX + sliderW + 4;
				int muteW = fullW - (muteX - colL);
				addRenderableWidget(Button.builder(peerMuteLabel(cfg.isPeerMuted(key)), b -> {
					cfg.togglePeerMuted(key);
					b.setMessage(peerMuteLabel(cfg.isPeerMuted(key)));
					VoiceConfig.save();
				}).bounds(muteX, y, muteW, 18)
					.tooltip(Tooltip.create(Component.translatable("seezzvc.tip.peer_mute"))).build());

				y += 21;
			}

			if (totalPages > 1) {
				int navY = this.height - 46;
				Button prev = Button.builder(Component.literal("<"), b -> {
					page = Math.max(0, page - 1);
					rebuild();
				}).bounds(cx - 56, navY, 24, 18).build();
				prev.active = page > 0;
				addRenderableWidget(prev);

				Button next = Button.builder(Component.literal(">"), b -> {
					page = Math.min(totalPages - 1, page + 1);
					rebuild();
				}).bounds(cx + 32, navY, 24, 18).build();
				next.active = page < totalPages - 1;
				addRenderableWidget(next);
			}
		}

		// Back button
		addRenderableWidget(Button.builder(Component.translatable("seezzvc.back"), b -> onClose())
			.bounds(cx - 90, this.height - 24, 180, 18).build());
	}

	private void rebuild() {
		String savedName = roomNameBox != null ? roomNameBox.getValue() : "";
		String savedPass = passwordBox != null ? passwordBox.getValue() : "";
		String savedCode = roomCodeBox != null ? roomCodeBox.getValue() : "";
		String savedPunch = peerPunchBox != null ? peerPunchBox.getValue() : "";
		this.clearWidgets();
		this.init();
		if (roomNameBox != null && !savedName.isEmpty()) roomNameBox.setValue(savedName);
		if (passwordBox != null && !savedPass.isEmpty()) passwordBox.setValue(savedPass);
		if (roomCodeBox != null && !savedCode.isEmpty() && !network.isHost()) roomCodeBox.setValue(savedCode);
		if (peerPunchBox != null && !savedPunch.isEmpty()) peerPunchBox.setValue(savedPunch);
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics) {
		// Automatically refresh when peers, room membership, host state, or joiner NAT code changes
		Set<UUID> currentIds = new HashSet<>();
		for (PeerState p : network.getPeers()) {
			currentIds.add(p.uuid);
		}
		boolean nowInRoom = network.isInRoom();
		boolean nowHostActive = network.isHost() && network.isActive();
		boolean nowHasJoinerCode = !network.isHost() && network.hasJoinerCode();
		if (!currentIds.equals(lastPeerIds)
			|| nowInRoom != lastInRoom
			|| nowHostActive != lastHostActive
			|| nowHasJoinerCode != lastHasJoinerCode) {
			rebuild();
		}

		int cx = this.width / 2;
		int colL = cx - 190;
		int fullW = 380;

		graphics.fill(colL - 10, 4, colL + fullW + 10, this.height - 4, 0x800B0F14);

		String liveCode = network.getRoomCode();
		if (network.isHost() && !liveCode.isEmpty() && !liveCode.equals(roomCodeBox.getValue())) {
			roomCodeBox.setValue(liveCode);
		}

		graphics.centeredText(this.font, this.title, cx, 8, 0xFFFFFFFF);

		String st = network.getStatusText();
		Component status = (System.currentTimeMillis() < feedbackUntilMs && !feedbackText.isEmpty())
			? Component.literal(feedbackText)
			: Component.translatable("seezzvc.status." + st, network.getPeerCount());
		int sColor = (System.currentTimeMillis() < feedbackUntilMs && !feedbackText.isEmpty())
			? feedbackColor
			: VoiceHubScreen.statusColor(st);
		graphics.text(this.font, status, colL, statusY, sColor, true);

		graphics.text(this.font, Component.translatable("seezzvc.hosts.header"), colL, lanHeaderY, 0xFFD1D5DB, true);

		int totalCount = nowInRoom ? network.getPeerCount() + 1 : 0;
		graphics.text(
			this.font,
			Component.translatable("seezzvc.players.header", totalCount),
			colL, playersHeaderY, 0xFFD1D5DB, true
		);

		// Self row (only when actually hosting or connected)
		if (selfRowY >= 0 && nowInRoom) {
			int dotColor = audio.isSelfSpeaking() ? 0xFF22C55E : 0xFF6B7280;
			graphics.fill(colL + 2, selfRowY + 2, colL + 8, selfRowY + 8, dotColor);
			String selfName = (this.minecraft != null && this.minecraft.player != null)
				? this.minecraft.player.getName().getString()
				: Component.translatable("seezzvc.players.you_fallback").getString();
			String role = network.isHost() ? " [Host]" : "";
			graphics.text(
				this.font,
				Component.translatable("seezzvc.players.self_row", selfName, role),
				colL + 12, selfRowY + 1, 0xFFE5E7EB, true
			);
		}

		// Remote peer speaking indicators and names
		for (PeerRow row : peerRows) {
			int dotColor = row.peer.isSpeaking() ? 0xFF22C55E : 0xFF6B7280;
			graphics.fill(row.indicatorX, row.indicatorY, row.indicatorX + 6, row.indicatorY + 6, dotColor);
			graphics.text(this.font, Component.literal(trimName(row.peer.name, 16)), row.nameX, row.nameY, 0xFFFFFFFF, true);
		}

		// Page indicator
		int peerCount = network.getPeerCount();
		int totalPages = Math.max(1, (peerCount + PEERS_PER_PAGE - 1) / PEERS_PER_PAGE);
		if (totalPages > 1) {
			graphics.centeredText(
				this.font,
				Component.literal((page + 1) + " / " + totalPages),
				cx, this.height - 41, 0xFFD1D5DB
			);
		}

		super.extractRenderState(graphics);
	}

	@Override
	public void onClose() {
		network.getLanDiscovery().stopListening();
		if (roomNameBox != null) {
			VoiceConfig.get().roomName = roomNameBox.getValue().trim();
			VoiceConfig.save();
		}
		if (this.minecraft != null) {
			this.minecraft.gui.setScreen(parent);
		}
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}

	private void showFeedback(String msg, int color) {
		this.feedbackText = msg;
		this.feedbackColor = color;
		this.feedbackUntilMs = System.currentTimeMillis() + 4000L;
	}

	private Component peerMuteLabel(boolean muted) {
		return Component.translatable(muted ? "seezzvc.players.muted" : "seezzvc.players.unmuted");
	}

	private static String trimName(String s, int max) {
		if (s == null) return "";
		return s.length() <= max ? s : s.substring(0, max - 1) + "…";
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
