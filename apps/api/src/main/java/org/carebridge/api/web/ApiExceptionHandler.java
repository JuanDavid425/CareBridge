package org.carebridge.api.web;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import java.util.TreeMap;
import org.carebridge.api.assignment.CaseAccessDeniedException;
import org.carebridge.api.careplan.PlanNotPublishableException;
import org.carebridge.api.careplan.PublicationNotFoundException;
import org.carebridge.api.careplan.StalePlanRevisionException;
import org.carebridge.api.careplan.StaleTaskVersionException;
import org.carebridge.api.careplan.TaskNotFoundException;
import org.carebridge.api.cases.CaseConflictException;
import org.carebridge.api.cases.CaseETags;
import org.carebridge.api.cases.CaseNotFoundException;
import org.carebridge.api.cases.CaseValidationException;
import org.carebridge.api.cases.PreconditionRequiredException;
import org.carebridge.api.cases.StaleCaseVersionException;
import org.carebridge.api.documents.DocumentIntegrityException;
import org.carebridge.api.documents.DocumentNotFoundException;
import org.carebridge.api.documents.DocumentRejectedException;
import org.carebridge.api.documents.StaleDocumentVersionException;
import org.carebridge.api.extraction.ExtractionJobNotFoundException;
import org.carebridge.api.extraction.ProposalNotFoundException;
import org.carebridge.api.summary.SummaryNotFoundException;
import org.carebridge.api.summary.SummaryOutputInvalidException;
import org.carebridge.api.summary.SummaryProviderException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/** Maps request errors to the {@link ApiError} envelope. */
@RestControllerAdvice
public class ApiExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    /**
     * Same body as the filter-chain 403. The reason (outside unit, not assigned, ...) is logged
     * with the request id for support and never returned to the client.
     */
    @ExceptionHandler(CaseAccessDeniedException.class)
    ResponseEntity<ApiError> caseAccessDenied(CaseAccessDeniedException ex, HttpServletRequest request) {
        log.info("Case access denied: reason={} permission={} target={}", ex.reason(), ex.permission(),
                ex.target());
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(ApiError.forbidden(RequestIdFilter.of(request)));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<ApiError> invalid(MethodArgumentNotValidException ex, HttpServletRequest request) {
        Map<String, String> fields = new TreeMap<>();
        ex.getBindingResult().getFieldErrors()
                .forEach(error -> fields.putIfAbsent(error.getField(), error.getDefaultMessage()));
        return ResponseEntity.status(HttpStatus.UNPROCESSABLE_ENTITY)
                .body(ApiError.validation(fields, RequestIdFilter.of(request)));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ApiError> unreadable(HttpServletRequest request) {
        return ResponseEntity.badRequest()
                .body(ApiError.of("malformed_request", "The request body could not be read.",
                        RequestIdFilter.of(request)));
    }

    // ---- framework refusals -------------------------------------------------------------------
    // Without these, Spring answers with an empty body (or the HTML/JSON of /error) that differs
    // from every other refusal. The envelope never repeats the method, type or path that was sent.

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    ResponseEntity<ApiError> unsupportedMediaType(HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.UNSUPPORTED_MEDIA_TYPE)
                .body(ApiError.of("unsupported_media_type", "This endpoint does not accept that content type.",
                        RequestIdFilter.of(request)));
    }

    @ExceptionHandler(HttpMediaTypeNotAcceptableException.class)
    ResponseEntity<ApiError> notAcceptable(HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.NOT_ACCEPTABLE)
                .body(ApiError.of("not_acceptable", "This endpoint answers in JSON only.",
                        RequestIdFilter.of(request)));
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    ResponseEntity<ApiError> methodNotAllowed(HttpRequestMethodNotSupportedException ex,
            HttpServletRequest request) {
        ResponseEntity.BodyBuilder response = ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED);
        if (ex.getSupportedHttpMethods() != null) {
            response.allow(ex.getSupportedHttpMethods().toArray(org.springframework.http.HttpMethod[]::new));
        }
        return response.body(ApiError.of("method_not_allowed", "This endpoint does not support that method.",
                RequestIdFilter.of(request)));
    }

    @ExceptionHandler(NoResourceFoundException.class)
    ResponseEntity<ApiError> noRoute(HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(ApiError.of("not_found", "There is nothing at this address.", RequestIdFilter.of(request)));
    }

    @ExceptionHandler({MissingServletRequestParameterException.class, MissingServletRequestPartException.class,
            MissingRequestHeaderException.class})
    ResponseEntity<ApiError> missingPart(HttpServletRequest request) {
        return ResponseEntity.badRequest()
                .body(ApiError.of("malformed_request", "A required part of the request is missing.",
                        RequestIdFilter.of(request)));
    }

    /** A multipart body that cannot be parsed (size limits have their own handler above). */
    @ExceptionHandler(MultipartException.class)
    ResponseEntity<ApiError> badMultipart(HttpServletRequest request) {
        return ResponseEntity.badRequest()
                .body(ApiError.of("malformed_request", "The request body could not be read.",
                        RequestIdFilter.of(request)));
    }

    @ExceptionHandler(CaseNotFoundException.class)
    ResponseEntity<ApiError> caseNotFound(HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(ApiError.of("not_found", "That case does not exist.", RequestIdFilter.of(request)));
    }

    @ExceptionHandler(CaseConflictException.class)
    ResponseEntity<ApiError> caseConflict(CaseConflictException ex, HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(ApiError.of(ex.code(), ex.getMessage(), RequestIdFilter.of(request)));
    }

    /** The current ETag is returned so a client can reload and retry deliberately. */
    @ExceptionHandler(StaleCaseVersionException.class)
    ResponseEntity<ApiError> staleVersion(StaleCaseVersionException ex, HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.PRECONDITION_FAILED)
                .eTag(CaseETags.of(ex.currentVersion()))
                .body(ApiError.of("stale_version", "This case changed since you opened it. Reload and try again.",
                        RequestIdFilter.of(request)));
    }

    @ExceptionHandler(PreconditionRequiredException.class)
    ResponseEntity<ApiError> preconditionRequired(HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.PRECONDITION_REQUIRED)
                .body(ApiError.of("precondition_required",
                        "Send the case version you are editing in the If-Match header.", RequestIdFilter.of(request)));
    }

    @ExceptionHandler(CaseValidationException.class)
    ResponseEntity<ApiError> caseInvalid(CaseValidationException ex, HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.UNPROCESSABLE_ENTITY)
                .body(ApiError.validation(new TreeMap<>(ex.fields()), RequestIdFilter.of(request)));
    }

    @ExceptionHandler(InvalidParameterException.class)
    ResponseEntity<ApiError> invalidParameter(InvalidParameterException ex, HttpServletRequest request) {
        return ResponseEntity.badRequest().body(new ApiError(new ApiError.Body("invalid_parameter",
                "Some request parameters are invalid.", RequestIdFilter.of(request), new TreeMap<>(ex.fields()))));
    }

    /** A malformed id in the path, such as {@code /cases/not-a-uuid}. */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ResponseEntity<ApiError> typeMismatch(MethodArgumentTypeMismatchException ex, HttpServletRequest request) {
        return ResponseEntity.badRequest().body(new ApiError(new ApiError.Body("invalid_parameter",
                "Some request parameters are invalid.", RequestIdFilter.of(request),
                Map.of(ex.getName(), "Invalid value."))));
    }

    // ---- documents ---------------------------------------------------------------------------

    @ExceptionHandler(DocumentRejectedException.class)
    ResponseEntity<ApiError> documentRejected(DocumentRejectedException ex, HttpServletRequest request) {
        HttpStatus status = switch (ex.code()) {
            case DocumentRejectedException.FILE_TOO_LARGE -> HttpStatus.PAYLOAD_TOO_LARGE;
            case DocumentRejectedException.UNSUPPORTED_TYPE -> HttpStatus.UNSUPPORTED_MEDIA_TYPE;
            case DocumentRejectedException.UNCHANGED_CONTENT -> HttpStatus.CONFLICT;
            default -> HttpStatus.UNPROCESSABLE_ENTITY;
        };
        log.info("Document upload rejected: code={}", ex.code());
        return ResponseEntity.status(status).body(ApiError.of(ex.code(), ex.getMessage(), RequestIdFilter.of(request)));
    }

    /** Bodies above the servlet multipart limit never reach the controller. */
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    ResponseEntity<ApiError> uploadTooLarge(HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE)
                .body(ApiError.of(DocumentRejectedException.FILE_TOO_LARGE, "Notes can be at most 256 KiB.",
                        RequestIdFilter.of(request)));
    }

    @ExceptionHandler(DocumentNotFoundException.class)
    ResponseEntity<ApiError> documentNotFound(HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(ApiError.of("not_found", "That document does not exist.", RequestIdFilter.of(request)));
    }

    @ExceptionHandler(StaleDocumentVersionException.class)
    ResponseEntity<ApiError> staleDocument(StaleDocumentVersionException ex, HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.PRECONDITION_FAILED)
                .eTag(CaseETags.of(ex.currentVersion()))
                .body(ApiError.of("stale_version",
                        "This document has a newer version than the one you opened. Reload and try again.",
                        RequestIdFilter.of(request)));
    }

    /** Logged by DocumentService with ids and hashes; the client only learns that it failed. */
    @ExceptionHandler(DocumentIntegrityException.class)
    ResponseEntity<ApiError> documentIntegrity(HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(ApiError.of("integrity_check_failed",
                        "This document version failed its integrity check and cannot be shown.",
                        RequestIdFilter.of(request)));
    }

    // ---- care plans --------------------------------------------------------------------------

    @ExceptionHandler(TaskNotFoundException.class)
    ResponseEntity<ApiError> taskNotFound(HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(ApiError.of("not_found", "That task does not exist.", RequestIdFilter.of(request)));
    }

    @ExceptionHandler(StaleTaskVersionException.class)
    ResponseEntity<ApiError> staleTask(StaleTaskVersionException ex, HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.PRECONDITION_FAILED)
                .eTag(CaseETags.of(ex.currentVersion()))
                .body(ApiError.of("stale_version", "This task changed since you opened it. Reload and try again.",
                        RequestIdFilter.of(request)));
    }

    @ExceptionHandler(ExtractionJobNotFoundException.class)
    ResponseEntity<ApiError> extractionJobNotFound(HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(ApiError.of("not_found", "That extraction run does not exist.", RequestIdFilter.of(request)));
    }

    @ExceptionHandler(ProposalNotFoundException.class)
    ResponseEntity<ApiError> proposalNotFound(HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(ApiError.of("not_found", "That proposal does not exist.", RequestIdFilter.of(request)));
    }

    @ExceptionHandler(PublicationNotFoundException.class)
    ResponseEntity<ApiError> publicationNotFound(HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(ApiError.of("not_found", "That publication does not exist.", RequestIdFilter.of(request)));
    }

    /** 409, not 412: the reviewer approved a revision, not a resource version, and must look again. */
    @ExceptionHandler(StalePlanRevisionException.class)
    ResponseEntity<ApiError> stalePlan(StalePlanRevisionException ex, HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .eTag("\"r" + ex.currentRevision() + "\"")
                .body(ApiError.of("stale_plan_revision",
                        "The plan changed after you opened it. Review the current revision before publishing.",
                        RequestIdFilter.of(request)));
    }

    @ExceptionHandler(PlanNotPublishableException.class)
    ResponseEntity<ApiError> notPublishable(PlanNotPublishableException ex, HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ApiError(new ApiError.Body(ex.code(),
                ex.getMessage(), RequestIdFilter.of(request), new TreeMap<>(ex.fields()))));
    }

    // ---- plan summaries ------------------------------------------------------------------------

    @ExceptionHandler(SummaryNotFoundException.class)
    ResponseEntity<ApiError> summaryNotFound(HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(ApiError.of("not_found", "That summary does not exist.", RequestIdFilter.of(request)));
    }

    /** The refusal codes name statement positions and rules only, never model text. */
    @ExceptionHandler(SummaryOutputInvalidException.class)
    ResponseEntity<ApiError> summaryInvalid(SummaryOutputInvalidException ex, HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(new ApiError(new ApiError.Body(
                "summary_output_invalid",
                "The model's summary was not grounded in the published plan, so nothing was saved. Try again or "
                        + "explain the plan yourself.",
                RequestIdFilter.of(request), Map.of("refusals", String.join(",", ex.refusals())))));
    }

    @ExceptionHandler(SummaryProviderException.class)
    ResponseEntity<ApiError> summaryProvider(SummaryProviderException ex, HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(ApiError.of(ex.code(), "The summary model is not available right now. Try again later.",
                        RequestIdFilter.of(request)));
    }
}
