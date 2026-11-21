package com.smeshariki.mod.client;

import com.smeshariki.mod.sync.SyncConfig;
import com.smeshariki.ui.Ui;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

/** Загрузчик, открытый кнопкой из главного меню, пока идёт проверка релиза или когда ставить нечего (или проверка не удалась). */
final class GitCheckScreen extends Screen {
	private final Screen parent;
	private final SyncConfig config;
	private Component status = Component.translatable("smesharikimod.loader.checking");
	private int color = Ui.HINT;

	GitCheckScreen(Screen parent, SyncConfig config) {
		super(Component.translatable("smesharikimod.loader.title"));
		this.parent = parent;
		this.config = config;
	}

	static Component askLabel(SyncConfig config) {
		return Component.translatable(config.gitAutoCheck ? "smesharikimod.loader.ask_on" : "smesharikimod.loader.ask_off");
	}

	void upToDate(String tag) {
		status = Component.translatable("smesharikimod.loader.up_to_date", tag);
		color = Ui.TEXT;
	}

	void failed(String message) {
		status = Component.translatable("smesharikimod.loader.failed", message);
		color = 0xFFFF5555;
	}

	@Override
	protected void init() {
		int cx = width / 2;
		int y = height - 28;
		addRenderableWidget(Button.builder(askLabel(config), b -> {
			config.gitAutoCheck = !config.gitAutoCheck;
			config.save();
			b.setMessage(askLabel(config));
		}).bounds(cx - 155, y, 150, 20).build());
		addRenderableWidget(Button.builder(Component.translatable("smesharikimod.close"), b -> onClose()).bounds(cx + 5, y, 150, 20).build());
	}

	@Override
	public void onClose() {
		minecraft.gui.setScreen(parent);
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
		super.extractRenderState(g, mouseX, mouseY, partialTick);
		g.centeredText(font, title, width / 2, 12, Ui.TEXT);
		int y = height / 2 - 20;
		for (FormattedCharSequence line : font.split(status, width - 40)) {
			g.centeredText(font, line, width / 2, y, color);
			y += font.lineHeight + 1;
		}
	}
}
