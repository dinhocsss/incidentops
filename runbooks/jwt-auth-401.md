---
title: "JWT Authentication Failures (HTTP 401)"
services: ["auth-service", "api-gateway", "order-service"]
errorCodes: ["HTTP_401", "JWT_EXPIRED", "INVALID_SIGNATURE"]
tags: ["auth", "jwt", "security", "clock-skew", "401"]
summary: "Triagem de falhas HTTP 401 causadas por expiração de JWT, rotação de chaves JWKS ou dessincronização de relógio (clock skew)."
---
# Sintomas
- Pico repentino de respostas `HTTP 401 Unauthorized` em rotas autenticadas.
- Logs de segurança exibindo `JWT_EXPIRED`, `Jwt expired at ...`, `INVALID_SIGNATURE` ou `Signed JWT rejected: Another algorithm expected, or no matching key(s) found`.
- Usuários ou integrações M2M sendo desconectados imediatamente após receberem um novo token.

# Causas Comuns
1. **Rotação de chave JWKS sem atualização de cache:** o `auth-service` passou a assinar tokens com um novo `kid`, mas o `api-gateway` ou serviços consumidores ainda possuem o conjunto JWKS antigo em cache.
2. **Clock skew (dessincronização NTP):** diferença de relógio entre o emissor do token e os nós validadores fazendo tokens recém-emitidos falharem nas claims `nbf`/`iat`/`exp`.
3. **Divergência de `iss` (issuer) ou `aud` (audience):** alteração de URL/ambiente na configuração de OAuth2/OIDC.
4. **TTL excessivamente curto ou refresh token falhando** no cliente consumidor.

# Passos de Diagnóstico
1. **Inspecionar o cabeçalho e payload do JWT (sem expor segredos em logs públicos):**
   - Verificar `kid` e `alg` no header e conferir `iss`, `aud`, `iat`, `nbf` e `exp` no payload.
2. **Comparar o `kid` com o endpoint JWKS ativo:**
   - Consultar `/.well-known/jwks.json` no `auth-service` e confirmar se o `kid` presente no token consta na lista publicada.
3. **Validar sincronização de relógio nos nós afetados:**
   - Comparar o timestamp UTC do pod/instância afetada com o relógio do emissor (`timedatectl` / métricas de NTP offset).
4. **Verificar métricas e logs de atualização de JWKS:**
   - Confirmar se há erros de rede, TLS ou timeout impedindo o refresh automático do endpoint JWKS pelos serviços consumidores.
5. **Checar escopo do impacto:**
   - Determinar se o 401 ocorre em todas as réplicas (rotação de chave/configuração) ou apenas em réplicas específicas (clock skew ou cache local corrompido).

# Mitigação Imediata
- Em caso de **rotação de chave JWKS**, republicar a chave anterior no JWKS durante a janela de transição (overlap mínimo igual ao maior TTL de access token) e forçar refresh de cache nos consumidores.
- Em caso de **clock skew**, resincronizar o NTP dos nós afetados ou drenar/substituir as instâncias com relógio fora de sincronia.
- Em caso de erro de configuração de `iss`/`aud` após deploy, reverter a variável de ambiente ou configuração modificada.

# Prevenção
- Adotar rotação de chaves JWKS em duas fases: publicar a nova chave pública antes de iniciar assinatura e manter a chave antiga publicada até todos os tokens anteriores expirarem.
- Configurar tolerância controlada de *clock skew* (ex.: 30s a 60s) na validação de JWT e alertas de desvio NTP acima de 5s.
- Monitorar a taxa de `HTTP 401` segmentada por motivo (`JWT_EXPIRED` vs `INVALID_SIGNATURE`).
