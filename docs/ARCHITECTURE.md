# IncidentOps — Arquitetura do Sistema

Este documento descreve a arquitetura implementada do MVP do **IncidentOps**, refletindo fielmente os pacotes, entidades, consultas JPA, parsing de runbooks e contratos MCP presentes no código-fonte.

- Especificação funcional e contratos JSON completos: [`docs/SPEC.md`](SPEC.md)
- Guia operacional e de uso local: [`README.md`](../README.md)

---

## 1. Arquitetura de Componentes e Camadas

O servidor expõe uma única superfície funcional via **Model Context Protocol (MCP)** sobre **Streamable HTTP síncrono** (`POST /mcp`), mantendo toda lógica de negócio, persistência e ranqueamento 100% determinística em Java 21 (sem chamadas externas a LLMs).

```mermaid
flowchart TD
    subgraph Client["Clientes MCP"]
        IDE["Antigravity IDE"]
        Inspector["MCP Inspector"]
    end

    subgraph Transport["Transporte MCP — Spring AI 1.1.8 WebMVC"]
        SseFilter["McpSseHeaderFlushFilter (flush headers GET /mcp SSE)"]
        Endpoint["Endpoint /mcp (STREAMABLE + SYNC)"]
    end

    subgraph McpLayer["Camada MCP (com.incidentops.mcp)"]
        RunbookTools["RunbookMcpTools (2 tools)"]
        IncidentTools["IncidentMcpTools (6 tools)"]
        Executor["McpToolExecutor (CallToolResult + JSON + isError)"]
        Dtos["MCP DTOs — 10 records imutaveis (mcp.dto)"]
    end

    subgraph ServiceLayer["Camada de Servico (com.incidentops.service)"]
        IncidentSvc["IncidentService (@Transactional + IncidentModels)"]
        RunbookSvc["RunbookService (scoring + leitura sob demanda)"]
        Parser["RunbookParser (SnakeYAML SafeConstructor)"]
        Normalizer["TextNormalizer (normalizeAction + tokenize)"]
    end

    subgraph PersistenceLayer["Camada de Persistencia (com.incidentops.repository)"]
        IncRepo["IncidentRepository (paginacao em 2 etapas)"]
        DiagRepo["DiagnosticEntryRepository (deteccao duplicata + GROUP BY)"]
    end

    subgraph Storage["Armazenamento Local"]
        H2["H2 Database (./data/incidentops ou mem em testes)"]
        RunbookFiles["Pasta local ./runbooks/*.md (RunbookProperties)"]
    end

    IDE -->|"JSON-RPC 2.0 + Mcp-Session-Id"| SseFilter
    Inspector -->|"JSON-RPC 2.0 + Mcp-Session-Id"| SseFilter
    SseFilter --> Endpoint

    Endpoint --> RunbookTools
    Endpoint --> IncidentTools

    RunbookTools --> Executor
    IncidentTools --> Executor
    RunbookTools --> Dtos
    IncidentTools --> Dtos
    RunbookTools --> RunbookSvc
    IncidentTools --> IncidentSvc

    IncidentSvc --> Normalizer
    IncidentSvc --> IncRepo
    IncidentSvc --> DiagRepo

    RunbookSvc --> Parser
    RunbookSvc --> Normalizer
    RunbookSvc --> RunbookFiles

    IncRepo --> H2
    DiagRepo --> H2
```

### Mapeamento de Pacotes Reais (`src/main/java/com/incidentops/`)

| Pacote | Componentes Principais | Responsabilidade |
| :--- | :--- | :--- |
| `com.incidentops` | `IncidentOpsApplication` | Bootstrap Spring Boot e `@EnableConfigurationProperties(RunbookProperties.class)` |
| `com.incidentops.config` | `RunbookProperties`, `McpSseHeaderFlushFilter` | Bind de `incidentops.runbooks.dir` (default `./runbooks`) e flush imediato dos headers HTTP (`200 OK` / `text/event-stream`) no stream assíncrono `GET /mcp` |
| `com.incidentops.domain` | `Incident`, `DiagnosticEntry`, `IncidentSeverity`, `IncidentStatus`, `DiagnosticResult`, `ErrorCode`, `IncidentOpsException` | Entidades JPA, invariantes de tamanho/validação e máquina de estados determinística |
| `com.incidentops.repository` | `IncidentRepository`, `DiagnosticEntryRepository` | Queries JPQL otimizadas para paginação, fetch de tags, agregação `GROUP BY` e busca de duplicatas |
| `com.incidentops.service` | `IncidentService`, `IncidentModels`, `RunbookService`, `RunbookParser`, `RunbookDocument`, `RunbookSearchResult`, `TextNormalizer` | Regras de negócio transacionais, materialização de DTOs internos, parsing YAML seguro e scoring determinístico |
| `com.incidentops.mcp` | `McpToolExecutor`, `RunbookMcpTools`, `IncidentMcpTools` | Registro das 8 `@McpTool` e conversão padronizada para `McpSchema.CallToolResult` |
| `com.incidentops.mcp.dto` | 10 `record`s de resposta | Contratos JSON públicos imutáveis (Seção 5.3 da `SPEC.md`) |

