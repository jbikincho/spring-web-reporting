package io.github.reporting.server.run;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import io.github.reporting.server.ReportProperties;
import org.junit.jupiter.api.Test;

class FileRulesTest {

    @Test
    void videosAndTracesAreStoredOnlyWhenSwitchedOn() {
        var nothing = rules(false, false);
        assertThat(nothing.refusal("video.webm", "video/webm")).isEqualTo("videos are not stored");
        assertThat(nothing.refusal("trace.zip", "application/zip")).isEqualTo("traces are not stored");

        var all = rules(true, true);
        assertThat(all.refusal("video.webm", "video/webm")).isNull();
        assertThat(all.refusal("trace.zip", "application/zip")).isNull();
    }

    @Test
    void otherFilesAreAlwaysStored() {
        var rules = rules(false, false);
        assertThat(rules.refusal("pay.png", "image/png")).isNull();
        assertThat(rules.refusal("orders.zip", "application/zip")).isNull();
        assertThat(rules.refusal("trace.png", "image/png")).isNull();
    }

    private static FileRules rules(boolean videos, boolean traces) {
        return new FileRules(new ReportProperties(true, List.of("key"), videos, traces, 365));
    }
}
