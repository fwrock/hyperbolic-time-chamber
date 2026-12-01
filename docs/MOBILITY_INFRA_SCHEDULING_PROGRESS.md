# Agendamento pela infraestrutura em `model.mobility`: progresso

Branch `feat/mobility-infra-scheduling`. Atualizado em 2026-11-22. Complementa `DELEGATED_SCHEDULING_PROTOCOL.md`
(especificação do protocolo cross-TM).

## 1. Objetivo

Reduzir o tráfego Car <-> infraestrutura por travessia de link no modo conservador, fazendo a infraestrutura (Link,
depois Node) agendar ou encerrar o spontaneous do veículo no time manager, sem tornar o Car intermediário. O
`model.mobility` é uma cópia de `model.hybrid` mantida como abordagem separada; o `hybrid` é a linha de base.

## 2. Linha do tempo

| Etapa | Commit | O que entregou |
|---|---|---|
| V0 | `f938249` | Métricas: operações de agendamento no TM (`htc_tm_schedule_ops_total`) e travessias concluídas (`htc_link_traversals_total`) |
| Ligação do modelo | `3baaa96` | `model.mobility` ligado ao engine por `ModelBindings` / `HTC_MODEL_NAMESPACE`; reproduziu os contadores do hybrid |
| V1 | `df82824` | O Link agenda o wake do Car na entrada MESO (`HTC_MOBILITY_DELEGATED_ENTRY_SCHEDULING`, desligada por padrão) |
| Cross-TM | `2256f16` | O wake delegado chega ao TM dono do alvo, em lote por destino, com fence e ack |
| V2a (Car) | `afe85f5` | O Car sai de um link MESO simples sem esperar a resposta do Link (`HTC_MOBILITY_LEAVE_WITHOUT_REPLY`, desligada por padrão) |
| V2a (Bus) | `21dbf09` | O mesmo para o Bus |
| V2a (Bicycle, Motorcycle) | (a commitar) | O mesmo para Bicycle e Motorcycle |

## 3. O problema que o cross-TM resolveu

No V1, o controle de agendamento do Link era aplicado pelo TM do Link, que só conhece os LPs que possui. O dono de um LP é
`selectRuntimeOwner(id, members)`, um hash do `LogicalProcessId`. Com mais de um TM local, Car e Link caem em donos
diferentes e o V1 lançava `target is not registered on this manager`. Não há como o Car saber o TM do Link, e com
N carros e M links não existe posicionamento que resolva isso.

Solução (detalhes em `DELEGATED_SCHEDULING_PROTOCOL.md`):

- O TM do Link resolve `owner(target)`. Se for ele mesmo, aplica local; senão enfileira por TM destino.
- O fence é registrado em `outgoing` no enfileiramento, então o batch do emissor não fecha antes do ack.
- O destino confirma só depois de guardar o wake (depois do `WakeStored` no node-local).
- O flush é uma mensagem para si mesmo, sem timer, com teto de 256 wakes por lote. O GTM não entra no cálculo.

## 4. Resultados medidos

Cenários gerados com `generate_hybrid_scenario.py --model mobility`, seed 11, `cluster-pool` com 4 TMs.

| Cenário | Flag | Travessias (meso/micro) | Ops no TM | Delegados | Lotes cross-owner |
|---|---|---|---|---|---|
| 4x4, 40 carros | desligada | 4301 / 33 | 43020 | 0 | 0 |
| 4x4, 40 carros | ligada | 4301 / 33 | 43020 | 161 | 98 |
| 10x10, 500 carros | desligada (2 runs) | 12366 / 2611 | 193521 | 0 | 0 |
| 10x10, 500 carros | ligada | 12366 / 2611 | 193519 | 5280 | 2252 |

Conclusões:

1. **Correção.** Travessias e contagem por tipo de evento são idênticas. O cross-TM não quebra o fechamento do tick.
2. **Equivalência dentro do ruído.** O `cluster-pool` não é determinístico bit a bit. No 10x10, duas execuções com a flag
   desligada diferem em 7040 linhas; desligada contra ligada difere em 7105 e 7105. Os mesmos tipos de evento variam
   (`enter_link`, `sumo_summary_step`, `sumo_tripinfo`, métricas de viagem). Nenhuma diferença é atribuível à flag.
   Sempre rodar um controle desligada/desligada antes de atribuir uma diferença à flag.
3. **Sem economia de operações.** Os `finish` viram `delegated` na proporção 1:1. A economia depende do V2.
4. **Lotes pequenos.** Cerca de 1,8 wakes por lote cross-owner (estimativa: com 4 donos, ~75% dos 5280 delegados
   atravessam; a métrica `delegated` mistura locais e cross). Cada lote custa também um ack, cerca de 4,5 mil mensagens
   entre TMs a mais para 15 mil travessias. O flush natural limita o tamanho; um teto adaptativo não compensa agora.
5. **A flag deve ficar desligada** até o V2 eliminar o callback de resposta.

## 5. Descobertas sobre o runtime

- `scheduling-strategy = "auto"` escolhe `node-local-tick` (um `NodeLocalTimeManager` por nó, 4 workers de partição) em
  execução conservadora direta sem rebalance. Nesse modo só existe um dono por nó, então o cross-TM nunca ocorre em
  single-node padrão. O run do V1 usou esse padrão, logo nunca exercitou o caso. Ele só aparece com
  `HTC_TIME_MANAGER_SCHEDULING_STRATEGY=cluster-pool HTC_TIME_MANAGER_PER_NODE=4 HTC_TIME_MANAGER_INSTANCES=4`
  (pool de `DirectConservativeLocalTimeManager`) ou com vários nós.
- O runtime admite um único `NodeLocalTimeManager` por nó (`expected one scheduler on LP node`).
- Fechamento de tick: o GTM coleta `ready` de todos, escolhe o menor `next`, executa e espera o
  `ConservativeBatchComplete` de todos. Um TM só completa ou responde ready com `outgoing` vazio. O fence de
  `outgoing` é o que torna seguro um efeito aplicado em outro TM.

## 6. Lacunas conhecidas

- O ack adiado do `NodeLocalTimeManager` (após `WakeStored`) não tem teste: só é alcançável com 2 nós. É o runtime
  padrão em multi-nó, então cobrir no harness de duas JVMs antes de ligar a flag lá.
- Uma seed e dois tamanhos de grade; tempo de parede não medido; só travessias e contagens foram comparadas além do
  controle de conteúdo.
- Se o TM destino cair, o fence nunca solta e a execução falha (mesmo comportamento do `ConservativeTransfer`).
- `SettingsRoutesHttpSpec` é flaky na suíte completa (vaza `api_override`) e passa isolado.

## 7. Análise do V2 (saída do MESO)

Fluxo MESO por travessia de Car: `EnterLink` (+resposta), `RequestLinkAccess` ao Node (+resposta), `LeaveLink`
(+resposta) e o wake do Car, cerca de 7 callbacks.

Achado: no caminho simples (Link sem `mesoCapacity`), a resposta `ReceiveLeaveLinkInfo` só traz o comprimento do link,
que o Car já guardou na entrada, e `mesoExitWaitSeconds = 0`. Nada a jusante depende dela, então pela disciplina de
sincronização do CLAUDE.md ela deveria ser fire-and-forget. O MICRO já sai assim (`movableLinkExitReported`). No caminho
com `mesoCapacity` o `LeaveLink` entra numa fila de fluxo de saída e a resposta carrega `exitWait`; ali permanece
request/reply.

Fatias propostas:

| Fatia | O que faz | Economia por travessia (só Car) | Risco |
|---|---|---|---|
| V2a | `LeaveLink` sem resposta no caminho simples; o reply de entrada avisa se o Link exige ack | -1 mensagem, -1 callback | Baixo |
| V2b | Pular o `RequestLinkAccess` quando o Node não tem controle | -1 round trip | Médio: o Car precisa saber se o Node é controlado |
| V2c | Eliminar a resposta de entrada, Link agenda e o carry (`mesoRoundingCredit`, `mesoLastExitTick`) viaja por `EnterLinkData` | -1 round trip | Alto: é onde o mecanismo cross-TM é necessário |

