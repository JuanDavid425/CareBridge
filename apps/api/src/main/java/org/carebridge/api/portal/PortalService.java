package org.carebridge.api.portal;

import java.time.Clock;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.carebridge.api.assignment.CaseAccessDenial;
import org.carebridge.api.assignment.CaseAccessDeniedException;
import org.carebridge.api.assignment.CaseAuthorizationService;
import org.carebridge.api.assignment.CaseScope;
import org.carebridge.api.careplan.CarePlanStore;
import org.carebridge.api.careplan.PlanPublication;
import org.carebridge.api.careplan.PublishedTask;
import org.carebridge.api.cases.CaseQuery;
import org.carebridge.api.cases.CaseStore;
import org.carebridge.api.cases.DischargeCase;
import org.carebridge.api.security.CareBridgeUser;
import org.springframework.stereotype.Service;

/**
 * What a patient or caregiver demo account may see: its linked cases and, for each, the tasks of
 * the latest <em>published</em> care plan exactly as a reviewer approved them.
 *
 * <p>Only {@code plan.read_published} with {@code own_case} scope opens the portal, so staff and
 * administrators get the shared 403. The case list comes from the same scoped query as the staff
 * case list ({@link CaseScope.Kind#OWN_CASE}: linked cases only). Tasks are read from the
 * publication snapshot, never from the live plan, so draft tasks, later unpublished edits,
 * cancelled tasks and AI proposals cannot reach the portal.
 */
@Service
public class PortalService {

    public static final String PLAN_READ = "plan.read_published";

    /** Portal accounts are linked to a handful of cases; this bounds the response. */
    static final int MAX_CASES = CaseQuery.MAX_SIZE;

    private final CaseStore cases;
    private final CarePlanStore plans;
    private final CaseAuthorizationService authorization;
    private final Clock clock;

    public PortalService(CaseStore cases, CarePlanStore plans, CaseAuthorizationService authorization, Clock clock) {
        this.cases = cases;
        this.plans = plans;
        this.authorization = authorization;
        this.clock = clock;
    }

    /** A linked case with its latest publication, or none while the plan was never published. */
    public record PortalCase(DischargeCase dischargeCase, Optional<PlanPublication> publication) {

        /** Published tasks by due date, then title, then id. */
        public List<PublishedTask> tasks() {
            return publication.map(p -> p.tasks().stream()
                            .sorted(Comparator.comparing(PublishedTask::dueDate)
                                    .thenComparing(PublishedTask::title)
                                    .thenComparing(PublishedTask::taskId))
                            .toList())
                    .orElse(List.of());
        }
    }

    public List<PortalCase> myCases(CareBridgeUser user) {
        CaseScope scope = authorization.scopeFor(user.id(), PLAN_READ);
        if (scope.kind() != CaseScope.Kind.OWN_CASE) {
            throw new CaseAccessDeniedException(CaseAccessDenial.NO_PERMISSION, PLAN_READ, user.id());
        }
        LocalDate today = LocalDate.now(clock);
        return cases.search(scope, new CaseQuery(null, Set.of(), null, 0, MAX_CASES), today).items().stream()
                // The scoped query already did this; checking again keeps the rule in one visible place.
                .filter(found -> authorization.check(user.id(), found.ref(), PLAN_READ).isEmpty())
                .map(found -> new PortalCase(found, plans.publications(found.id()).stream().findFirst()))
                .toList();
    }
}
