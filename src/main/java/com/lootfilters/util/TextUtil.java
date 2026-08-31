package com.lootfilters.util;

import java.io.IOException;
import java.util.Arrays;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public class TextUtil {
    private TextUtil() {}

    public static String quote(String text) {
        return '"' + text + '"';
    }

    public static boolean isNumeric(char c) {
        return c >= '0' && c <= '9';
    }

    public static boolean isAlpha(char c) {
        return c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z';
    }

    public static boolean isLegalIdent(char c) {
        return c == '_' || isAlpha(c) || isNumeric(c);
    }

    public static String abbreviate(int value) {
        if (value >= 1e9) { // > 1b
            return String.format("%.2fB", (float)value / 1e9);
        } else if (value >= 1e8) { // > 100m
            return String.format("%.0fM", (float)value / 1e6);
        } else if (value >= 1e7) { // > 10m
            return String.format("%.1fM", (float)value / 1e6);
        } else if (value >= 1e6) { // > 1m
            return String.format("%.2fM", (float)value / 1e6);
        } else if (value >= 1e5) { // > 100k
            return String.format("%.0fK", (float)value / 1e3);
        } else if (value >= 1e4) { // > 10k
            return String.format("%.1fK", (float)value / 1e3);
        } else if (value >= 1e3) { // > 1k
            return String.format("%.2fK", (float)value / 1e3);
        }
        return Integer.toString(value);
    }

    public static String abbreviateValue(int value) {
        return value < 1000 ? value + "gp" : abbreviate(value);
    }

    public static String withParentheses(String value) {
        return "(" + value + ")";
    }

    public static String normalizeCrlf(String str) {
        return str
                .replaceAll("\r\n", "\n")
                .replaceAll("\r", "\n");
    }

    /**
     * Entries of a comma-separated config list, trimmed and with blanks dropped. A hand-typed list is written "a, b",
     * and the padding would otherwise defeat both distinct() and the removal comparison- leaving an entry that can
     * never be un-toggled.
     */
    public static Stream<String> parseCsv(String csv) {
        return Arrays.stream(csv.split(","))
                .map(String::trim)
                .filter(it -> !it.isEmpty());
    }

    public static String setCsv(String csv, String value) {
        return Stream.concat(parseCsv(csv), Stream.of(value.trim()))
                .map(String::toLowerCase)
                .distinct()
                .collect(Collectors.joining(","));
    }

    public static String unsetCsv(String csv, String value) {
        return parseCsv(csv)
                .filter(it -> !it.equalsIgnoreCase(value.trim()))
                .collect(Collectors.joining(","));
    }

    public static String toggleCsv(String csv, String item) {
        if (parseCsv(csv).anyMatch(it -> it.equalsIgnoreCase(item.trim()))) {
            return unsetCsv(csv, item);
        } else {
            return setCsv(csv, item);
        }
    }

    public static boolean isInfixWildcard(String str) {
        var index = -1;
        for (var i = 0; i < str.length(); ++i) {
            if (str.charAt(i) == '*') {
                if (index != -1) {
                    return false;
                }
                index = i;
            }
        }
        return index != -1 && index < str.length() - 1;
    }
}
