package org.carebridge.api.cases;

import java.util.UUID;

/**
 * Whether a case's care plan has a reviewer-approved publication. A case only becomes active once
 * patients have an approved plan to read (ADR 0002); the care-plan module answers the question so
 * the case registry does not depend on it.
 */
public interface PlanPublicationCheck {

    boolean isPublished(UUID caseId);
}
