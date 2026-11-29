package dev.inicia.windows;

/** The window's answers, as a run reads them while it installs. */
public interface Answers {

    /** The next answer, waiting for it. */
    String next() throws InterruptedException;

    /** Puts an answer back at the front, for the next {@link #next} to return. */
    void putBack(String answer);
}