---

## 2. Modelo de Domínio, Tabelas, Enums e Índices

O domínio é composto por **2 entidades JPA** (`Incident` e `DiagnosticEntry`) e 1 tabela auxiliar `@ElementCollection` (`incident_tags`).

```mermaid
erDiagram
    INCIDENTS {
        BIGINT id PK "IDENTITY"
        VARCHAR_200 title "NOT NULL"
        VARCHAR_4000 description "NOT NULL"
        VARCHAR_120 service_name "NOT NULL"
        VARCHAR_20 severity "ENUM STRING: CRITICAL | HIGH | MEDIUM | LOW"
        VARCHAR_20 status "ENUM STRING: OPEN | INVESTIGATING | RESOLVED"
        VARCHAR_150 error_code "NULLABLE"
        VARCHAR_2000 root_cause "NULLABLE (obrigatorio ao resolver)"
        VARCHAR_4000 resolution_summary "NULLABLE (obrigatorio ao resolver)"
        TIMESTAMP created_at "NOT NULL, UTC, updatable=false"
        TIMESTAMP updated_at "NOT NULL, UTC"
        TIMESTAMP resolved_at "NULLABLE, UTC"
    }

    INCIDENT_TAGS {
        BIGINT incident_id FK "FK -> incidents.id"
        VARCHAR_100 tag "NOT NULL, lowercase + trim"
    }

    DIAGNOSTIC_ENTRIES {
        BIGINT id PK "IDENTITY"
        BIGINT incident_id FK "NOT NULL, FK -> incidents.id"
        VARCHAR_1000 hypothesis "NOT NULL"
        VARCHAR_1000 action_taken "NOT NULL"
        VARCHAR_1000 normalized_action "NOT NULL (TextNormalizer.normalizeAction)"
        VARCHAR_20 result "ENUM STRING: CONFIRMED | RULED_OUT | INCONCLUSIVE"
        VARCHAR_4000 evidence "NULLABLE"
        TIMESTAMP created_at "NOT NULL, UTC, updatable=false"
    }

    INCIDENTS ||--o{ INCIDENT_TAGS : "has tags (@ElementCollection LAZY)"
    INCIDENTS ||--o{ DIAGNOSTIC_ENTRIES : "has diagnostic history"
```

### Índices Declarados no Schema (`DiagnosticEntry`)

| Índice | Tabela | Colunas | Finalidade |
| :--- | :--- | :--- | :--- |
| `idx_diag_incident_norm_action` | `diagnostic_entries` | `(incident_id, normalized_action)` | Lookup rápido em `findFirstByIncidentIdAndNormalizedActionOrderByCreatedAtDescIdDesc` para bloqueio determinístico de diagnósticos repetidos |
| `idx_diag_incident_created_at` | `diagnostic_entries` | `(incident_id, created_at)` | Leitura cronológica crescente em `findByIncidentIdOrderByCreatedAtAscIdAsc` |

### Enums de Domínio (`com.incidentops.domain`)

- **`IncidentSeverity`**: `CRITICAL`, `HIGH`, `MEDIUM`, `LOW` (parsing case-insensitive via `IncidentSeverity.parse`).
- **`IncidentStatus`**: `OPEN` → `INVESTIGATING` → `RESOLVED` (estado terminal imutável; `OPEN` também pode ir diretamente para `RESOLVED`).
- **`DiagnosticResult`**: `CONFIRMED`, `RULED_OUT`, `INCONCLUSIVE` (parsing case-insensitive via `DiagnosticResult.parse`).
- **`ErrorCode`**: `VALIDATION_ERROR`, `INCIDENT_NOT_FOUND`, `INCIDENT_ALREADY_RESOLVED`, `DUPLICATE_DIAGNOSTIC`, `RUNBOOK_NOT_FOUND`.

