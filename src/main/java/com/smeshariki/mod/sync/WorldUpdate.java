package com.smeshariki.mod.sync;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Обновление уже установленного мира из релиза (2026-11-21, по просьбе: «пусть сканируется папка игры Ромашковая Долина и ищутся изменения»).
 * В манифесте у мира есть {@code contents}: путь внутри мира → [размер, SHA-256] каждого файла архива. Папка {@code saves/<мир>} сравнивается с ним по файлам.
 * <p>
 * Чтобы не затирать то, что игрок менял сам, рядом с игрой ({@code <папка игры>/data/smesharikimod/worlds/<мир>.json}) запоминается, какую версию
 * каждого файла ставил загрузчик ({@code installed}), и суммы файлов на диске по размеру и времени изменения ({@code cache}: второй раз мир не читается целиком).
 * Решение по файлу:
 * <ul>
 * <li>файла нет — ставится;</li>
 * <li>совпадает с релизом — ничего;</li>
 * <li>отличается, и релиз этот файл не менял с прошлой установки ({@code installed} = релиз) — оставить: это правка игрока;</li>
 * <li>иначе (релиз изменил файл или прошлой установки не помним) — ставится, прежний файл уходит в {@code <папка игры>/backups/smesharikimod/<мир>-<метка>/}.</li>
 * </ul>
 * Файлы мира, которых нет в релизе (игроки, прогоны уровней, история версий), не трогаются. Класс без Minecraft — проверяется отдельно.
 */
public final class WorldUpdate {
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

	/** Что делать с миром: какие файлы поставить и что запомнить после успешной установки. {@code authored} — в мире своя история версий (V). */
	public record Plan(List<String> files, Map<String, String> installedAfter, boolean known, boolean authored) {
	}

	private WorldUpdate() {
	}

	/** Путь внутри мира из манифеста: относительный, через {@code /}, без {@code ..} и пустых частей. */
	public static boolean safeRel(String rel) {
		if (rel == null || rel.isEmpty() || rel.length() > 400 || rel.startsWith("/") || rel.contains("\\") || rel.contains("\0")) return false;
		for (String part : rel.split("/", -1)) if (part.isEmpty() || part.equals(".") || part.equals("..")) return false;
		return true;
	}

	static Path stateFile(Path gameDir, String world) {
		return gameDir.resolve("data").resolve("smesharikimod").resolve("worlds").resolve(world + ".json");
	}

	private record Cached(long size, long mtime, String sha) {
	}

	private static Map<String, String> installed(JsonObject state) {
		Map<String, String> out = new TreeMap<>();
		if (state.has("installed") && state.get("installed").isJsonObject())
			for (var e : state.getAsJsonObject("installed").entrySet()) out.put(e.getKey(), e.getValue().getAsString());
		return out;
	}

	private static Map<String, Cached> cache(JsonObject state) {
		Map<String, Cached> out = new TreeMap<>();
		if (state.has("cache") && state.get("cache").isJsonObject())
			for (var e : state.getAsJsonObject("cache").entrySet()) {
				var a = e.getValue().getAsJsonArray();
				out.put(e.getKey(), new Cached(a.get(0).getAsLong(), a.get(1).getAsLong(), a.get(2).getAsString()));
			}
		return out;
	}

	private static JsonObject readState(Path gameDir, String world) {
		Path f = stateFile(gameDir, world);
		try {
			if (Files.isRegularFile(f)) {
				JsonElement e = JsonParser.parseString(Files.readString(f, StandardCharsets.UTF_8));
				if (e.isJsonObject()) return e.getAsJsonObject();
			}
		} catch (IOException | RuntimeException ignored) {
			// испорченный файл — как будто мир ставили не мы
		}
		return new JsonObject();
	}

