package org.carebridge.api.web;

import java.io.IOException;
import java.io.Writer;
import java.util.concurrent.atomic.AtomicBoolean;
import org.apache.catalina.connector.Request;
import org.apache.catalina.connector.Response;
import org.apache.catalina.valves.ErrorReportValve;
import org.apache.coyote.ActionCode;

/**
 * Tomcat's own error responses (requests refused before Spring sees them, such as an encoded
 * {@code /} or a NUL byte in the path) in the {@link ApiError} envelope instead of Tomcat's HTML
 * page, with the same {@code nosniff} and {@code no-store} headers as every other answer. Nothing
 * from the request is repeated and no server details are shown.
 */
public class JsonErrorReportValve extends ErrorReportValve {

    public JsonErrorReportValve() {
        setShowReport(false);
        setShowServerInfo(false);
    }

    @Override
    protected void report(Request request, Response response, Throwable throwable) {
        int status = response.getStatus();
        if (status < 400 || response.getContentWritten() > 0) {
            return;
        }
        AtomicBoolean ioAllowed = new AtomicBoolean(true);
        response.getCoyoteResponse().action(ActionCode.IS_IO_ALLOWED, ioAllowed);
        if (!ioAllowed.get() || !response.setErrorReported()) {
            return;
        }
        try {
            response.setContentType("application/json");
            response.setCharacterEncoding("UTF-8");
            response.setHeader("X-Content-Type-Options", "nosniff");
            response.setHeader("Cache-Control", "no-store");
            Writer writer = response.getReporter();
            if (writer != null) {
                writer.write(body(status));
                response.finishResponse();
            }
        } catch (IOException | IllegalStateException e) {
            // The client went away or the response was taken over; nothing more to send.
        }
    }

    static String body(int status) {
        String code;
        String message;
        if (status == 400) {
            code = "request_rejected";
            message = "The request was refused because its address or headers are not allowed.";
        } else if (status == 404) {
            code = "not_found";
            message = "There is nothing at this address.";
        } else if (status == 413) {
            code = "payload_too_large";
            message = "The request is too large.";
        } else if (status >= 500) {
            code = "internal_error";
            message = "Something went wrong on our side. Try again later.";
        } else {
            code = "request_failed";
            message = "The request could not be handled.";
        }
        return "{\"error\":{\"code\":\"" + code + "\",\"message\":\"" + message + "\"}}";
    }
}
