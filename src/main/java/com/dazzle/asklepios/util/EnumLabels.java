package com.dazzle.asklepios.util;

import java.util.Locale;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Turns stored enum names into the words people read: SAUDI_ARABIA becomes "Saudi Arabia". */
public final class EnumLabels {

    private EnumLabels() {
    }

    /** @return the label of an enum-style name; any other text is returned trimmed, blank as null */
    public static String label(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String text = value.trim();
        if (!text.matches("[A-Z0-9_]+")) {
            return text;
        }
        return Stream.of(text.split("_"))
                .filter(part -> !part.isEmpty())
                .map(part -> part.charAt(0) + part.substring(1).toLowerCase(Locale.ROOT))
                .collect(Collectors.joining(" "));
    }
}
