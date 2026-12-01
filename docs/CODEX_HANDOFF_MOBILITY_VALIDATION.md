# Handoff para o Codex: validar `model.mobility` contra SUMO e MATSim

Escrito em 2026-11-25. Branch `feat/mobility-infra-scheduling`, PR https://github.com/fwrock/hyperbolic-time-chamber/pull/88
(base `main`). Leia antes `CLAUDE.md` na raiz (regras do projeto, disciplina de sincronização) e, para o contexto desta
branch, `docs/MOBILITY_INFRA_SCHEDULING_PROGRESS.md` (seções 1 a 23) e `docs/DELEGATED_SCHEDULING_PROTOCOL.md`.

## 1. A tarefa

Gerar validações do `model.mobility` contra os mesmos simuladores de referência que já validaram o `model.hybrid`: SUMO
(MICRO) e MATSim (MESO). O critério de aceitação do usuário é: o mobility, com as flags de agendamento pela infraestrutura
ligadas, deve ficar no mesmo nível do hybrid em relação às referências externas. Equivalência com o hybrid não basta.

## 2. O que já está estabelecido (não refaça)

Vale como evidência de que o mobility é equivalente ao hybrid, medida sempre contra um controle com as flags desligadas
(o runtime não é bit a bit determinístico):

- Flags desligadas: o mobility reproduz exatamente os contadores do hybrid (3954 travessias e 43281 operações no MESO; 4613 e
  118468 no MICRO, cenário 3x3 seed 7).
- Flags ligadas (10x10, 500 carros, seed 11): travessias e viagens concluídas iguais ou quase (11892 e 11895 contra 11888),
  duração média de viagem igual (120,8 nos carros), 264 viagens de carro diferem do baseline contra 245 entre dois runs iguais.
- Congestionado (capacidade 8, 4, 2) e com semáforos: duração média dentro da faixa de dois baselines.
- Exceção real: o ônibus 468 diverge por veículo do baseline a partir do evento 2056 (ordem entre veículos no mesmo tick);
  os agregados ficam iguais.

Isso é auto-referência (mobility contra hybrid). Nada disso foi comparado ainda com SUMO ou MATSim para o mobility. É isso
que falta.

## 3. Infraestrutura de validação que já existe

| O quê | Onde | Cobre |
|---|---|---|
| HTC contra SUMO, MICRO | `tools/sumo_validation/` (`run_validation.py --jar <fatjar>`, cenários A e B em `scenario/`) | Seguimento de carro (Krauss) e um cruzamento semaforizado, trajetórias comparadas por RMSE |
| HTC MESO contra MATSim | `tools/matsim-validation/` (`run_comparison.py --config protocols/<x>.json --output <dir novo>`) | Berlin Open v6.4, 5000 viagens de rota fixa, MAE do tempo de viagem |
| MESO fluxo e armazenamento | `tools/matsim-validation/run_capacity_acceptance.py`, protocolo `native-meso-flow-storage-v3-destination.json` | Origem, armazenamento, horizonte, chegada ao destino, seeds 22003 e 22031 |
| Plano da campanha empírica | `../htc-docs/docs/MESO_EMPIRICAL_VALIDATION_PLAN.md` e `MESO_EXPERIMENT_KICKOFF_2026_11_18.md` | Contexto, limites e o que não se alega |
| Relatório do hybrid | `../htc-docs/docs/HTC_COMPARISON_REPORT_2026_10_27.md` | Linha de base de resultados do hybrid |

Resultado de referência do hybrid no Berlin (protocolo `berlin-car-meso-v4-direct`, 5000 viagens): MAE do tempo de viagem
250,27 s, rota e distância sem erro, `HTC_CONSERVATIVE_TRANSPORT=direct`. O relatório está em
`tools/matsim-validation/output/berlin-meso-v4-direct-20261117/current-5000/report/REPORT.html`.

`/usr/bin/sumo` está instalado. O MATSim vem do Maven wrapper do cenário (ver o README de `tools/matsim-validation`).

## 4. O que precisa ser feito

### 4.1. Fazer os geradores de cenário aceitarem o namespace `mobility`

O engine rejeita no carregamento um cenário cujos `classType` não pertencem ao namespace ativo
(`HTC_MODEL_NAMESPACE`, padrão `hybrid`). Os dois adaptadores têm `hybrid.actor.*` e `model.hybrid.entity.state.*`
escritos no código:

