package io.github.gandzala.avoidmessagestartduplicates.messagestartwithduplicatelistener;

import static io.camunda.process.test.api.CamundaAssert.assertThat;
import static io.camunda.process.test.api.assertions.ProcessInstanceSelectors.byKey;
import static org.assertj.core.api.Assertions.assertThat;

import io.camunda.client.CamundaClient;
import io.camunda.client.api.CamundaFuture;
import io.camunda.client.api.response.CorrelateMessageResponse;
import io.camunda.process.test.api.CamundaProcessTestContext;
import io.camunda.process.test.api.CamundaSpringProcessTest;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * The start message and a non-interrupting message event subprocess share one message, so a
 * duplicate start message lands in the running instance instead of being dropped.
 */
@SpringBootTest(properties = "camunda.client.worker.override.log-process-event.enabled=true")
@CamundaSpringProcessTest
class MessageStartWithDuplicateListenerProcessTest {

  private static final String MESSAGE_NAME = "Msg_MessageStartWithDuplicateListener";
  private static final Duration PROCESS_EXECUTION_DURATION = Duration.ofHours(1);
  private static final int PARALLEL_MESSAGES = 10;

  @Autowired private CamundaClient client;
  @Autowired private CamundaProcessTestContext processTestContext;

  /**
   * The message is sent with {@code correlationKey = deduplicationKey}. While an instance started
   * with that key is active, the message start event does not start another instance for the same
   * key (https://docs.camunda.io/docs/components/modeler/bpmn/message-events/#message-correlation).
   * The instance's event subprocess subscribes to the same message name with the correlation key
   * {@code =deduplicationKey}, so the message correlates to it instead. Once the instance has
   * ended, the next message with that key starts a new instance again: the guarantee holds only
   * while the instance is active.
   *
   * <p>Correlate returns the key of the instance the message started or correlated to, which makes
   * the outcome directly visible. It prefers starting a new instance over correlating to an
   * existing one (https://docs.camunda.io/docs/components/concepts/messages/#message-response).
   */
  @Test
  void shouldCorrelateDuplicateToRunningInstanceForSameDeduplicationKey() {
    final String deduplicationKey = UUID.randomUUID().toString();

    final long started = correlate(deduplicationKey, 0);
    assertThat(byKey(started))
        .isActive()
        .hasVariable("duplicateCounter", 0); // The value set by the first message

    // while the process instance is still active
    final long duplicate = correlate(deduplicationKey, 1);

    assertThat(duplicate).isEqualTo(started);
    assertThat(byKey(duplicate))
        .isActive()
        .hasVariable("duplicateCounter", 1); // The value was changed by the second message

    processTestContext.increaseTime(PROCESS_EXECUTION_DURATION);

    assertThat(byKey(started)).isCompleted();
  }

  /**
   * Sends many equal messages at once. The first one the broker processes starts the instance; each
   * of the others must correlate to that instance's event subprocess. A message processed after the
   * instance became active but before the event subprocess opened its subscription would be
   * rejected with 404 instead.
   *
   * <p>{@code send()} of the REST client is asynchronous and the client keeps up to 100 HTTP
   * connections per route by default, so firing all requests from one thread puts them on the wire
   * together; extra threads would add scheduling jitter, not parallelism. The broker processes the
   * commands of a partition one after another anyway.
   */
  @Test
  void shouldCorrelateAllParallelDuplicatesToOneInstanceForSameDeduplicationKey() {
    final String deduplicationKey = UUID.randomUUID().toString();

    final List<CamundaFuture<CorrelateMessageResponse>> responses =
        IntStream.range(0, PARALLEL_MESSAGES)
            .mapToObj(duplicateCounter -> sendCorrelate(deduplicationKey, duplicateCounter))
            .toList();

    // a rejected message (404) makes join() throw and fails the test
    final List<Long> instanceKeys =
        responses.stream()
            .map(CamundaFuture::join)
            .map(CorrelateMessageResponse::getProcessInstanceKey)
            .toList();

    assertThat(instanceKeys).hasSize(PARALLEL_MESSAGES).containsOnly(instanceKeys.getFirst());

    final long started = instanceKeys.getFirst();
    assertThat(byKey(started))
        .isActive()
        .hasCompletedElement("StartEvent_DuplicateReceived", PARALLEL_MESSAGES - 1);

    processTestContext.increaseTime(PROCESS_EXECUTION_DURATION);

    assertThat(byKey(started)).isCompleted();
  }

  /** Returns the key of the instance the message started or correlated to. */
  private long correlate(final String deduplicationKey, final int duplicateCounter) {
    return sendCorrelate(deduplicationKey, duplicateCounter).join().getProcessInstanceKey();
  }

  private CamundaFuture<CorrelateMessageResponse> sendCorrelate(
      final String deduplicationKey, final int duplicateCounter) {
    return client
        .newCorrelateMessageCommand()
        .messageName(MESSAGE_NAME)
        .correlationKey(deduplicationKey)
        .variables(
            Map.of(
                "deduplicationKey", deduplicationKey,
                "processExecutionDuration", PROCESS_EXECUTION_DURATION.toString(),
                "duplicateCounter", duplicateCounter))
        .send();
  }
}
