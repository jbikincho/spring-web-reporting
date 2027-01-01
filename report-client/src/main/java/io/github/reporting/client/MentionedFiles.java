package io.github.reporting.client;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Attaches files that a test names in its output, as [[ATTACHMENT|path]], or in an entry such as "screenshot". */
public final class MentionedFiles {

    private static final Pattern ATTACHMENT = Pattern.compile("\\[\\[ATTACHMENT\\|([^\\]]+)]]");
    private static final Pattern FILE_ENTRY = Pattern.compile("(?i)screenshot|attachment");

    private MentionedFiles() {
    }

    /** Attaches the file if the entry names one. Any other entry is kept as an extra field. */
    public static void addEntry(TestAttempt attempt, String name, String value) {
        if (!FILE_ENTRY.matcher(name).find() || !attach(attempt, value)) {
            attempt.extra(name, value);
        }
    }

    /** Returns the output, or null if it is empty. */
    public static String addFrom(TestAttempt attempt, String output) {
        Matcher mention = ATTACHMENT.matcher(output);
        while (mention.find()) {
            if (!attach(attempt, mention.group(1))) {
                attempt.missingAttachment(mention.group(1));
            }
        }
        return output.isEmpty() ? null : output;
    }

    private static boolean attach(TestAttempt attempt, String path) {
        try {
            Path file = Paths.get(path.trim());
            if (!Files.isRegularFile(file)) {
                return false;
            }
            attempt.attachments(List.of(Attachment.read(file)));
            return true;
        } catch (IOException | InvalidPathException e) {
            return false;
        }
    }
}
