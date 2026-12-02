package org.carebridge.api.documents;

import java.util.List;

/**
 * The text of an accepted note and where each line sits in it.
 *
 * <p>Offsets count Unicode code points from the start of {@link #text()}, end exclusive, and a
 * line's range never includes its newline. AI source spans and the preview use the same offsets,
 * so they stay valid as long as {@link #textSha256()} is unchanged.
 *
 * @param mediaType     {@code text/plain} or {@code text/markdown}
 * @param text          UTF-8 decoded, BOM removed, line endings LF, Unicode NFC
 * @param byteSize      size of the uploaded bytes
 * @param contentSha256 hash of the uploaded bytes
 * @param textSha256    hash of {@code text} as UTF-8
 * @param charCount     code points in {@code text}
 * @param lines         one entry per line; a final newline does not start an extra line
 */
public record ExtractedNote(String mediaType, String text, int byteSize, String contentSha256, String textSha256,
        int charCount, List<LineSpan> lines) {

    public ExtractedNote {
        lines = List.copyOf(lines);
    }

    public record LineSpan(int number, int start, int end) {
    }
}
