package com.oozly.core.model;

/**
 * Searchable document fields supported by Oozly Search.
 */
public enum IndexField {
    TITLE("title", 2.0),
    HEADINGS("headings", 1.5),
    BODY("body", 1.0);

    private final String fieldName;
    private final double defaultBoost;

    IndexField(String fieldName, double defaultBoost) {
        this.fieldName = fieldName;
        this.defaultBoost = defaultBoost;
    }

    public String fieldName() {
        return fieldName;
    }

    public double defaultBoost() {
        return defaultBoost;
    }

    public static IndexField fromName(String name) {
        if (name == null) {
            throw new IllegalArgumentException("Field name must not be null");
        }
        return switch (name.toLowerCase(java.util.Locale.ROOT)) {
            case "title" -> TITLE;
            case "headings", "heading" -> HEADINGS;
            case "body" -> BODY;
            default -> throw new IllegalArgumentException("Unsupported field: " + name);
        };
    }
}
