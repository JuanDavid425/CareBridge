package org.carebridge.api.summary;

/**
 * A reviewed snippet as it was given to the model for one summary.
 *
 * @param position   1-based order in the prompt
 * @param bodySha256 {@link EducationSnippet#sha256()} at generation time
 */
public record ResourceRef(int position, String resourceId, int resourceVersion, String bodySha256) {

    public String ref() {
        return resourceId + "@" + resourceVersion;
    }
}
