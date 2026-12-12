# IncidentOps — Especificação Técnica do MVP

> **Status:** Aprovado  
> **Escopo:** Servidor MCP local 100% determinístico para triagem de incidentes de software, registro de histórico de diagnósticos e consulta a runbooks técnicos em Markdown.

---

## 1. Visão Geral e Princípios de Arquitetura

O **IncidentOps** é um servidor **Model Context Protocol (MCP)** local construído em Java 21 + Spring Boot + Spring AI + H2 Database.

### Princípios Obrigatórios
1. **100% determinístico no backend:** Toda persistência, validação de máquina de estados, normalização de texto, detecção de diagnósticos repetidos, leitura de runbooks e ranqueamento de busca é implementada em código Java puro e determinístico.
2. **Sem LLM nem API keys no backend:** O backend não realiza nenhuma chamada externa a modelos de linguagem. A IA atua exclusivamente como **cliente MCP** consumindo as ferramentas expostas.
3. **Sem REST API de negócio no MVP:** A única superfície funcional exposta é o endpoint MCP (`/mcp`). O H2 Console (`/h2-console`) é exposto apenas quando o perfil `dev` é ativado explicitamente.
4. **Carregamento progressivo de contexto:** Ferramentas de busca/listagem retornam payloads enxutos e paginados por `limit`, evitando poluir a janela de contexto do cliente MCP.

### Clientes MCP Alvo no MVP
- **Antigravity IDE** (cliente principal).
- **MCP Inspector** (validação e testes isolados das ferramentas localmente).

---

## 2. Stack Tecnológica, Versões e Build

| Componente | Definição |
| :--- | :--- |
| **Linguagem** | Java 21 (LTS) |
| **Framework** | Spring Boot `3.5.16` (`spring-boot-starter-parent`) |
| **Spring AI** | `1.1.8` (`spring-ai-bom` via Maven Central) |
| **Starter MCP** | `org.springframework.ai:spring-ai-starter-mcp-server-webmvc` |
| **Transporte MCP** | Streamable HTTP (`spring.ai.mcp.server.protocol=STREAMABLE`, `spring.ai.mcp.server.type=SYNC`) |
| **Endpoint MCP** | `http://localhost:8080/mcp` (porta configurável via `server.port`, default `8080`) |
| **Persistência** | Spring Data JPA + H2 Database (arquivo local) |
| **Parsing YAML** | SnakeYAML (embutido no Spring Boot) usando `SafeConstructor` |
| **Build** | Maven com **Maven Wrapper (`mvnw` e `mvnw.cmd`)** versionado no repositório |
| **Coordenadas Maven** | `groupId = com.incidentops`, `artifactId = incidentops` |
| **Pacote base Java** | `com.incidentops` |

> **Decisões explícitas de transporte:**
> - **Não** usar HTTP+SSE legado (depreciado no Spring AI e incompatível com o requisito do Antigravity).
> - **Não** usar STDIO no MVP (evita conflitos de lock no arquivo H2 e interferência de logs em `stdout`).
> - Usar `type=SYNC` por compatibilidade direta com Spring WebMVC e Spring Data JPA bloqueante.

---

## 3. Persistência Local, Perfis e Configuração

### Banco de Dados H2
- **URL local (execução padrão e `dev`):** `jdbc:h2:file:./data/incidentops`
- **Diretório de dados:** `./data/` deve estar listado no `.gitignore` para nunca versionar o banco local.
- **Evolução de schema no MVP:** `spring.jpa.hibernate.ddl-auto=update` em execução local.
- **Testes automatizados:** H2 em memória (`jdbc:h2:mem:incidentops-test;DB_CLOSE_DELAY=-1`) com `spring.jpa.hibernate.ddl-auto=create-drop`.

### Perfis Spring
- **Perfil padrão (`application.yml`):**
  - Endpoint MCP ativo em `/mcp`.
  - H2 Console **desabilitado** (`spring.h2.console.enabled=false`).
  - `incidentops.runbooks.dir=./runbooks`.
- **Perfil `dev` (`application-dev.yml`):**
  - Ativado apenas explicitamente (ex.: `./mvnw spring-boot:run -Dspring-boot.run.profiles=dev`).
  - Habilita H2 Console em `/h2-console` (`spring.h2.console.enabled=true`) para inspeção visual das tabelas locais.

