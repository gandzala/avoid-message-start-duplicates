package io.github.gandzala.avoidmessagestartduplicates.basicmessagestart;

import static io.camunda.process.test.api.CamundaAssert.assertThatProcessInstance;
import static io.camunda.process.test.api.assertions.ProcessInstanceSelectors.byKey;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import io.camunda.client.CamundaClient;
import io.camunda.client.api.command.ClientHttpException;
import io.camunda.client.api.response.CorrelateMessageResponse;
import io.camunda.client.api.response.PublishMessageResponse;
import io.camunda.client.api.search.response.ProcessInstance;
import io.camunda.process.test.api.CamundaSpringProcessTest;
import java.time.Duration;
import java.time.OffsetDateTime;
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
 * Sends the same start message several times, 2s apart in real time, and counts the process
 * instances it starts.
 */
@SpringBootTest(
    properties = {
      "camunda.client.worker.override.log-process-event.enabled=true",
      "camunda.process-test.camunda-env-vars.CAMUNDA_PROCESSING_ENGINE_MESSAGES_TTLCHECKERINTERVAL=PT0.5S"
    })
@CamundaSpringProcessTest
class BasicMessageStartProcessTest {

  private static final Logger LOG = LoggerFactory.getLogger(BasicMessageStartProcessTest.class);

  private static final String PROCESS_ID = "BasicMessageStartProcess";
  private static final String MESSAGE_NAME = "Msg_BasicMessageStart";

  private static final Duration PUBLISH_INTERVAL = Duration.ofSeconds(2);
  private static final Duration TIME_TO_LIVE = Duration.ofSeconds(3);
  private static final Duration PROCESS_EXECUTION_DURATION = Duration.ofSeconds(5);

  @Autowired private CamundaClient client;

  /**
   * Publish, no correlation key, same message ID. A message is rejected while a message with the
   * same name, correlation key and message ID is still buffered, so only the TTL window
   * deduplicates. See https://docs.camunda.io/docs/components/concepts/messages/#message-uniqueness
   *
   * <p>An expired message leaves the buffer only when the broker's message TTL checker runs, every
   * minute by default, and keeps blocking its message ID until then. The test runs the checker
   * every 500 ms so that the buffer window matches the TTL closely.
   */
  @Test
  void shouldStartTwoInstancesForFourDuplicatePublishedMessages() throws InterruptedException {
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
          // message 2 started a second instance while the first was still running: message ID
          // uniqueness only looks at the buffer, never at running instances
          final StartedInstance first = started.get(0);
          final StartedInstance second = started.get(1);
          assertThat(first.endDate()).as("first instance end date").isNotNull();
          assertThat(second.startDate()).isBefore(first.endDate());
        });
  }

  /**
   * Correlate, same correlation key. Correlate never buffers a message. While an instance started
   * by a message with the same key is active, the message start event does not start another one,
   * so correlate rejects the message with 404 and it is gone. Once that instance has ended, the key
   * starts a new instance again. See
   * https://docs.camunda.io/docs/components/modeler/bpmn/message-events/#message-correlation and
   * https://docs.camunda.io/docs/apis-tools/orchestration-cluster-api-rest/specifications/correlate-message/
   */
  @Test
  void shouldRejectCorrelatedMessagesWhileInstanceWithSameCorrelationKeyIsActive()
      throws InterruptedException {
    // one random correlation key for all five messages; it doubles as test run ID
    final String correlationKey = UUID.randomUUID().toString();

    // t = 0s: no instance with this correlation key is active
    final Long first = correlate(correlationKey, 0).getProcessInstanceKey();
    assertThat(first).isNotNull();
    pause();
    // t = 2s and t = 4s: the first instance is still active (it runs about 5s)
    assertNotCorrelated(correlationKey, 1);
    pause();
    assertNotCorrelated(correlationKey, 2);
    pause();
    // t = 6s: the first instance has ended, so the key is free again
    assertThatProcessInstance(byKey(first)).isCompleted();
    final Long second = correlate(correlationKey, 3).getProcessInstanceKey();
    assertThat(second).isNotNull().isNotEqualTo(first);
    pause();
    // t = 8s: the second instance is active
    assertNotCorrelated(correlationKey, 4);

    await("instances started by messages with duplicateCounter 0 and 3")
        .pollInterval(Duration.ofSeconds(1))
        .atMost(Duration.ofSeconds(30))
        .untilAsserted(() -> {
          final List<StartedInstance> started = findStartedInstances(correlationKey);
          LOG.info("Started instances: {}", started);
          assertThat(started).extracting(StartedInstance::duplicateCounter).containsExactly(0, 3);
        });
  }

  private void pause() throws InterruptedException {
    Thread.sleep(PUBLISH_INTERVAL.toMillis()); // paces the publishes; not used to wait for results
  }

  private void assertRejectedAsDuplicate(final String messageId, final int duplicateCounter) {
    assertThatThrownBy(() -> publish(messageId, duplicateCounter))
        .isInstanceOfSatisfying(
            ClientHttpException.class, e -> assertThat(e.code()).isEqualTo(409));
  }

  private void assertNotCorrelated(final String correlationKey, final int duplicateCounter) {
    assertThatThrownBy(() -> correlate(correlationKey, duplicateCounter))
        .isInstanceOfSatisfying(
            ClientHttpException.class, e -> assertThat(e.code()).isEqualTo(404));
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
              .variables(variables(messageId, duplicateCounter))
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

  /** Correlates the start message; throws the client's exception if the broker rejects it. */
  private CorrelateMessageResponse correlate(
      final String deduplicationKey, final int duplicateCounter) {
    try {
      final CorrelateMessageResponse response =
          client
              .newCorrelateMessageCommand()
              .messageName(MESSAGE_NAME)
              .correlationKey(deduplicationKey)
              .variables(variables(deduplicationKey, duplicateCounter))
              .send()
              .join();
      LOG.info(
          "Message correlated, duplicateCounter={}, processInstanceKey={}",
          duplicateCounter,
          response.getProcessInstanceKey());
      return response;
    } catch (final ClientHttpException e) {
      LOG.info("Message rejected, duplicateCounter={}, error={}", duplicateCounter, e.code());
      throw e;
    }
  }

  private static Map<String, Object> variables(final String testRunId, final int duplicateCounter) {
    return Map.of(
        "testRunId", testRunId,
        "processExecutionDuration", PROCESS_EXECUTION_DURATION.toString(),
        "duplicateCounter", duplicateCounter);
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
        .map(pi ->
            new StartedInstance(
                pi.getProcessInstanceKey(),
                duplicateCounterOf(pi),
                pi.getStartDate(),
                pi.getEndDate()))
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

  /** {@code endDate} is null while the instance is still running. */
  private record StartedInstance(
      long processInstanceKey,
      int duplicateCounter,
      OffsetDateTime startDate,
      OffsetDateTime endDate) {}
}