---

## 3. Sequência de um Fluxo Completo de Triagem

O diagrama abaixo ilustra um ciclo ponta a ponta via Streamable HTTP (`/mcp`), incluindo a proteção determinística contra diagnósticos repetidos (`[DUPLICATE_DIAGNOSTIC]`) e a reexecução intencional com `allowRepeat=true`.

```mermaid
sequenceDiagram
    actor Client as Cliente MCP (Antigravity / Inspector)
    participant MCP as Endpoint /mcp (Streamable HTTP)
    participant Tools as RunbookMcpTools / IncidentMcpTools
    participant Exec as McpToolExecutor
    participant Svc as RunbookService / IncidentService
    participant Store as H2 Database / ./runbooks

    Client->>MCP: POST /mcp (initialize)
    MCP-->>Client: 200 OK + Header Mcp-Session-Id
    Client->>MCP: POST /mcp (notifications/initialized)
    MCP-->>Client: 202 Accepted

    Client->>MCP: tools/call search_runbooks(query, serviceName, errorCode)
    MCP->>Tools: searchRunbooks(...)
    Tools->>Exec: execute("search_runbooks", ...)
    Exec->>Svc: RunbookService.searchRunbooks(...)
    Svc->>Store: Leitura direta ./runbooks/*.md (SafeConstructor)
    Svc-->>Exec: RunbookSearchResponse (metadados + score)
    Exec-->>Client: CallToolResult(isError=false, JSON)

    Client->>MCP: tools/call get_runbook(runbookId)
    MCP->>Tools: getRunbook(runbookId)
    Tools->>Exec: execute("get_runbook", ...)
    Exec->>Svc: RunbookService.getRunbook(runbookId)
    Svc->>Store: Valida ^[a-z0-9-]+$ + toRealPath() + parse
    Svc-->>Exec: RunbookDetailResponse (conteudo Markdown completo)
    Exec-->>Client: CallToolResult(isError=false, JSON)

    Client->>MCP: tools/call create_incident(...)
    MCP->>Tools: createIncident(...)
    Tools->>Exec: execute("create_incident", ...)
    Exec->>Svc: IncidentService.createIncident(...)
    Svc->>Store: INSERT incidents (status=OPEN) + incident_tags
    Svc-->>Exec: IncidentSummaryResponse (id=1, status=OPEN)
    Exec-->>Client: CallToolResult(isError=false, JSON)

    Client->>MCP: tools/call record_diagnostic_entry(id=1, action="Check CPU!", result="RULED_OUT")
    MCP->>Tools: recordDiagnosticEntry(...)
    Tools->>Exec: execute("record_diagnostic_entry", ...)
    Exec->>Svc: IncidentService.recordDiagnosticEntry(...)
    Svc->>Store: INSERT diagnostic_entries + UPDATE status=INVESTIGATING
    Svc-->>Exec: RecordDiagnosticResponse (statusTransitioned=true)
    Exec-->>Client: CallToolResult(isError=false, JSON)

    Note over Client,Store: Protecao deterministica contra repeticao de diagnostico
    Client->>MCP: tools/call record_diagnostic_entry(id=1, action=" check cpu? ", allowRepeat=false)
    MCP->>Tools: recordDiagnosticEntry(...)
    Tools->>Exec: execute("record_diagnostic_entry", ...)
    Exec->>Svc: TextNormalizer.normalizeAction -> "check cpu"
    Svc->>Store: Busca por (incident_id=1, normalized_action="check cpu")
    Store-->>Svc: Encontra entrada anterior (id, actionTaken, result=RULED_OUT)
    Svc-->>Exec: lanca IncidentOpsException(DUPLICATE_DIAGNOSTIC)
    Exec-->>Client: CallToolResult(isError=true, "[DUPLICATE_DIAGNOSTIC] ... allowRepeat=true")

    Note over Client,Store: Override intencional com allowRepeat=true
    Client->>MCP: tools/call record_diagnostic_entry(id=1, action=" check cpu? ", allowRepeat=true)
    MCP->>Tools: recordDiagnosticEntry(...)
    Tools->>Exec: execute("record_diagnostic_entry", ...)
    Exec->>Svc: Ignora bloqueio de duplicata e registra nova tentativa
    Svc->>Store: INSERT diagnostic_entries (mantem INVESTIGATING)
    Svc-->>Exec: RecordDiagnosticResponse (statusTransitioned=false)
    Exec-->>Client: CallToolResult(isError=false, JSON)

    Client->>MCP: tools/call resolve_incident(id=1, rootCause, resolutionSummary)
    MCP->>Tools: resolveIncident(...)
    Tools->>Exec: execute("resolve_incident", ...)
    Exec->>Svc: IncidentService.resolveIncident(...)
    Svc->>Store: UPDATE incidents (status=RESOLVED, resolved_at=now)
    Svc-->>Exec: IncidentDetailResponse (status=RESOLVED + historico)
    Exec-->>Client: CallToolResult(isError=false, JSON)
```

