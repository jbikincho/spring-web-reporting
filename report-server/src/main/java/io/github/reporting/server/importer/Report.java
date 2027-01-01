package io.github.reporting.server.importer;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import io.github.reporting.server.run.Framework;
import io.github.reporting.server.run.NewContainer;
import io.github.reporting.server.run.NewResult;
import io.github.reporting.server.run.ResultService;

/** What one report file contains. */
record Report(Framework framework, String hostname, List<NewContainer> containers, List<Test> tests) {

    /** @param description all fields except the attempt */
    record Test(NewResult description, List<Attempt> attempts) {
    }

    /**
     * @param mentioned files that the report names for this attempt
     * @param included  files whose content is in the report itself
     */
    record Attempt(NewResult.NewAttempt result, List<String> mentioned, List<? extends ResultService.Upload> included) {

        Attempt(NewResult.NewAttempt result, List<String> mentioned) {
            this(result, mentioned, List.of());
        }
    }

    /** Makes the keys of an import unique: the same test can be in it several times, for example in two modules. */
    static final class Keys {
        private final Map<String, Integer> used = new HashMap<>();

        /** 1 for the first test with this key. */
        int occurrence(String key) {
            return used.merge(key, 1, Integer::sum);
        }
    }

    /** The server accepts 100 attempts. Of a longer list, the last ones decide the result. */
    static <T> List<T> lastAttempts(List<T> attempts) {
        return attempts.size() <= 100 ? attempts : new ArrayList<>(attempts.subList(attempts.size() - 100, attempts.size()));
    }
}