Restrições do V2a: só Car (Bus, Bicycle e Motorcycle têm handlers próprios), só runtime conservador (o Time Warp mantém a
resposta), atrás de flag, preservando o `tick+1` do MESO (ou `tick` com `htc.meso.immediate-node-transfer`). Medir com o
mesmo controle desligada/desligada/ligada.

V2a implementado e medido para Car, Bus, Bicycle e Motorcycle (seções 9, 11 e 12). V2b, como proposto, é inválido (seção 10). Sem ganho de tempo de parede detectável (seção 12).

## 8. Como reproduzir

Gerar: `htc-scenarios/scripts/scenario/generate_hybrid_scenario.py --rows 10 --cols 10 --num-persons 500 --num-cars 500
--num-bus-lines 2 --num-subway-lines 1 --seed 11 --model mobility --output-dir <dir>`.

Rodar (single-node, sem Kafka local; o flush final dos link-states falha depois do fim da simulação, então raspar
`localhost:9001/metrics` a cada segundo e guardar a última leitura que contém `htc_link_traversals`; encerrar o processo
quando aparecer `report flush failed`, que ele fica tentando reconectar ao Kafka):

```
JAVA_TOOL_OPTIONS="--add-opens=java.base/java.lang=ALL-UNNAMED --add-opens=java.base/jdk.internal.misc=ALL-UNNAMED"
HTC_CACHE_STRATEGY=disabled HTC_USE_DYNAMIC_WEIGHTS=false HTC_RUNTIME_MODE=single-node
HTC_MODEL_NAMESPACE=mobility HTC_MOBILITY_DELEGATED_ENTRY_SCHEDULING=<true|false>
HTC_TIME_MANAGER_SCHEDULING_STRATEGY=cluster-pool HTC_TIME_MANAGER_PER_NODE=4 HTC_TIME_MANAGER_INSTANCES=4
HTC_REPORT_PARQUET_DIRECTORY=<dir> HTC_SIMULATION_CONFIG_FILE=<scenario>/simulation.json HTC_METRICS_PORT=9001
java -jar target/scala-3.3.5/hyperbolic-time-chamber-3.10.0.jar
```

Comparar conteúdo: ler os Parquet com `pyarrow` (colunas `entity_id`, `tick`, `event_type`, `data`) e comparar o
multiconjunto `(entity_id, tick, event_type, data)` excluindo `execution_timing_summary`, sempre contra um controle
desligada/desligada.

Testes: `DelegatedSchedulingCrossOwnerSpec` (2 TMs, 1 e 8 LPs no mesmo tick, atraso de 1 tick) e
`LocalTimeManagerBatchStallSpec` (finish com revisão antiga). Suíte completa: 1803 verdes, 1 flaky conhecido.

## 9. V2a: `LeaveLink` sem resposta (implementado)

Mudança (só `model.mobility`, só Car, só runtime direto conservador, atrás de `HTC_MOBILITY_LEAVE_WITHOUT_REPLY`):

- `LinkInfoData.leaveAckRequired` (padrão `true`): o Link diz na resposta de entrada se vai exigir ack na saída. Só diz
  `false` no caminho MESO simples, para Car que não nasce no fim do link, com a flag ligada.
- `LeaveLinkData.replyRequired` (padrão `true`): o Car declara o que decidiu; o Link só responde quando é pedido. Um Car
  que perca a informação volta ao comportamento antigo.
- O Car completa a saída na hora com o mesmo código do handler da resposta (`CarLinkHandler.completeLeave`), usando o
  comprimento que guardou na entrada. O `leaveAckRequired` volta a `true` ao sair do link.
- Links com `mesoCapacity`, MICRO e os demais tipos de veículo mantêm request/reply.

Medição (10x10, 500 carros, seed 11, `cluster-pool` ×4, V1 desligada):

| Run | Mensagens enviadas | Eventos processados | Ops no TM (schedule+finish) | Travessias (meso/micro) |
|---|---|---|---|---|
| flag desligada | 172195 | 441328 | 193521 | 12366 / 2611 |
| flag desligada (controle) | 172195 | 441324 | 193516 | 12366 / 2611 |
| flag ligada | 166915 | 430767 | 188238 | 12366 / 2611 |

- Mensagens: -5280 (-3,1%), exatamente uma por travessia MESO de Car. `CA_total` de 11,50 para 11,14.
- Eventos processados: -10561 (-2,4%), cerca de 2 por travessia. Ops no TM: -5283 (-2,7%).
- Equivalência: contagem por tipo de evento idêntica; diferenças de conteúdo (7247 e 7255 linhas) no nível do controle
  desligada/desligada (7194), nos mesmos tipos de evento.
- Testes: `LinkVehicleFlowHandlerSpec` (resposta de entrada e de saída), `CarLinkHandlerLeaveSpec` (equivalência com o handler
  da resposta, trip contínuo e rota esgotada, reset do flag). `model.mobility.*`: 578 verdes.

Lição: a primeira versão guardava o ack com `requiresReplyCorrelation`, que é `isTimeWarp || directConservative`, ou seja,
verdadeiro justamente no runtime direto, e desligava o ganho. Os testes unitários passaram e só a medição de mensagens
acusou. Não há teste de ator para essa guarda; a verificação é o contador de mensagens. Mudar para `!isDirectConservativeRuntime`.

Lacuna: o V2a ainda não foi medido em `auto` (um `NodeLocalTimeManager`) nem em multi-nó.

## 10. V2b como proposto é inválido; para onde o ganho está

O plano era pular o `RequestLinkAccess` quando o Node não tem controle. A leitura do `NodeEventHandler` mostra que isso
não vale:

- Todo Link sem `mesoCapacity` registra a sua capacidade no Node de origem (`RegisterLinkCapacityData` em
  `Link.handlePostLoadRegistration`). Logo `availableCapacity.contains(alvo)` é verdadeiro em todo link comum.
- Cada concessão decrementa esse contador e cada `LeaveLink` devolve um `LinkCapacityFreed` que o incrementa. Sem folga o
  Node enfileira o veículo e responde `Full` (retropressão, `WaitingCapacity`). O request é a reserva de capacidade, então é
  consistency-critical: o Node precisa responder em todos os ramos e o Car precisa da resposta.
- Pular o request eliminaria a retropressão. Só seria válido com uma mudança de modelo (admissão no Link, ou capacidade
  nunca limitante), que é uma decisão de fidelidade, não uma otimização.
- Já o `scheduleSignalWake` só continua inline no mesmo tick com `usesNodeLocalScheduling`; em `cluster-pool` o Car agenda
  a si mesmo (uma op de TM e um callback a mais por travessia). No padrão (`auto`, node-local) isso já é inline.

Decomposição das mensagens no run 10x10 com o V2a ligado (166915 no total):

| Mensagens | Qtde | Parte |
|---|---|---|
| `MicroUpdate` (Link) | 55644 | 33% |
| `LinkCapacityFreed` (Link -> Node) | 14977 | 9% |
| `RequestLinkAccess` (Car 5440 + Bus 8569) e `ReceiveLinkAccess` | 14009 + 14009 | 17% |
| `ReceiveEnterLinkInfo` | 12368 | 7% |
| `ReceiveLeaveLinkInfo` (quase todas do Bus) | 7086 | 4% |
| Bus `EnterLink` / `LeaveLink` | 8571 / 8569 | |

O Bus domina as travessias MESO (8569 contra 6440 do Car) e ainda recebe a resposta de saída que o V2a removeu só para o
Car. O handler de saída do Bus também só usa `data.linkLength`, mas Bus, Bicycle e Motorcycle não guardam o comprimento do
link na entrada (só o Car guarda `currentLinkLength`); estender exige guardar esse valor (campo de estado e cópia de
snapshot) e um `completeLeave` por tipo. Ganho estimado no Bus neste cenário: até 7086 mensagens (4,2%).

O V2c (eliminar a resposta de entrada) continua sem caminho simples: a resposta carrega o estado do Link (contagem de
carros, tempo de viagem, carry de arredondamento) que o veículo não tem como obter de outro modo, e o Link→Car por
agendamento não entrega dados. Só uma mudança de modelo (o Link como dono do relógio, com o veículo reativo) o resolveria.

## 11. V2a para o Bus (implementado)

