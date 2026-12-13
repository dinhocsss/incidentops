---
title: "HikariCP Connection Pool Exhausted"
services: ["order-service", "payment-service"]
errorCodes: ["SQLTransientConnectionException", "HIKARI_POOL_EXHAUSTED"]
tags: ["database", "hikari", "timeout", "connection-pool"]
summary: "Diagnóstico e mitigação para esgotamento do pool de conexões HikariCP e timeouts de aquisição de conexão."
---
# Sintomas
- Exceções `java.sql.SQLTransientConnectionException: HikariPool-1 - Connection is not available, request timed out after 30000ms`.
- Métrica `hikaricp_connections_pending` subindo rapidamente enquanto `hikaricp_connections_active == hikaricp_connections_max`.
- Latência p95/p99 de endpoints que acessam o banco de dados disparando sob picos de tráfego ou após deploy.

# Causas Comuns
1. **Queries lentas ou sem índice** retendo conexões abertas por vários segundos.
2. **Transações `@Transactional` abrangendo chamadas HTTP externas**, mantendo a conexão JDBC presa enquanto aguarda I/O de rede.
3. **Vazamento de conexão (connection leak)** em código JDBC manual sem `try-with-resources`.
4. **Locks ou deadlocks no banco de dados** (ex.: migrações DDL concorrentes ou transações longas sem commit).
5. **Dimensionamento inadequado** de `maximum-pool-size` frente ao número de réplicas da aplicação e `max_connections` do banco.

# Passos de Diagnóstico
1. **Inspecionar métricas do pool HikariCP:**
   - Verificar `hikaricp_connections_active`, `hikaricp_connections_idle`, `hikaricp_connections_pending` e `hikaricp_connections_timeout_total`.
2. **Identificar queries lentas e bloqueios no banco:**
   - Consultar sessões ativas e locks (`pg_stat_activity` / `SHOW PROCESSLIST`) filtrando transações em estado `active` ou `idle in transaction` há mais de 5s.
3. **Analisar thread dumps da JVM:**
   - Procurar threads bloqueadas em `HikariPool.getConnection` e threads retendo conexões enquanto executam chamadas HTTP (`RestClient`, `WebClient`, `Feign`).
4. **Habilitar detecção de leak temporariamente em investigação:**
   - Configurar `spring.datasource.hikari.leak-detection-threshold=10000` (10s) para registrar stack traces de conexões não devolvidas.
5. **Conferir alterações recentes:**
   - Revisar deploys recentes que introduziram novas queries JPA/JPQL, `open-in-view=true` ou remoção de índices.

# Mitigação Imediata
- Encerrar manualmente queries travadas ou sessões `idle in transaction` que estejam bloqueando tabelas críticas.
- Se o incidente começou logo após um deploy com regressão de query, realizar **rollback imediato** da versão afetada.
- Aplicar *rate limiting* ou reduzir temporariamente a concorrência de consumidores de fila que sobrecarregam o banco.
- Evitar aumentar cegamente `maximum-pool-size` sem validar o limite global de `max_connections` do banco entre todas as réplicas.

# Prevenção
- Manter `spring.jpa.open-in-view=false` para não segurar conexões durante serialização HTTP.
- Nunca executar chamadas de rede externas dentro de blocos `@Transactional`.
- Definir timeouts explícitos de query (`statement_timeout`) e monitorar alertas para `hikaricp_connections_pending > 0` sustentado por mais de 1 minuto.