### Propriedades Principais de Referência
```yaml
server:
  port: 8080

spring:
  application:
    name: incidentops
  datasource:
    url: jdbc:h2:file:./data/incidentops
    driver-class-name: org.h2.Driver
    username: sa
    password: ""
  jpa:
    hibernate:
      ddl-auto: update
    open-in-view: false
  h2:
    console:
      enabled: false
  ai:
    mcp:
      server:
        name: incidentops
        version: 0.1.0
        protocol: STREAMABLE
        type: SYNC

incidentops:
  runbooks:
    dir: ./runbooks
```

---

## 4. Modelo de Dados e Regras de Negócio

O domínio possui exatamente **2 entidades JPA** (`Incident` e `DiagnosticEntry`), além da tabela auxiliar gerenciada por `@ElementCollection` para armazenar as `tags` de `Incident`.

### 4.1 Entidade `Incident` (tabela `incidents`)

| Campo | Tipo Java | Obrigatório | Observações / Constraints |
| :--- | :--- | :---: | :--- |
| `id` | `Long` | Sim | PK auto-incrementada (`GenerationType.IDENTITY`: `1`, `2`, `3`...) |
| `title` | `String` | Sim | Não vazio (`trim`), máx. 200 caracteres |
| `description` | `String` | Sim | Não vazio (`trim`), texto longo (`@Column(length = 4000)`) |
| `serviceName` | `String` | Sim | Não vazio (`trim`), máx. 120 caracteres |
| `severity` | `IncidentSeverity` | Sim | Enum armazenado como `STRING`: `CRITICAL`, `HIGH`, `MEDIUM`, `LOW` |
| `status` | `IncidentStatus` | Sim | Enum armazenado como `STRING`: `OPEN`, `INVESTIGATING`, `RESOLVED` |
| `errorCode` | `String` | Não | Opcional (`trim`), ex.: `SQLTransientConnectionException`, `HTTP_401`, máx. 150 caracteres |
| `tags` | `Set<String>` | Não | `@ElementCollection` (tabela `incident_tags`); cada tag normalizada em `lowercase` + `trim`, ignorando vazias e duplicatas |
| `rootCause` | `String` | Condicional | `null` até resolução; obrigatório (não vazio) ao resolver, máx. 2000 caracteres |
| `resolutionSummary` | `String` | Condicional | `null` até resolução; obrigatório (não vazio) ao resolver, máx. 4000 caracteres |
| `createdAt` | `Instant` | Sim | Preenchido automaticamente na criação (UTC) |
| `updatedAt` | `Instant` | Sim | Atualizado na criação e em cada mutação de estado (UTC) |
| `resolvedAt` | `Instant` | Condicional | `null` até resolução; preenchido na transição para `RESOLVED` (UTC) |

### 4.2 Entidade `DiagnosticEntry` (tabela `diagnostic_entries`)

| Campo | Tipo Java | Obrigatório | Observações / Constraints |
| :--- | :--- | :---: | :--- |
| `id` | `Long` | Sim | PK auto-incrementada (`GenerationType.IDENTITY`) |
| `incident` | `Incident` | Sim | `@ManyToOne(fetch = LAZY)`, FK `incident_id` obrigatória |
| `hypothesis` | `String` | Sim | O que estava sendo verificado/testado (não vazio, máx. 1000 caracteres) |
| `actionTaken` | `String` | Sim | Teste, consulta ou verificação executada (não vazio, máx. 1000 caracteres) |
| `normalizedAction` | `String` | Sim | Forma normalizada determinística de `actionTaken`, persistida para comparação e auditoria |
| `result` | `DiagnosticResult` | Sim | Enum `STRING`: `CONFIRMED`, `RULED_OUT`, `INCONCLUSIVE` |
| `evidence` | `String` | Não | Evidência, trecho de log ou observação resumida (máx. 4000 caracteres) |
| `createdAt` | `Instant` | Sim | Timestamp UTC da tentativa |

### 4.3 Máquina de Estados de `Incident`

```mermaid
stateDiagram-v2
    [*] --> OPEN : create_incident
    OPEN --> INVESTIGATING : primeiro record_diagnostic_entry
    INVESTIGATING --> INVESTIGATING : novos record_diagnostic_entry
    OPEN --> RESOLVED : resolve_incident
    INVESTIGATING --> RESOLVED : resolve_incident
    RESOLVED --> [*] : estado terminal (imutável)
```

