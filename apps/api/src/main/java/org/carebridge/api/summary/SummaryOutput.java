package org.carebridge.api.summary;

import java.util.List;

/**
 * What a model returns for a plan summary, before validation. Everything here is untrusted:
 * {@link SummaryValidator} checks every field and citation before anything is stored.
 */
public record SummaryOutput(List<Statement> statements) {

    /**
     * @param taskIds     published task ids the statement is based on
     * @param resourceIds snippet references ({@code EDU-…@n}) the statement uses
     */
    public record Statement(String text, List<String> taskIds, List<String> resourceIds) {
    }
}
