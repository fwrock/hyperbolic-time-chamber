# Delegated scheduling across time managers (conservative runtime)

Status: implementado em `ChannelAwareLocalTimeManager` e `NodeLocalTimeManager`.

Implementação, em relação ao texto abaixo:
- Mensagens `DelegatedWakeRequest`, `DelegatedSchedules`, `DelegatedSchedulesAccepted` em `ConservativeProtocol`.
- `applyScheduleControl` resolve `owner(target)`: igual a `self` aplica local; senão `delegateToOwner` (fence em `outgoing` no enfileiramento, lote por destino).
- Flush por `FlushDelegated` (mensagem a si mesmo, sem timer) mais teto `delegatedBatchLimit` (256). Nada do GTM entra no cálculo: o `ConservativeReady` é um retrato de antes do tick e os delegados nascem durante o tick. Se for preciso adaptar o teto, usar só estado local (volume do tick anterior).
- `acknowledgeDelegated` é o ponto de extensão do ack; o `NodeLocalTimeManager` o adia até `!assignments.hasPendingAcceptance`.
- Métrica `htc_tm_schedule_ops_total{op="delegated_batch"}`.
- Teste: `DelegatedSchedulingCrossOwnerSpec` (2 TMs, 1 e 8 LPs no mesmo tick, delay de 1 tick).
- `DelegatedSchedulingCrossOwnerSpec` força o efeito delegado antes da autorização local do lote; `NodeLocalTimeManagerSpec` força um callback estrangeiro com `WakeStored` pendente nessa mesma fronteira. A carga completa em duas JVMs continua uma validação distinta desses testes de protocolo.

## 1. Problema

No V1, o Link agenda o wake do Car (`scheduleDelegated` -> `ReplaceScheduleEvent`) e o controle viaja em
`DirectCallbackScope.controls` até o TM **dono do Link**, onde `applyScheduleControl` faz
`processes.getOrElse(target, throw ...)`. O Car só está em `processes` se o mesmo TM for dono dos dois.

O dono de um LP é `selectRuntimeOwner(id, members)`, um hash de `LogicalProcessId` sobre os membros
(`ChannelAwareLocalTimeManager.owner`). Com mais de um TM local (pool numa JVM ou multi-nó), Car e Link
caem em TMs diferentes na maior parte dos pares, e o V1 lança `target is not registered on this manager`.
Não existe como o Car conhecer o TM do Link, e não existe placement que resolva N carros x M links.

Requisito: o mecanismo é do engine, genérico (qualquer LP agenda outro LP que lhe entregou um token), sem
tipo de veículo e sem o emissor conhecer o TM do alvo.

## 2. Invariantes do runtime que o protocolo precisa respeitar (lidos no código)

| # | Invariante | Onde |
|---|---|---|
| I1 | GTM roda rounds: `collect` (ConservativeReady de todos) -> `chooseBatch` (min dos `next`) -> `ExecuteConservativeBatch` -> espera `ConservativeBatchComplete` de **todos** -> `collect` | `ChannelClosedGlobalTimeManager` 247-362 |
| I2 | Um TM só emite `ConservativeBatchComplete` com `outgoing.isEmpty && accepting.isEmpty && ledger fechado && !additionalWorkPending` | `ChannelAwareLocalTimeManager.completeBatch` |
| I3 | Um TM só responde `CollectConservativeReady` com `outgoing.isEmpty && !additionalWorkPending && ledger fechado`, e o `next` sai de `readyOrderedSchedules` | `reportReady` |
| I4 | Efeito entre donos é fechado por token: `outgoing(id)=destino` até `ConservativeTransferAccepted` | `RouteInteraction` / `ConservativeTransfer` |
| I5 | `owner(id)` é função pura de `id` e `members`; qualquer TM resolve o dono de qualquer LP | `selectRuntimeOwner` |
| I6 | Controles de um callback são aplicados uma vez por `DirectWorkId` (`directProcessed` ignora reentrega idêntica) | `DirectProcessed` handler |
| I7 | `NodeLocalTimeManager` só libera completions depois de `WakeStored` (`assignments.hasPendingAcceptance`) | `flushCompletions` |
| I8 | Wake com `tick <= highestProcessed` é empurrado a `previous + 1`; `scheduleEvent` exige `tick >= activeTick` | `NodeLocalTimeManager.scheduleEvent` |

Consequência de I1-I3: uma mudança de agenda gerada no TM A e aplicada no TM B dentro do round é segura
se, e só se, **A não completa o batch e B não responde ready antes de B ter guardado o wake**. O fence
`outgoing` de I4 já dá exatamente isso e não exige mudança no GTM.

### Admissão do lote e fechamento do tick

O broadcast `ExecuteConservativeBatch` não chega simultaneamente a todos os donos.
Um TM pode receber a autorização, executar sua raiz e disparar uma interação direta
cujo ator de destino executa antes de o TM desse destino receber o mesmo broadcast.
O callback do destino herda a autorização e a obrigação contábil da raiz; não depende
de uma segunda autorização local para executar.