Regras determinísticas de transição:
1. Todo incidente nasce com `status = OPEN`.
2. Ao registrar o primeiro `DiagnosticEntry` em um incidente `OPEN`, o status transita automaticamente para `INVESTIGATING` e `updatedAt` é atualizado.
3. Um incidente em `OPEN` ou `INVESTIGATING` pode ser resolvido via `resolve_incident`, desde que `rootCause` e `resolutionSummary` não estejam vazios; o sistema define `status = RESOLVED`, `resolvedAt = now` e `updatedAt = now`.
4. **`RESOLVED` é estado terminal no MVP:**
   - Não existe reabertura nem status intermediários (`MITIGATED`, `CLOSED`).
   - Qualquer tentativa de chamar `record_diagnostic_entry` ou `resolve_incident` em um incidente já `RESOLVED` falha deterministicamente com `[INCIDENT_ALREADY_RESOLVED]`.

### 4.4 Regra Determinística Contra Repetição de Diagnósticos

1. **Função de normalização de `actionTaken` (`normalizeAction`):**
   - Aplica `trim()`.
   - Converte para minúsculas com `Locale.ROOT`.
   - Remove pontuação básica substituindo caracteres de pontuação comuns (`.,;:!?'"()[]{}-_/\\`) por espaço.
   - Colapsa múltiplos espaços em branco consecutivos em um único espaço e aplica `trim()` final.
2. **Verificação na gravação (`record_diagnostic_entry`):**
   - Busca entradas anteriores do mesmo `incidentId` cuja `normalizedAction` seja igual à `normalizedAction` da nova tentativa.
   - Se existir correspondência **e** `allowRepeat` for `false` (ou omitido):
     - **Bloqueia a inserção** e retorna erro MCP `[DUPLICATE_DIAGNOSTIC]`.
     - A mensagem de erro deve informar explicitamente: `id`, `actionTaken` original e `result` da tentativa anterior mais recente correspondente, além da instrução clara para reenviar com `allowRepeat=true` caso a reexecução seja intencional.
   - Se `allowRepeat == true`, permite o registro normalmente no histórico cronológico.

---

## 5. Catálogo Fechado de MCP Tools e Contratos

Todas as tools são expostas via `@McpTool` / `@McpToolParam` (Spring AI `1.1.8`), usam nomes em `snake_case` e retornam **Java `record`s imutáveis serializados em JSON estruturado**.

### 5.1 Resumo das 8 Tools

| # | Tool | Papel |
| :-: | :--- | :--- |
| 1 | `search_runbooks` | Busca determinística de runbooks retornando apenas metadados leves e score |
| 2 | `get_runbook` | Retorna o conteúdo Markdown completo de um runbook específico |
| 3 | `search_resolved_incidents` | Busca determinística em incidentes anteriores com `status = RESOLVED` |
| 4 | `create_incident` | Registra um novo incidente em estado `OPEN` |
| 5 | `list_open_incidents` | Lista incidentes ativos (`OPEN` e `INVESTIGATING`) ordenados por prioridade |
| 6 | `get_incident_details` | Retorna incidente completo, histórico cronológico de diagnósticos e ações já descartadas |
| 7 | `record_diagnostic_entry` | Registra uma tentativa de diagnóstico aplicando máquina de estados e proteção contra duplicata |
| 8 | `resolve_incident` | Encerra o incidente com causa raiz e resumo da resolução (`RESOLVED`) |

### 5.2 Regra Global de `limit`
- Quando omitido ou `null`: usa o valor default da tool (`5` para buscas; `10` para listagem de abertos).
- Teto máximo global: **`20`**.
- Se o cliente informar `limit < 1` ou `limit > 20`: retorna `[VALIDATION_ERROR]` explicando o intervalo permitido (`1` a `20`).

### 5.3 Contratos Detalhados de Entrada e Saída

#### 1. `search_runbooks`
- **Entrada:**
  - `query` (`String`, opcional): sintomas, termos livres ou mensagem de erro.
  - `serviceName` (`String`, opcional): serviço afetado (usado como **boost de score**, não filtro eliminatório).
  - `errorCode` (`String`, opcional): código/exceção (usado como **boost de score**, não filtro eliminatório).
  - `limit` (`Integer`, opcional, default `5`, máx. `20`).