O handler de saída do Bus também só usava `data.linkLength`. O Bus não guardava o comprimento do link, então ganhou
`BusJourneyState.mesoLinkLength` e `leaveAckRequired` (no estado do percurso, que migra com o estado). O `BusLinkHandler`
foi refatorado como o do Car (`completeLeave` compartilhado entre a resposta e a saída direta) e o Link passou a
aceitar `Car` e `Bus` em `LinkVehicleFlowHandler.skipsLeaveReply`. Bicycle e Motorcycle continuam com request/reply.

Medição (10x10, 500 carros, `cluster-pool` ×4, V1 desligada, flag do V2a ligada):

| Run | Mensagens | Eventos processados | Ops no TM (schedule+finish) | `CA_total` |
|---|---|---|---|---|
| flag desligada | 172195 | 441328 | 193521 | 11,50 |
| Car apenas (seção 9) | 166915 | 430767 | 188238 | 11,14 |
| Car e Bus | 159829 | 416597 | 181156 | 10,67 |

- Mensagens: -12366 (-7,2%) em relação à desligada, exatamente uma por travessia MESO. As 1312 `ReceiveLeaveLinkInfo`
  restantes são do `RailLink` do metrô.
- Eventos processados: -24731 (-5,6%). Ops no TM: -12365 (-6,4%).
- Travessias idênticas (12366 / 2611); contagem por tipo de evento idêntica; diferenças de conteúdo (6923 linhas) abaixo do
  controle desligada/desligada (7194).
- Testes: `BusLinkHandlerLeaveSpec` (equivalência com o handler da resposta, rota contínua e esgotada, reset do flag),
  `LinkVehicleFlowHandlerSpec` (Bus passa a pular a resposta; Bicycle mantém).

## 12. Tempo de parede, `auto`, Bicycle e Motorcycle

### Tempo de parede e estratégia `auto`

`simulation_loop` reportado pelo simulador, 10x10 com 500 carros, 3 repetições alternadas por configuração
(flag do V2a desligada/ligada):

| Estratégia | Flag desligada | Flag ligada | Mensagens (desligada -> ligada) |
|---|---|---|---|
| `cluster-pool` ×4 | 67,1 s (dp 2,3) | 65,8 s (dp 0,6) | 172195 -> 159829 |
| `auto` (um `NodeLocalTimeManager`) | 67,9 s (dp 2,7) | 66,6 s (dp 2,8) | 166034 -> 154146 |

A redução de mensagens é a mesma nas duas estratégias (-7,2%). O tempo cai ~2% nas duas, dentro do ruído (dois runs idênticos
chegaram a diferir 13%, 76,1 s contra 67,4 s). **Não há ganho de tempo detectável neste cenário com 3 repetições.** Detectar 2%
exigiria muito mais repetições. A redução de mensagens não se traduziu em tempo: o laço é dominado por outros custos
(`MicroUpdate`, roteamento, sincronização).

### Bicycle e Motorcycle

Mesmo molde do Bus: `mesoLinkLength` e `leaveAckRequired` como parâmetros do estado (`BicycleState`, `MotorcycleState`),
`completeLeave` compartilhado entre a resposta e a saída direta, e `skipsLeaveReply` passa a aceitar os quatro tipos. Só o
Subway (`RailLink`) mantém a resposta.

Cenário misto (10x10, 200 carros, 150 bicicletas, 150 motos, 2 linhas de ônibus, 1 de metrô, seed 11, `cluster-pool`):

| Run | Mensagens | `ReceiveLeaveLinkInfo` de Link |
|---|---|---|
| flag desligada (4 runs) | 151281 | 10698 |
| flag ligada | 140581 | 0 |

- Mensagens: -10700 (-7,1%), uma por travessia MESO (10698). As 1298 restantes são do `RailLink`.
- Contagem por tipo de evento idêntica entre todos os runs. Diferenças de conteúdo (linhas): desligada/desligada 5237 a 6272;
  desligada/ligada 5928 a 6415. As faixas se sobrepõem, embora a ligada fique um pouco mais alta na média; com poucas amostras
  não é possível separá-las. As 5 linhas de `subway_station_passenger_arrived` que só apareceram contra a flag ligada também
  aparecem entre runs com a flag desligada (4, 4, 4 e 7): é a ordem de chegada no mesmo tick.
- **A Motorcycle não foi exercitada de ponta a ponta**: nenhuma moto apareceu nas mensagens do cenário (só Car 2546, Bus 8567 e
  Bicycle 1858 de `LeaveLink`). Ela só tem cobertura unitária (`MotorcycleLinkHandlerLeaveSpec`).
- Testes: `BicycleLinkHandlerLeaveSpec`, `MotorcycleLinkHandlerLeaveSpec`, `LinkVehicleFlowHandlerSpec`. `model.mobility.*`: 589 verdes.

### Leitura do `MicroUpdate` (nada implementado)

`MicroUpdate` (33% das mensagens) é fire-and-forget: o Link simula todos os veículos do link e envia a cinemática a cada um,
uma mensagem por veículo por tick. O que o veículo faz com ela: espelha `microState`, atualiza `sumoArrivalSpeed`, acumula
emissões por sub-tick (`CarEmissionHandler.onMicroUpdate`) e, a cada N atualizações, emite `micro_update` (desligado por padrão).
O Bus usa a posição para sondar paradas. Reduzir isso significa enviar as amostras em lote no `MicroLeaveLink` (ou o Link
acumular), o que muda quando o estado do veículo é observável no meio do link; só vale para Car, Bicycle e Motorcycle, não para o
Bus. É uma decisão de modelo, não de protocolo, e não foi feita.

## 13. Onde o tempo realmente vai (perfil do laço)

Contexto: cortar mensagens (seções 9 a 12) não mudou o tempo de parede. Perfil do laço no cenário 10x10, estratégia `auto`,
flag do V2a desligada.

Métricas do próprio simulador (`htc_manager_message_seconds`, `htc_tick_duration_seconds`):

- 47753 ticks em ~68 s, cerca de **1,4 ms por tick**. A CPU média do processo é ~4,5 núcleos de 12, o GC é ~3%.
- O `NodeLocalTimeManager` fica ocupado ~35 a 42 s do laço (cerca de 60%), numa só mailbox. O GTM fica ocupado ~3,5 s.
- Maiores custos no manager: `DirectProcessed` (279 mil chamadas, ~36 us), `WakeClaimed` (~75 us), `ExecuteConservativeBatch`
  (~160 us por tick) e `CollectConservativeReady` (~100 us por tick).
- A flag do V2a reduz os callbacks `DirectProcessed` em ~4% e quase não muda o tempo ocupado do manager, por isso o tempo de
  parede não se move.

JFR (HotSpot; a JVM padrão desta máquina é IBM Semeru/OpenJ9, que não tem JFR, então o perfil rodou em um JDK Oracle 21):

- `HashMap.filterInPlace` é o método mais quente sob o manager (218 de 784 amostras, 28%), todo dentro do handler de
  `ExecuteConservativeBatch`. Era a varredura de `directProcessed` a cada tick novo (a tabela de um `mutable.HashMap` não
  encolhe depois do pico do startup). **Corrigido** em `perf(runtime)`: índice por tick.
- Montagem de strings de diagnóstico a cada tick (`pendingState()`, `counters()` e as notas `READY-REPORTED`, `DRAIN-SENT`,
  `GRANT`): cerca de 10% das amostras do manager. **Não alterado**: mexe no que o trace mostra quando algo falha.
- Também aparecem `sendSpontaneousEvent`, `readyOrderedSchedules` e `EventOrder.root` (monta chave em string).

Efeito da correção (4 pares alternados, jar antigo contra novo, `auto`, máquina com carga externa):

| | Antigo | Novo |
|---|---|---|
| `ExecuteConservativeBatch`, us por chamada | 192,8 / 128,6 / 239,6 / 122,2 (média 170,8) | 129,6 / 105,5 / 121,3 / 112,5 (média 117,2) |
| `simulation_loop`, s | 85,0 / 65,8 / 128,8 / 66,1 | 73,8 / 68,7 / 73,0 / 67,9 |
| Resultado simulado | 11888 meso, 2520 micro | idêntico |

