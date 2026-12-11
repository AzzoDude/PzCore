package com.pzcore.sdk.gradle;

import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.MapProperty;
import org.gradle.api.provider.SetProperty;

/**
 * Workshop mods to install for dev runs, configured as a nested block inside
 * {@code pzCore}:
 *
 * <pre>{@code
 * pzCore {
 *     workshop {
 *         mod("Some Workshop Mod", "1234567890")
 *         id("2345678901")
 *         id("3456789012", false) // skipped for this run
 *     }
 * }
 * }</pre>
 *
 * <p>This is the legacy Workshop block. The ordered {@code pzCore.mods { workshop(...) }}
 * block is preferred because its entries keep their position relative to local and project
 * mods. This block's entries are appended after the {@code mods {}} list and merged with the
 * flat {@code pzCore.workshopMods} and {@code pzCore.workshopIds} settings (deduped by
 * Workshop ID). A disabled ID is removed from the final list even when a flat setting also
 * contains it.
 */
public abstract class PzWorkshopExtension {
    /** Named Workshop items to install: readable label to published file ID. */
    public abstract MapProperty<String, String> getMods();

    /** Plain Workshop item IDs to install, without a label. */
    public abstract ListProperty<String> getIds();

    /** Workshop IDs explicitly disabled; they are skipped even if another entry enables them. */
    public abstract SetProperty<String> getDisabledIds();

    /** Adds a named Workshop item, enabled by default. */
    public void mod(String name, String workshopId) {
        mod(name, workshopId, true);
    }

    /**
     * Adds a named Workshop item. A {@code false} entry is skipped entirely: it is not
     * checked, downloaded or enabled in the dev cache.
     */
    public void mod(String name, String workshopId, boolean enabled) {
        var id = workshopId.trim();
        if (enabled) {
            getMods().put(name.trim(), id);
        } else {
            getDisabledIds().add(id);
        }
    }

    /** Adds a plain Workshop item ID, enabled by default. */
    public void id(String workshopId) {
        id(workshopId, true);
    }

    /** Adds a plain Workshop item ID; {@code false} skips it entirely. */
    public void id(String workshopId, boolean enabled) {
        var id = workshopId.trim();
        if (enabled) {
            getIds().add(id);
        } else {
            getDisabledIds().add(id);
        }
    }
}
