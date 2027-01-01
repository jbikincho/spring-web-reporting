package io.github.reporting.server.run;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

public class RunNotFoundException extends ResponseStatusException {

    public RunNotFoundException(String suiteName, Object runIndex) {
        super(HttpStatus.NOT_FOUND, "Suite '" + suiteName + "' has no run " + runIndex);
    }
}
