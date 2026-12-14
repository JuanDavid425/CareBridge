package org.carebridge.api.summary;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.carebridge.api.assignment.CaseAccessDenial;
import org.carebridge.api.assignment.CaseAccessDeniedException;
import org.carebridge.api.assignment.CaseAuthorizationService;
import org.carebridge.api.careplan.CarePlan;
import org.carebridge.api.careplan.CarePlanService;
import org.carebridge.api.careplan.CarePlanStore;
import org.carebridge.api.careplan.PlanPublication;
import org.carebridge.api.cases.CaseConflictException;
import org.carebridge.api.cases.CaseNotFoundException;
import org.carebridge.api.cases.CaseStore;
import org.carebridge.api.cases.CaseValidationException;
import org.carebridge.api.cases.DischargeCase;
import org.carebridge.api.identity.Role;
import org.carebridge.api.security.CareBridgeUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Plain-language summaries of a <em>published</em> care plan.
 *
 * <pre>
 * generate (coordinator, summary.request) ─▶ draft ─ accept (reviewer, summary.review) ─▶ accepted
 *                                               ├─ reject + reason ───────────────────▶ rejected
 *                                               └─ another summary accepted ──────────▶ superseded
 * </pre>
 *
 * <p>The model sees the latest publication snapshot of a case the caller may work on, plus the
 * reviewed snippets {@link SnippetRetriever} picked for those tasks, and nothing else. Its answer is
 * stored only when {@link SummaryValidator} accepts every statement. A summary belongs to its
 * publication: once the plan is published again it is stale and can no longer be accepted.
 * Logs carry ids, versions and codes only, never plan, snippet or summary text.
 */
@Service
public class PlanSummaryService {

    public static final String REQUEST = "summary.request";
    public static final String REVIEW = "summary.review";

    public static final String ACCEPT = "accept";
    public static final String REJECT = "reject";

    public static final String PLAN_NOT_PUBLISHED = "plan_not_published";
    public static final String PLAN_TOO_LARGE = "plan_too_large";
    public static final String SUMMARY_STALE = "summary_stale";
    public static final String SUMMARY_DECIDED = "summary_decided";
    public static final String SUMMARY_MISMATCH = "summary_mismatch";

    /** Each task needs a statement of its own, so a summary covers at most this many tasks. */
    static final int MAX_TASKS = 24;
    static final int MAX_REASON = 500;

    private static final Logger log = LoggerFactory.getLogger(PlanSummaryService.class);

    private final CaseStore cases;
    private final CarePlanStore plans;
    private final PlanSummaryStore store;
    private final SnippetRetriever retriever;
    private final EducationLibrary library;
    private final SummaryProvider provider;
    private final CaseAuthorizationService authorization;

    public PlanSummaryService(CaseStore cases, CarePlanStore plans, PlanSummaryStore store, SnippetRetriever retriever,
            EducationLibrary library, SummaryProvider provider, CaseAuthorizationService authorization) {
        this.cases = cases;
        this.plans = plans;
        this.store = store;
        this.retriever = retriever;
        this.library = library;
        this.provider = provider;
        this.authorization = authorization;
    }

    /** A summary with whether it still describes the plan's latest publication. */
    public record Current(PlanSummary summary, boolean stale) {
    }

    /** {@code created} is false when an equal draft or accepted summary was returned instead. */
    public record Generated(Current summary, boolean created) {
    }

