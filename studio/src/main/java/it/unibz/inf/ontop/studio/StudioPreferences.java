package it.unibz.inf.ontop.studio;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.Properties;

final class StudioPreferences {
    private static final String FILENAME = "desktop-preferences.properties";
    private static final String VERSION = "studio.preferences.version";

    enum Language { SYSTEM, EN, ZH }
    enum Appearance { LIGHT, DARK }

    final Language language;
    final Appearance appearance;
    final boolean sidebarVisible;
    final boolean reopenWorkspace;
    final boolean showAllObjects;

    StudioPreferences(Language language, Appearance appearance, boolean sidebarVisible,
                      boolean reopenWorkspace, boolean showAllObjects) {
        this.language = language;
        this.appearance = appearance;
        this.sidebarVisible = sidebarVisible;
        this.reopenWorkspace = reopenWorkspace;
        this.showAllObjects = showAllObjects;
    }

    static StudioPreferences load(Path directory) {
        var file = directory.resolve(FILENAME);
        if (Files.isRegularFile(file)) {
            try (var reader = Files.newBufferedReader(file)) {
                var values = new Properties();
                values.load(reader);
                if ("1".equals(values.getProperty(VERSION))) {
                    return new StudioPreferences(Language.valueOf(values.getProperty("language", "SYSTEM")),
                            readAppearance(values.getProperty("appearance")),
                            Boolean.parseBoolean(values.getProperty("sidebarVisible", "true")),
                            Boolean.parseBoolean(values.getProperty("reopenWorkspace", "true")),
                            Boolean.parseBoolean(values.getProperty("showAllObjects", "false")));
                }
            } catch (IOException | IllegalArgumentException e) {
                System.err.println("Studio could not read the desktop preferences");
            }
        }
        return new StudioPreferences(Language.SYSTEM, Appearance.LIGHT, true, true, false);
    }

    private static Appearance readAppearance(String value) {
        return Appearance.DARK.name().equals(value) ? Appearance.DARK : Appearance.LIGHT;
    }

    Locale locale() {
        return language == Language.SYSTEM ? Locale.getDefault() : Locale.forLanguageTag(language.name());
    }

    StudioPreferences withAppearance(Appearance next) {
        return new StudioPreferences(language, next, sidebarVisible, reopenWorkspace, showAllObjects);
    }

    StudioPreferences withSidebar(boolean visible) {
        return new StudioPreferences(language, appearance, visible, reopenWorkspace, showAllObjects);
    }

    void save(Path directory) throws IOException {
        var values = new Properties();
        values.setProperty(VERSION, "1");
        values.setProperty("language", language.name());
        values.setProperty("appearance", appearance.name());
        values.setProperty("sidebarVisible", Boolean.toString(sidebarVisible));
        values.setProperty("reopenWorkspace", Boolean.toString(reopenWorkspace));
        values.setProperty("showAllObjects", Boolean.toString(showAllObjects));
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