- `tools/sumo_validation/htc_export/export.py` (linhas 89, 104, 176 a 178, 206 a 208, 234)
- `tools/matsim-validation/prepare.py` (linhas 150 a 186)

Mudança mínima e principiada: um parâmetro de namespace (`hybrid` ou `mobility`) usado para montar esses nomes, com `hybrid`
como padrão para não quebrar os resultados existentes, e o runner exportando `HTC_MODEL_NAMESPACE`. Os estados do mobility
têm os mesmos nomes de classe sob `model.mobility.entity.state.*`. Confirme com `generate_hybrid_scenario.py --model mobility`
(`htc-scenarios/scripts/scenario/`), que já gera o formato certo e pode servir de modelo.

Não edite os protocolos já congelados (`protocols/*.json`) nem os resultados em `output/`. Crie protocolos novos.

### 4.2. Braços da comparação

Para cada validação, três braços, mesmos cenários, mesmos seeds, mesma máquina e a mesma sequência alternada de execução:

1. `hybrid` (referência, já tem resultado publicado; rode de novo ao lado para ter o mesmo ambiente).
2. `mobility` com todas as flags desligadas.
3. `mobility` com as flags de agendamento ligadas:
   `HTC_MOBILITY_LEAVE_WITHOUT_REPLY=true HTC_MOBILITY_LINK_OWNED_EXIT=true HTC_MOBILITY_LINK_REQUESTS_ACCESS=true
   HTC_MOBILITY_LINK_LEAVES_AT_GRANT=true HTC_MOBILITY_LINK_PERMITS=true`.
   Opcionalmente um quarto braço só com `HTC_MOBILITY_DELEGATED_ENTRY_SCHEDULING` (V1), que muda a forma de agendar a entrada.

As flags exigem o runtime conservador direto: use `HTC_CONSERVATIVE_TRANSPORT=direct` (o protocolo v4 já pede isso) e
confirme pelos logs qual backend rodou; o pedido sozinho não prova nada.

### 4.3. Validações a produzir

1. **MATSim Berlin, MESO**: `run_comparison.py` com um protocolo derivado de `berlin-car-meso-v4-direct.json`, nos três
   braços. Métrica primária: MAE do tempo de viagem contra o MATSim (o hybrid dá 250,27 s). Auditar também completude
   (5000 de 5000), erro de rota e distância, armazenamento e chegada ao destino, como o protocolo original.
2. **MESO fluxo e armazenamento**: `run_capacity_acceptance.py` com `native-meso-flow-storage-v3-destination.json` nos três
   braços, seeds 22003 e 22031.
3. **SUMO, MICRO**: `run_validation.py` cenários A e B nos três braços. As flags atuam só na saída MESO, então espera-se
   trajetórias idênticas às do hybrid no MICRO; o objetivo é provar isso no mobility, não melhorar o RMSE. Isso exige o
   item 4.1 no `export.py`.
4. (Opcional, só depois dos anteriores) uma comparação em que o MICRO e o MESO convivem, usando cenário gerado por
   `generate_hybrid_scenario.py --model mobility --micro-pct 50`.

### 4.4. Critério de aceitação: congele antes de rodar

Escreva e fixe o critério num arquivo novo antes de ver qualquer resultado do mobility (como o protocolo v1 faz). Proposta,
a ser confirmada pelo usuário:

- O erro do mobility (MAE, RMSE) contra a referência externa não pode exceder o do hybrid por mais do que a variação
  entre execuções repetidas do próprio hybrid (meça essa variação com pelo menos 3 repetições do braço 1).
- Completude e erro de rota e distância iguais ao hybrid (5000 de 5000, zero).
- Sem deadlock, sem `unresolved replies without future work`, sem eventos órfãos nos logs.

Não ajuste parâmetros de tráfego para o mobility chegar mais perto da referência, e não escolha o melhor caso. Mantenha
as tentativas que falharem, como os protocolos existentes fazem.

## 5. Como rodar (receita que funcionou nesta branch)

Build: `sbt assembly` gera `target/scala-3.3.5/hyperbolic-time-chamber-3.10.0.jar`. A JVM padrão da máquina é OpenJ9/Semeru;
funciona, mas o JFR só roda em HotSpot (`~/.sdkman/candidates/java/21.0.8-oracle`).