- **Saída (`RunbookSearchResponse`):**
  ```json
  {
    "totalMatched": 2,
    "returned": 2,
    "results": [
      {
        "runbookId": "hikari-pool-exhausted",
        "title": "HikariCP Connection Pool Exhausted",
        "summary": "Diagnóstico e mitigação para esgotamento de pool de conexões.",
        "services": ["order-service", "payment-service"],
        "errorCodes": ["SQLTransientConnectionException", "HIKARI_POOL_EXHAUSTED"],
        "tags": ["database", "hikari", "timeout"],
        "score": 80
      }
    ]
  }
  ```

#### 2. `get_runbook`
- **Entrada:**
  - `runbookId` (`String`, obrigatório): slug do runbook (deve casar com `^[a-z0-9-]+$`).
- **Saída (`RunbookDetailResponse`):**
  ```json
  {
    "runbookId": "hikari-pool-exhausted",
    "title": "HikariCP Connection Pool Exhausted",
    "summary": "Diagnóstico e mitigação para esgotamento de pool de conexões.",
    "services": ["order-service", "payment-service"],
    "errorCodes": ["SQLTransientConnectionException", "HIKARI_POOL_EXHAUSTED"],
    "tags": ["database", "hikari", "timeout"],
    "content": "# Sintomas\n..."
  }
  ```
- **Erros:** `[VALIDATION_ERROR]` (formato inválido / tentativa de path traversal), `[RUNBOOK_NOT_FOUND]`.

#### 3. `search_resolved_incidents`
- **Entrada:**
  - `query` (`String`, opcional): termos livres para scoring determinístico.
  - `serviceName` (`String`, opcional): filtro eliminatório exato (case-insensitive).
  - `errorCode` (`String`, opcional): filtro eliminatório exato (case-insensitive).
  - `tag` (`String`, opcional): filtro eliminatório por tag (case-insensitive).
  - `limit` (`Integer`, opcional, default `5`, máx. `20`).
- **Saída (`ResolvedIncidentSearchResponse`):**
  ```json
  {
    "totalMatched": 1,
    "returned": 1,
    "results": [
      {
        "id": 12,
        "title": "Timeout no checkout sob pico de tráfego",
        "serviceName": "order-service",
        "severity": "HIGH",
        "errorCode": "SQLTransientConnectionException",
        "tags": ["database", "hikari"],
        "rootCause": "Query sem índice segurando conexões por 30s",
        "resolutionSummary": "Índice composto criado e timeout ajustado",
        "resolvedAt": "2026-12-10T18:22:00Z",
        "score": 45
      }
    ]
  }
  ```

#### 4. `create_incident`
- **Entrada:**
  - `title` (`String`, obrigatório)
  - `description` (`String`, obrigatório)
  - `serviceName` (`String`, obrigatório)
  - `severity` (`String`, obrigatório: `CRITICAL` | `HIGH` | `MEDIUM` | `LOW`, case-insensitive na entrada)
  - `errorCode` (`String`, opcional)
  - `tags` (`List<String>`, opcional)
- **Saída (`IncidentSummaryResponse`):**
  ```json
  {
    "id": 1,
    "title": "Falha ao processar pedidos",
    "serviceName": "order-service",
    "severity": "CRITICAL",
    "status": "OPEN",
    "errorCode": "SQLTransientConnectionException",
    "tags": ["database", "timeout"],
    "diagnosticCount": 0,
    "createdAt": "2026-12-12T18:30:00Z",
    "updatedAt": "2026-12-12T18:30:00Z"
  }
  ```
- **Erros:** `[VALIDATION_ERROR]` (campos obrigatórios vazios, severidade inválida ou excedendo limites de tamanho).

#### 5. `list_open_incidents`
- **Entrada:**
  - `serviceName` (`String`, opcional): filtro case-insensitive.
  - `severity` (`String`, opcional): filtro por severidade válida (`CRITICAL`, `HIGH`, `MEDIUM`, `LOW`).
  - `limit` (`Integer`, opcional, default `10`, máx. `20`).
- **Comportamento:** Retorna apenas incidentes com `status IN (OPEN, INVESTIGATING)`, ordenados por **severidade decrescente** (`CRITICAL > HIGH > MEDIUM > LOW`) e depois `createdAt DESC`.
- **Saída (`OpenIncidentsResponse`):**
  ```json
  {
    "totalOpen": 3,
    "returned": 3,
    "incidents": [ /* lista de IncidentSummaryResponse */ ]
  }
  ```

#### 6. `get_incident_details`
- **Entrada:**
  - `incidentId` (`Long`, obrigatório)
