package org.carebridge.api.report;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class CsvCellsTest {

    @ParameterizedTest
    @ValueSource(strings = {"=1+1", "+1", "-2", "@SUM(A1)", "\t=1", "\r=1", "＝1+1", "＋1", "－1",
            "＠x", "=cmd|' /C calc'!A0"})
    void formulaLookingCellsStartWithAnApostrophe(String value) {
        String cell = CsvCells.cell(value);
        assertThat(cell).startsWith("\"'");
    }

    @Test
    void plainTextIsQuotedAndQuotesDoubled() {
        assertThat(CsvCells.cell("Book \"follow-up\" visit")).isEqualTo("\"Book \"\"follow-up\"\" visit\"");
        assertThat(CsvCells.cell("a, b")).isEqualTo("\"a, b\"");
        assertThat(CsvCells.cell("")).isEqualTo("\"\"");
        assertThat(CsvCells.cell(null)).isEqualTo("\"\"");
        assertThat(CsvCells.cell("2026-03-02")).isEqualTo("\"2026-03-02\"");
    }

    @Test
    void controlCharactersCannotStartANewRow() {
        assertThat(CsvCells.cell("one\ntwo three\u0000")).isEqualTo("\"one two three \"");
        assertThat(CsvCells.cell("\r=1")).isEqualTo("\"' =1\"");
    }

    @Test
    void lineEndsWithCrLf() {
        assertThat(CsvCells.line(List.of("a", "=b"))).isEqualTo("\"a\",\"'=b\"\r\n");
    }

    @Test
    void cursorRoundTripsAndRefusesAnythingElse() {
        TaskReportCursor cursor = new TaskReportCursor(LocalDate.parse("2026-03-01"),
                UUID.fromString("00000000-0000-0000-0000-00000000000a"));
        assertThat(TaskReportCursor.decode(cursor.encode())).contains(cursor);
        assertThat(TaskReportCursor.decode(cursor.encode() + "=")).isEmpty();
        assertThat(TaskReportCursor.decode("")).isEmpty();
        assertThat(TaskReportCursor.decode("!!!")).isEmpty();
        assertThat(TaskReportCursor.decode("dDF-")).isEmpty();
    }

    @Test
    void cursorOrderMatchesPostgresUuidOrder() {
        // Java's UUID.compareTo is signed; PostgreSQL compares bytes unsigned. The report uses the latter.
        TaskReportCursor cursor = new TaskReportCursor(LocalDate.parse("2026-03-01"),
                UUID.fromString("7fffffff-0000-0000-0000-000000000000"));
        TaskReportRow later = new TaskReportRow(UUID.fromString("80000000-0000-0000-0000-000000000000"),
                UUID.randomUUID(), "DEMO-CASE-001", "U1", null, null, "t", null, null,
                LocalDate.parse("2026-03-01"), null);
        assertThat(cursor.isBefore(later)).isTrue();
    }
}
