package org.carebridge.api.documents;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import org.carebridge.api.documents.ExtractedNote.LineSpan;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class NoteTextExtractorTest {

    private static final String NOTE = "SYNTHETIC discharge note (DEMO)\nWalk twice a day.\n";

    private static byte[] utf8(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static String code(Runnable call) {
        try {
            call.run();
        } catch (DocumentRejectedException e) {
            return e.code();
        }
        throw new AssertionError("expected a rejection");
    }

    @Test
    void extractsTextHashesAndLineOffsets() {
        NoteTextExtractor.Upload upload = NoteTextExtractor.extract("note.txt", "text/plain", utf8(NOTE));

        ExtractedNote note = upload.note();
        assertThat(upload.fileName()).isEqualTo("note.txt");
        assertThat(note.mediaType()).isEqualTo("text/plain");
        assertThat(note.text()).isEqualTo(NOTE);
        assertThat(note.byteSize()).isEqualTo(utf8(NOTE).length);
        assertThat(note.contentSha256()).isEqualTo(ContentHashes.sha256(utf8(NOTE)));
        assertThat(note.textSha256()).isEqualTo(ContentHashes.sha256(NOTE));
        // The final newline does not start an empty third line.
        assertThat(note.lines()).containsExactly(new LineSpan(1, 0, 31), new LineSpan(2, 32, 49));
        assertThat(note.charCount()).isEqualTo(50);
    }

    @Test
    void offsetsCountCodePointsNotUtf16Units() {
        // "🩺" is one code point but two UTF-16 units; "é" stays one after NFC.
        String text = "SYNTHETIC 🩺 note\nJosé walks\n\nend";
        ExtractedNote note = NoteTextExtractor.read("text/plain", utf8(text));

        assertThat(note.lines()).containsExactly(new LineSpan(1, 0, 16), new LineSpan(2, 17, 27),
                new LineSpan(3, 28, 28), new LineSpan(4, 29, 32));
        assertThat(NoteTextExtractor.substring(note.text(), note.lines().get(1))).isEqualTo("José walks");
        assertThat(NoteTextExtractor.substring(note.text(), note.lines().get(0))).isEqualTo("SYNTHETIC 🩺 note");
        assertThat(note.charCount()).isEqualTo(32);
    }

    @Test
    void normalizesBomLineEndingsAndUnicodeButHashesTheOriginalBytes() {
        byte[] windows = utf8("\uFEFFSYNTHETIC note\r\nJose\u0301 walks\rend");
        ExtractedNote fromWindows = NoteTextExtractor.read("text/plain", windows);
        ExtractedNote fromUnix = NoteTextExtractor.read("text/plain", utf8("SYNTHETIC note\nJosé walks\nend"));

        assertThat(fromWindows.text()).isEqualTo("SYNTHETIC note\nJosé walks\nend");
        assertThat(fromWindows.textSha256()).isEqualTo(fromUnix.textSha256());
        assertThat(fromWindows.lines()).isEqualTo(fromUnix.lines());
        assertThat(fromWindows.contentSha256()).isNotEqualTo(fromUnix.contentSha256());
    }

    @Test
    void sameBytesAlwaysGiveTheSameResult() {
        assertThat(NoteTextExtractor.read("text/markdown", utf8(NOTE)))
                .isEqualTo(NoteTextExtractor.read("text/markdown", utf8(NOTE)));
    }

    @ParameterizedTest
    @CsvSource({
            "note.md, text/markdown, note.md",
            "NOTE.MD, , NOTE.md",
            "C:\\\\Users\\\\demo\\\\week 1_note-v2.txt, application/octet-stream, week 1_note-v2.txt",
            "/tmp/x/discharge.txt, text/plain; charset=utf-8, discharge.txt",
    })
    void acceptsPlainNamesAndTextTypes(String name, String type, String expected) {
        assertThat(NoteTextExtractor.extract(name, type, utf8(NOTE)).fileName()).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource({
            "note.pdf, application/pdf, unsupported_type",
            "note, text/plain, unsupported_type",
            "note.txt.exe, text/plain, unsupported_type",
            "note.txt, application/pdf, unsupported_type",
            "note.txt, text/html, unsupported_type",
            ".txt, text/plain, invalid_file_name",
            "-rf.txt, text/plain, invalid_file_name",
            "note<script>.txt, text/plain, invalid_file_name",
            "nöte.txt, text/plain, invalid_file_name",
    })
    void refusesOtherNamesAndTypes(String name, String type, String expected) {
        assertThat(code(() -> NoteTextExtractor.extract(name, type, utf8(NOTE)))).isEqualTo(expected);
    }

    @Test
    void refusesOverlongFileNames() {
        String name = "a".repeat(117) + ".txt";
        assertThat(code(() -> NoteTextExtractor.extract(name, "text/plain", utf8(NOTE))))
                .isEqualTo("invalid_file_name");
        assertThat(NoteTextExtractor.extract("a".repeat(116) + ".txt", "text/plain", utf8(NOTE)).fileName())
                .hasSize(120);
    }

    @Test
    void refusesEmptyBlankAndOversizedFiles() {
        assertThat(code(() -> NoteTextExtractor.read("text/plain", new byte[0]))).isEqualTo("empty_file");
        assertThat(code(() -> NoteTextExtractor.read("text/plain", utf8(" \n\t\n")))).isEqualTo("empty_file");
        assertThat(code(() -> NoteTextExtractor.read("text/plain", utf8("\uFEFF")))).isEqualTo("empty_file");

        String header = "SYNTHETIC\n";
        // 2,621 lines of 100 bytes plus 34 bytes: exactly 256 KiB.
        String atLimit = header + ("x".repeat(99) + "\n").repeat(2621) + "x".repeat(34);
        assertThat(NoteTextExtractor.read("text/plain", utf8(atLimit)).byteSize()).isEqualTo(NoteTextExtractor.MAX_BYTES);
        assertThat(code(() -> NoteTextExtractor.read("text/plain", utf8(atLimit + "x")))).isEqualTo("file_too_large");
    }

    @Test
    void refusesInvalidUtf8() {
        byte[] latin1 = "SYNTHETIC José".getBytes(StandardCharsets.ISO_8859_1);
        assertThat(code(() -> NoteTextExtractor.read("text/plain", latin1))).isEqualTo("not_utf8");
        byte[] overlong = {'S', 'Y', 'N', (byte) 0xC0, (byte) 0xAF};
        assertThat(code(() -> NoteTextExtractor.read("text/plain", overlong))).isEqualTo("not_utf8");
        byte[] surrogate = {(byte) 0xED, (byte) 0xA0, (byte) 0x80};
        assertThat(code(() -> NoteTextExtractor.read("text/plain", surrogate))).isEqualTo("not_utf8");
    }

    @ParameterizedTest
    @ValueSource(strings = {"\u0000", "\u0007", "\u001B[31m", "\u007F", "\u0085", "a\uFEFFb"})
    void refusesControlCharacters(String inner) {
        assertThat(code(() -> NoteTextExtractor.read("text/plain", utf8("SYNTHETIC\n" + inner + "\n"))))
                .isEqualTo("binary_content");
    }

    @Test
    void refusesBinaryFilesRenamedToTxt() {
        byte[] pdf = {'%', 'P', 'D', 'F', '-', '1', '.', '7', '\n', (byte) 0xE2, (byte) 0xE3, (byte) 0xCF, (byte) 0xD3};
        assertThat(code(() -> NoteTextExtractor.extract("note.txt", "text/plain", pdf))).isEqualTo("not_utf8");
        byte[] zipHeader = {'P', 'K', 3, 4, 20, 0};
        assertThat(code(() -> NoteTextExtractor.extract("note.txt", "text/plain", zipHeader))).isEqualTo("binary_content");
    }

    @Test
    void limitsLinesAndLineLength() {
        String longLine = "SYNTHETIC\n" + "é".repeat(NoteTextExtractor.MAX_LINE_LENGTH) + "\n";
        assertThat(NoteTextExtractor.read("text/plain", utf8(longLine)).lines()).hasSize(2);
        assertThat(code(() -> NoteTextExtractor.read("text/plain", utf8(longLine.strip() + "é"))))
                .isEqualTo("line_too_long");

        String manyLines = "SYNTHETIC\n" + "x\n".repeat(NoteTextExtractor.MAX_LINES - 1);
        assertThat(NoteTextExtractor.read("text/plain", utf8(manyLines)).lines()).hasSize(NoteTextExtractor.MAX_LINES);
        assertThat(code(() -> NoteTextExtractor.read("text/plain", utf8(manyLines + "x"))))
                .isEqualTo("too_many_lines");
    }

    @Test
    void requiresASyntheticMarkerNearTheTop() {
        assertThat(NoteTextExtractor.read("text/plain", utf8("\n\n# Discharge note (DEMO)\nbody")).lines()).hasSize(4);
        assertThat(NoteTextExtractor.read("text/plain", utf8("a\nb\nc\nd\nSynthetic record\n")).lines()).hasSize(5);
        assertThat(code(() -> NoteTextExtractor.read("text/plain", utf8("a\nb\nc\nd\ne\nSYNTHETIC\n"))))
                .isEqualTo("missing_synthetic_marker");
        assertThat(code(() -> NoteTextExtractor.read("text/plain", utf8("Nonsynthetical words only\n"))))
                .isEqualTo("missing_synthetic_marker");
        assertThatThrownBy(() -> NoteTextExtractor.read("text/plain", utf8("Discharge note\nWalk daily.\n")))
                .isInstanceOf(DocumentRejectedException.class)
                .hasMessageNotContaining("Walk daily");
    }
}
