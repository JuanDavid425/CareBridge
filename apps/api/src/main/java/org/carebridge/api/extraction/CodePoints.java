package org.carebridge.api.extraction;

/** Slicing by Unicode code point offsets, the unit every source span uses. */
final class CodePoints {

    private CodePoints() {
    }

    static int length(String text) {
        return text.codePointCount(0, text.length());
    }

    /** Text between code point offsets {@code start} (inclusive) and {@code end} (exclusive). */
    static String slice(String text, int start, int end) {
        int from = text.offsetByCodePoints(0, start);
        int to = text.offsetByCodePoints(from, end - start);
        return text.substring(from, to);
    }
}