- **Saída (`IncidentDetailResponse`):**
  ```json
  {
    "id": 1,
    "title": "Falha ao processar pedidos",
    "description": "Erros intermitentes de conexão ao banco no checkout.",
    "serviceName": "order-service",
    "severity": "CRITICAL",
    "status": "INVESTIGATING",
    "errorCode": "SQLTransientConnectionException",
    "tags": ["database", "timeout"],
    "rootCause": null,
    "resolutionSummary": null,
    "createdAt": "2026-12-12T18:30:00Z",
    "updatedAt": "2026-12-12T18:35:00Z",
    "resolvedAt": null,
    "ruledOutActions": [
      "Verificar uso de CPU no pod order-service"
    ],
    "diagnostics": [
      {
        "id": 10,
        "hypothesis": "Saturação de CPU causando timeout",
        "actionTaken": "Verificar uso de CPU no pod order-service",
        "result": "RULED_OUT",
        "evidence": "CPU média em 22% nos últimos 15 minutos",
        "createdAt": "2026-12-12T18:35:00Z"
      }
    ]
  }
  ```
  - `diagnostics`: sempre em ordem cronológica crescente (`createdAt ASC, id ASC`).
  - `ruledOutActions`: lista resumida das `actionTaken` com `result = RULED_OUT` para leitura imediata pelo cliente MCP.
- **Erros:** `[VALIDATION_ERROR]`, `[INCIDENT_NOT_FOUND]`.

#### 7. `record_diagnostic_entry`
- **Entrada:**
  - `incidentId` (`Long`, obrigatório)
  - `hypothesis` (`String`, obrigatório)
  - `actionTaken` (`String`, obrigatório)
  - `result` (`String`, obrigatório: `CONFIRMED` | `RULED_OUT` | `INCONCLUSIVE`, case-insensitive na entrada)
  - `evidence` (`String`, opcional)
  - `allowRepeat` (`Boolean`, opcional, default `false`)
- **Saída (`RecordDiagnosticResponse`):**
  ```json
  {
    "incidentId": 1,
    "incidentStatus": "INVESTIGATING",
    "statusTransitioned": true,
    "entry": {
      "id": 10,
      "hypothesis": "Saturação de CPU causando timeout",
      "actionTaken": "Verificar uso de CPU no pod order-service",
      "result": "RULED_OUT",
      "evidence": "CPU média em 22% nos últimos 15 minutos",
      "createdAt": "2026-12-12T18:35:00Z"
    }
  }
  ```
- **Erros:** `[VALIDATION_ERROR]`, `[INCIDENT_NOT_FOUND]`, `[INCIDENT_ALREADY_RESOLVED]`, `[DUPLICATE_DIAGNOSTIC]`.

#### 8. `resolve_incident`
- **Entrada:**
  - `incidentId` (`Long`, obrigatório)
  - `rootCause` (`String`, obrigatório, não vazio)
  - `resolutionSummary` (`String`, obrigatório, não vazio)
- **Saída (`IncidentDetailResponse`):** snapshot completo do incidente já em estado `RESOLVED` com `rootCause`, `resolutionSummary`, `resolvedAt` e histórico de diagnósticos.
- **Erros:** `[VALIDATION_ERROR]`, `[INCIDENT_NOT_FOUND]`, `[INCIDENT_ALREADY_RESOLVED]`.

### 5.4 Contrato de Erros MCP

Todas as falhas de validação ou regra de negócio são convertidas para resposta MCP padrão com **`isError: true`** e mensagem limpa (sem stack trace nem nome de classe Java interno), seguindo o padrão:

```text
[CODIGO_DE_ERRO] Descrição objetiva do problema. Orientação de correção.
```

| Código | Quando ocorre |
| :--- | :--- |
| `[VALIDATION_ERROR]` | Parâmetro obrigatório ausente/vazio, enum inválido, `limit` fora de `1..20`, `runbookId` fora da regex `^[a-z0-9-]+$` ou campo acima do tamanho máximo. |
| `[INCIDENT_NOT_FOUND]` | Nenhum incidente encontrado para o `incidentId` informado. |
| `[INCIDENT_ALREADY_RESOLVED]` | Tentativa de registrar diagnóstico ou resolver novamente um incidente que já está em `RESOLVED`. |
| `[DUPLICATE_DIAGNOSTIC]` | Tentativa de registrar `actionTaken` equivalente (após normalização) a uma entrada já existente no mesmo incidente com `allowRepeat=false`. Inclui `id`, `actionTaken` e `result` da tentativa anterior. |
| `[RUNBOOK_NOT_FOUND]` | Nenhum arquivo `<runbookId>.md` válido encontrado na pasta de runbooks configurada. |

