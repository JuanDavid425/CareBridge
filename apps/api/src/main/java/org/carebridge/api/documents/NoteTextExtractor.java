package org.carebridge.api.documents;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Accepts synthetic notes as UTF-8 plain text or Markdown and turns them into {@link ExtractedNote}.
 * Everything else is refused with a {@link DocumentRejectedException} code:
 *
 * <ul>
 *   <li>at most {@value #MAX_BYTES} bytes, {@value #MAX_LINES} lines and {@value #MAX_LINE_LENGTH}
 *       code points per line, and not blank</li>
 *   <li>{@code .txt} or {@code .md}; the declared type must be a text type or the generic
 *       {@code application/octet-stream} browsers send for Markdown</li>
 *   <li>strict UTF-8 without NUL or other control characters except tab and line breaks, so binary
 *       files renamed to {@code .txt} are caught</li>
 *   <li>one of the first {@value #MARKER_WINDOW} non-blank lines says {@code SYNTHETIC} or
 *       {@code (DEMO)}: the note declares itself invented (docs/security/synthetic-data-policy.md)</li>
 * </ul>
 *
 * Extraction is deterministic: the same bytes always give the same text, hash and offsets, which is
 * what lets the preview re-derive them from storage and compare.
 */
public final class NoteTextExtractor {

    public static final int MAX_BYTES = 256 * 1024;
    public static final int MAX_LINES = 5_000;
    public static final int MAX_LINE_LENGTH = 4_000;
    static final int MARKER_WINDOW = 5;
    static final int MAX_FILE_NAME = 120;

    public static final String TEXT_PLAIN = "text/plain";
    public static final String TEXT_MARKDOWN = "text/markdown";

    private static final Set<String> ACCEPTED_DECLARED_TYPES =
            Set.of(TEXT_PLAIN, TEXT_MARKDOWN, "text/x-markdown", "application/octet-stream");
    private static final Pattern FILE_NAME = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._ -]*\\.(txt|md)$");
    private static final Pattern MARKER =
            Pattern.compile("(?i)(?<![A-Za-z])SYNTHETIC(?![A-Za-z])|\\(DEMO\\)");

    private NoteTextExtractor() {
    }

    /** Checks the file name and declared type, then {@link #read}. Returns the sanitized name too. */
    public static Upload extract(String originalFileName, String declaredType, byte[] bytes) {
        String fileName = sanitizeFileName(originalFileName);
        String mediaType = mediaTypeFor(fileName);
        checkDeclaredType(declaredType);
        return new Upload(fileName, read(mediaType, bytes));
    }

    public record Upload(String fileName, ExtractedNote note) {
    }

    /** Decodes and checks content already known to be {@code mediaType}. */
    public static ExtractedNote read(String mediaType, byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            throw reject(DocumentRejectedException.EMPTY_FILE, "The file is empty.");
        }
        if (bytes.length > MAX_BYTES) {
            throw reject(DocumentRejectedException.FILE_TOO_LARGE, "Notes can be at most 256 KiB.");
        }
        String text = decode(bytes);
        if (!text.isEmpty() && text.charAt(0) == '﻿') {
            text = text.substring(1);
        }
        checkCharacters(text);
        text = Normalizer.normalize(text.replace("\r\n", "\n").replace('\r', '\n'), Normalizer.Form.NFC);
        if (text.isBlank()) {
            throw reject(DocumentRejectedException.EMPTY_FILE, "The file has no text.");
        }

        List<ExtractedNote.LineSpan> lines = lines(text);
        checkMarker(text, lines);
        int charCount = text.codePointCount(0, text.length());
        return new ExtractedNote(mediaType, text, bytes.length, ContentHashes.sha256(bytes),
                ContentHashes.sha256(text), charCount, lines);
    }

    /** The base name of an upload, refused unless it is a plain {@code .txt}/{@code .md} name. */
    static String sanitizeFileName(String original) {
        String name = original == null ? "" : original;
        // Browsers on some systems send the full client path.
        name = name.substring(Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\')) + 1).strip();
        int dot = name.lastIndexOf('.');
        String extension = dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
        if (!extension.equals("txt") && !extension.equals("md")) {
            throw reject(DocumentRejectedException.UNSUPPORTED_TYPE, "Upload a .txt or .md file.");
        }
        name = name.substring(0, dot + 1) + extension;
        if (name.length() > MAX_FILE_NAME || !FILE_NAME.matcher(name).matches()) {
            throw reject(DocumentRejectedException.INVALID_FILE_NAME,
                    "Use a file name of letters, digits, spaces, dots, hyphens and underscores (at most "
                            + MAX_FILE_NAME + " characters).");
        }
        return name;
    }

    static String mediaTypeFor(String fileName) {
        return fileName.endsWith(".md") ? TEXT_MARKDOWN : TEXT_PLAIN;
    }

    private static void checkDeclaredType(String declaredType) {
        String type = Optional.ofNullable(declaredType)
                .map(t -> t.split(";", 2)[0].strip().toLowerCase(Locale.ROOT))
                .orElse("");
        if (!type.isEmpty() && !ACCEPTED_DECLARED_TYPES.contains(type)) {
            throw reject(DocumentRejectedException.UNSUPPORTED_TYPE, "Upload a .txt or .md file.");
        }
    }

    private static String decode(byte[] bytes) {
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException e) {
            throw reject(DocumentRejectedException.NOT_UTF8, "Save the note as UTF-8 text.");
        }
    }

    private static void checkCharacters(String text) {
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            boolean control = (cp < 0x20 && cp != '\t' && cp != '\n' && cp != '\r')
                    || (cp >= 0x7F && cp <= 0x9F)
                    || cp == '﻿' || cp == 0xFFFE || cp == 0xFFFF;
            if (control) {
                throw reject(DocumentRejectedException.BINARY_CONTENT,
                        "The file contains control characters; upload a plain text note.");
            }
            i += Character.charCount(cp);
        }
    }

    private static List<ExtractedNote.LineSpan> lines(String text) {
        List<ExtractedNote.LineSpan> lines = new ArrayList<>();
        int offset = 0;
        int lineStart = 0;
        int index = 0;
        while (index <= text.length()) {
            boolean atEnd = index == text.length();
            if (atEnd || text.charAt(index) == '\n') {
                int length = offset - lineStart;
                if (!(atEnd && length == 0 && !lines.isEmpty())) {
                    if (length > MAX_LINE_LENGTH) {
                        throw reject(DocumentRejectedException.LINE_TOO_LONG,
                                "Line " + (lines.size() + 1) + " is longer than " + MAX_LINE_LENGTH + " characters.");
                    }
                    lines.add(new ExtractedNote.LineSpan(lines.size() + 1, lineStart, offset));
                    if (lines.size() > MAX_LINES) {
                        throw reject(DocumentRejectedException.TOO_MANY_LINES,
                                "Notes can have at most " + MAX_LINES + " lines.");
                    }
                }
                if (atEnd) {
                    break;
                }
                index++;
                offset++;
                lineStart = offset;
            } else {
                index += Character.charCount(text.codePointAt(index));
                offset++;
            }
        }
        return lines;
    }

    private static void checkMarker(String text, List<ExtractedNote.LineSpan> lines) {
        int seen = 0;
        for (ExtractedNote.LineSpan line : lines) {
            String content = substring(text, line);
            if (content.isBlank()) {
                continue;
            }
            if (MARKER.matcher(content).find()) {
                return;
            }
            if (++seen == MARKER_WINDOW) {
                break;
            }
        }
        throw reject(DocumentRejectedException.MISSING_SYNTHETIC_MARKER,
                "Start the note with a line that says SYNTHETIC or (DEMO); only invented notes may be uploaded.");
    }

    /** The text of one line, by code-point offsets. */
    public static String substring(String text, ExtractedNote.LineSpan line) {
        int from = text.offsetByCodePoints(0, line.start());
        int to = text.offsetByCodePoints(from, line.end() - line.start());
        return text.substring(from, to);
    }

    private static DocumentRejectedException reject(String code, String message) {
        return new DocumentRejectedException(code, message);
    }
}
