package org.carebridge.api.summary;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import org.carebridge.api.careplan.TaskKind;
import org.springframework.stereotype.Component;

/**
 * The reviewed educational snippets summaries may draw on, loaded once from
 * {@code education/approved-snippets.v1.json}. The file is checked on load (unique id + version,
 * known task kinds, short single-paragraph texts), so a broken library stops the application
 * instead of reaching a model. Changing a text means a new snippet version and a new file version.
 */
@Component
public class EducationLibrary {

    public static final String VERSION = "education-library.v1";

    private static final String RESOURCE = "/education/approved-snippets.v1.json";
    private static final Pattern ID = Pattern.compile("^EDU-[A-Z0-9-]{1,40}$");
    static final int MAX_TEXT = 400;

    record LibraryFile(String version, String notice, List<EducationSnippet> snippets) {
    }

    private final List<EducationSnippet> snippets;

    public EducationLibrary() {
        this(load());
    }

    EducationLibrary(List<EducationSnippet> snippets) {
        check(snippets);
        this.snippets = List.copyOf(snippets);
    }

    private static List<EducationSnippet> load() {
        try (InputStream in = EducationLibrary.class.getResourceAsStream(RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException("Missing education library " + RESOURCE);
            }
            LibraryFile file = new ObjectMapper().readValue(in, LibraryFile.class);
            if (!VERSION.equals(file.version())) {
                throw new IllegalStateException("Education library version is " + file.version() + ", expected " + VERSION);
            }
            return file.snippets();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static void check(List<EducationSnippet> snippets) {
        Set<String> refs = new HashSet<>();
        for (EducationSnippet s : snippets) {
            String at = "snippet " + s.id() + "@" + s.version() + ": ";
            if (s.id() == null || !ID.matcher(s.id()).matches() || s.version() < 1) {
                throw new IllegalStateException(at + "bad id or version");
            }
            if (!refs.add(s.ref())) {
                throw new IllegalStateException(at + "listed twice");
            }
            if (!EducationSnippet.APPROVED.equals(s.status()) && !"retired".equals(s.status())) {
                throw new IllegalStateException(at + "status must be approved or retired");
            }
            if (s.taskKinds().isEmpty() || s.taskKinds().stream().anyMatch(k -> TaskKind.parse(k).isEmpty())) {
                throw new IllegalStateException(at + "unknown task kind");
            }
            if (s.title() == null || s.title().isBlank() || s.text() == null || s.text().isBlank()
                    || s.text().length() > MAX_TEXT
                    || (s.title() + s.text()).codePoints().anyMatch(Character::isISOControl)) {
                throw new IllegalStateException(at + "title and text must be one short paragraph");
            }
            if (s.keywords().stream().anyMatch(k -> !k.equals(k.toLowerCase(java.util.Locale.ROOT)) || k.isBlank())) {
                throw new IllegalStateException(at + "keywords must be lower case");
            }
        }
        long approvedIds = snippets.stream().filter(EducationSnippet::isApproved).map(EducationSnippet::id).distinct().count();
        if (approvedIds != snippets.stream().filter(EducationSnippet::isApproved).count()) {
            throw new IllegalStateException("only one approved version per snippet id");
        }
    }

    public String version() {
        return VERSION;
    }

    /** Every snippet in file order, retired ones included. */
    public List<EducationSnippet> all() {
        return snippets;
    }

    /** Approved snippets only: the only ones retrieval ever returns. */
    public List<EducationSnippet> approved() {
        return snippets.stream().filter(EducationSnippet::isApproved).toList();
    }

    /** A snippet by its {@code id@version} reference, retired or not. */
    public Optional<EducationSnippet> find(String ref) {
        return snippets.stream().filter(s -> s.ref().equals(ref)).findFirst();
    }
}