> **Garantia de implementação:** A camada MCP deve encapsular a invocação das tools garantindo que exceções de domínio (`IncidentOpsException`) sejam convertidas em `CallToolResult` com `isError=true` contendo exatamente `[CODE] message`, e que falhas inesperadas sejam logadas no servidor retornando mensagem genérica limpa sem vazar stack trace.

---

## 6. Runbooks Markdown e Busca Determinística

### 6.1 Estrutura e Parsing Seguro
- **Localização:** pasta plana configurável via `incidentops.runbooks.dir` (default `./runbooks`). Não percorre subdiretórios.
- **Identificador (`runbookId`):** nome do arquivo sem a extensão `.md`.
- **Segurança:** `runbookId` deve casar estritamente com `^[a-z0-9-]+$` (bloqueia `..`, `/`, `\`, espaços ou caracteres especiais, eliminando *path traversal*).
- **Leitura:** direta do disco a cada chamada de `search_runbooks` ou `get_runbook` (permite editar/adicionar `.md` sem reiniciar o servidor).
- **Frontmatter YAML:** delimitado por `---` no início do arquivo e parseado com SnakeYAML configurado com `new SafeConstructor(new LoaderOptions())`:
  ```markdown
  ---
  title: "HikariCP Connection Pool Exhausted"
  services: ["order-service", "payment-service"] # opcional
  errorCodes: ["SQLTransientConnectionException", "HIKARI_POOL_EXHAUSTED"] # opcional
  tags: ["database", "hikari", "timeout"] # opcional
  summary: "Diagnóstico e mitigação para esgotamento do pool de conexões HikariCP."
  ---
  # Sintomas
  ...
  ```
  - Campos obrigatórios no frontmatter: `title` e `summary` (não vazios).
  - Campos opcionais: `services`, `errorCodes`, `tags` (listas de strings; ausentes viram listas vazias).
- **Tolerância a falhas:** arquivos `.md` com nome fora do padrão, sem frontmatter válido, sem campos obrigatórios ou com YAML malformado são **ignorados** com registro em log `WARN` informando o nome do arquivo e o motivo — sem derrubar o servidor nem falhar a busca dos demais runbooks.

### 6.2 Algoritmo Determinístico de Busca

#### Tokenização (`tokenize(String text)`)
- Converte para `lowercase` (`Locale.ROOT`), substitui caracteres não alfanuméricos (exceto hífen/underscore tratados como separadores) por espaço, separa por whitespace, descarta tokens com comprimento `< 2` e remove duplicatas mantendo ordem.

#### Scoring em `search_runbooks(query, serviceName, errorCode, limit)`
- **Caso sem critérios** (`query`, `serviceName` e `errorCode` todos ausentes/vazios):
  - Retorna todos os runbooks válidos com `score = 0`, ordenados por `runbookId ASC`, limitados por `limit`.
- **Caso com ao menos um critério:**
  - `serviceName` e `errorCode` atuam como **boost de score** (não eliminatórios).
  - Pontuação aditiva (comparações case-insensitive):
    - `errorCode` informado casa exatamente com algum item de `runbook.errorCodes`: **`+50`** (ou substring/contenção case-insensitive em `errorCodes`: **`+25`**).
    - `serviceName` informado casa exatamente com algum item de `runbook.services`: **`+30`**.
    - Para cada token único de `query`:
      - Presente em `errorCodes` ou `tags` ou `title`: **`+15`** (por campo distinto onde casar, ou no máximo uma vez por categoria de metadado — fixado em: `+15` se casar em `title`, `+15` se casar em `tags`, `+15` se casar em `errorCodes`).
      - Presente em `summary` ou corpo Markdown (`content`): **`+5`** (uma vez por token se encontrado no texto).
  - Filtra mantendo apenas runbooks com `score > 0`.
  - Ordenação determinística: `score DESC, runbookId ASC`.

#### Scoring e Filtros em `search_resolved_incidents(query, serviceName, errorCode, tag, limit)`
- **Restrição fixa:** sempre consulta apenas incidentes com `status = RESOLVED`.
- **Filtros eliminatórios opcionais (case-insensitive):**
  - `serviceName`: correspondência exata em `incident.serviceName`.
  - `errorCode`: correspondência exata em `incident.errorCode`.
  - `tag`: correspondência exata com algum elemento de `incident.tags`.
- **Scoring de `query`:**
  - Se `query` for omitida/vazia: mantém todos os registros que passaram nos filtros com `score = 0`, ordenados por `resolvedAt DESC, id DESC`.
  - Se `query` for informada: aplica tokenização e scoring aditivo (case-insensitive) por token único:
    - Match em `errorCode`: **`+30`**
    - Match em `title` ou `tags`: **`+15`** (por categoria)
    - Match em `rootCause` ou `resolutionSummary`: **`+10`** (por categoria)
    - Match em `description`: **`+5`**
  - Mantém apenas incidentes com `score > 0`, ordenados por `score DESC, resolvedAt DESC, id DESC`.

### 6.3 Runbooks Iniciais do MVP (`runbooks/`)
O repositório incluirá **4 runbooks técnicos realistas** prontos para validação imediata:
1. `runbooks/hikari-pool-exhausted.md` — esgotamento de pool de conexões HikariCP (`SQLTransientConnectionException`, `HIKARI_POOL_EXHAUSTED`).
2. `runbooks/jwt-auth-401.md` — falhas de autenticação/expiração/clock skew em JWT (`HTTP_401`, `JWT_EXPIRED`, `INVALID_SIGNATURE`).
3. `runbooks/jvm-oom-heap.md` — `OutOfMemoryError: Java heap space` / GC overhead (`OutOfMemoryError`, `GC_OVERHEAD_LIMIT`).
4. `runbooks/downstream-timeout-circuit-breaker.md` — timeouts em chamadas HTTP downstream e abertura de circuit breaker (`HTTP_504`, `READ_TIMEOUT`, `CIRCUIT_BREAKER_OPEN`).

---

## 7. Estrutura de Pacotes e Diretórios Proposta

```text
incidentops/
├── docs/
│   └── SPEC.md
├── runbooks/
│   ├── hikari-pool-exhausted.md
│   ├── jwt-auth-401.md
│   ├── jvm-oom-heap.md
│   └── downstream-timeout-circuit-breaker.md
├── src/
│   ├── main/
│   │   ├── java/com/incidentops/
│   │   │   ├── IncidentOpsApplication.java
│   │   │   ├── config/          # Properties (RunbookProperties) e configuração MCP
│   │   │   ├── domain/          # Entidades JPA (Incident, DiagnosticEntry), Enums e Exceptions de domínio
│   │   │   ├── repository/      # IncidentRepository, DiagnosticEntryRepository
│   │   │   ├── service/         # IncidentService, TextNormalizer, RunbookService, RunbookParser
│   │   │   └── mcp/             # IncidentMcpTools, RunbookMcpTools e DTOs (records)
│   │   └── resources/
│   │       ├── application.yml
│   │       └── application-dev.yml
│   └── test/
│       ├── java/com/incidentops/
│       │   ├── unit/            # Testes unitários puros (sem Spring)
│       │   ├── integration/     # Testes Spring Data JPA / Service + H2 em memória
│       │   └── mcp/             # Testes ponta a ponta MCP Streamable HTTP (RANDOM_PORT)
│       └── resources/
│           └── application-test.yml
├── .mvn/wrapper/
├── mvnw
├── mvnw.cmd
├── pom.xml
└── .gitignore                   # Inclui data/, target/, *.mv.db, *.trace.db
```

---

## 8. Estratégia de Testes e Isolamento

Todos os testes automatizados serão escritos com **JUnit 5 + Spring Boot Test**, garantindo **isolamento total**:
- Sempre executam contra **H2 em memória** (`create-drop`), nunca tocando `./data/incidentops`.
- Testes de runbooks usam exclusivamente fixtures dedicadas ou `@TempDir` do JUnit 5, nunca dependendo de mutações na pasta `./runbooks/` da raiz.

### Camada 1 — Testes Unitários (sem contexto Spring)
- Normalização de `actionTaken` (pontuação, espaços múltiplos, maiúsculas/minúsculas).
- Transições válidas e inválidas da máquina de estados de `Incident` (`OPEN -> INVESTIGATING -> RESOLVED`, bloqueio pós-`RESOLVED`, validação de `rootCause` e `resolutionSummary`).
- Parser YAML seguro (`SafeConstructor`) de runbooks: frontmatter válido, `services` opcional, arquivos sem frontmatter ou YAML malformado ignorados com log `WARN`, rejeição de `runbookId` inválido / *path traversal*.
- Algoritmo de scoring determinístico e ordenação/desempate em `search_runbooks` e `search_resolved_incidents` (incluindo `serviceName`/`errorCode` como boost em runbooks e filtros eliminatórios em incidentes resolvidos).

### Camada 2 — Testes de Integração (Spring + H2 em memória)
- Ciclo de vida completo: `create_incident` → `list_open_incidents` → `record_diagnostic_entry` (transição automática `OPEN → INVESTIGATING`) → bloqueio de diagnóstico duplicado (`[DUPLICATE_DIAGNOSTIC]` com `id`, `actionTaken` e `result` anteriores) → reexecução permitida com `allowRepeat=true` → `get_incident_details` (validando ordem cronológica e `ruledOutActions`) → `resolve_incident` → bloqueio de novas escritas (`[INCIDENT_ALREADY_RESOLVED]`).
- Persistência e normalização de `tags` (`@ElementCollection`) e consultas em `search_resolved_incidents` (isolando incidentes `OPEN`/`INVESTIGATING`).

### Camada 3 — Testes Ponta a Ponta MCP (Streamable HTTP em `RANDOM_PORT`)
- Sobe a aplicação completa em porta aleatória (`WebEnvironment.RANDOM_PORT`) com H2 em memória e `@TempDir` de runbooks.
- Executa chamadas reais sobre HTTP Streamable (`/mcp`):
  1. Handshake `initialize`.
  2. `tools/list` validando que exatamente as **8 tools** estão registradas com seus nomes e schemas esperados.
  3. `tools/call` em fluxo feliz (ex.: `search_runbooks`, `get_runbook`, `create_incident`, `record_diagnostic_entry`, `resolve_incident`) validando payloads JSON estruturados.
  4. `tools/call` em cenários de erro (`[INCIDENT_NOT_FOUND]`, `[DUPLICATE_DIAGNOSTIC]`, `[INCIDENT_ALREADY_RESOLVED]`, `[RUNBOOK_NOT_FOUND]`, `[VALIDATION_ERROR]`) confirmando `isError: true`, prefixo de código determinístico e ausência de stack trace.
  5. Verificação de que `/h2-console` não está exposto no perfil padrão.

---

## 9. Fora de Escopo do MVP (Evoluções Futuras)

- Migrações SQL formais com **Flyway** ou **Liquibase** (no MVP usa-se Hibernate `ddl-auto=update`).
- Reabertura de incidentes ou estados adicionais (`MITIGATED`, `CLOSED`).
- Chamadas a LLMs externos, geração de embeddings ou busca vetorial no backend.
- Endpoints REST de negócio ou interface web própria.
- Autenticação/autorização multiusuário ou controle de acesso por equipe.
- Subdiretórios recursivos ou versionamento em banco de dados para runbooks.
- Transportes MCP alternativos (STDIO ou HTTP+SSE legado).

---

## 10. Critérios de Aceite do MVP

- [ ] Projeto compila e executa todos os testes das 3 camadas via `./mvnw test` (ou `.\mvnw.cmd test` no Windows) usando apenas Java 21.
- [ ] Servidor sobe localmente com `./mvnw spring-boot:run` expondo `/mcp` em Streamable HTTP (`SYNC`), persistindo dados em `./data/incidentops` e com `/h2-console` desabilitado por padrão.
- [ ] Com `-Dspring-boot.run.profiles=dev`, `/h2-console` fica acessível para inspeção das tabelas `INCIDENTS`, `INCIDENT_TAGS` e `DIAGNOSTIC_ENTRIES`.
- [ ] **MCP Inspector** conecta em `http://localhost:8080/mcp`, lista exatamente as 8 tools e executa o fluxo completo de triagem e consulta aos 4 runbooks iniciais.
- [ ] **Antigravity IDE** conecta ao servidor MCP local e consegue executar um fluxo real de triagem (consultar runbooks/incidentes resolvidos, abrir incidente, registrar diagnósticos respeitando o bloqueio de duplicatas e resolver o incidente).
- [ ] Erros de validação e regras de negócio retornam `isError: true` com código determinístico padronizado e sem stack trace.
