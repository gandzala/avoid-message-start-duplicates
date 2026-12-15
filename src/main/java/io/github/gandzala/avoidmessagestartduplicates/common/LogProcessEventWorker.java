package io.github.gandzala.avoidmessagestartduplicates.common;

import io.camunda.client.annotation.JobWorker;
import io.camunda.client.api.response.ActivatedJob;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Reusable worker that logs a process event with the process instance key.
 *
 * <p>Configure it per service task with task headers:
 *
 * <ul>
 *   <li>{@code event}: what happened, for example {@code process started}
 *   <li>{@code logVariables}: optional comma-separated variable names to include in the log line
 * </ul>
 *
 * <p>Logging is idempotent, so a job delivered twice only logs twice.
 */
@Component
public class LogProcessEventWorker {

  public static final String JOB_TYPE = "log-process-event";
  static final String HEADER_EVENT = "event";
  static final String HEADER_LOG_VARIABLES = "logVariables";

  private static final Logger LOG = LoggerFactory.getLogger(LogProcessEventWorker.class);

  @JobWorker(type = JOB_TYPE)
  public void logProcessEvent(final ActivatedJob job) {
    final Map<String, String> headers = job.getCustomHeaders();
    final String event = headers.getOrDefault(HEADER_EVENT, job.getElementId());
    final Map<String, Object> variables = selectVariables(job, headers.get(HEADER_LOG_VARIABLES));

    LOG.info(
        "{} ({}/{}): processInstanceKey={}, variables={}",
        event,
        job.getBpmnProcessId(),
        job.getElementId(),
        job.getProcessInstanceKey(),
        variables);
  }

  private static Map<String, Object> selectVariables(
      final ActivatedJob job, final String variableNames) {
    final Map<String, Object> selected = new LinkedHashMap<>();
    if (variableNames == null || variableNames.isBlank()) {
      return selected;
    }
    final Map<String, Object> all = job.getVariablesAsMap();
    Arrays.stream(variableNames.split(","))
        .map(String::trim)
        .filter(name -> !name.isEmpty())
        .forEach(name -> selected.put(name, all.get(name)));
    return selected;
  }
}
