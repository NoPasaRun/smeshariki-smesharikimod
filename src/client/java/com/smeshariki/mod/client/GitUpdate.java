package com.smeshariki.mod.client;

import java.util.Set;
import java.util.function.Consumer;

import com.smeshariki.mod.SmesharikiMod;
import com.smeshariki.mod.sync.GitRelease;
import com.smeshariki.mod.sync.SyncConfig;
import com.smeshariki.ui.MenuRow;

import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.network.chat.Component;

/**
 * Установка с GitHub для того, у кого нет хоста (сам хост или игрок один): последний релиз репозитория из {@code config/smesharikimod.json}
 * ({@code gitRepo}). Без согласия ничего не скачивается и не ставится.
 * <ul>
 * <li>При запуске игры (один раз, на экране заголовка, если {@code gitAutoCheck}): есть что ставить вне выключенных разделов — окно предложения
 * с кнопкой «Больше не спрашивать» (выключает {@code gitAutoCheck}). Сетевая ошибка только пишется в журнал.</li>
 * <li>Кнопка «Загрузчик» в сетке главного меню, в паре с Realms ({@link MenuRow}) открывает загрузчик всегда: проверка, затем то же окно (или «всё установлено»), с переключателем
 * «Спрашивать при запуске».</li>
 * </ul>
 */
final class GitUpdate {
	private static boolean checked;

	private GitUpdate() {
	}

	static void init() {
		ScreenEvents.AFTER_INIT.register((client, screen, width, height) -> {
			if (!(screen instanceof TitleScreen) || repo(SyncConfig.load()).isEmpty()) return;
			Button button = Button.builder(Component.translatable("smesharikimod.loader.button"), b -> open(client, screen))
				.tooltip(Tooltip.create(Component.translatable("smesharikimod.loader.tooltip")))
				.build();
			// в общей сетке меню (2026-11-23, по просьбе): в паре с «Minecraft Realms» — отдельной строке на экране высотой 240 места нет
			// («Настройки / Выйти» уходили под надпись внизу); нет Realms — строкой над «Настройки… / Выйти», нет и её — слева сверху, как раньше
			if (!MenuRow.pairWith(screen, "menu.online", button) && !MenuRow.insertBefore(screen, "menu.options", button, false)) {
				button.setRectangle(90, 20, 4, 4);
				try {
					Screens.getWidgets(screen).add(button);
				} catch (RuntimeException e) {
					// загрузчик останется только при запуске
				}
			}
		});
	}

	static String repo(SyncConfig config) {
		return config.gitRepo == null ? "" : config.gitRepo.trim();
	}

	static String api(SyncConfig config) {
		return config.gitApiBase == null || config.gitApiBase.isBlank() ? "https://api.github.com" : config.gitApiBase.trim();
	}

	/** Проверка при запуске игры. */
	static void tick(Minecraft mc) {
		if (checked || !(mc.gui.screen() instanceof TitleScreen title)) return;
		checked = true;
		SyncConfig config = SyncConfig.load();
		String repo = repo(config);
		if (repo.isEmpty() || !config.gitAutoCheck) return;
		check(config, plan -> {
			Set<GitSection> skipped = GitSection.fromIds(config.gitSkip);
			if (plan.obsolete().isEmpty() && plan.entries().stream().allMatch(e -> skipped.contains(GitSection.of(e.file().category())) || e.update() != null && e.update().authored())) {
				SmesharikiMod.LOGGER.info("Установка с GitHub: {} {}, нового нет (выключенные разделы и рабочий мир со своей историей версий не считаются)", repo, plan.tag());
				return;
			}
			GitSession session = session(config, plan);
			session.setExtra(() -> Component.translatable("smesharikimod.loader.never"), () -> {
				config.gitAutoCheck = false;
				config.save();
				return true;
			});
			mc.execute(() -> {
				if (mc.gui.screen() == title) mc.gui.setScreen(new SyncScreen(session, title, () -> mc.gui.setScreen(title)));
			});
		}, e -> SmesharikiMod.LOGGER.info("Установка с GitHub: проверка {} не удалась ({})", repo, e.toString()));
	}

	/** Загрузчик по кнопке: окно проверки, затем предложение. */
	static void open(Minecraft mc, Screen parent) {
		checked = true; // проверка при запуске больше не нужна
		SyncConfig config = SyncConfig.load();
		GitCheckScreen screen = new GitCheckScreen(parent, config);
		mc.gui.setScreen(screen);
		if (repo(config).isEmpty()) {
			screen.failed("gitRepo");
			return;
		}
		check(config, plan -> mc.execute(() -> {
			if (mc.gui.screen() != screen) return;
			if (plan.entries().isEmpty() && plan.obsolete().isEmpty()) {
				screen.upToDate(plan.tag());
				return;
			}
			GitSession session = session(config, plan);
			session.setExtra(() -> GitCheckScreen.askLabel(config), () -> {
				config.gitAutoCheck = !config.gitAutoCheck;
				config.save();
				return false;
			});
			mc.gui.setScreen(new SyncScreen(session, null, () -> mc.gui.setScreen(parent)));
		}), e -> mc.execute(() -> {
			SmesharikiMod.LOGGER.info("Установка с GitHub: проверка {} не удалась ({})", repo(config), e.toString());
			if (mc.gui.screen() == screen) screen.failed(e.getMessage() == null ? e.toString() : e.getMessage());
		}));
	}

	private static GitSession session(SyncConfig config, GitRelease.Plan plan) {
		GitSession session = new GitSession(api(config), repo(config), plan, FabricLoader.getInstance().getGameDir());
		session.skip(GitSection.fromIds(config.gitSkip));
		session.onChoice(skipped -> {
			config.gitSkip = new java.util.ArrayList<>(GitSection.ids(skipped));
			config.save();
		});
		session.onPacksInstalled(names -> Minecraft.getInstance().execute(() -> enablePacks(Minecraft.getInstance(), names)));
		return session;
	}

	/**
	 * Поставленные ресурспаки включаются сами (2026-11-21, по просьбе): {@code file/<имя>} добавляется в выбранные поверх остальных, настройки сохраняются,
	 * ресурсы перезагружаются ({@code Options.updateResourcePacks}). Уже включённый пак, который заменили новой версией, просто перечитывается.
	 * Пак, который игрок выключил, при следующей установке его новой версии включится снова.
	 */
	static void enablePacks(Minecraft mc, java.util.List<String> names) {
		var repo = mc.getResourcePackRepository();
		repo.reload();
		boolean added = false, replaced = false;
		for (String name : names) {
			String id = "file/" + name;
			if (!repo.isAvailable(id)) {
				SmesharikiMod.LOGGER.warn("Установка с GitHub: ресурспак {} не виден игре, не включён", name);
				continue;
			}
			if (repo.getSelectedIds().contains(id)) replaced = true;
			else added |= repo.addPack(id);
		}
		if (added) {
			mc.options.updateResourcePacks(repo);
			SmesharikiMod.LOGGER.info("Установка с GitHub: включены ресурспаки {}", names);
		} else if (replaced) {
			mc.reloadResourcePacks();
		}
	}

	private static void check(SyncConfig config, Consumer<GitRelease.Plan> done, Consumer<Exception> failed) {
		String repo = repo(config), api = api(config);
		var game = FabricLoader.getInstance().getGameDir();
		Thread thread = new Thread(() -> {
			try {
				done.accept(GitRelease.fetch(api, repo, game));
			} catch (Exception e) {
				failed.accept(e);
			}
		}, "SmesharikiMod-Git-Check");
		thread.setDaemon(true);
		thread.start();
	}
}
