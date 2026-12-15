package io.github.gandzala.avoidmessagestartduplicates;

import io.camunda.client.annotation.Deployment;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
@Deployment(resources = "classpath*:/bpmn/**/*.bpmn")
public class AvoidMessageStartDuplicatesApplication {

  public static void main(final String[] args) {
    SpringApplication.run(AvoidMessageStartDuplicatesApplication.class, args);
  }
}
