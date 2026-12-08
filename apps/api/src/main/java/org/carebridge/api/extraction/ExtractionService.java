package org.carebridge.api.extraction;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import org.carebridge.api.assignment.CaseAuthorizationService;
import org.carebridge.api.cases.CaseConflictException;
import org.carebridge.api.cases.CaseNotFoundException;
import org.carebridge.api.cases.CaseService;
import org.carebridge.api.cases.CaseStore;
import org.carebridge.api.cases.CaseValidationException;
import org.carebridge.api.cases.DischargeCase;
import org.carebridge.api.documents.DocumentService;
import org.carebridge.api.documents.ExtractedNote;
import org.carebridge.api.security.CareBridgeUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

/**
 * Runs a model over one version of a case's note and stores what it proposes as pending
 * proposals. Coordinators start runs ({@code proposal.request}); the care team reads jobs and
 * proposals ({@code case.read}). Nothing here writes plan tasks or publishes anything: proposals
 * wait for a reviewer.
 *
 * <p>The note is read through {@link DocumentService#preview}, so its stored bytes are re-hashed
 * before the model sees them, and the job records the text hash every span refers to. Logs carry
 * ids, counts and codes only, never note text or model output.
 */
@Service
public class ExtractionService {

    public static final String REQUEST = "proposal.request";
    public static final String READ = CaseService.READ;
    public static final String EXECUTOR = "extractionExecutor";

    public static final String QUEUE_FULL = "queue_full";
    public static final String INTERNAL_ERROR = "internal_error";


    private static final Logger log = LoggerFactory.getLogger(ExtractionService.class);

    private final CaseStore cases;
    private final DocumentService documents;
    private final ExtractionStore store;
    private final ExtractionProvider provider;
    private final CaseAuthorizationService authorization;
    private final Executor executor;
    private final ExtractionPrompt prompt = ExtractionPrompt.current();

    public ExtractionService(CaseStore cases, DocumentService documents, ExtractionStore store,
            ExtractionProvider provider, CaseAuthorizationService authorization,
            @Qualifier(EXECUTOR) Executor executor) {
        this.cases = cases;
        this.documents = documents;
        this.store = store;
        this.provider = provider;
        this.authorization = authorization;
        this.executor = executor;
    }

    /**
     * Starts a run over {@code version} of the document (its current version when null), or returns
     * the run that already covers that version with this prompt and provider.
     */
    public ExtractionStore.Started start(CareBridgeUser user, UUID caseId, UUID documentId, Integer version) {
        DischargeCase found = caseFor(user, caseId, REQUEST);
        if (documentId == null) {
            throw new CaseValidationException(Map.of("documentId", "Choose the note to read."));
        }
        if (version != null && version < 1) {
            throw new CaseValidationException(Map.of("version", "Use a version number from the document."));
        }
        if (found.status().isClosed()) {
            throw new CaseConflictException(CaseConflictException.CASE_CLOSED,
                    "Tasks cannot be proposed for a closed case.");
        }
        int chosen = version != null ? version
                : documents.get(user, caseId, documentId).document().currentVersion();
        // Throws for unknown documents/versions and for stored bytes that fail their hashes.
        DocumentService.Preview preview = documents.preview(user, caseId, documentId, chosen);
        ExtractedNote note = preview.note();
        ExtractionStore.Started started = store.createJob(new ExtractionStore.NewJob(found.id(), found.careUnitId(),
                documentId, chosen, note.textSha256(), prompt.version(), prompt.sha256(), provider.name(),
                provider.model(), user.id()));
        if (!started.created()) {
            return started;
        }
        UUID jobId = started.job().id();
        log.info("Extraction queued: case={} document={} version={} job={} prompt={} provider={}", found.id(),
                documentId, chosen, jobId, prompt.version(), provider.name());
        Map<String, String> context = MDC.getCopyOfContextMap();
        try {
            executor.execute(() -> {
                // The request id of the start request, so the job's log lines can be traced to it.
                Map<String, String> previous = MDC.getCopyOfContextMap();
                if (context != null) {
                    MDC.setContextMap(context);
                }
                try {
                    run(jobId, note);
                } finally {
                    if (previous == null) {
                        MDC.clear();
                    } else {
                        MDC.setContextMap(previous);
                    }
                }
            });
        } catch (RejectedExecutionException e) {
            log.warn("Extraction queue full: job={}", jobId);
            return new ExtractionStore.Started(store.fail(jobId, QUEUE_FULL), true);
        }
        return new ExtractionStore.Started(store.job(found.id(), jobId).orElseThrow(), true);
    }

    /** Runs one queued job to its end; every outcome is recorded on the job. */
    void run(UUID jobId, ExtractedNote note) {
        if (!store.markRunning(jobId)) {
            return;
        }
        try {
            ExtractionOutput output = provider.extract(new ExtractionProvider.Request(prompt.version(),
                    prompt.render(note.text()), note, ExtractableTaskKinds.codes()));
            SourceSpanValidator.Result result = SourceSpanValidator.validate(output, note);
            store.complete(jobId, result.accepted(), result.rejected());
            log.info("Extraction finished: job={} proposals={} rejected={}", jobId, result.accepted().size(),
                    result.rejected().size());
        } catch (ExtractionProviderException e) {
            log.warn("Extraction failed: job={} code={}", jobId, e.code());
            store.fail(jobId, e.code());
        } catch (RuntimeException e) {
            // The exception type only: messages from parsers can quote the input.
            log.error("Extraction failed: job={} code={} exception={}", jobId, INTERNAL_ERROR, e.getClass().getName());
            store.fail(jobId, INTERNAL_ERROR);
        }
    }

    public List<ExtractionJob> jobs(CareBridgeUser user, UUID caseId) {
        return store.jobs(caseFor(user, caseId, READ).id());
    }

    public ExtractionJob job(CareBridgeUser user, UUID caseId, UUID jobId) {
        DischargeCase found = caseFor(user, caseId, READ);
        return store.job(found.id(), jobId).orElseThrow(ExtractionJobNotFoundException::new);
    }

    public List<TaskProposal> proposals(CareBridgeUser user, UUID caseId, String status, UUID documentId) {
        DischargeCase found = caseFor(user, caseId, READ);
        return store.proposals(found.id(), status, documentId);
    }

    public TaskProposal proposal(CareBridgeUser user, UUID caseId, UUID proposalId) {
        DischargeCase found = caseFor(user, caseId, READ);
        return store.proposal(found.id(), proposalId).orElseThrow(ProposalNotFoundException::new);
    }

    /** Whether {@code user} could start a run on this case now. */
    public boolean canRequest(CareBridgeUser user, DischargeCase found) {
        return !found.status().isClosed() && authorization.check(user.id(), found.ref(), REQUEST).isEmpty();
    }

    public DischargeCase caseFor(CareBridgeUser user, UUID caseId, String permission) {
        DischargeCase found = cases.findById(caseId).orElseThrow(CaseNotFoundException::new);
        authorization.require(user, found.ref(), permission);
        return found;
    }
}
