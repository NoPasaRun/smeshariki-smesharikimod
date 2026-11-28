package com.smeshariki.ui;

import java.util.List;

import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.contents.TranslatableContents;

/**
 * Строка во всю ширину в сетке кнопок ванильного меню (главное меню, меню паузы), вызывать из {@code ScreenEvents.AFTER_INIT}.
 * Кнопка встаёт на место строки, где лежит кнопка с ключом {@code anchorKey}, а эта строка и всё ниже неё (кроме прижатого к низу экрана)
 * сдвигаются на {@link Ui#ROW}. Несколько модов могут вставлять строки по очереди: каждая следующая ищет якорь уже на новом месте.
 * Где места по высоте нет (главное меню на экране высотой 240), кнопка встаёт в пару к существующей: {@link #pairWith}.
 */
public final class MenuRow {
	private MenuRow() {
	}

	/**
	 * @param anchorKey  языковой ключ кнопки, перед строкой которой встаёт новая
	 * @param recenter   сдвинуть всю сетку вверх на половину строки (меню, выровненное по середине экрана, как меню паузы)
	 * @return вставлена ли кнопка (нет якоря или экран не принимает чужие кнопки — нет)
	 */
	public static boolean insertBefore(Screen screen, String anchorKey, Button button, boolean recenter) {
		List<AbstractWidget> widgets;
		try {
			widgets = Screens.getWidgets(screen);
		} catch (RuntimeException e) {
			return false;
		}
		AbstractWidget anchor = null;
		for (AbstractWidget w : widgets) {
			if (w.getMessage().getContents() instanceof TranslatableContents tc && tc.getKey().equals(anchorKey)) {
				anchor = w;
				break;
			}
		}
		if (anchor == null) return false;
		int rowY = anchor.getY(), bottom = screen.height - Ui.BUTTON_H - 4;
		// ширина сетки: от левого края самой левой кнопки до правого края самой правой в строке якоря и выше — у ванили это 200 или 204
		int left = Integer.MAX_VALUE, right = Integer.MIN_VALUE;
		for (AbstractWidget w : widgets) {
			if (w.getY() > bottom || w.getWidth() < 40) continue; // иконки по бокам и надписи внизу ширину не задают
			if (w.getY() == rowY || w.getY() < rowY && w.getWidth() >= 150) {
				left = Math.min(left, w.getX());
				right = Math.max(right, w.getX() + w.getWidth());
			}
		}
		if (left >= right) {
			left = anchor.getX();
			right = anchor.getX() + anchor.getWidth();
		}
		int shiftUp = recenter ? Ui.ROW / 2 : 0;
		for (AbstractWidget w : widgets) {
			if (w.getY() > bottom) continue;
			if (w.getY() >= rowY) w.setY(w.getY() + Ui.ROW - shiftUp);
			else w.setY(w.getY() - shiftUp);
		}
		button.setRectangle(right - left, Ui.BUTTON_H, left, rowY - shiftUp);
		widgets.add(button);
		return true;
	}

	/**
	 * Кнопка справа от кнопки с ключом {@code anchorKey} в той же строке: обе по половине прежней ширины с зазором 4, как «Настройки | Выйти».
	 * Ничего не сдвигает. Якорь уже не во всю ширину (кто-то поставил пару раньше) — не вставляет.
	 * @return вставлена ли кнопка
	 */
	public static boolean pairWith(Screen screen, String anchorKey, Button button) {
		List<AbstractWidget> widgets;
		try {
			widgets = Screens.getWidgets(screen);
		} catch (RuntimeException e) {
			return false;
		}
		for (AbstractWidget w : widgets) {
			if (!(w.getMessage().getContents() instanceof TranslatableContents tc && tc.getKey().equals(anchorKey))) continue;
			if (w.getWidth() < 150) return false;
			int half = (w.getWidth() - 4) / 2;
			button.setRectangle(w.getWidth() - 4 - half, w.getHeight(), w.getX() + half + 4, w.getY());
			w.setWidth(half);
			widgets.add(button);
			return true;
		}
		return false;
	}
}
