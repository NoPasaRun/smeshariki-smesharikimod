package com.smeshariki.mod.client;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import com.smeshariki.mod.SmesharikiMod;
import com.smeshariki.mod.sync.GitRelease;
import com.smeshariki.mod.sync.SyncCategory;

import net.minecraft.network.chat.Component;

/**
 * Установка с GitHub: то же «предложение → согласие → загрузка», что и с хоста ({@link SyncSession}), но файлы идут по https из релиза репозитория
 * ({@link GitRelease}). Загрузка идёт в отдельном потоке, поля читает экран; каждый файл сверяется по SHA-256 из манифеста, заменяемый не удаляется, а
 * переименовывается в {@code *.smesharikimod-old}; мир распаковывается во временную папку и только потом ложится в {@code saves/} (существующий не трогается).
 */
public final class GitSession implements SyncView {
	/** Предел распаковки мира: защита от архива-бомбы. */
	private static final long MAX_UNPACKED = 8L << 30;
	private static final int MAX_FILES = 300_000;

	private final String apiBase, repo, tag;
	private final Path gameDir;
	private final List<GitRelease.Entry> entries;
	private final List<String> obsolete;
	private final List<SyncSession.Item> items = new ArrayList<>();
	private final List<String> errors = new CopyOnWriteArrayList<>();
	private volatile SyncSession.State state = SyncSession.State.OFFER;
	private volatile long doneBytes;
	private volatile int next, installed;
	private volatile boolean modsInstalled, cancelled;
	/** Выключенные игроком разделы (по умолчанию все включены). */
	private final Set<GitSection> skipped = EnumSet.noneOf(GitSection.class);
	private final List<GitSection> sections;
	private volatile Consumer<Set<GitSection>> choiceListener;
	private volatile Supplier<Component> extraLabel;
	private volatile BooleanSupplier extraAction;
	private volatile String current = "";
	/** Поставленные в этот раз ресурспаки и что с ними сделать (клиент их включает; в проверке вне игры слушателя нет). */
	private final List<String> packs = new CopyOnWriteArrayList<>();
	private volatile Consumer<List<String>> packsListener;
	private Thread worker;

	public GitSession(String apiBase, String repo, GitRelease.Plan plan, Path gameDir) {
		this.apiBase = apiBase;
		this.repo = repo;
		this.tag = plan.tag();
		this.gameDir = gameDir;
		this.entries = plan.entries();
		this.obsolete = plan.obsolete();
		for (int i = 0; i < entries.size(); i++) {
			var file = entries.get(i).file();
			Path local = gameDir.resolve(file.category().dir).resolve(file.name());
			items.add(new SyncSession.Item(i, file, file.category() != SyncCategory.WORLD && Files.exists(local) ? List.of(local) : List.of()));
		}
		this.sections = java.util.Arrays.stream(GitSection.values())
			.filter(s -> items.stream().anyMatch(i -> GitSection.of(i.entry().category()) == s)).toList();
		// мир со своей историей версий (V) — рабочий мир автора: обновление из релиза по умолчанию выключено
		if (entries.stream().anyMatch(e -> e.update() != null && e.update().authored())) skipped.add(GitSection.WORLD);
	}

	@Override
	public SyncSession.State state() {
		return state;
	}

	@Override
	public List<SyncSession.Item> items() {
		return items;
	}

	@Override
	public long totalBytes() {
		return items.stream().filter(this::isSelected).mapToLong(i -> i.entry().size()).sum();
	}

	@Override
	public boolean isSelected(SyncSession.Item item) {
		return sectionSelected(GitSection.of(item.entry().category()));
	}

	@Override
	public List<GitSection> sections() {
		return sections;
	}

	@Override
	public synchronized boolean sectionSelected(GitSection section) {
		return !skipped.contains(section);
	}

	@Override
	public synchronized void setSectionSelected(GitSection section, boolean selected) {
		if (state != SyncSession.State.OFFER) return;
		if (selected) skipped.remove(section);
		else skipped.add(section);
	}

	/** Выключить разделы, от которых игрок отказался раньше (из настроек). */
	public void skip(Set<GitSection> sections) {
		for (GitSection s : sections) setSectionSelected(s, false);
	}

	/** Что сделать с выбором игрока, когда он нажал «Скачать и установить»: получает выключенные разделы (клиент запоминает их в настройках). */
	public void onChoice(Consumer<Set<GitSection>> listener) {
		this.choiceListener = listener;
	}

	/** Что сделать с поставленными ресурспаками (имена файлов в {@code resourcepacks/}); зовётся из потока загрузки в конце. */
	public void onPacksInstalled(Consumer<List<String>> listener) {
		this.packsListener = listener;
	}

