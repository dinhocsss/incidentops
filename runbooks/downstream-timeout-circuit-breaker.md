---
title: "Downstream HTTP Timeout and Circuit Breaker Open"
services: ["api-gateway", "order-service", "payment-service"]
errorCodes: ["HTTP_504", "READ_TIMEOUT", "CIRCUIT_BREAKER_OPEN"]
tags: ["timeout", "downstream", "circuit-breaker", "resilience", "http"]
summary: "Diagnóstico e contenção para timeouts em integrações HTTP downstream e abertura de circuit breakers."
---
# Sintomas
- Respostas `HTTP 504 Gateway Timeout` ou `HTTP 503 Service Unavailable` propagadas aos clientes.
- Logs indicando `SocketTimeoutException: Read timed out` (`READ_TIMEOUT`) seguidos de `CallNotPermittedException` (`CIRCUIT_BREAKER_OPEN`).
- Aumento abrupto de taxa de falhas em chamadas de saída para um serviço dependente específico enquanto demais rotas permanecem saudáveis.

# Causas Comuns
1. **Degradação real no serviço downstream:** banco saturado, deploy com bug ou lentidão no provedor externo (ex.: gateway de pagamento).
2. **Tempestade de retries (retry storm):** clientes reenviando requisições rapidamente sem *exponential backoff* + *jitter*, amplificando a sobrecarga no downstream.
3. **Timeouts desalinhados na cadeia de chamadas:** timeout do chamador menor que o tempo normal de processamento do downstream ou ausência de timeout de leitura causando esgotamento de threads.
4. **Problemas de conectividade de rede, DNS ou esgotamento de pool de conexões HTTP.**

# Passos de Diagnóstico
1. **Identificar qual dependência disparou o circuit breaker:**
   - Verificar métricas do circuit breaker (`resilience4j_circuitbreaker_state`, taxa de falhas e taxa de chamadas lentas) para isolar o serviço alvo.
2. **Checar saúde e latência do serviço downstream:**
   - Consultar dashboards e incidentes abertos do serviço dependente para confirmar se a lentidão ocorre no processamento interno dele ou na camada de rede/gateway.
3. **Validar distribuição de erros (`connect timeout` vs `read timeout`):**
   - `connect timeout` aponta para DNS, firewall, balanceador ou serviço fora do ar; `read timeout` indica que a conexão abriu, mas a resposta excedeu o prazo.
4. **Verificar amplificação por retries:**
   - Comparar o volume de requisições recebidas no upstream com o volume disparado ao downstream para detectar multiplicação excessiva de tentativas.

# Mitigação Imediata
- Permitir que o **circuit breaker permaneça aberto** (fail-fast) para proteger threads e recursos do serviço chamador, evitando falha em cascata.
- Ativar **fallback degradado** quando aplicável (ex.: resposta em cache, enfileiramento assíncrono para reprocessamento posterior ou mensagem clara de indisponibilidade temporária).
- Reduzir ou desativar retries agressivos enquanto o downstream estiver em recuperação.
- Coordenar a mitigação diretamente com o time/serviço downstream antes de forçar fechamento manual do circuit breaker.

# Prevenção
- Definir timeouts explícitos e coerentes (connect timeout curto, read timeout alinhado ao SLO) em todos os clientes HTTP.
- Configurar retries apenas para operações idempotentes, sempre com *exponential backoff*, *jitter* e limite baixo de tentativas.
- Isolar chamadas a dependências críticas com *bulkhead* e *circuit breaker* dedicados por integração.
