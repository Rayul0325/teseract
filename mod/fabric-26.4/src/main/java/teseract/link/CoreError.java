package teseract.link;

/** An error of the core, ready to show: {@code message} says what happened, {@code hint} what to do. */
public record CoreError(String error, String message, String hint) {}
