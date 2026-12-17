package de.felix.lifeplugin.integration;

import de.felix.lifeplugin.Main;

/** Only touched when PlaceholderAPI is enabled, so LifeCore never loads its classes otherwise. */
public final class PlaceholderHook {
    private PlaceholderHook() { }

    /** Registers {@code %lifecore_...%}; returns the matching unregister action, or null if PlaceholderAPI refused. */
    public static Runnable register(Main plugin) {
        LifeCoreExpansion expansion = new LifeCoreExpansion(plugin);
        return expansion.register() ? expansion::unregister : null;
    }
}
