package io.github.reporting.client;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.UnaryOperator;

/**
 * Settings from system properties such as {@code report.externalKey}, or environment variables such as
 * {@code REPORT_EXTERNAL_KEY}. The system property wins. Reporting is off unless the server address is set.
 */
public final class ReportSettings {

    final String url;
    final String apiKey;
    final String suite;
    final String externalKey;
    final String title;
    final Map<String, String> meta;
    final boolean finish;

    private ReportSettings(String url, String suite, UnaryOperator<String> setting) {
        this.url = url.replaceAll("/+$", "");
        this.suite = suite;
        this.apiKey = setting.apply("apiKey");
        this.externalKey = setting.apply("externalKey");
        this.title = setting.apply("title");
        this.meta = parseMeta(setting.apply("meta"));
        // With a shared key other processes may still be running, so nobody finishes the run without being told to.
        String finishSetting = setting.apply("finish");
        this.finish = finishSetting == null ? externalKey == null : Boolean.parseBoolean(finishSetting);
    }

    public static Optional<ReportSettings> load() {
        return load(System::getProperty, System::getenv);
    }

    static Optional<ReportSettings> load(UnaryOperator<String> properties, UnaryOperator<String> environment) {
        UnaryOperator<String> setting = name -> {
            String value = properties.apply("report." + name);
            if (value == null || value.isBlank()) {
                value = environment.apply("REPORT_" + name.replaceAll("([A-Z])", "_$1").toUpperCase(Locale.ROOT));
            }
            return value == null || value.isBlank() ? null : value.trim();
        };
        String url = setting.apply("url");
        if (url == null) {
            return Optional.empty();
        }
        String suite = setting.apply("suite");
        if (suite == null) {
            Log.warn("Results are not reported, because report.suite (or REPORT_SUITE) is not set");
            return Optional.empty();
        }
        return Optional.of(new ReportSettings(url, suite, setting));
    }

    /** For example "Branch=main;Browser=Chrome 129". */
    private static Map<String, String> parseMeta(String text) {
        Map<String, String> meta = new LinkedHashMap<>();
        if (text != null) {
            for (String pair : text.split(";")) {
                int equals = pair.indexOf('=');
                if (equals > 0) {
                    meta.put(pair.substring(0, equals).trim(), pair.substring(equals + 1).trim());
                }
            }
        }
        return meta;
    }
}
