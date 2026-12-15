package io.github.gandzala.avoidmessagestartduplicates.basicpublicmessagestart;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import io.camunda.client.CamundaClient;
import io.camunda.client.api.command.ClientHttpException;
import io.camunda.client.api.response.PublishMessageResponse;
import io.camunda.client.api.search.response.ProcessInstance;
import io.camunda.process.test.api.CamundaSpringProcessTest;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * Publishes the same start message (same name and message ID, no correlation key) several times and
 * observes how many process instances it starts.
 *
 * <p>Relies on message uniqueness: a message is rejected while a message with the same name,
 * correlation key and message ID is still buffered. See
 * https://docs.camunda.io/docs/components/concepts/messages/#message-uniqueness
 *
 * <p>An expired message leaves the buffer only when the broker's message TTL checker runs, every
 * minute by default. Until then it keeps blocking its message ID. The test runs the checker every
 * 500 ms so that the buffer window matches the TTL closely.
 *
 * <p>Runs in real time, because the point is to observe the TTL window against wall-clock spacing.
 */
@SpringBootTest(
    properties = {
      "camunda.client.worker.override.log-process-event.enabled=true",
      "camunda.process-test.camunda-env-vars.CAMUNDA_PROCESSING_ENGINE_MESSAGES_TTLCHECKERINTERVAL=PT0.5S"
    })
@CamundaSpringProcessTest
class BasicPublicMessageStartProcessTest {

  private static final Logger LOG =
      LoggerFactory.getLogger(BasicPublicMessageStartProcessTest.class);

  private static final String PROCESS_ID = "BasicPublicMessageStartProcess";
  private static final String MESSAGE_NAME = "Msg_BasicPublicMessageStart";
  private static final int HTTP_CONFLICT = 409;

  private static final Duration PUBLISH_INTERVAL = Duration.ofSeconds(2);
  private static final Duration TIME_TO_LIVE = Duration.ofSeconds(3);
  private static final String PROCESS_EXECUTION_DURATION = "PT5S";

  @Autowired private CamundaClient client;

  @Test
  void shouldStartTwoInstancesForFourDuplicateMessages() throws InterruptedException {
    // the message ID doubles as test run ID, so searches only see this run's instances
    final String messageId = UUID.randomUUID().toString();

    // t = 0s: nothing buffered yet
    assertThat(publish(messageId, 0)).isNotNull();
    pause();
    // t = 2s: message 0 is still buffered (TTL 3s)
    assertRejectedAsDuplicate(messageId, 1);
    pause();
    // t = 4s: message 0 has expired and left the buffer
    assertThat(publish(messageId, 2)).isNotNull();
    pause();
    // t = 6s: message 2 is still buffered
    assertRejectedAsDuplicate(messageId, 3);

    // after the last accepted message's TTL plus 1s nothing can start any more instances
    await("instances started by messages with duplicateCounter 0 and 2")
        .pollDelay(TIME_TO_LIVE.plusSeconds(1))
        .pollInterval(Duration.ofSeconds(1))
        .atMost(Duration.ofSeconds(30))
        .untilAsserted(() -> {
          final List<StartedInstance> started = findStartedInstances(messageId);
          LOG.info("Started instances: {}", started);
          assertThat(started).extracting(StartedInstance::duplicateCounter).containsExactly(0, 2);
        });
  }

  private void pause() throws InterruptedException {
    Thread.sleep(PUBLISH_INTERVAL.toMillis()); // paces the publishes; not used to wait for results
  }

  private void assertRejectedAsDuplicate(final String messageId, final int duplicateCounter) {
    assertThatThrownBy(() -> publish(messageId, duplicateCounter))
        .isInstanceOfSatisfying(
            ClientHttpException.class, e -> assertThat(e.code()).isEqualTo(HTTP_CONFLICT));
  }

  /** Publishes the start message; throws the client's exception if the broker rejects it. */
  private PublishMessageResponse publish(final String messageId, final int duplicateCounter) {
    try {
      final PublishMessageResponse response =
          client
              .newPublishMessageCommand()
              .messageName(MESSAGE_NAME)
              .withoutCorrelationKey()
              .messageId(messageId)
              .timeToLive(TIME_TO_LIVE)
              .variables(
                  Map.of(
                      "testRunId", messageId,
                      "processExecutionDuration", PROCESS_EXECUTION_DURATION,
                      "duplicateCounter", duplicateCounter))
              .send()
              .join();
      LOG.info(
          "Message accepted, duplicateCounter={}, messageKey={}",
          duplicateCounter,
          response.getMessageKey());
      return response;
    } catch (final ClientHttpException e) {
      LOG.info("Message rejected, duplicateCounter={}, error={}", duplicateCounter, e.code());
      throw e;
    }
  }

  /** Variable values are filtered as JSON, so the string ID is quoted. */
  private List<StartedInstance> findStartedInstances(final String testRunId) {
    return client
        .newProcessInstanceSearchRequest()
        .filter(f ->
            f.processDefinitionId(PROCESS_ID)
                .variables(Map.of("testRunId", "\"" + testRunId + "\"")))
        .send()
        .join()
        .items()
        .stream()
        .map(pi -> new StartedInstance(pi.getProcessInstanceKey(), duplicateCounterOf(pi)))
        .sorted(Comparator.comparingInt(StartedInstance::duplicateCounter))
        .toList();
  }

  private int duplicateCounterOf(final ProcessInstance instance) {
    final String value =
        client
            .newVariableSearchRequest()
            .filter(f ->
                f.processInstanceKey(instance.getProcessInstanceKey()).name("duplicateCounter"))
            .send()
            .join()
            .items()
            .getFirst()
            .getValue();
    return Integer.parseInt(value);
  }

  private record StartedInstance(long processInstanceKey, int duplicateCounter) {}
}