Ambiente de uma execução single-node sem Kafka:

```
JAVA_TOOL_OPTIONS="--add-opens=java.base/java.lang=ALL-UNNAMED --add-opens=java.base/jdk.internal.misc=ALL-UNNAMED"
HTC_MODEL_NAMESPACE=mobility HTC_CACHE_STRATEGY=disabled HTC_USE_DYNAMIC_WEIGHTS=false HTC_RUNTIME_MODE=single-node
HTC_REPORT_PARQUET_DIRECTORY=<dir> HTC_SIMULATION_CONFIG_FILE=<cenario>/simulation.json
java -jar target/scala-3.3.5/hyperbolic-time-chamber-3.10.0.jar
```

Sem Kafka local, o flush final dos link-states falha depois do fim da simulação e o processo fica reconectando. Leia os
resultados antes disso e encerre o processo. Atenção: um `pkill -f` com o padrão no próprio comando casa e mata o seu shell;
ancore o padrão ou mate por PID.

Duas JVMs: `htc-scenarios/scripts/scenario/benchmark_node_local_scheduler.py --compare linkexit` (fora do git). Pede
`immediate-node-transfer=false` e o validador foi ajustado para o mobility.

## 6. Armadilhas conhecidas (já custaram rodadas)

- **Não bit a bit.** `cluster-pool` e o `auto` em single-node diferem entre duas execuções idênticas. Nenhuma diferença pode
  ser atribuída a uma flag sem um controle desligada contra desligada e repetições.
- **Carga da máquina.** O load average chegou a 12 a 27 por processos alheios; o tempo de parede variou até 2x. Use CPU do
  processo (`ps -o times`) e contadores, e verifique o load antes de rodar.
- **`requiresReplyCorrelation` é verdadeiro no runtime direto.** Nunca o use para significar "Time Warp"; use
  `!isDirectConservativeRuntime`.
- **Testes verdes com a feature desligada.** Depois de ligar uma flag, confira o contador de mensagens
  (`htc_manager_message_seconds`, `htc_link_traversals_total`, `htc_tm_schedule_ops_total`).
- **Estado do Link substituído por cópia.** `recomputeAndPublishMesoDynamics` troca `state`; releia `getLinkStateFn()`.
- **Bus.** Continua em T+1 depois de sair do link; `scheduleEvent(currentTick)` de um handler de interação pode cair em T+1.
- **Parâmetros do Krauss no HTC.** Só dois dos cinco vêm do cenário (ver o README de `tools/sumo_validation`, seção
  "Known gap"). O MICRO do mobility herdou isso do hybrid; não é um defeito novo.

## 7. O que continua não verificado (não alegue o contrário)

- Motorcycle nunca é escolhida nos cenários gerados; o caminho dela só tem teste de unidade.
- Subway e `RailLink` ainda usam request e reply na saída.
- O ônibus diverge por veículo do baseline; só os agregados batem.
- As medições anteriores são de uma execução por configuração, um seed (11), grades até 10x10, dois nós em loopback.
- O MICRO com as flags nunca foi comparado como diferente do baseline (as flags não o tocam).

## 8. Regras do usuário para o trabalho

- Correção principiada e genérica na camada base, não workaround. Nada de watchdog ou timeout para "consertar" um travamento:
  ache a resposta que falta.
- `docs/` deste repositório fica fora do git (decisão do usuário); registre resultados lá, não commite.
- Commits sem trailer de co-autor. Não dê push nem abra PR sem o usuário pedir.
- Não mude o padrão das flags (todas desligadas) nem os protocolos congelados.
- Relate o que mediu e o que não mediu, com o controle de ruído; nada de afirmar equivalência por uma execução.

## 9. Entregáveis

1. Adaptadores com suporte ao namespace e seus testes (`tools/*/tests`).
2. Protocolos novos e o critério de aceitação congelado, escritos antes dos resultados.
3. Resultados dos três braços em `tools/*/output/` (novo diretório por execução), com a variação do hybrid.
4. Um registro em `docs/MOBILITY_VALIDATION_RESULTS.md` com: o que passou, o que falhou, os números contra cada referência,
   e a lista do que continua não verificado.
