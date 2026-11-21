package com.smeshariki.mod.client;

import com.smeshariki.ui.Ui;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

import java.util.List;
import java.util.Locale;

/** Экран подтверждения, прогресса и итога установки. */
public class SyncScreen extends Screen {
	private static final int WHITE = Ui.TEXT;
	private static final int GRAY = Ui.HINT;
	private static final int YELLOW = 0xFFFFFF55;
	private static final int RED = 0xFFFF5555;

	private final SyncView session;
	private final Runnable finish;
	/** Экран подключения, поверх которого мы показаны: он же «тикает» соединение. */
	private final Screen previous;
	private SyncSession.State shown;
	/** Нижняя граница списка файлов (над кнопками предложения). */
	private int listBottom;
	private static final int ROW_W = 310, GAP = 4;

	public SyncScreen(SyncSession session, Screen previous) {
		this(session, previous, null);
	}

	/** @param finish что сделать по закрытию окна; {@code null} — как после раздачи с хоста ({@link SyncClient#finish}) */
	public SyncScreen(SyncView session, Screen previous, Runnable finish) {
		super(session.title());
		this.session = session;
		this.previous = previous;
		this.finish = finish;
	}

	@Override
	protected void init() {
		shown = session.state();
		int cx = width / 2;
		int y = height - 28;
		switch (shown) {
			case OFFER -> {
				// снизу вверх: «Скачать» и «Отказаться» (и доп. кнопка, если влезает в ряд), над ними — доп. кнопка, если не влезла, выше — разделы
				Button accept = Button.builder(Component.translatable("smesharikimod.accept"), b -> session.start()).build();
				accept.active = session.canStart();
				Button decline = Button.builder(Component.translatable("smesharikimod.decline"), b -> onClose()).build();
				Component extraLabel = session.extraLabel();
				Button extra = extraLabel == null ? null : Button.builder(extraLabel, b -> {
					if (session.extraAction()) onClose();
					else rebuildWidgets();
				}).build();
				int rowY = y;
				if (extra == null) row(rowY, accept, decline);
				else if (fits(accept, decline, extra)) row(rowY, accept, decline, extra);
				else {
					row(rowY, accept, decline);
					rowY -= 24;
					row(rowY, extra);
				}
				List<GitSection> sections = session.sections();
				if (!sections.isEmpty()) {
					rowY -= 24;
					Button[] toggles = new Button[sections.size()];
					for (int i = 0; i < toggles.length; i++) {
						GitSection section = sections.get(i);
						boolean on = session.sectionSelected(section);
						Component name = Component.translatable(section.key());
						toggles[i] = Button.builder(Component.literal(on ? "✔ " : "✘ ").withColor(on ? 0xFF55FF55 : RED).append(name.copy().withColor(on ? WHITE : GRAY)), b -> {
							session.setSectionSelected(section, !session.sectionSelected(section));
							rebuildWidgets();
						}).tooltip(Tooltip.create(Component.translatable(on ? "smesharikimod.section.on" : "smesharikimod.section.off", name))).build();
					}
					row(rowY, toggles);
				}
				listBottom = rowY - 4;
			}
			case DOWNLOADING -> addRenderableWidget(Button.builder(Component.translatable("smesharikimod.cancel"),
				b -> session.cancel()).bounds(cx - 75, y, 150, 20).build());
			case DONE -> addRenderableWidget(Button.builder(Component.translatable("smesharikimod.close"),
				b -> onClose()).bounds(cx - 75, y, 150, 20).build());
		}
	}

	private int textWidth(Button b) {
		return font.width(b.getMessage()) + 12;
	}

	private boolean fits(Button... buttons) {
		int sum = (buttons.length - 1) * GAP;
		for (Button b : buttons) sum += textWidth(b);
		return sum <= Math.min(ROW_W, width - 10);
	}

	/** Ряд кнопок по центру, общая ширина {@link #ROW_W} (не шире экрана); ширина каждой — по подписи, остаток делится поровну. */
	private void row(int y, Button... buttons) {
		int total = Math.min(ROW_W, width - 10);
		int free = total - (buttons.length - 1) * GAP;
		int need = 0;
		for (Button b : buttons) need += textWidth(b);
		int extra = Math.max(0, free - need) / buttons.length;
		int x = width / 2 - total / 2;
		for (int i = 0; i < buttons.length; i++) {
			Button b = buttons[i];
			int w = need > free ? free / buttons.length : textWidth(b) + extra;
			if (i == buttons.length - 1) w = width / 2 - total / 2 + total - x; // последний добирает округление
			b.setX(x);
			b.setY(y);
			b.setWidth(w);
			b.setHeight(20);
			addRenderableWidget(b);
			x += w + GAP;
		}
	}