Assim, `outgoing` ou `WakeStored` pendente podem ser efeitos legítimos do lote que
está chegando. Essas pendências impedem a conclusão do lote e a publicação da próxima
fronteira; não impedem sua admissão. A admissão continua rejeitando lote local ativo,
migração e raízes/drains de um tick anterior. O avanço das partições continua exigindo
que os ticks a serem descartados tenham sido armazenados e consumidos.

Há outra ordem válida: o TM do destino já concluiu seu próprio lote quando chega o
callback estrangeiro. Nesse caso, o repasse de `DirectAccounted` ao dono contábil da
raiz fica retido até os recibos dos efeitos. A obrigação da raiz mantém o round global
aberto, mesmo que o lote local do destino já tenha terminado.

A aposentadoria física usa candidatos capturados ao publicar `ConservativeReady`,
revalidados na próxima autorização. Um callback do novo lote que anuncia término
antes dessa autorização não entra nessa lista. Assim, receber a autorização não
aposenta um ator cujos efeitos pertencem ao lote que ainda está em execução.

## 3. Protocolo proposto

### 3.1 Mensagens

```
DelegatedSchedules(epoch, token, wakes: Vector[DelegatedWakeRequest])      // TM_L -> TM_C
DelegatedSchedulesAccepted(epoch, token)                                    // TM_C -> TM_L

DelegatedWakeRequest(target: LogicalProcessId, tick, order: EventOrder, revision)
```

`ConservativeTransfer` não é reaproveitado porque carrega `ActorInteractionEvent`; o espelho dele é a
mesma máquina de `outgoing`/`receipts`.

### 3.2 Emissor (TM do Link, TM_L)

Ao aplicar `ReplaceScheduleEvent` de um callback (dentro de `applyScheduleControl`):

1. `target = LogicalProcessId(classType, id)`.
2. Se `processes.contains(target)`: caminho atual (aplica local via `scheduleEvent`).
3. Senão `dest = owner(target)`:
   - `dest == self` e não registrado: erro de runtime (LP inexistente ou aposentado). Falha rápida.
   - `dest != self`: enfileira em `delegatedOut[dest]` e **registra o fence na hora do enfileiramento**
     (`outgoing(token) = dest`, um token por destino por burst), nunca no flush. Assim `completeBatch`
     não passa entre o enfileiramento e o envio.
4. Flush em lote: um `FlushDelegated` (mesmo padrão de `FlushDirectReports`) envia um
   `DelegatedSchedules` por destino. Custo: O(pares de TM) por tick, não O(carros).
5. `DelegatedSchedulesAccepted(token)`: `outgoing.remove(token)`, `receipts += 1`, `completeBatch()`.

A autorização `value.id == source.id.id` não vale para `ReplaceScheduleEvent` delegado (o alvo não é o
emissor). A capability é o token `DelegatedWake` que o dono entregou na requisição; o TM não consegue
verificá-lo, então a confiança é a mesma de `ConservativeTransfer`: só `members` enviam.

### 3.3 Receptor (TM do Car, TM_C)

Ao receber `DelegatedSchedules` de um membro:

1. `require(members.contains(sender()) && wakes.forall(w => owner(w.target) == self))`.
2. Para cada wake: `processes(target)` deve existir (senão falha). Aplica por `scheduleEvent` com
   `revision` e `order`, igual ao V1 (aditivo no node-local).
3. Acke **depois do armazenamento**:
   - TM default: ao retornar de `scheduleEvent` (síncrono).
   - `NodeLocalTimeManager`: quando `assignments.hasPendingAcceptance` zerar para esses wakes
     (`WakeStored`), reaproveitando o ponto de `flushCompletions`. Fila `delegatedAcks` esvaziada ali.
4. `DelegatedSchedulesAccepted(token)` para o `sender()`.

### 3.4 Lado do ator

Mudança mínima: `supportsDelegatedScheduling` perde a restrição de "mesmo TM"
(`directConservative && usesConservativeRuntime`). `delegateWake()` / `finishAwaitingDelegate` /
`scheduleDelegated` não mudam. O emissor não sabe se o alvo é local ou remoto.

## 4. Por que é correto (argumento)

Seja o callback do Link no tick `t` do round `r`, agendando o Car em `t' > t`.

- TM_L aplica o controle ao processar o `DirectProcessed` do Link e cria o fence antes de
  `completeBatch`. Se seu lote local já terminou ou ainda não começou, a conclusão do callback
  estrangeiro permanece retida até o ack dos efeitos.
- O GTM só chama `collect` do round `r+1` depois de **todos** completarem `r` (I1), incluindo
  o dono contábil da raiz que aguarda esse callback.
- O ack só sai depois de o wake estar guardado em TM_C (3.3.3). Portanto, quando TM_C é perguntado por
  `CollectConservativeReady(r+1)`, `readyOrderedSchedules` já contém `t'` e o `next` global não pula o
  wake. Não há como o GTM conceder um tick `> t'` antes de `t'` ser considerado.
