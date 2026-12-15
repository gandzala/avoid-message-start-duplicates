# avoid-message-start-duplicates

Example and test applications for Camunda 8 showing how to avoid duplicate process
instances started by message start events.

Stack: Java 21, Spring Boot 4.1.3, Camunda Spring Boot Starter 8.10.13, Camunda Process
Test (CPT), Maven wrapper. See [CLAUDE.md](CLAUDE.md) for conventions.

## Build and test

```bash
./mvnw verify            # build, Spotless check and CPT tests (needs Docker running)
./mvnw spotless:apply    # format code with Google Java Format
./mvnw spring-boot:run   # run against a local Camunda 8 cluster
```

The app expects a local Camunda 8 Self-Managed cluster without auth (REST
`http://localhost:8080`, gRPC `http://localhost:26500`), for example Camunda 8 Run.

## Layout

```
src/main/resources/bpmn/<scenario>/   BPMN models per scenario
src/main/java/.../<scenario>/         workers and services
src/test/java/.../<scenario>/         CPT tests
docs/<scenario>.md                    explanation and links to the Camunda docs
```

## One-time machine setup (for Claude Code)

```bash
npm install -g @camunda8/cli   # c8ctl, needs Node 22.18+; used by the Camunda skills
```

The official Camunda skills plugin is declared in `.claude/settings.json`; Claude Code
offers to install it when you trust the repo folder. `.mcp.json` adds the Camunda Docs MCP
and the local cluster MCP (`http://localhost:8080/mcp/cluster`).