O custo por chamada cai ~27 a 31% em todos os pares. O tempo de parede não melhora de forma distinguível: o melhor antigo
(65,8 s) e o melhor novo (67,9 s) estão no ruído, e a máquina tinha load average de 12 a 27 por processos alheios (um run
antigo chegou a 128,8 s). O laço continua limitado pela sincronização por tick: cada tick é uma rodada GTM->TM
(Collect/Ready, Execute/Complete) mais drenos e liquidações das partições, com pouco trabalho útil por tick (~9 eventos).

Próxima alavanca (não implementada): reduzir o custo fixo por tick ou o número de rodadas. Por exemplo, o TM responder
`ConservativeReady` junto com o `ConservativeBatchComplete` evitaria uma ida e volta por tick; é uma mudança no protocolo
do GTM, com riscos de congelamento de migração, pausa e parada.

Ressalva sobre testes: `DelegatedSchedulingCrossOwnerSpec` falhou (timeout de 10 s) nas duas primeiras execuções logo após o
build, durante a carga externa, e passou em 28 execuções seguintes, inclusive sob carga sintética de 12 processos. Não foi
possível reproduzir nem obter a mensagem completa da falha; a causa não está determinada.

## 13. E2a: o Link é dono do evento de saída (implementado, 2026-11-23)

Objetivo: chegar ao desenho da proposta (saída conduzida pelo Link) mantendo o resultado do hybrid, que foi validado contra
SUMO e MATSim. Cada etapa só passa se travessias, viagens e conteúdo dos relatórios ficarem dentro do ruído do controle.

Mudança (só `model.mobility`, só Car, só MESO simples, só runtime direto conservador, atrás de
`HTC_MOBILITY_LINK_OWNED_EXIT`, desligada por padrão):

- O Car manda `EnterLinkData.delegatedEntry` com `deferReply = true` (carry de arredondamento incluído) e não reserva
  wake. Ele termina o spontaneous como antes e continua esperando a resposta de entrada.
- O Link calcula o tick de saída com a mesma fórmula do V1, guarda a resposta em `LinkState.pendingMesoExits` (obrigação
  de resposta, por isso no estado) e agenda a si mesmo para a saída mais cedo.
- No `actSpontaneous` o Link envia as respostas vencidas (`answerDueExits`) e devolve o próximo tick pendente, que é
  fundido com o agendamento que o método já fazia.
- A resposta leva `LinkInfoData.entryTick`. O Car roda a contabilidade da entrada com esse tick, então o relatório
  `enter_link` mantém o `tick` do payload original. Como o Car recebe a resposta no tick de saída, ele continua o wake
  inline (`mesoExitTick = None; requestSignalState()`). No node-local um wake no mesmo tick não é reagendado.
- Se a travessia não dura nenhum tick, ou o veículo não é Car, vale o caminho antigo (resposta imediata).

Armadilhas encontradas:

1. `recomputeAndPublishMesoDynamics` substitui `state` por uma cópia. Gravar `pendingMesoExits` na instância lida antes
   dele perdia a lista, e nenhum Car recebia resposta. Reler `getLinkStateFn()` ao gravar. O teste de regressão cobre isso.
2. A coluna `tick` da linha do parquet é o tick de emissão. O `enter_link` agora é emitido no tick de saída, então o
   comparador usa o `tick` do payload para esse tipo.
3. Single-node com `auto` também não é bit-exato (off/off difere em 684 linhas no 4x4). O controle off/off é obrigatório.

Medição (single-node, `auto`, seed 11):

| Cenário | Run | Travessias meso/micro | Viagens concluídas | Mensagens | Linhas diferentes de off1 |
|---|---|---|---|---|---|
| 4x4, 40 carros | off1 | 4103 / 33 | 80 | – | – |
| 4x4, 40 carros | off2 | 4103 / 33 | 80 | – | 684 |
| 4x4, 40 carros | on | 4103 / 33 | 80 | – | 782 |
| 10x10, 500 carros | off1 | 11888 / 2520 | 1000 | 166035 | – |
| 10x10, 500 carros | off2 | 11888 / 2520 | 1000 | 166027 | 10355 |
| 10x10, 500 carros | on | 11888 / 2520 | 1000 | 166030 | 11444 |

Conclusão: equivalente ao hybrid dentro do ruído do controle, e sem ganho de mensagens (as mesmas duas por entrada:
pedido e resposta). Ops no TM: schedule +2100, finish −1477 no 10x10. É a base para o E2b, em que o Link pede a
transferência ao Node no evento de saída e funde a resposta do Node com a resposta de entrada adiada; aí sai o
`RequestLinkAccess` do Car e o `LeaveLink`.

Testes: três novos em `LinkVehicleFlowHandlerSpec`. Suíte completa: 1826 verdes e `SettingsRoutesHttpSpec` (flaky
conhecido, passa isolado).

## 14. E2b: o Link pede ao Node e executa a saída (implementado, 2026-11-23)

Duas flags novas, em cima de `HTC_MOBILITY_LINK_OWNED_EXIT` (seção 13):

- `HTC_MOBILITY_LINK_REQUESTS_ACCESS` (E2b-1): no tick de saída o Link envia o `RequestLinkAccessData` ao Node em nome do
  Car e funde a resposta do Node com a resposta de entrada adiada (`LinkInfoData.access`). O Car deixa de pedir ao Node.
- `HTC_MOBILITY_LINK_LEAVES_AT_GRANT` (E2b-2): quando o primeiro reply do Node é verde com capacidade, o Link remove o
  veículo do link, recalcula a dinâmica MESO, informa `LinkCapacityFreed` e conta a travessia. O Car recebe
  `LinkInfoData.leaveDone` e conclui a saída inline, sem enviar `LeaveLinkData`.

Pontos do desenho:

- O Node continua dono da reserva de capacidade e do backpressure. O Link só muda quem pergunta.
- `RequestLinkAccessData.requesterId/requesterShard/requesterSeq` fazem o Node ordenar, cancelar e relatar pelo veículo
  (`PendingLinkAccessRequest.orderId`) e ecoar o `seq` do Car em `LinkAccessData.requestSeq`. Sem isso a correlação de
  resposta da direct runtime (`requiresReplyCorrelation`) descarta o reply como obsoleto.
- O Car registra a resposta de acesso como aguardada ao enviar `EnterLink` (`Movable.enterLink`), com a chave
  `link-access:<linkId>` que o `CarSignalHandler` já usa.
- Capacidade cheia: o primeiro reply segue fundido (o Car vai a `WaitingCapacity`) e o grant tardio chega ao Link, que o
  encaminha ao Car sem mudança. Vermelho: o Car reagenda e, depois da espera, pede ao Node ele mesmo.

Mensagens por travessia MESO simples de Car, com a saída sem resposta (V2a) ligada:

- Antes: `EnterLink`, reply de entrada, `Car→Node`, `Node→Car`, `LeaveLink` (5).
- E2b-1: `EnterLink`, `Link→Node`, `Node→Link`, reply fundido, `LeaveLink` (5). O pedido ao Node ganhou um salto
  (`Node→Link→Car`), que paga a fusão com o reply de entrada. Medido, não muda nada (166035 = 166035 no 10x10).
- E2b-2: o Link executa a saída quando vê o grant, então o `LeaveLink` some (4). É a única economia real.

Medição (10x10, 500 carros, single-node, seed 11):

| Configuração | Mensagens | Ops finish no TM | Travessias meso/micro | Viagens |
|---|---|---|---|---|
| tudo desligado | 166035 | 160951 | 11888 / 2520 | 1000 |
| E2b-1 | 166035 | – | 11888 / 2520 | 1000 |
| só V2a (saída sem resposta) | 154140 (−7,2%) | 149067 | 11888 / 2520 | 1000 |
| V2a + E2a + E2b-1 + E2b-2 | 149690 (−9,8%) | 143138 | 11888 / 2520 | 1000 |

Linhas de relatório diferentes (mesmo conteúdo, comparador pelo `tick` do payload): controle off/off 10355; E2b-2 contra
V2a 11155. Mesmos tipos de evento, ordem de grandeza do controle.