---

## 4. Decisões Arquiteturais (ADRs)

| ID | Decisão | Implementação no Código | Justificativa Técnica |
| :--- | :--- | :--- | :--- |
| **ADR-01** | Transporte MCP `STREAMABLE` + `SYNC` em `/mcp` | `spring-ai-starter-mcp-server-webmvc` com `protocol: STREAMABLE` e `type: SYNC` em `application.yml`, complementado por `McpSseHeaderFlushFilter` | Compatível com Antigravity IDE e MCP Inspector. Evita HTTP+SSE legado (depreciado) e evita STDIO (que gera conflitos de lock no arquivo H2 e poluição de `stdout` por logs). O modo `SYNC` alinha-se ao modelo bloqueante de Spring WebMVC + JPA, e o `McpSseHeaderFlushFilter` força `flushBuffer()` quando `GET /mcp` abre o stream SSE assíncrono sem bytes iniciais, evitando que o Tomcat retenha os headers indefinidamente e bloqueie clientes MCP. |
| **ADR-02** | Backend 100% determinístico (sem LLM externo) | `Incident`, `TextNormalizer`, `IncidentService.scoreResolvedIncident`, `RunbookService.scoreRunbook` | Garante previsibilidade, testes reproduzíveis em milissegundos, custo zero de inferência no servidor e ausência de chaves de API no backend. A IA atua exclusivamente como cliente MCP. |
| **ADR-03** | `open-in-view: false`, paginação em 2 etapas e `GROUP BY` | `application.yml`, `IncidentService.listOpenIncidents`, `IncidentRepository.findOpenIncidentIds` + `findAllWithTagsByIdIn`, `DiagnosticEntryRepository.countByIncidentIds` | Evita manter conexões JDBC abertas fora de `@Transactional` e impede vazamento de entidades JPA para a camada MCP. A paginação em 2 etapas (IDs ordenados via `CASE` no banco → `LEFT JOIN FETCH i.tags` apenas para os IDs da página) evita `HHH90003004` (paginação em memória), enquanto a contagem em lote via `GROUP BY` elimina consultas N+1. |
| **ADR-04** | Parsing seguro com `SafeConstructor` e leitura direta do disco | `RunbookParser` (`new Yaml(new SafeConstructor(new LoaderOptions()))`) e `RunbookService` (`^[a-z0-9-]+$`, `normalize()`, `toRealPath()`) | Bloqueia desserialização arbitrária em YAML e previne *path traversal* (inclusive via symlinks/case mismatch). Ler direto do disco a cada chamada permite adicionar/editar runbooks `.md` sem reiniciar o servidor, ignorando arquivos corrompidos com log `WARN` sem afetar os demais. |
| **ADR-05** | Envelope único `CallToolResult` via `McpToolExecutor` | `McpToolExecutor.execute(...)` usado por todas as 8 tools em `RunbookMcpTools` e `IncidentMcpTools` | Centraliza serialização JSON com o `ObjectMapper` do Spring e garante o contrato MCP: erros de domínio (`IncidentOpsException`) retornam `isError: true` com um único `TextContent` `[CODE] message` (sem duplicação de prefixo nem stack trace), e erros inesperados são logados no servidor retornando `[INTERNAL_ERROR]` limpo. |
| **ADR-06** | Separação de perfis e isolamento total de testes | `application.yml` (`h2.console.enabled=false`, `./data/incidentops`), `application-dev.yml` (`h2.console.enabled=true`), `application-test.yml` (`jdbc:h2:mem:incidentops-test`, `create-drop`) | Mantém `/h2-console` fechado por padrão e evita qualquer colisão entre testes automatizados e o banco local (`./data/`) ou os runbooks reais (`./runbooks/`), usando H2 em memória e `@TempDir`. |