    public Generated generate(CareBridgeUser user, UUID caseId) {
        DischargeCase found = caseFor(user, caseId, REQUEST);
        if (found.status().isClosed()) {
            throw new CaseConflictException(CaseConflictException.CASE_CLOSED,
                    "Summaries of a closed case cannot be written.");
        }
        CarePlan plan = plans.plan(found.id());
        if (plan.publishedVersion() == null) {
            throw new CaseConflictException(PLAN_NOT_PUBLISHED,
                    "Only a published plan can be summarized. Ask the reviewer to publish it first.");
        }
        PlanPublication publication = plans.publication(found.id(), plan.publishedVersion()).orElseThrow();
        if (publication.tasks().size() > MAX_TASKS) {
            throw new CaseConflictException(PLAN_TOO_LARGE,
                    "Plans with more than " + MAX_TASKS + " published tasks cannot be summarized yet.");
        }
        SummaryPrompt prompt = SummaryPrompt.current();
        var reusable = store.reusable(found.id(), publication.version(), prompt.version(), library.version(),
                provider.name());
        if (reusable.isPresent()) {
            return new Generated(new Current(reusable.get(), false), false);
        }
        List<SnippetRetriever.Retrieved> retrieved = retriever.retrieve(publication.tasks());
        SummaryOutput output;
        try {
            output = provider.summarize(new SummaryProvider.Request(prompt.version(),
                    prompt.render(publication.tasks(), retrieved), publication.tasks(), retrieved));
        } catch (SummaryProviderException e) {
            log.warn("Summary model unavailable: case={} publication={} provider={} code={}", found.id(),
                    publication.version(), provider.name(), e.code());
            throw e;
        } catch (RuntimeException e) {
            log.error("Summary model failed: case={} publication={} provider={} error={}", found.id(),
                    publication.version(), provider.name(), e.getClass().getSimpleName());
            throw new SummaryProviderException(SummaryProviderException.MODEL_UNAVAILABLE, "summary model failed");
        }
        SummaryValidator.Result result = SummaryValidator.validate(output, publication.tasks(), retrieved);
        if (!result.valid()) {
            log.info("Summary refused: case={} publication={} provider={} refusals={}", found.id(),
                    publication.version(), provider.name(), result.refusals());
            throw new SummaryOutputInvalidException(result.refusals());
        }
        List<ResourceRef> resources = new ArrayList<>();
        for (SnippetRetriever.Retrieved r : retrieved) {
            resources.add(new ResourceRef(resources.size() + 1, r.snippet().id(), r.snippet().version(),
                    r.snippet().sha256()));
        }
        PlanSummaryStore.Result stored = store.create(new PlanSummaryStore.NewSummary(found.id(), found.careUnitId(),
                plan.id(), publication.version(), publication.snapshotSha256(), prompt.version(), prompt.sha256(),
                library.version(), provider.name(), provider.model(), result.statements(),
                SummaryValidator.contentSha256(result.statements()), resources, user.id()));
        return switch (stored.outcome()) {
            case CREATED -> {
                log.info("Summary drafted: case={} summary={} publication={} statements={} resources={}",
                        found.id(), stored.summary().id(), publication.version(), result.statements().size(),
                        resources.size());
                yield new Generated(new Current(stored.summary(), false), true);
            }
            case REUSED -> new Generated(new Current(stored.summary(), false), false);
            case STALE -> throw new CaseConflictException(SUMMARY_STALE,
                    "The plan was published again while the summary was written. Try again.");
            default -> throw new IllegalStateException("unexpected outcome " + stored.outcome());
        };
    }

    public List<Current> list(CareBridgeUser user, UUID caseId) {
        DischargeCase found = caseFor(user, caseId, CarePlanService.READ);
        Integer latest = plans.plan(found.id()).publishedVersion();
        return store.list(found.id()).stream().map(s -> current(s, latest)).toList();
    }

    public Current get(CareBridgeUser user, UUID caseId, UUID summaryId) {
        DischargeCase found = caseFor(user, caseId, CarePlanService.READ);
        PlanSummary summary = store.find(found.id(), summaryId).orElseThrow(SummaryNotFoundException::new);
        return current(summary, plans.plan(found.id()).publishedVersion());
    }

    public record DecisionCommand(String decision, String contentSha256, String reason) {
    }