	/** Поставленные в этот раз ресурспаки. */
	public List<String> installedPacks() {
		return List.copyOf(packs);
	}

	/** Дополнительная кнопка окна: подпись (спрашивается при каждой перестройке окна) и действие ({@code true} — закрыть окно). */
	public void setExtra(Supplier<Component> label, BooleanSupplier action) {
		this.extraLabel = label;
		this.extraAction = action;
	}

	@Override
	public Component extraLabel() {
		var label = extraLabel;
		return label == null ? null : label.get();
	}

	@Override
	public boolean extraAction() {
		var action = extraAction;
		return action != null && action.getAsBoolean();
	}

	@Override
	public boolean canStart() {
		return selectedCount() > 0 || !obsolete.isEmpty();
	}

	@Override
	public long doneBytes() {
		return doneBytes;
	}

	@Override
	public int installed() {
		return installed;
	}

	@Override
	public boolean modsInstalled() {
		return modsInstalled;
	}

	@Override
	public boolean cancelled() {
		return cancelled;
	}

	@Override
	public List<String> errors() {
		return errors;
	}

	@Override
	public int currentNumber() {
		return Math.min(next, selectedCount());
	}

	@Override
	public String currentName() {
		return current;
	}

	@Override
	public Component title() {
		return Component.translatable("smesharikimod.git.title", tag);
	}

	@Override
	public Component warning() {
		Component warning = Component.translatable("smesharikimod.git.warning", repo);
		if (!obsolete.isEmpty()) warning = warning.copy().append(" ").append(Component.translatable("smesharikimod.git.obsolete", String.join(", ", obsolete)));
		for (GitRelease.Entry e : entries) {
			if (e.update() == null) continue;
			warning = warning.copy().append(" ").append(Component.translatable("smesharikimod.git.world_update", e.world(), String.valueOf(e.update().files().size())));
			if (e.update().authored()) warning = warning.copy().append(" ").append(Component.translatable("smesharikimod.git.world_authored"));
		}
		return warning;
	}

	@Override
	public void tick() {
	}

	@Override
	public void start() {
		if (state != SyncSession.State.OFFER) return;
		state = SyncSession.State.DOWNLOADING;
		var listener = choiceListener;
		if (listener != null) {
			Set<GitSection> choice;
			synchronized (this) {
				choice = EnumSet.noneOf(GitSection.class);
				choice.addAll(skipped);
			}
			listener.accept(choice);
		}
		worker = new Thread(this::run, "SmesharikiMod-Git-Download");
		worker.setDaemon(true);
		worker.start();
	}

	@Override
	public void cancel() {
		if (state == SyncSession.State.DONE) return;
		cancelled = true;
		if (worker != null) worker.interrupt();
	}

	private void run() {
		for (int i = 0; i < items.size() && !cancelled; i++) {
			var item = items.get(i);
			if (!isSelected(item)) continue;
			next++;
			current = item.entry().name();
			try {
				install(entries.get(i), item);
				installed++;
				modsInstalled |= item.entry().category() == SyncCategory.MOD;
				if (item.entry().category() == SyncCategory.RESOURCE_PACK) packs.add(item.entry().name());
			} catch (InterruptedException e) {
				cancelled = true;
			} catch (IOException | RuntimeException e) {
				errors.add(item.entry().name() + ": " + e.getMessage());
				SmesharikiMod.LOGGER.warn("Установка с GitHub: {} не поставлен", item.entry().name(), e);
			}
		}
		if (!cancelled) disableObsolete();
		var listener = packsListener;
		if (listener != null && !packs.isEmpty()) listener.accept(List.copyOf(packs));
		state = SyncSession.State.DONE;
	}

	/** Устаревшие моды (прежние имена) не удаляются, а переименовываются в {@code *.smesharikimod-old}: рядом с новым они дают дубль и игра не запускается. */
	private void disableObsolete() {
		Path mods = gameDir.resolve(SyncCategory.MOD.dir);
		for (String name : obsolete) {
			Path old = mods.resolve(name);
			try {
				if (Files.isRegularFile(old)) {
					Files.move(old, old.resolveSibling(name + ".smesharikimod-old"), StandardCopyOption.REPLACE_EXISTING);
					modsInstalled = true;
				}
			} catch (IOException e) {
				errors.add(name + ": " + e.getMessage());
			}
		}
	}