Limites: só Car, MESO simples, só runtime direto conservador. O Bus domina as travessias MESO neste cenário
(~8,5k contra ~6,4k do Car) e ainda usa o caminho antigo. O ganho adicional sobre o V2a é de 2,9% das mensagens.
Tempo de parede não medido (V2a não mostrou ganho detectável, ver seção 12).

## 15. E2 para o Bus (implementado, 2026-11-23)

O Bus ganhou as mesmas três flags do Car (seções 13 e 14): `deferReply` na entrada, pedido ao Node pelo Link e saída feita
pelo Link no grant. O Link calcula o tick de saída do Bus com `MesoLinkTiming.busTravelSeconds/busDelegatedExitTick`
(trunca sem carry e trata velocidade zero, diferente do Car).

Armadilha que custou duas rodadas: com `htc.meso.immediate-node-transfer` ligado, `completeLeave` pede um wake no mesmo
tick (`Some(tick)`). O time manager só concede esse wake se o ator ainda não rodou duas vezes no tick. No baseline o Bus
sempre já tinha rodado dois wakes (o de saída e o disparado pelo verde do Node), então a continuação caía em T+1, que é o
tick da parada. Com a saída inline o Bus rodava menos wakes e continuava em T (um tick mais rápido por link; no 4x4 o ciclo
foi de 21 para 20 ticks). Reagendar o wake com `scheduleEvent(currentTick)` a partir da resposta também falha: o TM adia esse
wake para T+1 em alguns casos, atrasando a saída em um tick. A solução é continuar inline e forçar `tick + 1` em
`BusLinkHandler.completeLeave` quando o Link é dono da saída (`BusJourneyState.linkOwnedExit`). O Car não depende disso
porque `Movable.finishOrContinueSpontaneous` continua inline.

Medição (10x10, 500 carros, single-node, seed 11), todas as flags ligadas:

| Configuração | Mensagens | Ops finish no TM | Travessias meso/micro | Viagens |
|---|---|---|---|---|
| tudo desligado | 166035 | 160951 | 11888 / 2520 | 1000 |
| só V2a | 154140 (−7,2%) | 149067 | 11888 / 2520 | 1000 |
| E2 só Car | 149690 (−9,8%) | 143138 | 11888 / 2520 | 1000 |
| E2 Car + Bus | 143086 (−13,8%) | 161617 | 11890 / 2520 | 1000 |

Fidelidade: duração média das viagens de carro 120,8 em todos os runs, e as viagens de ônibus e metrô têm as mesmas
durações. Por carro, 264 viagens diferem do baseline contra 245 entre dois runs iguais do controle (diferença máxima de
duração 91 contra 100 ticks). Os ônibus são determinísticos no baseline (boff1 = boff2 linha a linha) e aqui a trajetória
do ônibus 464 é idêntica (0 diferenças em 7304 linhas), mas a do 468 diverge a partir do evento 2056 por causa da ordem
entre veículos no mesmo tick; por isso as linhas de relatório diferentes (78556) superam o controle (10460), concentradas
em `bus_stop_passengers_loaded`, `enter_link`/`leave_link` e `sumo_summary_step`. Os agregados ficam iguais.

Ops de schedule no TM sobem (5445 para 14029) porque o Link agenda a si mesmo; o `finish` volta a 161617 porque o Bus tem
mais wakes por travessia que o Car (parada de passageiros).

## 16. Custo de CPU e tempo de parede (2026-11-23)

Máquina com carga externa (load average de 2 a 12 durante as medições), então o tempo de parede varia até 2x entre runs
iguais. Troquei a métrica pelo CPU do processo (`ps -o times`, user+sys de todas as threads, 10x10, 500 carros, single-node).

| Configuração | CPU por run (s) | Média |
|---|---|---|
| tudo desligado | 199, 214, 206 | 206 |
| só saída sem resposta (V2a) | 257, 204 | 230 |
| V2a + E2a (saída do Link) | 227, 264 | 245 |
| V2a + E2a + E2b-1 | 246, 233 | 240 |
| todas as flags (E2 Car + Bus) | 239, 250, 244 | 244 |

Leitura: nenhuma configuração reduz o CPU. As que ligam a saída do Link ficam cerca de 15 a 18% acima do baseline, embora
enviem 13,8% menos mensagens. A ablação por flag não é conclusiva (V2a sozinho variou de 204 a 257), mas o conjunto das
configurações com E2 fica sempre acima da faixa do baseline (199 a 214). O tempo de parede foi 22,3 s contra 29,3 s em médias
de 3 runs, dentro do ruído.

Hipótese, não testada: o Link agenda a si mesmo (ops de schedule de 5445 para 14050) e o Bus roda mais wakes por travessia,
então o TM faz mais trabalho por tick do que economiza em mensagens. Em single-node a mensagem local é barata; o ganho
esperado da proposta está em mensagens remotas e em vários nós, que ainda não medimos (o harness de duas JVMs existe).

Sobre o protocolo de barreira: `CollectConservativeReady` / `ConservativeReady` / `ExecuteConservativeBatch` /
`ConservativeBatchComplete` somam 4 mensagens por worker por rodada. Colar o `Ready` no `BatchComplete` só é seguro com um
único worker: com vários, o frontier de um worker pode mudar depois, quando outro entrega eventos a ele no mesmo batch, e o
`Ready` precisa ser lido depois de todos completarem. O ganho seria limitado a single-node, que é onde medimos que a
sincronização por tick domina, mas sem medição confiável não dá para validar um ganho dessa ordem nesta máquina.

## 17. Dois nós (2026-11-24)

Harness: `benchmark_node_local_scheduler.py --compare linkexit` (em `htc-scenarios`, fora de git), duas JVMs em loopback
fixadas em 4 CPUs, `node-local-tick`, 2 workers por nó, cenário 8x8 só MESO com 300 pessoas/carros (sem ônibus/metrô),
`model.mobility`, `immediate-node-transfer=false` (o validador exige o tick de permanência). Braços: as quatro flags
desligadas contra ligadas. 1 par de aquecimento e 3 pares medidos, ordem alternada. O harness aborta se o par divergir em
viagens concluídas, resumos diários ou distâncias; não abortou.

Bloqueios resolvidos no caminho:

- `placement = "node-local"` (padrão) faz o `NodeLocalReporters` perguntar `GetRoutees` ao router do pool, que fica em outro
  nó; a mensagem não tinha serializador e gerava um erro por segundo. `application.conf` agora liga `GetRoutees$` e `Routees`
  ao Kryo.
- O validador fixava `hybrid.actor.*` e exigia `timeManagerType`/`randomSeed` no cenário; agora detecta o namespace e aceita
  a ausência desses campos.
- Meus novos tipos serializam sem registro (`id-strategy = automatic`), confirmado em dois nós.

| Par | Tempo de simulação (s) off / on | CPU (s) off / on | Mensagens remotas off / on |
|---|---|---|---|
| 1 | 22,7 / 22,3 | 312,8 / 277,2 | 29548 / 26935 |
| 2 | 17,9 / 14,2 | 254,3 / 212,0 | 29394 / 25642 |
| 3 | 13,7 / 16,6 | 191,3 / 242,7 | 29384 / 26183 |
| mediana | 17,9 / 16,6 (−7,2%) | 254,3 / 242,7 (−4,6%) | 29394 / 26183 (−10,9%) |

- Mensagens remotas: queda de 10,9% (bytes −13,1%), consistente (as faixas não se sobrepõem: off 29384 a 29548, on 25642 a
  26935). O tráfego de agendamento do TM não muda (6655 contra 6783); a queda vem das mensagens de domínio entre atores de nós
  diferentes (cerca de −14%) e de relatórios (−16,7%).
- Tempo e CPU: as medianas caem 7,2% e 4,6%, mas as faixas se sobrepõem totalmente (o par 3 inverte o sinal) e o load do
  host chegou a 12 a 22. Não dá para afirmar ganho de tempo; só se pode dizer que não há piora detectável em dois nós, ao
  contrário do single-node (seção 16).
- Sincronização do TM sobe 22,6% na mediana, de valores pequenos (0,4 a 1,3 s).

## 18. E4 (Node publica a fase ao Link): não preserva o resultado (2026-11-24)

Análise, sem código. A resposta de vermelho do Node não é só a fase:

