package dev.jpm.mcpublish;

/**
 * A user-facing failure: printed without a stack trace.
 */
public final class McPublishException extends RuntimeException {
    /**
     * @param message what went wrong, for the user
     */
    public McPublishException(String message) {
        super(message);
    }
}
