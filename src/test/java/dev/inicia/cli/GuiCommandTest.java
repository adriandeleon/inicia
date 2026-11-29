package dev.inicia.cli;

import dev.inicia.windows.Answers;
import org.junit.jupiter.api.Test;

import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/** The window's answers while a run installs: cancel cancels, the rest waits for after the run. */
class GuiCommandTest {

    /** Answers as the window sends them, with putBack at the front, as WinFormsUi does. */
    static final class Queue implements Answers {
        final LinkedBlockingDeque<String> answers = new LinkedBlockingDeque<>();

        @Override
        public String next() throws InterruptedException {
            return answers.takeFirst();
        }

        @Override
        public void putBack(String answer) {
            answers.addFirst(answer);
        }
    }

    @Test
    void cancelCancelsAndTheNextAnswerIsKeptForLater() throws Exception {
        Queue ui = new Queue();
        ui.answers.add("cancel");
        ui.answers.add("cancel");
        ui.answers.add("closed");
        ui.answers.add("later");
        AtomicInteger cancels = new AtomicInteger();
        Thread t = GuiCommand.watchForCancel(ui, cancels::incrementAndGet);
        t.join(5000);
        assertThat(t.isAlive()).isFalse();
        assertThat(cancels).hasValue(2);
        // "closed" was put back, ahead of what came after it
        assertThat(ui.answers).containsExactly("closed", "later");
    }

    @Test
    void theWatchStopsWhenTheRunEnds() throws Exception {
        Queue ui = new Queue();
        Thread t = GuiCommand.watchForCancel(ui, () -> { });
        t.interrupt();
        t.join(5000);
        assertThat(t.isAlive()).isFalse();
        assertThat(ui.answers).isEmpty();
    }
}
