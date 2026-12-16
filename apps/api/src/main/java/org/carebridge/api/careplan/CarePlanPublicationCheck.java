package org.carebridge.api.careplan;

import java.util.UUID;
import org.carebridge.api.cases.PlanPublicationCheck;
import org.springframework.stereotype.Component;

/** Publications are append-only, so once a plan has one it keeps it: no lock is needed. */
@Component
class CarePlanPublicationCheck implements PlanPublicationCheck {

    private final CarePlanStore store;

    CarePlanPublicationCheck(CarePlanStore store) {
        this.store = store;
    }

    @Override
    public boolean isPublished(UUID caseId) {
        return store.plan(caseId).publishedVersion() != null;
    }
}
