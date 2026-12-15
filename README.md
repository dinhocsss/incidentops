# IncidentOps

[![CI](https://github.com/dinhocsss/incidentops/actions/workflows/ci.yml/badge.svg)](https://github.com/dinhocsss/incidentops/actions/workflows/ci.yml)

Servidor **Model Context Protocol (MCP)** local, **100% determinístico**, construído em **Java 21 + Spring Boot 3.5 + Spring AI 1.1 + H2 Database**, projetado para apoiar agentes de IA na triagem de incidentes de software, registro estruturado de histórico de diagnósticos (com bloqueio contra testes repetidos) e busca em runbooks técnicos em Markdown.

- **Especificação Técnica e Contratos:** [`docs/SPEC.md`](docs/SPEC.md)
- **Arquitetura, Diagramas e ADRs:** [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md)

---

## Principais Características

- **Zero LLM / zero API keys no backend:** toda máquina de estados, normalização de texto, detecção de diagnóstico duplicado, leitura de runbooks e ranqueamento de busca é implementada em Java puro e determinístico. A IA atua apenas como **cliente MCP**.
- **Transporte MCP Streamable HTTP (`SYNC`):** exposto em `http://localhost:8080/mcp` via `spring-ai-starter-mcp-server-webmvc`.
- **Sem REST API de negócio:** a única superfície funcional é `/mcp`. O H2 Console (`/h2-console`) fica desabilitado por padrão e é ativado apenas explicitamente no perfil `dev`.
- **Carregamento progressivo de contexto:** buscas retornam metadados enxutos e ranqueados com `limit` configurável (`1..20`); o conteúdo completo é buscado sob demanda (`get_runbook` / `get_incident_details`).
- **Runbooks com hot-reload em disco:** adicione ou edite arquivos `.md` em `runbooks/` sem reiniciar o servidor.

---

## Pré-requisito e Execução Local

O único pré-requisito é **Java 21 (LTS)** — o projeto já inclui o Maven Wrapper (`mvnw` / `mvnw.cmd`).

### Subir o servidor (perfil padrão)

- **Windows (PowerShell):**
  ```powershell
  .\mvnw.cmd spring-boot:run
  ```
- **Linux / macOS:**
  ```bash
  ./mvnw spring-boot:run
  ```

O servidor sobe por padrão em **`http://localhost:8080/mcp`**, lê runbooks da pasta **`./runbooks`** (configurável via `incidentops.runbooks.dir`) e persiste os incidentes em **`./data/incidentops`** (diretório ignorado no `.gitignore`).

> **Alterar a porta padrão (opcional):** passe `-Dspring-boot.run.arguments="--server.port=8081"` (ou defina `SERVER_PORT=8081`).

---

## Perfil `dev` e H2 Console

No perfil padrão, o H2 Console está **desabilitado** (`GET /h2-console` retorna `404`). Para inspecionar visualmente as tabelas `INCIDENTS`, `INCIDENT_TAGS` e `DIAGNOSTIC_ENTRIES` localmente, suba com o perfil `dev`:

- **Windows (PowerShell):** *(mantenha as aspas em volta do argumento `-D` no PowerShell)*
  ```powershell
  .\mvnw.cmd spring-boot:run "-Dspring-boot.run.profiles=dev"
  ```
- **Linux / macOS:**
  ```bash
  ./mvnw spring-boot:run -Dspring-boot.run.profiles=dev
  ```

Acesse **`http://localhost:8080/h2-console`** com os dados:

| Campo | Valor |
| :--- | :--- |
| **JDBC URL** | `jdbc:h2:file:./data/incidentops` |
| **User Name** | `sa` |
| **Password** | *(deixe em branco)* |

---

## Conectando Clientes MCP

### 1. Testando no MCP Inspector

1. Com o servidor IncidentOps rodando localmente (`http://localhost:8080/mcp`), inicie o MCP Inspector (requer Node.js):
   ```bash
   npx @modelcontextprotocol/inspector
   ```
2. Na interface web do Inspector:
   - **Transport Type:** selecione **`Streamable HTTP`**.
   - **URL:** informe **`http://localhost:8080/mcp`**.
   - Clique em **Connect**.
3. Acesse a aba **Tools** → **List Tools** e confirme que exatamente as **8 tools** aparecem listadas.
4. Fluxo rápido de validação:
   - Execute `search_runbooks` com `errorCode = "SQLTransientConnectionException"` → retorna `hikari-pool-exhausted` com `score > 0`.
   - Execute `get_runbook` com `runbookId = "hikari-pool-exhausted"` → retorna o conteúdo Markdown completo.
   - Execute `create_incident` → `record_diagnostic_entry` (tente repetir a mesma `actionTaken` com pontuação/maiúsculas diferentes para ver o bloqueio `[DUPLICATE_DIAGNOSTIC]`) → `get_incident_details` → `resolve_incident`.

### 2. Conectando no Antigravity IDE

Adicione o servidor MCP na configuração de servidores MCP do Antigravity IDE (`mcp_config.json`) apontando para o endpoint Streamable HTTP local:

```json
{
  "mcpServers": {
    "incidentops": {
      "url": "http://localhost:8080/mcp"
    }
  }
}
```

> Certifique-se de que o servidor Spring Boot esteja em execução antes de atualizar a lista de tools no IDE. Depois de conectado, você pode pedir ao agente algo como:
> *"Estamos recebendo `SQLTransientConnectionException` no `order-service`. Busque runbooks e incidentes resolvidos relacionados, abra um incidente `CRITICAL` e registre os diagnósticos sem repetir verificações descartadas."*

---

## Demonstração

### Agente de IA consumindo o servidor MCP (Antigravity IDE)

![Agente no Antigravity IDE executando ferramentas MCP do IncidentOps](docs/screenshots/agente-utilizando-mcp.jpg)

*Agente no Antigravity IDE invocando diretamente `search_runbooks` e `list_open_incidents` no servidor local `incidentops` e apresentando os 4 runbooks indexados.*

### Busca determinística de runbooks no MCP Inspector

![Chamada da tool search_runbooks no MCP Inspector](docs/screenshots/busca-deterministica-runbooks.jpg)

*Execução da tool `search_runbooks` via MCP Inspector (Streamable HTTP) com `serviceName = "order-service"` e `errorCode = "SQLTransientConnectionException"`.*

### Resultado ranqueado com score determinístico

![Resultado JSON da busca determinística de runbooks no MCP Inspector](docs/screenshots/resultado-busca-deterministica-runbooks.jpg)

*Resposta JSON retornada pelo servidor ranqueando o runbook `hikari-pool-exhausted` no topo com `score: 80` a partir dos boosts de serviço e código de erro.*

---

## Catálogo das 8 MCP Tools

Todas as tools retornam JSON estruturado em `CallToolResult`. Erros de domínio/validação retornam `isError: true` com um único bloco de texto no formato `[CODIGO] mensagem` (sem stack trace): `[VALIDATION_ERROR]`, `[INCIDENT_NOT_FOUND]`, `[INCIDENT_ALREADY_RESOLVED]`, `[DUPLICATE_DIAGNOSTIC]` e `[RUNBOOK_NOT_FOUND]`.

| Tool | Parâmetros Obrigatórios | Parâmetros Opcionais | Descrição |
| :--- | :--- | :--- | :--- |
| `search_runbooks` | — | `query`, `serviceName`, `errorCode`, `limit` (default `5`, máx. `20`) | Busca determinística em runbooks retornando metadados leves e `score` (`serviceName`/`errorCode` atuam como boost) |
| `get_runbook` | `runbookId` (`^[a-z0-9-]+$`) | — | Retorna metadados e conteúdo Markdown completo do runbook |
| `search_resolved_incidents` | — | `query`, `serviceName`, `errorCode`, `tag`, `limit` (default `5`, máx. `20`) | Busca determinística apenas em incidentes `RESOLVED` com filtros exatos opcionais e scoring por tokens |
| `create_incident` | `title`, `description`, `serviceName`, `severity` (`CRITICAL` \| `HIGH` \| `MEDIUM` \| `LOW`) | `errorCode`, `tags` | Cria um novo incidente persistido em estado `OPEN` |
| `list_open_incidents` | — | `serviceName`, `severity`, `limit` (default `10`, máx. `20`) | Lista incidentes `OPEN` e `INVESTIGATING` ordenados por severidade decrescente e `createdAt DESC` |
| `get_incident_details` | `incidentId` | — | Retorna incidente completo, histórico cronológico (`diagnostics`) e lista resumida de `ruledOutActions` |
| `record_diagnostic_entry` | `incidentId`, `hypothesis`, `actionTaken`, `result` (`CONFIRMED` \| `RULED_OUT` \| `INCONCLUSIVE`) | `evidence`, `allowRepeat` (default `false`) | Registra tentativa de diagnóstico, transita `OPEN → INVESTIGATING` na 1ª entrada e bloqueia ações equivalentes repetidas salvo `allowRepeat=true` |
| `resolve_incident` | `incidentId`, `rootCause`, `resolutionSummary` | — | Encerra o incidente no estado terminal `RESOLVED` registrando `resolvedAt` |

---

## Runbooks Markdown (`runbooks/`)

O repositório já inclui **4 runbooks técnicos prontos** para triagem imediata:
- [`runbooks/hikari-pool-exhausted.md`](runbooks/hikari-pool-exhausted.md) — esgotamento de pool HikariCP (`SQLTransientConnectionException`, `HIKARI_POOL_EXHAUSTED`)
- [`runbooks/jwt-auth-401.md`](runbooks/jwt-auth-401.md) — falhas de autenticação/expiração/clock skew em JWT (`HTTP_401`, `JWT_EXPIRED`, `INVALID_SIGNATURE`)
- [`runbooks/jvm-oom-heap.md`](runbooks/jvm-oom-heap.md) — `OutOfMemoryError: Java heap space` e `GC_OVERHEAD_LIMIT`
- [`runbooks/downstream-timeout-circuit-breaker.md`](runbooks/downstream-timeout-circuit-breaker.md) — timeouts HTTP downstream e abertura de circuit breaker (`HTTP_504`, `READ_TIMEOUT`, `CIRCUIT_BREAKER_OPEN`)

### Adicionando novos runbooks (sem reiniciar o servidor)

Os arquivos `.md` são lidos diretamente do disco a cada chamada de `search_runbooks` ou `get_runbook` — basta salvar o novo arquivo na pasta `./runbooks/` (pasta plana, sem subdiretórios):

1. Nomeie o arquivo no formato **`<runbookId>.md`** usando apenas letras minúsculas, dígitos e hífen (`^[a-z0-9-]+$`), por exemplo `redis-connection-reset.md`.
2. Inclua um frontmatter YAML delimitado por `---` no topo com os campos obrigatórios **`title`** e **`summary`** (e os opcionais `services`, `errorCodes`, `tags`):

```markdown
---
title: "Redis Connection Reset"
services: ["session-service", "cart-service"]
errorCodes: ["REDIS_CONNECTION_RESET", "RedisConnectionFailureException"]
tags: ["redis", "cache", "network"]
summary: "Diagnóstico e mitigação para quedas de conexão e timeouts no cluster Redis."
---
# Sintomas
- Exceções intermitentes de conexão resetada ao acessar o Redis.

# Passos de Diagnóstico
1. Verificar latência de rede e saturação de CPU no nó primário do Redis.
2. Conferir métricas de `connected_clients` e `rejected_connections`.
```

> Arquivos fora do padrão de nome, sem frontmatter válido ou com YAML malformado são **ignorados com log `WARN`** sem derrubar o servidor nem afetar a busca dos demais runbooks.

---

## Testes e Verificação

A suíte conta com **61 testes automatizados** distribuídos em 3 camadas, todos isolados em **H2 em memória** e `@TempDir` (sem nunca criar ou modificar `./data/` nem `./runbooks/`):

1. **Camada 1 — Unitários (sem Spring):** normalização/tokenização (`TextNormalizerTest`), máquina de estados (`IncidentDomainTest`), parser YAML seguro (`RunbookParserTest`) e scoring determinístico (`RunbookServiceTest`).
2. **Camada 2 — Integração Spring + H2 em memória:** ciclo de vida transacional completo, tags `@ElementCollection`, duplicatas e busca em resolvidos (`IncidentServiceIntegrationTest`, `IncidentOpsApplicationTests`).
3. **Camada 3 — Ponta a ponta MCP Streamable HTTP (`RANDOM_PORT`):** handshake `initialize`, `notifications/initialized`, `tools/list` (8 tools), `tools/call` completo, os 5 códigos de erro de domínio, `[INTERNAL_ERROR]` e confirmação de `/h2-console` fechado (`McpStreamableHttpIntegrationTest`).

### Comandos

- **Windows (PowerShell):**
  ```powershell
  .\mvnw.cmd test
  .\mvnw.cmd clean verify
  ```
- **Linux / macOS:**
  ```bash
  ./mvnw test
  ./mvnw clean verify
  ```
