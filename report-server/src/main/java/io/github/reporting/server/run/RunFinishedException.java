package io.github.reporting.server.run;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

public class RunFinishedException extends ResponseStatusException {

    public RunFinishedException(Run run) {
        super(HttpStatus.CONFLICT,
                "Run " + run.runIndex() + " of suite '" + run.suiteName() + "' is finished and accepts no more changes");
    }
}