- `queuePosition` vem de `NodeState.signalWaitingCounts[targetLinkId]`, incrementado a cada pedido vermelho para aquele
  link de destino, de qualquer link de aproximação, e zerado quando a fase fica verde (`NodeEventHandler`, linhas 130, 151
  e 554). O Car calcula `waitUntilTick = nextTick + queuePosition * headway` (`CarSignalHandler`, linha 140), então o contador
  alimenta diretamente o tempo de viagem.
- No verde, o pedido ao Node é a reserva de capacidade do link de destino (decremento na concessão, `LinkCapacityFreed` na
  devolução, `WaitingCapacity` quando cheio), também compartilhada entre links de aproximação.

Um Link que conhecesse a fase por assinatura poderia decidir "vermelho" sozinho, mas não conseguiria reproduzir
`queuePosition` (estado compartilhado entre vários Links) nem a reserva de capacidade. Dispensar o pedido ao Node muda o
modelo: as esperas no vermelho e o backpressure passam a depender de outro critério. Portanto o E4 só seria possível como
mudança de fidelidade, e não como otimização que mantém os resultados validados contra SUMO/MATSim. Fica fora do escopo
enquanto o critério de aceite for a equivalência com o hybrid.

O que a assinatura permitiria sem mudar o modelo: nada além do que o E2b já faz (o Link pergunta uma vez por saída, e
o re-pedido depois do vermelho continua partindo do veículo).

## 19. Permissão publicada pelo Node (medição de folga, 2026-11-24)

Ideia (do usuário): os links de destino informam sua capacidade ao Node; o Node, com o semáforo quando houver, publica a
permissão de cada movimento aos links de aproximação, e a contrapressão se propaga. É o `MovementPermissionChanged` da
proposta com a reserva de capacidade incluída (pergunta aberta 4).

Medição (baseline 10x10, 500 carros, instrumentação temporária no Node, revertida): em 13440 decisões de reserva, 99,8%
tinham mais de 10 vagas livres, 0,2% capacidade desconhecida e nenhuma estava cheia ou com 1 a 10 vagas. Nesse cenário o
Node sempre responde "concedido", então qualquer esquema de permissão publicada preservaria o resultado e eliminaria as
26880 mensagens de pedido/resposta. O cenário não exercita congestionamento, então não valida a regime em que a fidelidade
importa (spillback), onde a vaga é disputada entre links de aproximação.

### 19.1 Regime congestionado e ruído do baseline

Cenário: o mesmo 8x8 só MESO com 300 carros, com `capacity` de cada link reduzida em `links_0.json` (600 original, 8, 4, 2).
Baseline (tudo desligado): capacidade 600 e 8 sem espera por vaga; 4 com espera leve (soma de `waitingTime` 1116 a 1704);
2 com espera pesada (soma 53432 a 148940, duração média 2246 a 2437 ticks). As 600 viagens completam em todos, sem gridlock;
as travessias são idênticas (3102).

O ruído entre dois runs iguais é grande no regime congestionado: capacidade 2, off/off, duração média 2437,6 contra 2245,9,
soma de espera 88772 contra 53432, diferença média por viagem de 999 ticks (233 de 300 viagens diferem). Capacidade 4: 607,6
contra 646,0. Então a equivalência por viagem não é verificável aí; vale o agregado contra a faixa de vários runs iguais.

E2 (Car + Bus, todas as flags) no regime congestionado, uma execução por capacidade: duração média 2336,9 (capacidade 2) e
635,5 (capacidade 4), dentro da faixa dos dois baselines (2246 a 2437 e 607 a 646); mensagens 22575 → 17594 (−22%) e
22248 → 16655 (−25%); travessias idênticas (3102). Primeira vez que o E2b é exercitado com capacidade cheia (`Full` e
concessão tardia encaminhada pelo Link), sem travar.

### 19.2 Especificação: cotas de capacidade publicadas pelo Node (proposta, não implementada)

Objetivo: o link de aproximação decide a saída sem consultar o Node enquanto houver folga ampla, mantendo o regime
disputado exatamente como hoje (pedido e resposta ao Node, FIFO por chegada).

1. Dono: o Node continua dono de `availableCapacity[destino]`. Os links de destino continuam informando-o
   (`RegisterLinkCapacity` na carga e `LinkCapacityFreed` por vaga liberada).
2. Cota: para cada par (link de aproximação A, destino D) o Node pode publicar `PermitGrant(A, D, budget, version)`. A cota
   sai de `availableCapacity[D]` na hora da publicação (a vaga fica reservada para A). Condição para publicar: folga ampla,
   `availableCapacity[D] - reservadoEmCotas >= limiar`, e o movimento sem semáforo vermelho nem regra de junção.
3. Uso: na saída, A consome uma unidade da cota local sem mensagem ao Node. Sem cota (zero, revogada ou versão antiga) A
   usa o pedido e resposta atuais, que continuam exatos.
4. Relatório de consumo: A informa em lote, no fim do tick em que consumiu, `PermitUsed(A, D, n, version)`; o Node abate
   a cota e repõe até o teto se ainda houver folga. Sem o relatório o Node ficaria cego, então ele é parte do protocolo.
5. Revogação: quando a folga cai abaixo do limiar, o Node publica `PermitRevoke(A, D, version+1)` e passa a atender A pelo
   pedido e resposta. Cota já consumida sem relatório é contada pelo `PermitUsed` que chegar depois (o Node nunca usa uma
   vaga que A já gastou: a reserva da cota é descontada de `availableCapacity` desde a publicação).
6. Semáforo: movimentos com semáforo ou junção nunca recebem cota; vermelho continua sendo resposta do Node (preserva
   `queuePosition`).
7. Segurança: a soma de cotas publicadas nunca excede `availableCapacity[D]` no momento da publicação, então nenhuma
   concessão local pode estourar a capacidade. Perde-se a ordem FIFO entre links de aproximação só enquanto a folga for
   ampla, onde todo pedido seria concedido de qualquer forma.
8. Custo: pedido e resposta por travessia (2 mensagens) viram um relatório por link por tick; `LinkCapacityFreed` continua.

Pontos a decidir antes de implementar: valor de `limiar` e do teto de cota (por tick? por link de aproximação?), e se o
relatório de consumo pode ser agregado por Node em vez de por link.

### 19.3 Cotas implementadas (`HTC_MOBILITY_LINK_PERMITS`, 2026-11-24)

Implementação da seção 19.2, sem relatório de consumo: a cota sai do contador do Node na hora da concessão
(`availableCapacity -= budget`), então o consumo local não muda o contador e só o saldo precisa voltar, na revogação.

- Node (`NodeEventHandler`): na concessão imediata para um Link que pede em nome de um veículo, sem junção, sem decisão em lote
  e com capacidade conhecida, `issuePermit` calcula `spare = availableCapacity - max(2, ceil(0.25 * capacidade))` e a cota
  `min(8, spare / (aproximações vistas + 1))`; abaixo de 2 não há cota. A cota viaja em `LinkAccessData.permit`. Quando o
  contador chega a `<= reserva` (após uma concessão ou ao bufferizar um pedido), `revokePermitsIfScarce` envia
  `PermitRevokeData` a cada titular e bloqueia novas cotas até todos devolverem; `handlePermitReturn` soma o saldo ao contador,
  limpa o bloqueio e drena a fila de espera por capacidade.
- Link (`LinkVehicleFlowHandler`): em `answerDueExits`, com cota para o destino, responde como o Node responderia (verde,
  disponível, com o `seq` do veículo) sem enviar nada; `revokePermit` zera a cota local e devolve o saldo.
- Parâmetros: `htc.mobility.link-permits-max-budget` (8) e `htc.mobility.link-permits-reserve-fraction` (0,25).

Armadilha repetida: `answerDueExits` guardava `state` numa variável; a saída inline do primeiro veículo substitui o estado
do Link por uma cópia e o segundo veículo vencido no mesmo tick ficava sem resposta de entrada (3095 respostas para 3102
entradas, `unresolved replies without future work`). Passou a reler o estado por veículo; há teste de regressão.

Medição (single-node, seed 11; o baseline congestionado é ruidoso, então vale a faixa dos baselines):

