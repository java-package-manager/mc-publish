package dev.jpm.mcpublish;

import java.nio.file.Path;

/**
 * A user-facing failure: printed without a stack trace. One about mc-publish.jsonc knows the file and, when the parser
 * does, the line, which {@code jpm check} shows next to the problem.
 */
public final class McPublishException extends RuntimeException {
    private final transient Path file;
    private final int line;
    private final String reason;

    /**
     * @param message what went wrong, for the user
     */
    public McPublishException(String message) {
        this(message, null, 0, message);
    }

    /**
     * @param message what went wrong, for the user, with where
     * @param file    the file it is about, or null
     * @param line    the 1-based line in it, or 0 when it is not known
     * @param reason  what went wrong, without the file
     */
    public McPublishException(String message, Path file, int line, String reason) {
        super(message);
        this.file = file;
        this.line = line;
        this.reason = reason;
    }

    /**
     * @return the file it is about, or null
     */
    public Path file() {
        return file;
    }

    /**
     * @return the 1-based line in {@link #file()}, or 0 when it is not known
     */
    public int line() {
        return line;
    }

    /**
     * @return what went wrong, without the file: the message of a problem that names its file apart
     */
    public String reason() {
        return reason;
    }
}