	@Override
	public void tick() {
		super.tick();
		if (previous != null) {
			previous.tick(); // без этого соединение в фазе конфигурации не обрабатывалось бы
		}
		session.tick();
		if (session.state() != shown) {
			rebuildWidgets();
		}
	}

	@Override
	public boolean shouldCloseOnEsc() {
		return session.state() != SyncSession.State.DOWNLOADING;
	}

	@Override
	public void onClose() {
		if (finish != null) {
			finish.run();
			return;
		}
		SyncClient.finish(minecraft);
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
		super.extractRenderState(g, mouseX, mouseY, partialTick);
		g.centeredText(font, title, width / 2, 12, WHITE);
		switch (session.state()) {
			case OFFER -> renderOffer(g);
			case DOWNLOADING -> renderProgress(g);
			case DONE -> renderResult(g);
		}
	}

	private int wrapped(GuiGraphicsExtractor g, Component text, int y, int color) {
		for (FormattedCharSequence line : font.split(text, width - 40)) {
			g.centeredText(font, line, width / 2, y, color);
			y += font.lineHeight + 1;
		}
		return y;
	}

	private void renderOffer(GuiGraphicsExtractor g) {
		int y = wrapped(g, session.warning(), 28, YELLOW) + 2;
		g.centeredText(font, Component.translatable("smesharikimod.summary",
			session.selectedCount(), formatSize(session.totalBytes())), width / 2, y, GRAY);
		y += font.lineHeight + 8;

		int maxLines = Math.max(1, (listBottom - y) / (font.lineHeight + 2));
		List<SyncSession.Item> items = session.items();
		int shownCount = items.size() > maxLines ? maxLines - 1 : items.size();
		int x = Math.max(20, width / 2 - 160);
		for (int i = 0; i < shownCount; i++) {
			SyncSession.Item item = items.get(i);
			String line = "[" + Component.translatable(item.entry().category().translationKey).getString() + "] "
				+ item.entry().name() + " — " + formatSize(item.entry().size())
				+ (item.isUpdate() ? " (" + Component.translatable("smesharikimod.update").getString() + ")" : "");
			boolean skipped = !session.isSelected(item);
			if (skipped) line += " — " + Component.translatable("smesharikimod.skipped").getString();
			g.text(font, line, x, y, skipped ? GRAY : WHITE);
			y += font.lineHeight + 2;
		}
		if (shownCount < items.size()) {
			g.text(font, Component.translatable("smesharikimod.more", items.size() - shownCount), x, y, GRAY);
		}
	}

	private void renderProgress(GuiGraphicsExtractor g) {
		int cx = width / 2;
		int cy = height / 2;
		g.centeredText(font, Component.translatable("smesharikimod.downloading",
			session.currentName(), session.currentNumber(), session.selectedCount()), cx, cy - 20, WHITE);
		int barW = Math.min(300, width - 40);
		int barLeft = cx - barW / 2;
		int barRight = cx + barW / 2;
		g.fill(barLeft - 1, cy - 1, barRight + 1, cy + 11, 0xFF000000);
		g.fill(barLeft, cy, barRight, cy + 10, 0xFF444444);
		double ratio = session.totalBytes() == 0 ? 0 : (double) session.doneBytes() / session.totalBytes();
		g.fill(barLeft, cy, barLeft + (int) (barW * Math.min(1, ratio)), cy + 10, 0xFF55FF55);
		g.centeredText(font, formatSize(session.doneBytes()) + " / " + formatSize(session.totalBytes()),
			cx, cy + 16, GRAY);
	}

	private void renderResult(GuiGraphicsExtractor g) {
		int y = 40;
		if (session.cancelled()) {
			g.centeredText(font, Component.translatable("smesharikimod.cancelled"), width / 2, y, YELLOW);
			y += font.lineHeight + 4;
		}
		g.centeredText(font, Component.translatable("smesharikimod.done", session.installed(), session.selectedCount()),
			width / 2, y, WHITE);
		y += font.lineHeight + 6;
		if (session.modsInstalled()) {
			y = wrapped(g, Component.translatable("smesharikimod.restart"), y, YELLOW) + 4;
		}
		List<String> errors = session.errors();
		for (int i = 0; i < errors.size() && y < height - 40; i++) {
			y = wrapped(g, Component.literal(errors.get(i)), y, RED) + 1;
		}
	}

	private static String formatSize(long bytes) {
		if (bytes < 1024) {
			return bytes + " B";
		}
		if (bytes < 1024 * 1024) {
			return String.format(Locale.ROOT, "%.1f KiB", bytes / 1024.0);
		}
		return String.format(Locale.ROOT, "%.1f MiB", bytes / (1024.0 * 1024.0));
	}
}
