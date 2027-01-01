package io.github.reporting.server.importer;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Finds the names of files in the output of a test. The rules come from report-js (MIT). */
final class MentionedFiles {

    // The length of a path is limited, because logs can have lines of many megabytes.
    private static final Pattern MARKER = Pattern.compile("\\[\\[ATTACHMENT\\|([^\\]]{1,1000}+)]]");
    private static final Pattern LOGGED_IMAGE = Pattern.compile("(?i)(?:screenshot|attachment|image)[^:=\\n]{0,40}[:=]"
            + "[ \\t]{0,20}[\"']?([^\\s\"'<>]{1,500}\\.(?:png|jpe?g|gif|webp|bmp|svg))");
    private static final Pattern FILE_ENTRY = Pattern.compile("(?i)screenshot|attachment");

    private MentionedFiles() {
    }

    /** Whether a property or attribute with this name holds the name of a file. */
    static boolean isFileEntry(String name) {
        return FILE_ENTRY.matcher(name).find();
    }

    static List<String> in(String output) {
        var files = new ArrayList<String>();
        if (output != null) {
            MARKER.matcher(output).results().map(m -> m.group(1)).forEach(files::add);
            LOGGED_IMAGE.matcher(output).results().map(m -> m.group(1)).forEach(files::add);
        }
        return files;
    }
}
