package realseezz.seezzvc.client.gui;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

import java.util.ArrayList;
import java.util.List;

/**
 * Scrollable in-game setup and troubleshooting guide opened from VoiceHubScreen.
 */
public final class VoiceHelpScreen extends Screen {
	private static final int CONTENT_W = 364;
	private static final int TOP_Y = 26;
	private static final int BOTTOM_PAD = 30;
	private static final int LINE_H = 11;

	private final Screen parent;
	private final List<Row> rows = new ArrayList<>();
	private double scrollY = 0.0;
	private int contentHeight = 0;

	private record Row(FormattedCharSequence text, int color, int extraSpaceBefore) {}

	private static final String[][] SECTIONS = {
		{"seezzvc.help.s1.title", "seezzvc.help.s1.b1", "seezzvc.help.s1.b2", "seezzvc.help.s1.b3"},
		{"seezzvc.help.s2.title", "seezzvc.help.s2.b1", "seezzvc.help.s2.b2", "seezzvc.help.s2.b3", "seezzvc.help.s2.b4"},
		{"seezzvc.help.s3.title", "seezzvc.help.s3.b1", "seezzvc.help.s3.b2"},
		{"seezzvc.help.s4.title", "seezzvc.help.s4.b1", "seezzvc.help.s4.b2", "seezzvc.help.s4.b3"},
		{"seezzvc.help.s5.title", "seezzvc.help.s5.b1", "seezzvc.help.s5.b2"},
		{"seezzvc.help.s6.title", "seezzvc.help.s6.b1", "seezzvc.help.s6.b2"},
		{"seezzvc.help.s7.title", "seezzvc.help.s7.b1", "seezzvc.help.s7.b2", "seezzvc.help.s7.b3"}
	};

	public VoiceHelpScreen(Screen parent) {
		super(Component.translatable("seezzvc.help.title"));
		this.parent = parent;
	}

	@Override
	protected void init() {
		int cx = this.width / 2;
		rows.clear();
		int totalH = 4;

		for (int s = 0; s < SECTIONS.length; s++) {
			String[] sec = SECTIONS[s];
			int gapBefore = (s == 0) ? 0 : 8;
			List<FormattedCharSequence> headerLines = this.font.split(
				Component.translatable(sec[0]), CONTENT_W
			);
			for (int i = 0; i < headerLines.size(); i++) {
				int extra = (i == 0) ? gapBefore : 0;
				rows.add(new Row(headerLines.get(i), 0xFFFACC15, extra));
				totalH += extra + LINE_H;
			}

			for (int b = 1; b < sec.length; b++) {
				Component bullet = Component.literal("• ").append(Component.translatable(sec[b]));
				List<FormattedCharSequence> lines = this.font.split(bullet, CONTENT_W - 8);
				for (int i = 0; i < lines.size(); i++) {
					int extra = (i == 0) ? 2 : 0;
					rows.add(new Row(lines.get(i), 0xFFE5E7EB, extra));
					totalH += extra + LINE_H;
				}
			}
		}

		contentHeight = totalH + 6;
		clampScroll();

		addRenderableWidget(Button.builder(Component.translatable("seezzvc.back"), b -> onClose())
			.bounds(cx - 80, this.height - 24, 160, 18).build());
	}

	private int maxScroll() {
		int viewH = Math.max(1, this.height - TOP_Y - BOTTOM_PAD);
		return Math.max(0, contentHeight - viewH);
	}

	private void clampScroll() {
		double max = maxScroll();
		if (scrollY < 0) scrollY = 0;
		if (scrollY > max) scrollY = max;
	}

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
		this.scrollY -= scrollY * 18.0;
		clampScroll();
		return true;
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics) {
		int cx = this.width / 2;
		int panelL = cx - 196;
		int panelR = cx + 196;
		int viewTop = TOP_Y;
		int viewBottom = this.height - BOTTOM_PAD;
		int viewH = Math.max(1, viewBottom - viewTop);

		graphics.fill(panelL, 4, panelR, this.height - 4, 0x900B0F14);
		graphics.centeredText(this.font, this.title, cx, 10, 0xFFFFFFFF);

		// Subtle separators
		graphics.fill(panelL + 8, viewTop - 2, panelR - 8, viewTop - 1, 0x40FFFFFF);
		graphics.fill(panelL + 8, viewBottom + 1, panelR - 8, viewBottom + 2, 0x40FFFFFF);

		// Scrolled content
		graphics.enableScissor(panelL + 4, viewTop, panelR - 12, viewBottom);
		int y = viewTop + 4 - (int) Math.round(scrollY);
		int textX = panelL + 12;
		for (Row row : rows) {
			y += row.extraSpaceBefore;
			if (y + LINE_H >= viewTop && y <= viewBottom) {
				int x = (row.color == 0xFFFACC15) ? textX : textX + 6;
				graphics.text(this.font, row.text, x, y, row.color, true);
			}
			y += LINE_H;
		}
		graphics.disableScissor();

		// Scrollbar
		int max = maxScroll();
		if (max > 0) {
			int barX = panelR - 8;
			graphics.fill(barX, viewTop, barX + 4, viewBottom, 0x40FFFFFF);
			int thumbH = Math.max(18, Math.round((float) viewH * viewH / contentHeight));
			int thumbY = viewTop + Math.round((float) (scrollY / max) * (viewH - thumbH));
			graphics.fill(barX, thumbY, barX + 4, thumbY + thumbH, 0xFF93C5FD);
		}

		super.extractRenderState(graphics);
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