	private void install(GitRelease.Entry entry, SyncSession.Item item) throws IOException, InterruptedException {
		var file = entry.file();
		Path dir = gameDir.resolve(file.category().dir).normalize();
		Files.createDirectories(dir);
		Path part = dir.resolve(file.name() + ".smesharikimod-part");
		try {
			String sum = GitRelease.download(apiBase, entry.url(), part, n -> doneBytes += n);
			if (!sum.equals(file.sha256())) throw new IOException("контрольная сумма не совпала");
			if (file.category() == SyncCategory.WORLD) {
				if (entry.update() == null) {
					unpackWorld(part, dir, entry.world());
					if (!entry.contents().isEmpty()) com.smeshariki.mod.sync.WorldUpdate.installedAll(gameDir, entry.world(), entry.contents());
				} else {
					updateWorld(part, dir, entry);
				}
				return;
			}
			Path target = dir.resolve(file.name()).normalize();
			if (!dir.equals(target.getParent())) throw new IOException("недопустимое имя файла");
			for (Path old : item.replaces()) {
				if (Files.exists(old)) Files.move(old, old.resolveSibling(old.getFileName() + ".smesharikimod-old"), StandardCopyOption.REPLACE_EXISTING);
			}
			Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
		} finally {
			Files.deleteIfExists(part);
		}
	}

	/** Архив мира → {@code saves/<мир>}: через временную папку, с проверкой путей и размера; уже существующий мир не заменяется. */
	private static void unpackWorld(Path zip, Path saves, String world) throws IOException {
		Path target = saves.resolve(world).normalize();
		if (!saves.equals(target.getParent())) throw new IOException("недопустимое имя мира");
		if (Files.exists(target)) throw new IOException("мир «" + world + "» уже есть");
		Path tmp = saves.resolve(".smesharikimod-unpack-" + System.nanoTime());
		try {
			Files.move(unpack(zip, tmp), target);
		} finally {
			deleteTree(tmp);
		}
	}

	/** Обновление установленного мира: архив распаковывается во временную папку, в мир идут только файлы плана, заменяемые — в {@code backups/}. */
	private void updateWorld(Path zip, Path saves, GitRelease.Entry entry) throws IOException {
		String world = entry.world();
		Path target = saves.resolve(world).normalize();
		if (!saves.equals(target.getParent())) throw new IOException("недопустимое имя мира");
		Path tmp = saves.resolve(".smesharikimod-unpack-" + System.nanoTime());
		String stamp = (tag.isEmpty() ? "" : tag.replaceAll("[^A-Za-z0-9._-]", "_") + "-") + java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
		Path backup = gameDir.resolve("backups").resolve("smesharikimod").resolve(world + "-" + stamp);
		try {
			com.smeshariki.mod.sync.WorldUpdate.apply(gameDir, world, unpack(zip, tmp), entry.update(), backup);
			SmesharikiMod.LOGGER.info("Мир «{}» обновлён из релиза {}: {} файлов, прежние — в {}", world, tag, entry.update().files().size(), backup);
		} finally {
			deleteTree(tmp);
		}
	}

	private static void deleteTree(Path dir) throws IOException {
		if (!Files.exists(dir)) return;
		try (var walk = Files.walk(dir)) {
			for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
		}
	}

	/** Распаковать архив мира в {@code tmp} (с проверкой путей и размера); вернуть корень мира внутри. */
	private static Path unpack(Path zip, Path tmp) throws IOException {
		Files.createDirectories(tmp);
		{
			long total = 0;
			int count = 0;
			try (InputStream raw = Files.newInputStream(zip); ZipInputStream in = new ZipInputStream(raw)) {
				for (ZipEntry e; (e = in.getNextEntry()) != null; ) {
					if (++count > MAX_FILES) throw new IOException("в архиве слишком много файлов");
					Path out = tmp.resolve(e.getName()).normalize();
					if (!out.startsWith(tmp) || out.equals(tmp)) throw new IOException("недопустимый путь в архиве: " + e.getName());
					if (e.isDirectory()) {
						Files.createDirectories(out);
						continue;
					}
					Files.createDirectories(out.getParent());
					try (var o = Files.newOutputStream(out)) {
						byte[] buffer = new byte[1 << 16];
						for (int n; (n = in.read(buffer)) > 0; ) {
							total += n;
							if (total > MAX_UNPACKED) throw new IOException("архив слишком большой после распаковки");
							o.write(buffer, 0, n);
						}
					}
				}
			}
			// корень: либо единственная папка внутри архива, либо сам архив (есть level.dat)
			Path root = tmp;
			if (!Files.exists(tmp.resolve("level.dat"))) {
				try (var s = Files.list(tmp)) {
					List<Path> top = s.toList();
					if (top.size() == 1 && Files.isDirectory(top.get(0)) && Files.exists(top.get(0).resolve("level.dat"))) root = top.get(0);
					else throw new IOException("в архиве не мир (нет level.dat)");
				}
			}
			return root;
		}
	}
}
