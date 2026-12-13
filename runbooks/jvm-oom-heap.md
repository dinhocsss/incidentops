---
title: "JVM OutOfMemoryError (Java Heap Space / GC Overhead)"
services: ["order-service", "inventory-service", "report-service"]
errorCodes: ["OutOfMemoryError", "GC_OVERHEAD_LIMIT"]
tags: ["jvm", "memory", "heap", "gc", "oom"]
summary: "Investigação e estabilização de incidentes de esgotamento de heap na JVM e saturação de Garbage Collection."
---
# Sintomas
- Erros fatais `java.lang.OutOfMemoryError: Java heap space` ou `java.lang.OutOfMemoryError: GC overhead limit exceeded`.
- Pods reiniciando em loop (`CrashLoopBackOff` / `OOMKilled`) ou travamentos severos de latência por pausas longas de Full GC.
- Gráfico de uso de memória Old Gen em padrão "dente de serra" ascendente sem recuperação após coletas de lixo.

# Causas Comuns
1. **Consultas sem paginação ou carregamento em massa:** carregar dezenas de milhares de entidades JPA ou gerar relatórios completos em memória.
2. **Cache em memória sem limite de tamanho ou TTL:** `HashMap`/`ConcurrentHashMap` crescendo indefinidamente sem política de evicção.
3. **Vazamento de referências (memory leak):** listeners não removidos, `ThreadLocal` não limpo em pools de threads ou coleções estáticas acumulando objetos.
4. **Dimensionamento incorreto de heap:** `-Xmx` subdimensionado para o perfil de tráfego atual ou desproporcional ao limite de memória do contêiner.

# Passos de Diagnóstico
1. **Confirmar tipo de OOM nos logs e eventos do orquestrador:**
   - Diferenciar `Java heap space` / `GC overhead` (heap da JVM) de `OOMKilled` pelo kernel Linux (RSS/off-heap excedendo o limit do contêiner).
2. **Analisar métricas de JVM e GC:**
   - Inspecionar `jvm_memory_used_bytes{area="heap"}`, taxa de alocação e tempo gasto em `jvm_gc_pause_seconds`.
3. **Coletar ou analisar Heap Dump (`-XX:+HeapDumpOnOutOfMemoryError`):**
   - Abrir o arquivo `.hprof` (Eclipse MAT / VisualVM) e inspecionar o *Dominator Tree* e *Leak Suspects* para localizar as classes que retêm maior percentual da heap.
4. **Correlacionar com endpoints ou jobs em execução:**
   - Cruzar o horário de subida abrupta de memória com requisições de exportação/relatório, consumo de lotes grandes ou deploys recentes.

# Mitigação Imediata
- Reiniciar gradualmente (rolling restart) réplicas degradadas para restaurar capacidade sem derrubar o serviço por completo.
- Se um job agendado ou endpoint de relatório específico estiver causando o pico, desabilitá-lo temporariamente ou limitar o tamanho máximo da consulta.
- Se causado por regressão introduzida em release recente, executar **rollback**.
- Quando o crescimento for legítimo de carga (não leak), ajustar proporcionalmente o limite de memória do contêiner e `-XX:MaxRAMPercentage` (mantendo folga para metaspace, threads e buffers nativos).

# Prevenção
- Manter `-XX:+HeapDumpOnOutOfMemoryError` apontando para volume persistente ou efêmero coletável.
- Impor paginação obrigatória (`limit` / `Pageable`) em consultas e streaming na geração de arquivos/relatórios.
- Utilizar caches com limite explícito de entradas e TTL (ex.: Caffeine) em vez de mapas sem limite.
- Configurar alertas preventivos quando o uso de Old Gen após GC permanecer acima de 80% por mais de 5 minutos.
