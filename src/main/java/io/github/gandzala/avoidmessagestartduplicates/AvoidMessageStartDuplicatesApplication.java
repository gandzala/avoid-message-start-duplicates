package io.github.gandzala.avoidmessagestartduplicates;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
// Add @Deployment(resources = "classpath*:/bpmn/**/*.bpmn") together with the first BPMN file:
// the starter fails at startup when the pattern matches no resources.
public class AvoidMessageStartDuplicatesApplication {

  public static void main(final String[] args) {
    SpringApplication.run(AvoidMessageStartDuplicatesApplication.class, args);
  }
}
