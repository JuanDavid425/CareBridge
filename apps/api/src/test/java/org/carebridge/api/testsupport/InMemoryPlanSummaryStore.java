package org.carebridge.api.testsupport;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.carebridge.api.identity.Account;
import org.carebridge.api.summary.PlanSummary;
import org.carebridge.api.summary.PlanSummaryStore;
import org.carebridge.api.summary.SummaryNotFoundException;

/** {@link PlanSummaryStore} for web-layer tests with the same rules as {@code JdbcPlanSummaryStore}. */
public class InMemoryPlanSummaryStore implements PlanSummaryStore {

    private final InMemoryCarePlanStore plans;
    private final InMemoryIdentityStore identities;
    private final Clock clock;
    private final Map<UUID, PlanSummary> summaries = new LinkedHashMap<>();

    public InMemoryPlanSummaryStore(InMemoryCarePlanStore plans, InMemoryIdentityStore identities, Clock clock) {
        this.plans = plans;
        this.identities = identities;
        this.clock = clock;
    }

    public synchronized void reset() {
        summaries.clear();
    }

    @Override
    public synchronized Optional<PlanSummary> reusable(UUID caseId, int publicationVersion, String promptVersion,
            String libraryVersion, String provider) {
        return summaries.values().stream()
                .filter(s -> s.caseId().equals(caseId) && s.publicationVersion() == publicationVersion
                        && s.promptVersion().equals(promptVersion) && s.libraryVersion().equals(libraryVersion)
                        && s.provider().equals(provider)
                        && (s.isDraft() || PlanSummary.ACCEPTED.equals(s.status())))
                .max(Comparator.comparingInt(PlanSummary::version));
    }

    @Override
    public synchronized Result create(NewSummary s) {
        if (!current(s.caseId(), s.publicationVersion())) {
            return new Result(Outcome.STALE, null);
        }
        Optional<PlanSummary> existing = reusable(s.caseId(), s.publicationVersion(), s.promptVersion(),
                s.libraryVersion(), s.provider());
        if (existing.isPresent()) {
            return new Result(Outcome.REUSED, existing.get());
        }
        int version = summaries.values().stream().filter(x -> x.caseId().equals(s.caseId()))
                .mapToInt(PlanSummary::version).max().orElse(0) + 1;
        PlanSummary created = new PlanSummary(UUID.randomUUID(), s.caseId(), s.planId(), s.publicationVersion(),
                s.publicationSha256(), version, s.promptVersion(), s.promptSha256(), s.libraryVersion(), s.provider(),
                s.model(), s.statements(), s.contentSha256(), s.resources(), PlanSummary.DRAFT, s.requestedBy(),
                name(s.requestedBy()), now(), null, null, null, null, null, null);
        summaries.put(created.id(), created);
        return new Result(Outcome.CREATED, created);
    }

    @Override
    public synchronized List<PlanSummary> list(UUID caseId) {
        return summaries.values().stream().filter(s -> s.caseId().equals(caseId))
                .sorted(Comparator.comparingInt(PlanSummary::version).reversed())
                .toList();
    }

    @Override
    public synchronized Optional<PlanSummary> find(UUID caseId, UUID summaryId) {
        return Optional.ofNullable(summaries.get(summaryId)).filter(s -> s.caseId().equals(caseId));
    }

    @Override
    public synchronized Result accept(UUID caseId, UUID summaryId, UUID reviewerId) {
        PlanSummary s = find(caseId, summaryId).orElseThrow(SummaryNotFoundException::new);
        if (!s.isDraft()) {
            return new Result(Outcome.ALREADY_DECIDED, s);
        }
        if (!current(caseId, s.publicationVersion())) {
            return new Result(Outcome.STALE, s);
        }
        for (PlanSummary other : new ArrayList<>(summaries.values())) {
            if (other.caseId().equals(caseId) && PlanSummary.ACCEPTED.equals(other.status())) {
                summaries.put(other.id(), with(other, PlanSummary.SUPERSEDED, other.reviewerId(), other.decidedAt(),
                        null, summaryId, now()));
            }
        }
        PlanSummary accepted = with(s, PlanSummary.ACCEPTED, reviewerId, now(), null, null, null);
        summaries.put(s.id(), accepted);
        return new Result(Outcome.DECIDED, accepted);
    }

    @Override
    public synchronized Result reject(UUID caseId, UUID summaryId, String reason, UUID reviewerId) {
        PlanSummary s = find(caseId, summaryId).orElseThrow(SummaryNotFoundException::new);
        if (!s.isDraft()) {
            return new Result(Outcome.ALREADY_DECIDED, s);
        }
        PlanSummary rejected = with(s, PlanSummary.REJECTED, reviewerId, now(), reason, null, null);
        summaries.put(s.id(), rejected);
        return new Result(Outcome.DECIDED, rejected);
    }

    private boolean current(UUID caseId, int publicationVersion) {
        Integer published = plans.plan(caseId).publishedVersion();
        return published != null && published == publicationVersion;
    }

    private PlanSummary with(PlanSummary s, String status, UUID reviewerId, Instant decidedAt, String reason,
            UUID supersededBy, Instant supersededAt) {
        return new PlanSummary(s.id(), s.caseId(), s.planId(), s.publicationVersion(), s.publicationSha256(),
                s.version(), s.promptVersion(), s.promptSha256(), s.libraryVersion(), s.provider(), s.model(),
                s.statements(), s.contentSha256(), s.resources(), status, s.requestedBy(), s.requestedByName(),
                s.createdAt(), reviewerId, name(reviewerId), decidedAt, reason, supersededBy, supersededAt);
    }

    private String name(UUID accountId) {
        return accountId == null ? null : identities.findById(accountId).map(Account::displayName).orElse(null);
    }

    private Instant now() {
        return clock.instant();
    }
}