| Cenário | Duração média: baselines / com cotas | Espera total: baselines / com cotas | Mensagens: base → E2 → cotas |
|---|---|---|---|
| capacidade 8 | 152,0 e 151,9 / 152,5 e 152,8 | 0 / 0 | 22238 → 16634 → 15128 (−32%) |
| capacidade 4 | 645,5 e 644,9 / 650,5 e 643,4 | 1704 e 2196 (E2: 3070) / 1750 e 1560 | 22248 → 16664 → 16538 (−26%) |
| capacidade 2 | 2332 e 2315 / 2347 e 2314 | 148940 e 123260 (E2: 170198) / 162386 e 181840 | 22575 → 17645 → 17590 (−22%) |
| 10x10 (capacidade 600) | – | – | 166035 → 143087 → 125782 e 124785 (−24%) |

Travessias idênticas (3102 nos cenários 8x8; 11892 e 11895 contra 11888 no 10x10). Revogações exercitadas: 5 e 7 na
capacidade 8, 1 na capacidade 2. Pedidos ao Node no 10x10: 13442 → 4224. Testes: 3 no Node, 1 no Link; suíte completa 1837
verdes mais o `SettingsRoutesHttpSpec` flaky.

Limite: com capacidade 4 e 2 a economia sobre o E2 é pequena (cotas quase nunca são concedidas, como projetado).
Sem medir CPU nem dois nós ainda.

## 20. E2 e cotas para Bicycle e Motorcycle (2026-11-24)

Mesmo molde do Bus (seção 15): estado com `leaveHandledByLink` e `linkOwnedExit`, handler com o tick de entrada vindo do Link,
sem agendar o wake quando a resposta chega no tick de saída e continuação em T+1 após a saída; ator com continuação inline,
`linkAccessRequest`, `delegatedEntry` e `leaveHandledByLink`; o Link calcula a saída de cada um
(`MesoLinkTiming.tickDelegatedExitTick`: bicicleta com velocidade constante `bicycleSpeedMps`, moto com a velocidade de
densidade vezes 1,2, ambas contando o tempo em ticks de um segundo).

Medição (8x8 só MESO, 120 carros, 90 bicicletas, 90 motos, single-node, seed 11):

| Configuração | Mensagens | Travessias | Viagens | Duração média |
|---|---|---|---|---|
| tudo desligado (dois runs) | 16204 | 2240 | 420 | 140,7 |
| E2 (quatro flags) | 12144 (−25%) | 2240 | 420 | 140,7 |
| E2 + cotas | 9648 (−40,5%) | 2240 | 420 | 140,7 |

O baseline é determinístico neste cenário (os dois runs não diferem em nenhum veículo). Com as flags, 0 das 90 bicicletas e
1 dos 120 carros diferem do baseline. As motos não geram eventos de link neste cenário (já era assim), então o caminho delas
só está coberto por compilação e pelos testes unitários (`BicycleLinkHandlerOwnedExitSpec`, `MotorcycleLinkHandlerOwnedExitSpec`).
Suíte completa: 1850 verdes mais o `SettingsRoutesHttpSpec` flaky.

## 21. Motocicleta nunca é escolhida nos cenários gerados (2026-11-24, não resolvido)

No cenário misto (120 carros, 90 bicicletas, 90 motos, todos MESO) as pessoas donas de moto resolvem a viagem como `walk`
(escolhas de modo: 240 `car`, 180 `walk`, 180 `bicycle`, nenhuma `motorcycle`). Restringir `allowedModes` a `Motorcycle` nessas
decisões não muda o resultado, e o `Person` registra `no viable journey for pending decision (travel-time: resolved mode Walk
not in allowedModes ...)`. A bicicleta, pelo mesmo caminho, é escolhida. Hipótese: o candidato de moto não é gerado em
`TravelTimeModeChoiceStrategy` (ou o caminho do `Person` até ele). Causa não encontrada. Consequência: o E2 e as cotas da moto só
estão cobertos por compilação e por `MotorcycleLinkHandlerOwnedExitSpec`; não há execução com moto trafegando. O usuário
informou que a moto nunca foi validada e precisa de modelagem própria (comportamentos que dependem da cidade).

## 22. Cotas e semáforos: correção e viabilidade da cota com validade (2026-11-24)

### 22.1 Correção (commit 9d5fc73)

As cotas ignoravam a fase: um movimento controlado por semáforo recebia cota no verde e o Link continuava liberando
veículos depois que o sinal fechava. Em um cenário com 60 semáforos (ciclo 60, 2 fases) a duração média caiu para 113
contra 135 dos baselines. Com `signalControlled = true` nos dois ramos de verde de `handleRequestLinkAccess`, a duração
ficou em 133,9 e 133,8 (baselines 133,8 e 133,5) e a espera em semáforo em cerca de 1490 a 1500. Teste de regressão em
`NodeEventHandlerSpec`. Suíte `*model.mobility*`: 617 verdes.

### 22.2 O que já existe (achado da leitura, não medido)

O Node já publica a fase aos Links de aproximação em toda troca (`LinkSignalStateData(phase, nextTick)`, em
`handleReceiveSignalChangeStatus`), e o Link a guarda (`signalAtExit`, `signalControls`). Hoje só o caminho MICRO a usa.
Ou seja, o assinante de fase do E4 existe; o que falta é o MESO decidir com ele. Por isso o E4 não é "criar publicação",
e sim "o Link responder o verde sozinho".

### 22.3 O que o E4 de 18 deixou sem resposta e a cota com validade resolve

- Verde = reserva de capacidade: a cota já é a reserva. Uma cota emitida no verde passa a valer só até `nextTick` da fase.
- `queuePosition` e o reset do contador: o vermelho continua consultando o Node, que mantém `signalWaitingCounts`. O reset
  ocorre em dois pontos: na troca de fase para verde (`handleReceiveSignalChangeStatus`) e na primeira requisição verde
  de um movimento (ramo `Some(_)` de `handleRequestLinkAccess`). O primeiro basta, então o Node não precisa ver as
  requisições do verde (verificado por leitura, não por execução).
- Empate no tick da troca: o Link só usa a cota com `tick < validade`; em `tick == nextTick` pergunta ao Node, que decide.

### 22.4 O que continua sem resposta

1. (Verificado por grep em htc-scenarios: só os fixtures MICRO/NGSIM emitem `bindings`; os cenários MESO gerados usam o
   sinal simples, então este é o caso relevante.) Junção nativa (movimentos com `bindings`, `conflictBlocked`, decisão em lote): o Node vê todos os pedidos para decidir
   conflito entre aproximações. Esses movimentos não podem receber cota. Só o caminho de sinal simples
   (`state.signals`/`connections`) é candidato. Falta confirmar quais cenários reais usam cada um.
2. Devolução do saldo: a cota não usada no fim do verde tem de voltar ao contador do Node. O Node pode enviar
   `PermitRevoke` na troca de fase (já recebe o evento), ao custo de uma revogação e uma devolução por titular por troca.
   Se um verde atende poucos veículos por aproximação, esse custo supera os 2 mensagens poupadas por veículo.
3. Economia: não medida. Depende de veículos por verde por aproximação. Experimento proposto: no cenário com semáforos,
   contar pedidos verde vs vermelho e veículos por (aproximação, janela verde), com instrumentação temporária.

Veredito provisório: possível sem mudar o modelo para o sinal simples; o ganho precisa da medição do item 3 antes de
implementar.

### 22.5 Medição: veículos por janela verde (2026-11-24)

Cenário: 10x10, 500 carros, seed 11, `--model mobility`, sem ônibus nem metrô, tudo MESO. Um semáforo por nó com 2 ou mais
aproximações (100 sinais), ciclo 60, amarelo 3, todo-vermelho 1, construídos com `tools/scenario_common/traffic_signals.py`
(fase por aproximação, `connections` ligando cada saída à aproximação mais alinhada). Instrumentação temporária no
`handleRequestLinkAccess` (revertida), uma execução, single-node. As atividades terminam antes do tick 1800, então a
simulação acaba perto do tick 2450.

- 12140 pedidos a movimentos com sinal: 5642 verdes (46%) e 6498 vermelhos (54%). Os vermelhos continuam no Node de qualquer
  forma.
