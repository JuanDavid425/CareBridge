package org.carebridge.api.summary;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.util.List;
import org.carebridge.api.careplan.PublishedTask;
import org.junit.jupiter.api.Test;

class SnippetRetrieverTest {

    private static final LocalDate DAY = LocalDate.of(2026, 3, 9);
    private final EducationLibrary library = new EducationLibrary();
    private final SnippetRetriever retriever = new SnippetRetriever(library);

    private static PublishedTask task(String kind, String title, String instructions, int day) {
        return SummaryValidatorTest.task(kind, title, instructions, DAY.plusDays(day));
    }

    @Test
    void theLibraryLoadsAndOnlyApprovedSnippetsAreCandidates() {
        assertThat(library.version()).isEqualTo(EducationLibrary.VERSION);
        assertThat(library.all()).extracting(EducationSnippet::ref).contains("EDU-MED-LIST-OLD@1");
        assertThat(library.approved()).extracting(EducationSnippet::ref).doesNotContain("EDU-MED-LIST-OLD@1");
        assertThat(library.find("EDU-MED-LIST@2")).isPresent();
    }

    @Test
    void keywordMatchesWinOverTheGeneralSnippetOfTheKind() {
        List<SnippetRetriever.Retrieved> got = retriever.retrieve(List.of(
                task("home_care", "Nurse changes the wound dressing", "District nurse visit.", 1),
                task("home_care", "Support at home", "", 2)));
        assertThat(got).extracting(r -> r.snippet().ref()).containsExactly("EDU-WOUND-CARE@1", "EDU-HOME-VISIT@1");
        assertThat(got.get(0).reason()).startsWith("keywords:");
        assertThat(retriever.retrieve(List.of(task("equipment", "Something arrives", "", 1))))
                .extracting(r -> r.snippet().ref(), SnippetRetriever.Retrieved::reason)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("EDU-EQUIPMENT-DELIVERY@1", "kind_general"));
    }

    @Test
    void snippetsNeverCrossTaskKinds() {
        // "wound" is a home-care keyword; on a medication task it must not pull in wound care.
        assertThat(retriever.retrieve(List.of(task("medication_review", "Wound cream prescription", "", 1))))
                .extracting(r -> r.snippet().ref()).containsExactly("EDU-MED-LIST@2");
        assertThat(retriever.retrieve(List.of(task("other", "Wound medicine follow-up visit", "", 1)))).isEmpty();
    }

    @Test
    void sharedSnippetsAreListedOnceAndTheTotalIsCapped() {
        List<SnippetRetriever.Retrieved> got = retriever.retrieve(List.of(
                task("medication_review", "Review medicines", "", 1),
                task("medication_review", "Medicine list check", "", 2),
                task("follow_up_appointment", "Clinic visit", "", 3),
                task("education", "Explain inhaler", "", 4),
                task("equipment", "Walking frame", "", 5),
                task("home_care", "Wound dressing", "", 6)));
        assertThat(got).hasSize(SnippetRetriever.MAX_SNIPPETS);
        assertThat(got.get(0).snippet().ref()).isEqualTo("EDU-MED-LIST@2");
        assertThat(got.get(0).taskIds()).hasSize(2);
    }

    @Test
    void wordsSplitHyphenatedTerms() {
        assertThat(SnippetRetriever.words("Book a Follow-up, visit!")).contains("follow-up", "follow", "up", "visit");
    }

    @Test
    void aBrokenLibraryIsRefusedOnLoad() {
        EducationSnippet good = library.find("EDU-MED-LIST@2").orElseThrow();
        assertThatThrownBy(() -> new EducationLibrary(List.of(good, good))).hasMessageContaining("listed twice");
        EducationSnippet badKind = new EducationSnippet("EDU-X", 1, "approved", "T", List.of("surgery"), List.of(),
                false, "Text.", "r", "2026-01-01");
        assertThatThrownBy(() -> new EducationLibrary(List.of(badKind))).hasMessageContaining("unknown task kind");
        EducationSnippet secondApproved = new EducationSnippet("EDU-MED-LIST", 3, "approved", "T",
                List.of("medication_review"), List.of(), false, "Text.", "r", "2026-01-01");
        assertThatThrownBy(() -> new EducationLibrary(List.of(good, secondApproved)))
                .hasMessageContaining("one approved version");
        EducationSnippet longText = new EducationSnippet("EDU-Y", 1, "approved", "T", List.of("education"),
                List.of(), false, "x".repeat(EducationLibrary.MAX_TEXT + 1), "r", "2026-01-01");
        assertThatThrownBy(() -> new EducationLibrary(List.of(longText))).hasMessageContaining("short paragraph");
    }
}
