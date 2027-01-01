package io.github.reporting.server.importer;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Finds the uploaded files that belong to a test. Only files of the same upload are considered: a path in a report is
 * never opened on the server.
 */
final class FileMatcher {

    private static final Pattern IMAGE = Pattern.compile("(?i)\\.(png|jpe?g|gif|webp|bmp|svg)$");
    private static final Pattern ATTEMPT = Pattern.compile("attempt[-_ ]?(\\d{1,3})(?!\\d)");

    private final Map<String, List<UploadedFile>> byName = new HashMap<>();
    private final List<UploadedFile> images;

    FileMatcher(Collection<UploadedFile> files) {
        files.forEach(f -> byName.computeIfAbsent(lower(f.baseName()), k -> new ArrayList<>()).add(f));
        images = files.stream().filter(f -> IMAGE.matcher(f.name()).find()).toList();
    }

    /** @param missing why a mentioned file is not in the report */
    record Match(Set<UploadedFile> files, List<String> missing) {
    }

    /** The files mentioned by one attempt. */
    Match mentioned(List<String> paths) {
        var files = new LinkedHashSet<UploadedFile>();
        var missing = new LinkedHashSet<String>();
        for (String path : paths) {
            String clean = path.strip().replace('\\', '/').replaceFirst("^file:(//)?", "");
            var candidates = byName.getOrDefault(lower(clean.substring(clean.lastIndexOf('/') + 1)), List.of());
            var best = mostSimilar(candidates, clean);
            if (best.size() == 1) {
                files.add(best.getFirst());
            } else {
                missing.add(best.isEmpty() ? path.strip()
                        : path.strip() + " (" + best.size() + " uploaded files have this name)");
            }
        }
        return new Match(files, List.copyOf(missing));
    }

    /** Paths often come from another computer, so they are compared from their end. */
    private static List<UploadedFile> mostSimilar(List<UploadedFile> candidates, String path) {
        int longest = candidates.stream().mapToInt(f -> sameEnd(f.name(), path)).max().orElse(0);
        return candidates.stream().filter(f -> sameEnd(f.name(), path) == longest).toList();
    }

    /** The number of equal folders, counted from the file name. */
    private static int sameEnd(String a, String b) {
        String[] first = lower(a).split("/");
        String[] second = lower(b).split("/");
        int same = 0;
        while (same < Math.min(first.length, second.length)
                && first[first.length - 1 - same].equals(second[second.length - 1 - same])) {
            same++;
        }
        return same;
    }

    /** Images named like the test, for example "CartTest_pays.png", "shop.CartTest.pays-1.png" or "CartTest/pays.png". */
    List<UploadedFile> namedLike(String className, String methodName) {
        if (className == null || methodName == null || methodName.isBlank() || images.isEmpty()) {
            return List.of();
        }
        String method = lower(methodName);
        String full = lower(className);
        String simple = full.substring(full.lastIndexOf('.') + 1);
        var exact = new ArrayList<UploadedFile>();
        var loose = new ArrayList<UploadedFile>();
        for (var image : images) {
            String name = lower(IMAGE.matcher(image.baseName()).replaceFirst(""));
            String[] path = lower(image.name()).split("/");
            String folder = path.length < 2 ? "" : path[path.length - 2];
            boolean namesClass = Stream.of(full, simple).anyMatch(c -> Stream.of(".", "_", "-", "#")
                    .anyMatch(separator -> startsWithWord(name, c + separator + method)));
            if (namesClass || (folder.equals(simple) || folder.equals(full)) && startsWithWord(name, method)) {
                exact.add(image);
            } else if (startsWithWord(name, method)) {
                loose.add(image);
            }
        }
        // A file with only the name of the method is used when no file names the class.
        return exact.isEmpty() ? loose : exact;
    }

    /** "login" matches "login" and "login-2", but not "loginFails". */
    private static boolean startsWithWord(String name, String start) {
        return name.startsWith(start)
                && (name.length() == start.length() || !Character.isLetterOrDigit(name.charAt(start.length())));
    }

    /** The attempt named in the file, such as 2 in "CartTest_pays-attempt2.png", otherwise the last one. */
    static int attemptOf(UploadedFile file, int attempts) {
        Matcher number = ATTEMPT.matcher(lower(file.baseName()));
        if (number.find()) {
            int attempt = Integer.parseInt(number.group(1));
            if (attempt >= 1 && attempt <= attempts) {
                return attempt;
            }
        }
        return attempts;
    }

    private static String lower(String text) {
        return text.toLowerCase(Locale.ROOT);
    }
}
