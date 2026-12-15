# CLAUDE.md

Example and test BPM applications for Camunda 8, built to follow Camunda's own rules and
best practices. The first topic is avoiding duplicate process instances started by message
start events. Treat every example as reference material other people will copy: correct and
minimal beats clever.

## Stack

- Java 21, Spring Boot 4.1.3, Maven wrapper (`./mvnw`, Maven 3.9.16)
- `io.camunda:camunda-spring-boot-starter` 8.10.13 (`${camunda.version}`)
- Tests: Camunda Process Test (CPT) `io.camunda:camunda-process-test-spring` (same version), JUnit 5
- Base package: `io.github.gandzala.avoidmessagestartduplicates`
- Local runtime: Camunda 8 Self-Managed, no auth. REST `http://localhost:8080`, gRPC `http://localhost:26500`

Keep the Spring Boot version aligned with the one the Camunda starter is built against. Ask
before adding any other dependency.

## Commands

```bash
./mvnw verify                          # build + all tests (CPT needs Docker running)
./mvnw test -Dtest=<TestClass>         # one test class
./mvnw spring-boot:run                 # run the app against the local cluster
```

Docker is available. CPT uses its default Testcontainers runtime; don't switch tests to the
remote runtime. If Docker isn't running, say so and stop rather than working around it.

## Ground rules

- **Verify Camunda facts before writing them down.** Camunda 8 changes quickly and training data
  mixes in Camunda 7 and Zeebe 1.x. Check message semantics, API names, FEEL functions, property
  names and version requirements with the Camunda docs MCP (`camunda-docs` skill or the
  `search_camunda_knowledge_sources` tool). Link the docs page in a code comment or README when an
  example depends on a non-obvious behaviour.
- **Camunda 8 only.** No Camunda 7 APIs (`RuntimeService`, `businessKey`, `@EnableProcessApplication`),
  no `zeebe-client-java`, no Zeebe Process Test (`@ZeebeSpringTest`, removed in 8.10). Use
  `CamundaClient`, `@JobWorker`, `@Deployment`, `@CamundaSpringProcessTest`.
- **Properties use the `camunda.client.*` prefix**, never the legacy `zeebe.client.*`.
- Prefer the Orchestration Cluster REST API paths of the client (the starter default).

## Project layout

```
src/main/resources/bpmn/<scenario>/*.bpmn     one folder per scenario
src/main/java/.../<scenario>/                 workers, starters, services for that scenario
src/test/java/.../<scenario>/*Test.java       CPT tests for that scenario
docs/<scenario>.md                            what it shows, why, and links to the Camunda docs
```

Each scenario stands alone: its own process IDs, message names and job types, so scenarios
never correlate with each other.

## BPMN modeling

Follow Camunda's best practices (docs.camunda.io > Best practices > Modeling):

- Model with Camunda Desktop Modeler conventions; never hand-edit IDs in the XML without keeping
  the DI section in sync. Prefer the `camunda-bpmn` skill and lint before committing.
- Set `modeler:executionPlatformVersion="8.10.0"` in the definitions.
- **IDs** (naming-technically-relevant-ids): `<Name>Process`, `StartEvent_<Name>`,
  `Message_<Name>` with name `Msg_<Name>`, `Task_<Name>`, `Gateway_<Name>`,
  `SequenceFlow_<Gateway><Answer>`, `BoundaryEvent_<Name>`, `Error_<Name>` with code
  `Err_<Name>`, `EndEvent_<Name>`.
- **Labels**: tasks are verb + object ("Check order"), events are object + past participle
  ("Order received"), gateways are questions ("Order valid?").
- Model beyond the happy path: errors, timeouts and cancellations are explicit in the diagram.
- Keep process data small: store references (IDs), not payloads.
- Job types are kebab-case and scenario-prefixed, for example `msd-check-order`.

## Workers and integration

- Use `@JobWorker` on Spring beans. Workers must be **idempotent**: a job can be delivered more
  than once.
- Business failures become BPMN errors (`throw CamundaError.bpmnError(...)`); technical failures
  throw an exception so the job retries and eventually raises an incident.
- Fetch only the variables you need (`fetchVariables` or method parameters with `@Variable`).

## Message start events and duplicates (core domain of this repo)

Verify against docs.camunda.io > Concepts > Messages before relying on any of this:

- A message with a **correlation key** does not start a new instance while an instance of the same
  process, started by a message with the same key, is active. With TTL > 0 the message is
  buffered and starts a new instance after the active one ends; with TTL = 0 it is discarded.
- An empty correlation key always starts a new instance.
- **Message ID** gives idempotent publishing: a message with the same name, correlation key and
  ID is rejected while an equal one is still buffered.
- Camunda 8.9+ **business ID** on process instances; 8.10 adds business ID on messages and
  optional cluster-wide uniqueness
  (`camunda.process-instance-creation.business-id-uniqueness-enabled`, rejects with
  `ALREADY_EXISTS` / HTTP 409). With uniqueness on, a blocked message start stays buffered until
  the ID is released or TTL expires.
- Each guarantee has a window (instance active, message buffered). Examples must say which
  window they rely on and test both inside and outside it.

## Testing with CPT

Follow docs.camunda.io > Best practices > Testing process definitions:

- `@SpringBootTest` + `@CamundaSpringProcessTest`; inject `CamundaClient` and
  `CamundaProcessTestContext`.
- Disable workers by default (`camunda.client.worker.defaults.enabled=false`) and enable or mock
  them per test (`processTestContext.mockJobWorker(...)`, `@MockitoBean` for services).
- Assert with `CamundaAssert` (`assertThat(processInstance).isCompleted()`,
  `hasCompletedElementsInOrder(...)`); select elements by ID (`byId`, `byElementId`).
- Use `processTestContext.increaseTime(...)` for timers instead of waiting.
- Cluster settings for a test (such as business ID uniqueness) go through
  `camunda.process-test.camunda-env-vars.*`.
- Search results are eventually consistent: wait with CPT assertions or Awaitility, never
  `Thread.sleep`.
- Aim for every BPMN element and every sequence flow covered at least once (CPT coverage report
  in `target/coverage-report`).
- Name tests by behaviour: `shouldNotStartSecondInstanceForSameCorrelationKey`.

## Code style

- Google Java Format (as Camunda's own repos use via Spotless). `final` locals and parameters
  where it helps reading.
- Records for message and variable payloads.
- No `@PostConstruct` or `CommandLineRunner` that talks to Camunda: CPT can't drive them
  per test. Start example traffic from a REST endpoint or a test instead.

## Commits

Conventional Commits (`feat:`, `fix:`, `test:`, `docs:`, `build:`, `refactor:`), no scope.
The header names the effect, the body explains why. Separate refactoring from behaviour changes.

## Ask first

- Adding dependencies or changing Spring Boot / Camunda versions
- Changing an existing scenario's process IDs, message names or job types
- Anything that deploys to or mutates a cluster other than the local one
