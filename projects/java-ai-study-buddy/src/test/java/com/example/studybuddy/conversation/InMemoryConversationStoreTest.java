package com.example.studybuddy.conversation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

/**
 * Plain unit tests (no Spring): the store must keep every conversation separate.
 */
class InMemoryConversationStoreTest {

    private final InMemoryConversationStore store = new InMemoryConversationStore();

    @Test
    void conversationsAreIsolatedFromEachOther() {
        store.appendExchange("session-A",
                ConversationMessage.user("My name is Ravi."), ConversationMessage.assistant("Hi Ravi!"));
        store.appendExchange("session-B",
                ConversationMessage.user("My name is Priya."), ConversationMessage.assistant("Hi Priya!"));

        // Each conversation sees ONLY its own messages.
        assertThat(store.history("session-A")).containsExactly(
                ConversationMessage.user("My name is Ravi."), ConversationMessage.assistant("Hi Ravi!"));
        assertThat(store.history("session-B")).containsExactly(
                ConversationMessage.user("My name is Priya."), ConversationMessage.assistant("Hi Priya!"));
    }

    @Test
    void clearRemovesOnlyTheGivenConversation() {
        store.appendExchange("session-A", ConversationMessage.user("A1"), ConversationMessage.assistant("A2"));
        store.appendExchange("session-B", ConversationMessage.user("B1"), ConversationMessage.assistant("B2"));

        int removed = store.clear("session-A");

        assertThat(removed).isEqualTo(2);
        assertThat(store.history("session-A")).isEmpty();
        assertThat(store.history("session-B")).hasSize(2);   // untouched
    }

    @Test
    void unknownConversationHasEmptyHistoryAndClearsNothing() {
        assertThat(store.history("never-used")).isEmpty();
        assertThat(store.clear("never-used")).isZero();
    }

    @Test
    void historySnapshotIsReadOnlyAndDoesNotChangeLater() {
        store.appendExchange("s1", ConversationMessage.user("Q1"), ConversationMessage.assistant("A1"));
        List<ConversationMessage> snapshot = store.history("s1");

        // Callers cannot modify the stored history through the snapshot...
        assertThatThrownBy(() -> snapshot.add(ConversationMessage.user("hack")))
                .isInstanceOf(UnsupportedOperationException.class);

        // ...and a later save does not change a snapshot someone is already using.
        store.appendExchange("s1", ConversationMessage.user("Q2"), ConversationMessage.assistant("A2"));
        assertThat(snapshot).hasSize(2);
        assertThat(store.history("s1")).hasSize(4);
    }

    @Test
    void parallelWritesToTwoConversationsStayIsolatedAndPaired() throws Exception {
        int writesPerConversation = 200;
        ExecutorService pool = Executors.newFixedThreadPool(8);
        CountDownLatch start = new CountDownLatch(1);

        for (int i = 0; i < writesPerConversation; i++) {
            int n = i;
            pool.submit(() -> {
                start.await();
                store.appendExchange("session-A",
                        ConversationMessage.user("Ravi question " + n), ConversationMessage.assistant("Ravi answer " + n));
                return null;
            });
            pool.submit(() -> {
                start.await();
                store.appendExchange("session-B",
                        ConversationMessage.user("Priya question " + n), ConversationMessage.assistant("Priya answer " + n));
                return null;
            });
        }
        start.countDown();               // let all threads write at the same moment
        pool.shutdown();
        assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue();

        assertPairedAndOnlyContains(store.history("session-A"), "Ravi");
        assertPairedAndOnlyContains(store.history("session-B"), "Priya");
    }

    /** Every user message is directly followed by ITS OWN answer, and no other name leaks in. */
    private void assertPairedAndOnlyContains(List<ConversationMessage> history, String name) {
        assertThat(history).hasSize(20);  // the store keeps the most recent 20 messages
        for (int i = 0; i < history.size(); i += 2) {
            ConversationMessage question = history.get(i);
            ConversationMessage answer = history.get(i + 1);
            assertThat(question.role()).isEqualTo(ConversationMessage.USER);
            assertThat(answer.role()).isEqualTo(ConversationMessage.ASSISTANT);
            String number = question.content().replace(name + " question ", "");
            assertThat(answer.content()).isEqualTo(name + " answer " + number);
        }
        assertThat(history).allSatisfy(message -> assertThat(message.content()).startsWith(name));
    }
}
