package com.smeshariki.mod.client;

import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import com.smeshariki.mod.sync.SyncCategory;

/**
 * Раздел предложения установки с GitHub: игрок включает и выключает его целиком. Настройки шейдера идут вместе с шейдерпаками. {@link #id} хранится в
 * {@code config/smesharikimod.json} ({@code gitSkip}): не переименовывать.
 */
public enum GitSection {
	WORLD("world"), MODS("mods"), RESOURCE_PACKS("resourcepacks"), SHADER_PACKS("shaderpacks");

	public final String id;

	GitSection(String id) {
		this.id = id;
	}

	public String key() {
		return "smesharikimod.section." + id;
	}

	public static GitSection of(SyncCategory category) {
		return switch (category) {
			case MOD -> MODS;
			case RESOURCE_PACK -> RESOURCE_PACKS;
			case SHADER_PACK, SHADER_SETTINGS -> SHADER_PACKS;
			case WORLD -> WORLD;
		};
	}

	/** Разделы по сохранённым именам; незнакомые имена пропускаются. */
	public static Set<GitSection> fromIds(Collection<String> ids) {
		Set<GitSection> out = EnumSet.noneOf(GitSection.class);
		if (ids == null) return out;
		for (GitSection s : values()) if (ids.contains(s.id)) out.add(s);
		return out;
	}

	public static List<String> ids(Set<GitSection> sections) {
		return sections.stream().map(s -> s.id).toList();
	}
}
