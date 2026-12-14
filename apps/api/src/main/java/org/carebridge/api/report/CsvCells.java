package org.carebridge.api.report;

import java.util.List;
import java.util.stream.Collectors;

/**
 * Spreadsheet-safe CSV (RFC 4180 with every field quoted). A cell that a spreadsheet could read as
 * a formula, because it starts with {@code = + - @}, a tab or a carriage return (or the full-width
 * forms {@code ＝ ＋ － ＠}), gets a leading apostrophe so it is shown as text and never evaluated.
 * Other control characters are replaced by a space; quotes are doubled.
 */
public final class CsvCells {

    private CsvCells() {
    }

    public static String line(List<String> cells) {
        return cells.stream().map(CsvCells::cell).collect(Collectors.joining(",")) + "\r\n";
    }

    public static String cell(String value) {
        if (value == null || value.isEmpty()) {
            return "\"\"";
        }
        String text = neutralize(value);
        StringBuilder out = new StringBuilder(text.length() + 2).append('"');
        text.codePoints().forEach(cp -> {
            if (cp == '"') {
                out.append("\"\"");
            } else if (Character.isISOControl(cp) || cp == 0x2028 || cp == 0x2029) {
                out.append(' ');
            } else {
                out.appendCodePoint(cp);
            }
        });
        return out.append('"').toString();
    }

    /** The value with an apostrophe in front when a spreadsheet could take it for a formula. */
    static String neutralize(String value) {
        if (value.isEmpty()) {
            return value;
        }
        return switch (value.charAt(0)) {
            case '=', '+', '-', '@', '\t', '\r', '＝', '＋', '－', '＠' -> "'" + value;
            default -> value;
        };
    }
}