	private static void writeState(Path gameDir, String world, Map<String, String> installed, Map<String, Cached> cache) throws IOException {
		JsonObject state = new JsonObject();
		JsonObject inst = new JsonObject();
		installed.forEach(inst::addProperty);
		state.add("installed", inst);
		JsonObject c = new JsonObject();
		cache.forEach((k, v) -> {
			var a = new com.google.gson.JsonArray();
			a.add(v.size());
			a.add(v.mtime());
			a.add(v.sha());
			c.add(k, a);
		});
		state.add("cache", c);
		Path f = stateFile(gameDir, world);
		Files.createDirectories(f.getParent());
		Path tmp = f.resolveSibling(f.getFileName() + ".tmp");
		Files.writeString(tmp, GSON.toJson(state), StandardCharsets.UTF_8);
		Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING);
	}

	/** Сравнить папку мира с содержимым релиза ({@code contents}: путь → SHA-256). Кэш сумм обновляется на диске. */
	public static Plan scan(Path gameDir, String world, Map<String, String> contents) throws IOException {
		Path root = gameDir.resolve("saves").resolve(world);
		JsonObject state = readState(gameDir, world);
		Map<String, String> installed = installed(state);
		Map<String, Cached> cache = cache(state);
		boolean known = !installed.isEmpty();
		List<String> files = new ArrayList<>();
		Map<String, String> after = new TreeMap<>(installed);
		Map<String, Cached> newCache = new TreeMap<>();
		for (var e : contents.entrySet()) {
			String rel = e.getKey(), release = e.getValue();
			Path local = root.resolve(rel).normalize();
			if (!local.startsWith(root)) throw new IOException("недопустимый путь в манифесте мира: " + rel);
			if (!Files.isRegularFile(local)) {
				files.add(rel);
				after.put(rel, release);
				continue;
			}
			long size = Files.size(local), mtime = Files.getLastModifiedTime(local).toMillis();
			Cached c = cache.get(rel);
			String sha = c != null && c.size() == size && c.mtime() == mtime ? c.sha() : GitRelease.sha256(local);
			newCache.put(rel, new Cached(size, mtime, sha));
			if (sha.equals(release)) {
				after.put(rel, release);
			} else if (!release.equals(installed.get(rel))) {
				files.add(rel);
				after.put(rel, release);
			}
			// иначе релиз файл не менял, а игрок менял — оставляем, installed прежний
		}
		writeState(gameDir, world, installed, newCache);
		boolean authored = Files.isDirectory(root.resolve("data").resolve("smesharikimod").resolve("versions")) || Files.isDirectory(root.resolve("managementmod_versions"));
		return new Plan(List.copyOf(files), after, known, authored);
	}

	/** Мир поставлен целиком: запомнить, что стоит версия релиза. */
	public static void installedAll(Path gameDir, String world, Map<String, String> contents) throws IOException {
		writeState(gameDir, world, new TreeMap<>(contents), cache(readState(gameDir, world)));
	}

	/**
	 * Положить файлы {@code files} из распакованного мира {@code fresh} в {@code saves/<мир>}; заменяемые — в {@code backup} (с теми же путями).
	 * После этого запоминается {@code installedAfter}.
	 */
	public static void apply(Path gameDir, String world, Path fresh, Plan plan, Path backup) throws IOException {
		Path root = gameDir.resolve("saves").resolve(world);
		for (String rel : plan.files()) {
			Path from = fresh.resolve(rel).normalize(), to = root.resolve(rel).normalize();
			if (!from.startsWith(fresh) || !to.startsWith(root)) throw new IOException("недопустимый путь: " + rel);
			if (!Files.isRegularFile(from)) throw new IOException("в архиве мира нет " + rel);
			if (Files.exists(to)) {
				Path old = backup.resolve(rel).normalize();
				if (!old.startsWith(backup)) throw new IOException("недопустимый путь: " + rel);
				Files.createDirectories(old.getParent());
				Files.move(to, old, StandardCopyOption.REPLACE_EXISTING);
			}
			Files.createDirectories(to.getParent());
			Files.move(from, to, StandardCopyOption.REPLACE_EXISTING);
		}
		writeState(gameDir, world, plan.installedAfter(), cache(readState(gameDir, world)));
	}

	/** {@code contents} из манифеста: {@code {"путь": [размер, "sha256"]}} → путь → sha256. Неверная запись — исключение. */
	public static Map<String, String> parseContents(JsonObject contents) throws IOException {
		Map<String, String> out = new LinkedHashMap<>();
		for (var e : contents.entrySet()) {
			if (!safeRel(e.getKey())) throw new IOException("недопустимый путь в манифесте мира: " + e.getKey());
			var a = e.getValue().getAsJsonArray();
			String sha = a.get(1).getAsString().toLowerCase(java.util.Locale.ROOT);
			if (!sha.matches("[0-9a-f]{64}")) throw new IOException("неверная сумма в манифесте мира: " + e.getKey());
			out.put(e.getKey(), sha);
		}
		return out;
	}
}
