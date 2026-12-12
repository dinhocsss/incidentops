# AGENTS.md — Regras do Projeto IncidentOps

Este arquivo define as regras obrigatórias para qualquer alteração no repositório **IncidentOps**. A especificação completa está em `docs/SPEC.md`.

## Regras de Arquitetura
1. **100% determinístico no backend:** Toda persistência, validação de máquina de estados, normalização de texto, detecção de diagnóstico duplicado, leitura de runbooks e scoring de busca deve ser escrita em Java puro e determinístico.
2. **Proibido LLM externo no backend:** Não adicione clientes de LLM, chaves de API ou embeddings neste MVP. A IA atua apenas como cliente MCP chamando as ferramentas.
3. **Transporte MCP fixo:** `spring-ai-starter-mcp-server-webmvc` com `spring.ai.mcp.server.protocol=STREAMABLE` e `spring.ai.mcp.server.type=SYNC` no endpoint `/mcp`. Não usar HTTP+SSE legado nem STDIO.
4. **Sem REST API de negócio:** Não expor controllers REST de negócio no MVP. O H2 Console (`/h2-console`) deve permanecer desabilitado no perfil padrão e habilitado apenas no perfil `dev`.
5. **Isolamento JPA (`open-in-view: false`):** Entidades JPA (`Incident`, `DiagnosticEntry`) não devem atravessar a fronteira da camada de serviço. Materialize coleções (`tags`, `diagnostics`) dentro de `@Transactional` em `record`s imutáveis.
6. **Segurança em runbooks:** Usar SnakeYAML com `SafeConstructor`, validar `runbookId` com `^[a-z0-9-]+$` (prevenção de *path traversal*) e ignorar arquivos inválidos com log `WARN` sem derrubar o servidor.
7. **Contrato de erros MCP:** Todas as tools `@McpTool` devem retornar `CallToolResult` via `McpToolExecutor`, convertendo `IncidentOpsException` para `isError: true` com `[CODE] message` limpo e ocultando stack traces de erros inesperados.

## Stack e Versões Fixadas
- Java 21
- Spring Boot `3.5.16`
- Spring AI `1.1.8`
- H2 Database (arquivo local `./data/incidentops` em runtime; H2 em memória nos testes)
- Maven Wrapper (`mvnw` / `mvnw.cmd`)

## Comandos de Verificação
- **Windows (PowerShell):**
  - Rodar toda a suíte de testes: `.\mvnw.cmd test`
  - Verificação completa (build + testes + pacote): `.\mvnw.cmd clean verify`
  - Subir servidor local (padrão): `.\mvnw.cmd spring-boot:run`
  - Subir servidor local com H2 Console (`dev`): `.\mvnw.cmd spring-boot:run "-Dspring-boot.run.profiles=dev"`
- **Linux/macOS / CI:**
  - `./mvnw test`

## Isolamento de Testes
- Testes nunca devem criar ou modificar `./data/` nem depender de mutações na pasta `./runbooks/` da raiz. Use sempre perfil `test` (H2 em memória) e `@TempDir`/fixtures.