- Agrupando os verdes por (nó, aproximação, destino, fim da janela verde): 3530 grupos, média 1,6 veículos por janela.
  Distribuição: 1 veículo em 2216 grupos, 2 em 784, 3 em 332, 4 em 143, 5 em 43, 6 em 9, 7 em 3 (máximo 7).
- Política "cota na primeira concessão": serviria localmente 2112 pedidos (todos menos o primeiro de cada grupo), ou seja
  4224 mensagens poupadas, mas cada grupo deixa saldo para devolver (revogação mais devolução: até 7060 mensagens).
  Saldo líquido: −2836 mensagens.
- Política "cota só a partir do segundo pedido da janela": serve 798 pedidos (1596 mensagens poupadas) contra 1060 de
  revogação e devolução nos 530 grupos com 3 ou mais veículos. Saldo líquido: cerca de +536 mensagens, sobre 12140
  pedidos (24280 mensagens de consulta), ou seja cerca de 2% delas.

Conclusão para este cenário: a cota com validade é possível sem mudar o modelo, mas a economia é desprezível, porque
poucos veículos chegam por aproximação durante o mesmo verde. Só valeria em demanda bem maior por aproximação (corredores
saturados). Não foi medido com outra demanda nem outro ciclo; é uma execução e a contagem não tem controle de ruído (os
pedidos vermelhos incluem repetições do mesmo veículo).

## 23. E5 (filas locais, V3 a V5 da proposta): o que já existe e medição de eventos pendentes (2026-11-24)

### 23.1 Mapeamento da proposta para o código (leitura)

- V3/Nível 2 (fila local por link, um evento no TM): com `HTC_MOBILITY_LINK_OWNED_EXIT`, o Link mantém `pendingMesoExits`
  ordenada por tick e só chama `scheduleEvent` quando entra uma saída anterior à primeira da fila
  (`LinkVehicleFlowHandler.holdReplyUntilExit`); `answerDueExits` devolve o próximo tick e `actSpontaneous` o repassa a
  `onFinishSpontaneous`. Ou seja, para a saída MESO o Nível 2 já existe (Car, Bus, Bicycle, Motorcycle).
- Fora disso: a entrada no link, o MICRO (um wake por tick enquanto há veículos) e o Subway/RailLink não usam fila local.
- V4 (TM conhece só o próximo evento local): o `NodeLocalTimeManager` guarda um `TickWake` por (tick, ator); não há noção
  de "próximo evento do recurso" além do wake que o próprio Link agenda.
- V5 (ACK + agendamento no mesmo envelope): já ocorre no runtime direto, onde cada callback emite um `DirectProcessed` com
  finish e schedule dentro (seção 5). Falta checar o caso de mais de um worker antes de qualquer mudança de barreira.

### 23.2 Medição: wakes pendentes no TM

Instrumentação temporária (revertida): log do `NodeLocalTimeManager` a cada tick concedido, com os contadores
`stored` e `claimed`; pendentes no grant = stored − claimed. Single-node, 10x10, só carros MESO, seed 11, sem semáforos,
uma execução por configuração. E2 = LEAVE_WITHOUT_REPLY + LINK_OWNED_EXIT + LINK_REQUESTS_ACCESS + LINK_LEAVES_AT_GRANT +
LINK_PERMITS.

| Cenário | Config | Ticks concedidos | Pendentes no grant (máx / média / mediana) | Wakes armazenados no total |
|---|---|---|---|---|
| 500 carros | base | 59 | 500 / 500 / 500 | 9642 |
| 500 carros | E2 | 58 | 500 / 432 / 480 | 6562 (−32%) |
| 3000 carros | base | 236 | 3000 / 3000 / 3000 | 57718 |
| 3000 carros | E2 | 234 | 3000 / 2321 / 2628 | 29419 (−49%) |

Leitura:
- Baseline: cada carro tem um wake pendente (pendentes = número de carros), como a proposta descreve para o estado atual.
- O número total de wakes cai à metade com 3000 carros (−49%), mas os pendentes simultâneos caem só 23% na média
  (mediana −12%), longe do teto teórico de um por link (360 links). A redução cresce com a densidade (−14% com 500 carros,
  −23% com 3000), coerente com a proposta (o ganho depende de veículos por link), mas o teto não é atingido.
- O que impede de chegar perto de 360 não foi investigado. Hipóteses não verificadas: o Car mantém wakes próprios fora da
  saída MESO (partida, espera em sinal, espera por vaga), e a entrada no link ainda passa pelo Car.
- Não foi medido CPU nem tempo, e não há controle off/off nem repetição; os totais de wakes são contagens de uma execução.
  Desde a seção 16 sabemos que menos mensagens não significa menos CPU em nó único.

### 23.3 Conclusão provisória

O E5 não é construir a fila local do Link: ela já existe para a saída MESO e já reduz os wakes totais à metade no cenário
denso. O que falta para aproximar o TM de um evento por link é identificar de onde vêm os ~2300 pendentes restantes
(contar por tipo de ator), e só então decidir se vale estender a fila local à entrada e ao MICRO. Mudar a barreira (V5)
não tem ganho medido que a justifique.

### 23.4 Pendentes por classe de ator: correção da leitura de 23.2 (2026-11-24)

Mesma instrumentação, com contagem por `classType` (`stored − claimed` por classe; revertida). 3000 carros, 10x10, uma
execução por configuração, média sobre os ticks concedidos entre 300 e 86400:

| Config | Car | Link | Person | Total |
|---|---|---|---|---|
| base | 863 (mediana 571) | 0 | 2137 | 3000 |
| E2 | 26 (mediana 0) | 171 (máx 328) | 2112 | 2309 |

- Os ~2100 pendentes que sobravam em 23.2 são wakes de Person, não de infraestrutura: cada pessoa tem um wake futuro à
  espera do fim da atividade (ticks 1800 e 86400 neste cenário). Eles existem igual no baseline e não dependem do E2.
- Só os wakes de veículos em trânsito respondem à infraestrutura: Car + Link passam de 863 para 197 (−77%), e o Link fica
  abaixo do teto de 360 (máx 328, média 171). A leitura de 23.2 ("−23%, longe do teto") misturava as pessoas e subestimava
  o efeito; a hipótese de "wakes próprios do Car" não se confirma (Car cai para 26).
- Com isso o Nível 2 da proposta (um evento pendente por link) está cumprido para a saída MESO neste cenário. Os wakes
  de Person são outro assunto (agendamento de atividades), fora do escopo do E5.
- Limites: uma execução por configuração, sem CPU nem tempo; só MESO, só carros; os pendentes são medidos no grant do tick.

### 23.5 MICRO: o TM já vê um wake por link (2026-11-24)

Mesma instrumentação (revertida). 10x10, 1000 carros, todos os links em MICRO (`--micro-pct 100`), single-node, uma execução
por configuração; média dos pendentes entre os ticks concedidos de 300 a 86400.

| Config | Car | Link | Person | Wakes armazenados no total |
|---|---|---|---|---|
| base | 3 (mediana 0) | 158 (máx 331) | 603 | 108593 |
| E2 | 3 (mediana 0) | 158 (máx 331) | 603 | 108603 |

- No MICRO o veículo não tem wake próprio em trânsito: quem acorda é o Link (um por link, abaixo de 360 links), já no
  baseline. As flags do E2 não mudam nada (diferença de 10 wakes em 108 mil, dentro do ruído), como esperado, já que
  elas só atuam na saída MESO.
- Portanto o Nível 2 da proposta (um evento pendente por link) já vale para o MICRO e, com o E2, para o MESO. O que domina
  o custo do MICRO continua sendo o número de wakes por link ao longo do tempo (um por sub-tick com veículos) e as
  mensagens `MicroUpdate` (seção 12), não a quantidade de eventos pendentes.
- Limites: uma execução por configuração, sem CPU nem tempo, só carros.

### 23.6 Fecho do E5 (V3 a V5)

- V3 (fila local por link): existe para MESO (com E2) e MICRO. Sem trabalho restante medido.
- V4 (TM conhece o próximo evento local): o TM vê um wake por link com veículos em ambos os modos.
- V5 (ACK + agendamento no envelope): já ocorre no runtime direto; mexer na barreira não tem ganho medido.
- Sobra fora do E5: wakes de Person (fim de atividade) e o custo por sub-tick do MICRO.