- `t' > t` e TM_C ainda não avançou além de `t` (o round `r` não fechou), então `schedule below
  node-local frontier` (I8) não dispara.
- Sem ciclo de espera: TM_C responde ao `DelegatedSchedules` sem depender de TM_L, de Car ou de Link.
  Está dentro da disciplina de sincronização do CLAUDE.md (reply em todos os ramos, sem round-trip
  aninhado).

## 5. Casos (viram testes)

| Caso | Esperado |
|---|---|
| C1 mesmo TM | caminho local, nenhuma mensagem nova, sem fence |
| C2 TMs diferentes, ack rápido | wake guardado, Car acordado em `t'`, mesmo resultado do C1 |
| C3 finish do Car chega em TM_C antes do schedule delegado | Car libera o dispatch, wake aditivo preservado |
| C4 schedule delegado chega antes do finish do Car | idem (já coberto no V1 por `LocalTimeManagerBatchStallSpec`, repetir cross-TM) |
| C5 N carros -> 1 destino no mesmo tick | 1 mensagem `DelegatedSchedules` e 1 ack |
| C6 carros em K destinos | K mensagens, fence só libera com K acks |
| C7 ack atrasado por canal injetado | `ConservativeBatchComplete` de TM_L só depois do ack, GTM não avança |
| C8 alvo inexistente/aposentado | falha rápida com mensagem diagnóstica, sem hang |
| C9 reentrega idêntica do `DirectProcessed` | controle aplicado uma vez (I6), um único token |
| C10 node-local com `WakeStored` atrasado | ack só após o `WakeStored` |
| C11 `t' == t+1` com wake do Car já em `t+1` | `previous+1`/dedup de `assignments.admit` sem conflito de identidade |
| C12 efeito delegado antes da autorização local do lote | admissão aceita; conclusão ainda espera armazenamento do wake |
| C13 callback estrangeiro antes da autorização node-local | `WakeStored` pendente mantém o lote aberto, sem rejeitar sua admissão |
| C14 callback terminal chega antes da autorização local | aposentadoria aguarda a confirmação global dos efeitos desse callback |

Verificação de equivalência: a mesma bateria do V1 (4x4, 40 carros, seed 11) com **pool de >=2 TMs
locais**, flag ligada e desligada, comparando traversals, journeys e histograma de travel time.

## 6. Custos e riscos

- Fica um fence novo por tick. O envio é antecipado (assim que o Link processa), então o ack volta
  enquanto o resto do tick executa; só o último delegado do tick pode aparecer na cauda. Medir.
- O repasse troca um `finish` local no TM do Car por mensagem entre TMs. Em multi-nó é rede. O ganho
  líquido de TM ops só se materializa quando o V2 eliminar o callback de resposta do Car; sem isso, o
  caminho cross-TM pode ser mais caro que o status quo. Decisão de manter ou não a flag cross-TM deve
  vir de medida (CA_TM, latência por tick), não de princípio.
- TM_L pode virar funil (todo delegado passa por ele). O lote por destino limita a mensagem, não o
  trabalho de `applyScheduleControl`.
- Abre-se uma segunda classe de efeito entre donos (além de `ConservativeTransfer` e do ledger). Se
  surgirem mais, unificar sob um `OwnerEffect` genérico.

## 7. Pontos em aberto (não verificados)

1. **V1 em pool.** O resultado "idêntico" do V1 foi num run single-node. É preciso confirmar com quantos
   membros (`members.size`) e `workerCount` ele rodou. Se foi 1 membro, o V1 nunca exercitou o caso
   cross-TM e o `throw` do 3.2 atual seria alcançável em qualquer pool.
2. **Dono por hash vs. `owners`.** `NodeLocalTimeManager` mantém `owners` publicado via
   `PartitionOwners` e sobrescreve `selectRuntimeOwner`. Confirmar que `owner(target)` já é estável e
   publicado antes do primeiro wake delegado (LP de nascimento dinâmico).
3. **Migração.** Fora de escopo: a migração de shards segue desligada e o token não sobrevive a ela.
4. **Optimistic/Time Warp.** Fora de escopo: este protocolo é só do modo conservador; `ReplaceScheduleEvent`
   no accounted/Time Warp continua owner-sent.

## 8. Plano de implementação

1. Teste que reproduz o `throw` com 2+ TMs (red).
2. `DelegatedSchedules` / `DelegatedSchedulesAccepted` em `ConservativeProtocol` + Kryo.
3. Emissor com fence e lote em `ChannelAwareLocalTimeManager`; receptor idem.
4. Ack após `WakeStored` no `NodeLocalTimeManager`.
5. Remover a restrição "mesmo TM" de `supportsDelegatedScheduling` e do comentário.
6. Casos C1-C11 e a comparação de equivalência em pool.
7. Métricas: `delegated_cross_owner`, mensagens e acks por tick.
