package it.unibz.inf.ontop.studio;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.EnumMap;

final class StudioPreferences {
    private static final String FILENAME = "desktop-preferences.properties";
    private static final String VERSION = "studio.preferences.version";

    enum Language { SYSTEM, EN, ZH }
    enum Appearance { LIGHT, DARK, SYSTEM }

    final Language language;
    final Appearance appearance;
    final boolean sidebarVisible;
    final boolean reopenWorkspace;
    final boolean showAllObjects;
    final boolean checkUpdates;
    final StudioAiCli.Provider aiProvider;
    final StudioAiCli.Provider terminalProvider;
    final Map<StudioAiCli.Provider, String> aiPaths;

    private StudioPreferences(Language language, Appearance appearance, boolean sidebarVisible,
                              boolean reopenWorkspace, boolean showAllObjects, boolean checkUpdates,
                              StudioAiCli.Provider aiProvider, StudioAiCli.Provider terminalProvider,
                              Map<StudioAiCli.Provider, String> aiPaths) {
        this.language = language;
        this.appearance = appearance;
        this.sidebarVisible = sidebarVisible;
        this.reopenWorkspace = reopenWorkspace;
        this.showAllObjects = showAllObjects;
        this.checkUpdates = checkUpdates;
        this.aiProvider = aiProvider;
        this.terminalProvider = terminalProvider;
        this.aiPaths = Map.copyOf(aiPaths);
    }

    static StudioPreferences load(Path directory) {
        var file = directory.resolve(FILENAME);
        if (Files.isRegularFile(file)) {
            try (var reader = Files.newBufferedReader(file)) {
                var values = new Properties();
                values.load(reader);
                if ("1".equals(values.getProperty(VERSION))) {
                    var paths = new EnumMap<StudioAiCli.Provider, String>(StudioAiCli.Provider.class);
                    for (var provider : StudioAiCli.Provider.values()) {
                        String path = values.getProperty("ai.path." + provider.name(), "");
                        if (!path.isBlank()) paths.put(provider, path);
                    }
                    return new StudioPreferences(Language.valueOf(values.getProperty("language", "SYSTEM")),
                            readAppearance(values.getProperty("appearance")),
                            Boolean.parseBoolean(values.getProperty("sidebarVisible", "true")),
                            Boolean.parseBoolean(values.getProperty("reopenWorkspace", "true")),
                            Boolean.parseBoolean(values.getProperty("showAllObjects", "false")),
                            Boolean.parseBoolean(values.getProperty("checkUpdates", "true")),
                            StudioAiCli.Provider.DRAFTING.stream()
                                    .filter(provider -> provider.name().equals(values.getProperty("ai.provider")))
                                    .findFirst().orElse(StudioAiCli.Provider.CODEX),
                            StudioAiCli.Provider.TERMINALS.stream()
                                    .filter(provider -> provider.name().equals(values.getProperty("terminal.provider")))
                                    .findFirst().orElse(null), paths);
                }
            } catch (IOException | IllegalArgumentException e) {
                System.err.println("Studio could not read the desktop preferences");
            }
        }
        return new StudioPreferences(Language.SYSTEM, Appearance.LIGHT, true, true, false, true,
                StudioAiCli.Provider.CODEX, null, Map.of());
    }

    private static Appearance readAppearance(String value) {
        if (Appearance.SYSTEM.name().equals(value)) return Appearance.SYSTEM;
        return Appearance.DARK.name().equals(value) ? Appearance.DARK : Appearance.LIGHT;
    }

    Locale locale() {
        return language == Language.SYSTEM ? Locale.getDefault() : Locale.forLanguageTag(language.name());
    }

    StudioPreferences withAppearance(Appearance next) {
        return withInterface(language, next, reopenWorkspace, showAllObjects, checkUpdates);
    }

    StudioPreferences withInterface(Language language, Appearance appearance, boolean reopenWorkspace, boolean showAllObjects,
                                    boolean checkUpdates) {
        return new StudioPreferences(language, appearance, sidebarVisible, reopenWorkspace, showAllObjects, checkUpdates,
                aiProvider, terminalProvider, aiPaths);
    }

    StudioPreferences withSidebar(boolean visible) {
        return new StudioPreferences(language, appearance, visible, reopenWorkspace, showAllObjects, checkUpdates,
                aiProvider, terminalProvider, aiPaths);
    }

    StudioPreferences withAi(StudioAiCli.Provider provider, String path) {
        return new StudioPreferences(language, appearance, sidebarVisible, reopenWorkspace, showAllObjects, checkUpdates,
                provider, terminalProvider, withCliPath(provider, path));
    }

    StudioPreferences withTerminal(StudioAiCli.Provider provider, String path) {
        return new StudioPreferences(language, appearance, sidebarVisible, reopenWorkspace, showAllObjects, checkUpdates,
                aiProvider, provider, withCliPath(provider, path));
    }

    private Map<StudioAiCli.Provider, String> withCliPath(StudioAiCli.Provider provider, String path) {
        var paths = new EnumMap<StudioAiCli.Provider, String>(StudioAiCli.Provider.class);
        paths.putAll(aiPaths);
        if (path.isBlank()) paths.remove(provider); else paths.put(provider, path);
        return paths;
    }

    void save(Path directory) throws IOException {
        var values = new Properties();
        values.setProperty(VERSION, "1");
        values.setProperty("language", language.name());
        values.setProperty("appearance", appearance.name());
        values.setProperty("sidebarVisible", Boolean.toString(sidebarVisible));
        values.setProperty("reopenWorkspace", Boolean.toString(reopenWorkspace));
        values.setProperty("showAllObjects", Boolean.toString(showAllObjects));
        values.setProperty("checkUpdates", Boolean.toString(checkUpdates));
        values.setProperty("ai.provider", aiProvider.name());
        if (terminalProvider != null) values.setProperty("terminal.provider", terminalProvider.name());
        aiPaths.forEach((provider, path) -> values.setProperty("ai.path." + provider.name(), path));
        Files.createDirectories(directory);
        Path temporary = Files.createTempFile(directory, ".desktop-preferences-", ".properties");
        try {
            try (var writer = Files.newBufferedWriter(temporary)) {
                values.store(writer, null);
            }
            Files.move(temporary, directory.resolve(FILENAME), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
