package it.unibz.inf.ontop.studio;

import java.util.Locale;
import java.util.ResourceBundle;

final class StudioText {
    private final Locale locale;
    private final ResourceBundle words;

    StudioText(Locale locale) {
        this.locale = locale;
        words = ResourceBundle.getBundle("dyontop.studio.desktop", locale,
                ResourceBundle.Control.getNoFallbackControl(ResourceBundle.Control.FORMAT_PROPERTIES));
    }

    Locale locale() { return locale; }

    String get(String key, Object... arguments) {
        String text = words.getString(key);
        return arguments.length == 0 ? text : String.format(locale, text, arguments);
    }

    String step(String id, String fallback) {
        return words.containsKey("step." + id) ? get("step." + id) : fallback;
    }
}