    /**
     * A reviewer accepts or rejects a draft. The reviewer sends the {@code contentSha256} of the
     * summary they read. 409 {@code summary_decided}, {@code summary_stale} (the plan was
     * published again), {@code summary_mismatch}, {@code case_closed}.
     */
    public Current decide(CareBridgeUser user, UUID caseId, UUID summaryId, DecisionCommand command) {
        DischargeCase found = caseFor(user, caseId, REVIEW);
        if (user.role() != Role.REVIEWER) {
            throw new CaseAccessDeniedException(CaseAccessDenial.NO_PERMISSION, REVIEW, found.id());
        }
        PlanSummary summary = store.find(found.id(), summaryId).orElseThrow(SummaryNotFoundException::new);
        String decision = command.decision() == null ? "" : command.decision().strip().toLowerCase(Locale.ROOT);
        if (!decision.equals(ACCEPT) && !decision.equals(REJECT)) {
            throw new CaseValidationException(Map.of("decision", "Choose accept or reject."));
        }
        String sha = command.contentSha256();
        if (sha == null || !sha.matches("[0-9a-f]{64}")) {
            throw new CaseValidationException(Map.of("contentSha256", "Send the content hash of the summary you read."));
        }
        String reason = decision.equals(REJECT) ? checkReason(command.reason()) : null;
        if (!summary.isDraft()) {
            throw decided(summary);
        }
        if (!sha.equals(summary.contentSha256())) {
            throw new CaseConflictException(SUMMARY_MISMATCH,
                    "You read a different summary than this one. Reload it.");
        }
        if (found.status().isClosed()) {
            throw new CaseConflictException(CaseConflictException.CASE_CLOSED,
                    "Summaries of a closed case cannot be decided.");
        }
        Integer latest = plans.plan(found.id()).publishedVersion();
        if (decision.equals(ACCEPT) && (latest == null || latest != summary.publicationVersion())) {
            throw stale(summary, latest);
        }
        PlanSummaryStore.Result result = decision.equals(ACCEPT)
                ? store.accept(found.id(), summary.id(), user.id())
                : store.reject(found.id(), summary.id(), reason, user.id());
        return switch (result.outcome()) {
            case DECIDED -> {
                log.info("Summary decided: case={} summary={} status={}", found.id(), summary.id(),
                        result.summary().status());
                yield new Current(result.summary(), false);
            }
            case ALREADY_DECIDED -> throw decided(result.summary());
            case STALE -> throw stale(summary, plans.plan(found.id()).publishedVersion());
            default -> throw new IllegalStateException("unexpected outcome " + result.outcome());
        };
    }

    private static Current current(PlanSummary summary, Integer latestPublication) {
        return new Current(summary, latestPublication == null || latestPublication != summary.publicationVersion());
    }

    private static CaseConflictException decided(PlanSummary summary) {
        return new CaseConflictException(SUMMARY_DECIDED, "This summary is already " + summary.status() + ".");
    }

    private static CaseConflictException stale(PlanSummary summary, Integer latest) {
        log.info("Stale summary refused: summary={} publication={} latest={}", summary.id(),
                summary.publicationVersion(), latest);
        return new CaseConflictException(SUMMARY_STALE,
                "The plan was published again after this summary was written. Write a new summary.");
    }

    private static String checkReason(String raw) {
        String reason = raw == null ? "" : raw.strip().replaceAll("\\s+", " ");
        if (reason.isEmpty()) {
            throw new CaseValidationException(Map.of("reason", "Say why the summary is rejected."));
        }
        if (reason.length() > MAX_REASON || reason.codePoints().anyMatch(Character::isISOControl)) {
            throw new CaseValidationException(Map.of("reason", "Use at most " + MAX_REASON + " characters on one line."));
        }
        return reason;
    }

    private DischargeCase caseFor(CareBridgeUser user, UUID caseId, String permission) {
        DischargeCase found = cases.findById(caseId).orElseThrow(CaseNotFoundException::new);
        authorization.require(user, found.ref(), permission);
        return found;
    }

    /** Hints for the UI; the server checks again on submit. */
    public boolean canRequest(CareBridgeUser user, DischargeCase found) {
        return !found.status().isClosed() && authorization.check(user.id(), found.ref(), REQUEST).isEmpty();
    }

    public boolean canReview(CareBridgeUser user, DischargeCase found) {
        return user.role() == Role.REVIEWER && !found.status().isClosed()
                && authorization.check(user.id(), found.ref(), REVIEW).isEmpty();
    }

    public DischargeCase caseForRead(CareBridgeUser user, UUID caseId) {
        return caseFor(user, caseId, CarePlanService.READ);
    }
}
