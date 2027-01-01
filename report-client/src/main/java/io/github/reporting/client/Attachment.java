package io.github.reporting.client;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/** A screenshot or another file that belongs to a test. */
public final class Attachment {

    private final String name;
    private final String contentType;
    private final byte[] content;

    public Attachment(String name, String contentType, byte[] content) {
        this.name = name;
        this.contentType = contentType;
        this.content = content;
    }

    /** Reads the file now, because tests often delete their files at the end. */
    public static Attachment read(Path file) throws IOException {
        String name = file.getFileName().toString();
        return new Attachment(name, contentType(name), Files.readAllBytes(file));
    }

    private static String contentType(String name) {
        String extension = name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        switch (extension) {
            case "png":
                return "image/png";
            case "jpg":
            case "jpeg":
                return "image/jpeg";
            case "gif":
                return "image/gif";
            case "webp":
                return "image/webp";
            case "txt":
            case "log":
                return "text/plain";
            default:
                return "application/octet-stream";
        }
    }

    public String name() {
        return name;
    }

    String contentType() {
        return contentType;
    }

    byte[] content() {
        return content;
    }
}
