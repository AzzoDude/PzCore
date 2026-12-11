package com.pzcore.sdk.gradle;

import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.MapProperty;

/**
 * Workshop mods to install for dev runs, configured as a nested block inside
 * {@code pzCore}:
 *
 * <pre>{@code
 * pzCore {
 *     workshop {
 *         mod("Some Workshop Mod", "1234567890")
 *         id("2345678901")
 *     }
 * }
 * }</pre>
 *
 * <p>Entries are merged with the flat {@code pzCore.workshopMods} and
 * {@code pzCore.workshopIds} settings (deduped by workshop ID).
 */
public abstract class PzWorkshopExtension {
    /** Named Workshop items to install: readable label to published file ID. */
    public abstract MapProperty<String, String> getMods();

    /** Plain Workshop item IDs to install, without a label. */
    public abstract ListProperty<String> getIds();

    /** Adds a named Workshop item, e.g. {@code mod("Some Mod", "1234567890")}. */
    public void mod(String name, String workshopId) {
        getMods().put(name.trim(), workshopId.trim());
    }

    /** Adds a plain Workshop item ID, e.g. {@code id("1234567890")}. */
    public void id(String workshopId) {
        getIds().add(workshopId.trim());
    }
}
