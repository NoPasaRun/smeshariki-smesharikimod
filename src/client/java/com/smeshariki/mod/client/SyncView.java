package com.smeshariki.mod.client;

import java.util.List;

import net.minecraft.network.chat.Component;

/** Что экран установки знает о сессии: предложение, ход загрузки, итог. Её дают {@link SyncSession} (с хоста) и {@link GitSession} (с GitHub). */
public interface SyncView {
	SyncSession.State state();

	List<SyncSession.Item> items();

	long totalBytes();

	long doneBytes();

	int installed();

	boolean modsInstalled();

	boolean cancelled();

	List<String> errors();

	int currentNumber();

	String currentName();

	/** Разделы предложения, которые игрок может включать и выключать (только установка с GitHub; у раздачи с хоста — пусто). */
	default List<GitSection> sections() {
		return List.of();
	}

	default boolean sectionSelected(GitSection section) {
		return true;
	}

	default void setSectionSelected(GitSection section, boolean selected) {
	}

	/** Будет ли файл установлен с учётом выключенных разделов. */
	default boolean isSelected(SyncSession.Item item) {
		return true;
	}

	/** Сколько файлов будет установлено с учётом выключенных разделов. */
	default int selectedCount() {
		return (int) items().stream().filter(this::isSelected).count();
	}

	/** Можно ли нажать «Скачать и установить». */
	default boolean canStart() {
		return selectedCount() > 0;
	}

	/** Дополнительная кнопка окна предложения («Больше не спрашивать»); {@code null} — её нет. */
	default Component extraLabel() {
		return null;
	}

	/** Нажатие дополнительной кнопки; {@code true} — закрыть окно. */
	default boolean extraAction() {
		return false;
	}

	void start();

	void cancel();

	void tick();

	default Component title() {
		return Component.translatable("smesharikimod.title");
	}

	default Component warning() {
		return Component.translatable("smesharikimod.warning");
	}
}
