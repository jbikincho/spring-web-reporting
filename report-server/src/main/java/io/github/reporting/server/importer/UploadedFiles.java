package io.github.reporting.server.importer;

import java.io.Closeable;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import org.springframework.http.HttpStatus;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

/**
 * All files of one import. ZIP files are opened, because a request can have only 50 parts and a project has more files
 * than that. The limits protect the server from small ZIP files with enormous content.
 */
final class UploadedFiles implements Closeable {

    private static final int MAX_FILES = 20_000;
    private static final long MAX_TOTAL_SIZE = 2_000_000_000;

    /** A trace belongs to a test as it is. */
    private static final Pattern TRACE = Pattern.compile("(?i)trace.*\\.zip");

    private final long maxFileSize;
    private final List<UploadedFile> files = new ArrayList<>();
    private final List<String> warnings = new ArrayList<>();
    private final List<ZipFile> openZips = new ArrayList<>();
    private final List<Path> temporary = new ArrayList<>();
    private long remaining = MAX_TOTAL_SIZE;

    UploadedFiles(long maxFileSize) {
        this.maxFileSize = maxFileSize;
    }

    List<UploadedFile> files() {
        return files;
    }

    List<String> warnings() {
        return warnings;
    }

    void add(MultipartFile part, boolean report) throws IOException {
        String name = part.getOriginalFilename() == null || part.getOriginalFilename().isBlank() ? "file"
                : part.getOriginalFilename();
        boolean zip = name.toLowerCase().endsWith(".zip") && !TRACE.matcher(name.replaceAll(".*[/\\\\]", "")).matches();
        if (zip) {
            addZip(part, name);
        } else {
            files.add(new UploadedFile(name, part.getContentType(), part.getSize(), part::getInputStream, report));
        }
    }

    private void addZip(MultipartFile part, String zipName) throws IOException {
        Path copy = Files.createTempFile("report-import", ".zip");
        temporary.add(copy);
        part.transferTo(copy);
        ZipFile zip;
        try {
            zip = new ZipFile(copy.toFile());
        } catch (IOException | IllegalArgumentException e) {
            warnings.add(zipName + " is not a readable ZIP file: " + e.getMessage());
            return;
        }
        openZips.add(zip);
        for (Enumeration<? extends ZipEntry> entries = zip.entries(); entries.hasMoreElements(); ) {
            var entry = entries.nextElement();
            if (entry.isDirectory()) {
                continue;
            }
            if (files.size() >= MAX_FILES) {
                throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE,
                        "An import can have up to " + MAX_FILES + " files");
            }
            if (entry.getSize() > maxFileSize) {
                warnings.add(entry.getName() + " is larger than the limit for one file and was left out");
                continue;
            }
            long[] counted = {0};
            files.add(new UploadedFile(entry.getName(), null, entry.getSize(),
                    () -> new Limited(zip.getInputStream(entry), counted), false));
        }
    }

    /** The size written in a ZIP file can be wrong, so the real size is checked while reading. */
    private final class Limited extends FilterInputStream {
        private final long[] counted;
        private long read;

        /** @param counted how much of this file is already part of the total, because a file can be read again */
        private Limited(InputStream in, long[] counted) {
            super(in);
            this.counted = counted;
        }

        @Override
        public int read() throws IOException {
            int b = super.read();
            count(b < 0 ? 0 : 1);
            return b;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            int count = super.read(buffer, offset, length);
            count(Math.max(0, count));
            return count;
        }

        private void count(int bytes) {
            read += bytes;
            if (read > counted[0]) {
                remaining -= read - counted[0];
                counted[0] = read;
            }
            if (read > maxFileSize || remaining < 0) {
                throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE, "The content of a ZIP file is too large");
            }
        }
    }

    @Override
    public void close() throws IOException {
        for (var zip : openZips) {
            zip.close();
        }
        for (var file : temporary) {
            Files.deleteIfExists(file);
        }
    }
}
