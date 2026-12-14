# Gestão da operação ferroviária

Status: registro, fechamento e medidas operacionais implementados para execução conservativa. Decisões discutidas em 14/12/2026.

## Oferta, falhas e manutenção disponíveis

A operadora administra três listas programadas no seu estado:

| Campo | Alvo e efeito |
|---|---|
| `serviceChanges` | Estação-garagem e serviço (linha/sentido): muda intervalo e/ou limita capacidade e portas das próximas composições |
| `technicalHolds` | Serviço e, opcionalmente, composição específica: interrompe temporariamente a circulação sem retirar passageiros |
| `stationClosures` | Estação sob sua gestão: aplica o fechamento acordado durante uma manutenção programada |

Cada período usa `id`, `beginTick`, `endTick` e `cause`. O início é inclusivo e o fim
exclusivo. Os tempos são ticks do cenário; horários e dias devem ser convertidos para
essa escala. `Maintenance` distingue manutenção planejada de `TechnicalFailure`,
sem introduzir um processo de evacuação ou reparação física.

A operadora envia a programação aos alvos após registro validado. As confirmações
são interações independentes e não prendem o ciclo periódico do gestor. Composições
criadas dinamicamente recebem a operadora e se registram nela. Elas já nascem com
as falhas/manutenções aplicáveis conhecidas pela garagem, evitando uma janela sem
restrição enquanto o registro da nova composição chega ao gestor.

Os comandos `SetRailDispatchSchedule`, `SetRailTechnicalSchedule` e
`SetRailStationSchedule` validam autoridade e revisão. Repetições idênticas não
reaplicam a programação; revisões antigas e conflitos são rejeitados. Cada alvo se
agenda nos limites dos períodos, portanto o fim de uma manutenção não depende de
esperar a próxima consulta periódica da operadora.

Validação operacional concluída: 138 testes Scala em 27 suites e 22 testes Python,
incluindo regressões de passageiros, barreiras, restauração de estado, capacidade,
sentidos, espera na garagem e progresso durante falhas. O teste de ciclo de vida Kafka
com dois nós Pekko passou. Um probe separado executou duas JVMs distintas com broker
Redpanda real, verificando contagem, fechamento/reabertura, redução/restauração da
oferta e parada/liberação técnica. Esse probe usa o transporte real e os handlers de
domínio; não é uma campanha urbana completa no motor distribuído. O broker efêmero
foi encerrado após os testes. Evidências em
[`validation/rail-service-operations-20261214.json`](validation/rail-service-operations-20261214.json).
Os exemplos dos dois namespaces e os três schemas alterados também foram validados.

### Intervalos e capacidade

A estação-garagem gerenciada cria a composição no tick de saída, mantendo as futuras
composições na fila até então. O caminho legado sem operadora continua usando o
preparador anterior. Assim não há composições gerenciadas já criadas com um horário
futuro que escapem de uma alteração de intervalo ou capacidade.

A configuração base vem de `RailStationService.intervalTicks` e
`firstDepartureTick` por sentido. Esses valores são opcionais no vínculo e nos
`dispatchPoints` do preparador; na ausência deles usa-se `SubwayLineInformation`.
Sem primeira partida explícita, usa-se início da estação mais o intervalo base.
Após uma saída, o próximo horário parte da última saída efetiva. Uma alteração que
já encontre o prazo ultrapassado permite uma próxima saída, sem criar viagens
retroativas ou uma sequência de saídas para compensar partidas antigas.

Quando há sobreposição, vale o maior intervalo entre os períodos ativos que alteram
intervalo. Períodos que só mudam capacidade não alteram a frequência. Sem restrição
ativa, retorna o intervalo base. Isso permite aumentar ou diminuir o intervalo.

Para reduzir capacidade, declarar `capacity` e `numberOfPorts` juntos. A garagem usa
o menor valor entre os limites ativos e a configuração original da composição.
Essas alterações só alcançam composições ainda na garagem; nenhuma capacidade de
veículo com passageiros é reduzida. No fim do período a próxima saída volta aos
valores originais, respeitando outros limites ainda ativos.

Para despachar os dois sentidos da mesma linha na mesma estação, preencher
`SubwayInformation.direction` em cada composição e `SubwayStationState.railRoutes`
com uma rota por serviço. Cada rota declara `service` e uma lista de `stops` com
`railLinkId`, `stationId` e `nodeId`. Uma garagem com um único sentido pode continuar
usando `linesRoute` e inferir o sentido das composições sem `direction` explícita.
Entradas ambíguas são rejeitadas na carga.

### Paradas técnicas

Durante o percurso, a composição guarda tempo de movimento restante e tick da última
atualização. O cálculo integra a união dos períodos de parada, sem contar duas vezes
sobreposições. Uma falha recebida durante a viagem primeiro credita o progresso sob a
programação anterior e só então aplica a nova programação. A retomada usa o restante
da travessia. Um despertar antigo de chegada não permite chegar antes desse cálculo.

Nas estações, o tempo mínimo de parada permanece registrado. Uma falha que sobreponha
a saída adia a partida; um despertar em um limite de manutenção não pula as respostas
de embarque/desembarque. Passageiros continuam embarcados e o estado de movimento e
as obrigações de criação/visita ficam no estado serializável.

Se a composição seguinte estiver em manutenção ainda na garagem, ela permanece na
fila até a liberação. A próxima frequência se ancora nessa saída efetiva. Esta etapa
não troca automaticamente a composição por outra nem implementa um inventário físico
de vagões, reutilização ou reposicionamento de frota.

### Avisos e exemplo

A estação publica `RailServiceNotice` em
`rail-service/dispatch/<station>/<service-key>` com intervalo, limites de capacidade
e portas e próxima partida prevista. A composição publica `RailVehicleNotice` em
`rail-service/vehicle/<id>` quando entra ou sai da parada técnica. Cada chave tem
um único publicador; garagens diferentes não disputam a mesma chave de serviço.
Esses dados ficam disponíveis para o futuro algoritmo de escolha.

```bash
sbt 'runMain org.interscity.htc.tools.rail.PrepareRailScenario docs/examples/rail/operations-topology.json /tmp/htc-rail-operations hybrid'
```

O exemplo contém redução do serviço, parada técnica e manutenção de estação. O
preparador escreve `operators.json` com as programações e `station-bindings.json`
com as bases por sentido. Os alvos e serviços precisam estar declarados na topologia;
a preparação rejeita uma mudança de oferta sem ponto de despacho ou uma manutenção
de estação inexistente.

As medidas gerenciadas usam o runtime conservativo. A publicação compartilhada após
commit para Time Warp continua fora desta entrega. O algoritmo de escolha de modo
permanece separado, conforme o escopo acordado.

## Fechamento por manifestação disponível

A operadora agora avalia `protestPolicies` no próprio ciclo, soma as contagens dos
links do entorno e envia `SetStationRestriction` somente quando a decisão muda.
Informação ausente ou de tick futuro não provoca uma nova decisão nem reabertura.
O comando é validado pela estação contra sua operadora responsável e por revisão;
causas diferentes coexistem e remover uma delas não remove as demais.

A estação mantém sua fila e o embarque, recusa novos acessos e responde à composição
com a permissão de desembarque para a visita. A pessoa impedida de descer responde
imediatamente que permanece embarcada, sem concluir a perna nem mudar sua localização.
Ela desce na próxima estação permitida e reconsidera a rota pelo mecanismo existente,
a partir do nó real de desembarque até a próxima atividade. Se a decisão for assíncrona,
a resposta à composição já foi enviada. Se não houver próxima estação permitida, a
pessoa permanece embarcada até que seja possível descer ou até o horizonte da simulação.

A recusa de acesso agenda reconsideração em `disruptionPolicy.reconsiderAfterTicks`.
Uma solução que tente embarcar novamente na mesma estação recusada é adiada pelo mesmo
intervalo, evitando repetição infinita no mesmo tick enquanto o algoritmo de escolha
não considera avisos ferroviários. Pessoas que já estavam na fila não são retiradas.

As contagens e avisos usam a infraestrutura `SharedState`, com chaves
`rail-environment/link/<id>` e `rail-service/station/<id>`. A leitura local admite
atraso de propagação; o aviso é publicado pela estação após aplicar a alteração.
Não há novo algoritmo de escolha nem envio automático de conhecimento a todos.
Erros assíncronos de publicação voltam ao ator e são registrados como
`rail_shared_publication_failed`; falhas de transporte/sessão seguem o ciclo de vida
já existente em `SharedState`.

Essa integração compartilhada requer `htc.shared-state.enabled = true`, com o broker
configurado no startup. Nesta etapa usa sincronização conservativa. Os atores recusam
publicações/decisões compartilhadas sob Time Warp; habilitá-las exige publicação após
commit, ainda não implementada. O diálogo estação/composição e o estado de recuperação
continuam cobertos pelos testes de serialização e barreiras, inclusive os testes
existentes de Time Warp sem publicação compartilhada.

Validação da etapa de fechamento: compilação e 114 testes Scala em 21 suites,
mais 20 testes Python de contratos. Cobertos contagem civil, autorização das atualizações,
raio pela rede, limiar, informação ausente/futura, causas sobrepostas, autoridade da
operadora, publicação após aplicação, fila preservada, recusa de acesso, resposta de
visita, barreiras de embarque/desembarque e recuperação a partir da próxima estação
permitida. O teste de dados compartilhados simula réplicas com entrega atrasada e
reproduz leituras registradas; não é uma execução real entre JVMs com broker.
O preparador foi executado nos dois namespaces usando o mapa JSON do exemplo, e as
saídas foram validadas pelos schemas. Os cinco schemas alterados conferem com uma
regeneração canônica isolada. Não houve deploy nem execução urbana.

### Preparar raio e limiar

```bash
sbt 'runMain org.interscity.htc.tools.rail.PrepareRailScenario docs/examples/rail/protest-topology.json /tmp/htc-rail-protest hybrid'
```

`protestPolicies` declara estação, nós de acesso, `radiusMeters` e `threshold`.
O preparador deriva `linkIds` pelo caminho acumulado na rede de pedestres, incluindo
cada via uma vez. Uma via entra no conjunto se seu ponto alcançável mais próximo
estiver dentro do raio; sua contagem é incluída inteira. O arquivo aceita
`roadNetworkFile` (mapa JSON ou SQLite já usado pelo HTC), relativo ao arquivo de
entrada, ou `roadLinks` normalizados em memória. Os dois formatos são alternativas.
O leitor utiliza `CityMapUtil` do namespace selecionado, com as permissões de calçada.

O exemplo `protest-topology.json` usa `catchment-map.json`. A estação 102 fica sob a
operadora 9001, com limiar 500 e raio 1000 m; seu entorno contém os links 201, 202 e 203.
O preparador escreve os atores das operadoras e os vínculos das estações, sem alterar
os arquivos originais do cenário.

### Ligar o modelo civil aos links

O modelo civil atual localiza participantes em nós. `CivilEnvironmentState.protestCoupling`
atribui esses nós às vias que publicarão suas contagens, sem duplicar pessoas:

```json
{
  "intervalTicks": 30,
  "beginTick": 0,
  "endTick": 3600,
  "links": [
    {"linkId": 201, "nodeIds": [1001, 1002]},
    {"linkId": 202, "nodeIds": [1003]},
    {"linkId": 203, "nodeIds": [1004]}
  ]
}
```

Cada nó pode pertencer a uma única via nessa configuração. São contados participantes
ativos, presentes e estacionários, sem custódia iniciada antes da avaliação. Como no
acoplamento civil rodoviário existente, a observação usa a presença anterior ao tick
atual. No fim do período é enviado zero. As atualizações usam revisões monotônicas.

Em cada Link correspondente, configurar `protest: {"environmentId": <ID do CivilEnvironment>}`.
Só esse ambiente, com o classType esperado, pode atualizar o total da via. O Link publica
um zero inicial e cada alteração aceita; mensagens antigas são ignoradas. Não existem
IDs de manifestação ou grupos nesse fluxo. A atribuição nó/via é uma aproximação
explícita para a representação atual de participação civil em nós.

O fechamento é combinado com as medidas de oferta e manutenção descritas acima;
retirar a causa de manifestação não remove uma manutenção ainda ativa.

## Base de registro (primeira etapa)

Implementados contratos e estado em `model/rail/entity/`, handlers e preparação em
`model/rail/support/`, com um tipo por arquivo. Os atores `RailServiceManager` ficam
em `model/hybrid/actor/` e `model/mobility/actor/`, usando o mesmo handler sem estado.

As estações aceitam um `railBinding` opcional e se apresentam às operadoras no
post-load registration. A apresentação comunica separadamente gestão da estação,
serviços da operadora e serviços que a estação-garagem despacha. A operadora valida
origem, atribuição e repetição e guarda os registros no estado serializável.
A apresentação não cria obrigação de resposta; sua aceitação/rejeição é reportada.

O ciclo periódico reporta se o registro está completo, mantém contadores e próximo
tick em estado e termina no horizonte. Nesta etapa não consulta contagens civis nem
emite comandos de fechamento/oferta. Cenários sem `railBinding` mantêm o fluxo anterior.

Para preparar os vínculos de duas operadoras com estação compartilhada:

```bash
sbt 'runMain org.interscity.htc.tools.rail.PrepareRailScenario docs/examples/rail/operator-topology.json /tmp/htc-rail-prepared hybrid'
```

O preparador gera `operators.json` com envelopes de atores e `station-bindings.json`
com os valores de `railBinding` por ID de estação. O terceiro argumento aceita
`hybrid` ou `mobility`; o estado da operadora é compartilhado em ambos. O input também
aceita `stationManagerOverrides`, um mapa de ID da estação para ID da operadora.
Cada override precisa indicar uma operadora que atenda à estação.

Adicionar `operators.json` como fonte de atores `RailServiceManager`, com criação
`LoadBalancedDistributed` e carga `EAGER`, e inserir cada vínculo no conteúdo do estado
da estação correspondente. O preparador não altera os arquivos de estação originais.
Estações com serviços de despacho precisam ter `garage = true`; os vínculos devem
cobrir exatamente as linhas declaradas na estação. A direção é explícita no vínculo;
o despachante gerenciado aplica os limites por serviço e sentido.

Schemas canônicos da operadora e do vínculo opcional estão em
`htc-scenarios/schemas/actors/`, registrados para os dois namespaces. O exemplo é uma
topologia de preparação, não um cenário urbano completo nem uma simulação de passageiros.

Validação da primeira etapa: `sbt compile`; 38 testes Scala em oito suites, incluindo
registro pelos hooks das estações e regressões dos handlers de estação nos dois
namespaces; 19 testes Python dos contratos canônicos. O preparador foi executado para
hybrid e mobility e suas saídas foram validadas pelos schemas: duas operadoras e quatro
estações, com a estação 102 sob gestão da operadora 9001. Os schemas novos e alterados
também foram comparados com uma regeneração isolada do gerador canônico.
Essas verificações não incluem uma execução distribuída completa nem o futuro fluxo
de interrupção/replanejamento.

## Objetivo e escopo acordado

Introduzir operadoras como entidades da simulação. Cada operadora administra várias
linhas, conhece suas estações e pontos de despacho e decide periodicamente, pelo
Time Manager, quando alterar a operação.

A primeira etapa cobre fechamento de estação, alteração de intervalo por linha e
sentido, redução da capacidade de composições futuras e parada técnica temporária.
Manutenção pode ser a causa programada de uma dessas medidas. Não modelar evacuação,
conflitos entre grupos, demanda histórica, circulação completa de frota ou um novo
algoritmo de escolha de modo nesta etapa.

O fechamento por manifestação tem semântica específica: impede novos acessos e
desembarques, preservando a fila existente e seu direito de embarcar. A composição
continua podendo parar para embarque. A pessoa impedida de desembarcar permanece
embarcada e recebe informação para reconsiderar sua rota.

## Base existente e pontos de integração

Os caminhos abaixo são relativos a `src/main/scala/`, salvo indicação contrária.

| Área | Código existente | Consequência para o desenho |
|---|---|---|
| Estação e registro | `model/hybrid/actor/SubwayStation.scala` | Já participa do post-load registration e registra as linhas no Node |
| Despacho | `model/hybrid/support/subwaystation/SubwayStationCreator.scala` | Estação-garagem gerenciada cria na saída efetiva; o caminho legado permanece disponível |
| Intervalos | `model/hybrid/entity/state/model/SubwayLineInformation.scala` | Base em `SubwayLineInformation`; vínculos e `RailDispatchState` mantêm bases e última saída por sentido |
| Capacidade | `model/hybrid/entity/state/SubwayState.scala` | Capacidade e portas são copiadas na criação da composição |
| Fila | `model/hybrid/support/subwaystation/SubwayPassengerManager.scala` | Registro atual adiciona passageiros sem resposta de admissão; embarque respeita espaço disponível |
| Desembarque | `model/hybrid/support/subway/SubwayPassengerHandler.scala` | Composição consulta todos os passageiros e aguarda suas respostas |
| Execução da pessoa | `model/hybrid/support/person/PersonPTTripHandler.scala` e `PersonPlanManager.scala` | Hoje a chegada ao nó previsto permite desembarque; será necessário carregar a permissão da estação |
| Movimento | `model/hybrid/actor/Subway.scala` | A chegada é agendada pelo tempo de percurso; parada técnica precisa preservar progresso e invalidar despertares antigos |
| Rede | `model/hybrid/util/CityMapUtil.scala` | Fornece topologia estática para calcular o entorno das estações |
| Custos dinâmicos | `model/hybrid/util/DynamicWeightCache.scala` | Exemplo de publicação/consulta; o backend in-memory atual é local, não sincroniza JVMs |
| Dados compartilhados | `core/shared/SharedData.scala`, `SharedSession.scala`, `SharedState.scala` | Há chaves tipadas, dono único, versão, tick e isolamento por execução, com transporte Kafka |
| Acoplamento civil | `model/civil/support/CivilRoadCoupling.scala` | Produz restrições rodoviárias; `CivilProtestCoupling` acrescenta contagem por atribuição única de nós a links |
| Namespaces | `model/hybrid/HybridModelBindings.scala`, `model/mobility/MobilityModelBindings.scala` | Há atores equivalentes nos dois modelos; a integração deve manter paridade |

Os avisos ferroviários agora têm contrato tipado sobre a infraestrutura compartilhada
existente (`RailStationNotice` e `RailSharedData`). O consumo desses avisos pelo futuro
algoritmo de escolha continua separado da aplicação operacional das restrições.

`ConcreteMode` contém `Subway`, sem `Train` separado. Usar contratos ferroviários
genéricos, mas integrar primeiro a entidade existente. Um novo modo Train e seus
geradores/rotas exigem escopo próprio; não declarar suporte independente já existente.

## Operadora e atribuição das estações

Nome proposto: `RailServiceManager`, derivado de `SimulationBaseActor`, com criação
`LoadBalancedDistributed` (sharding no runtime cluster, região local no single-node).
Usar as fábricas e o roteamento existentes; nenhuma referência Pekko em estado.

Cada linha tem uma operadora. Cada estação tem uma única operadora responsável pelo
funcionamento da estação, independentemente das operadoras das linhas atendidas.
Responsabilidade pela estação não concede controle sobre partidas de outra operadora.

O preparador do cenário escolhe a linha responsável entre as que atendem à estação:

1. Maior quantidade de estações distintas ao longo da linha.
2. Maior quantidade de outras linhas distintas acessíveis por transferência ao longo
   da linha; não contar repetidamente a mesma linha conectada.
3. Menor identificador estável de linha em ordenação definida pelo preparador.

A operadora dessa linha é registrada como responsável. A atribuição é fixa durante a
execução e admite configuração explícita no cenário. Sentidos não contam como linhas
distintas para essa classificação. Trata-se de uma heurística topológica, sem dados
históricos nem afirmação de que mede demanda ou impacto real.

## Estado proposto

| Entidade | Acréscimos ao estado |
|---|---|
| Operadora | Intervalo de avaliação; linhas/sentidos administrados; estações sob responsabilidade; pontos de despacho; composições conhecidas; políticas; próxima avaliação; observações utilizadas; decisões desejadas; resultados aplicados e revisões dos comandos |
| Estação | Operadora responsável; operadoras das linhas atendidas; permissões de acesso, embarque e desembarque; restrições ativas por causa; revisão aplicada |
| Ponto de despacho, hoje estação-garagem | Referência à operadora por serviço; intervalo base e efetivo; última partida efetiva; próxima partida; capacidade/portas base e efetivas para próximas saídas; viagens preparadas ainda não iniciadas |
| Composição | Operadora e serviço/sentido; restrições técnicas; progresso restante; fim da parada; geração do agendamento; obrigações pendentes de parada e respostas |
| Pessoa | Contexto de acesso recusado ou desembarque impedido, conhecimento recebido e necessidade de reconsideração, mantendo vínculo com a composição enquanto embarcada |
| Link | Quantidade atual de manifestantes no próprio link e versão da publicação |

Contratos e políticas puros podem ficar em `model/rail/`; atores e adaptadores ficam
nos namespaces ativos `hybrid` e `mobility`. São nomes propostos, não classes já existentes.
Handlers continuam sem estado próprio. Estado necessário para rollback, migração ou
respostas pendentes deve permanecer no estado serializável da entidade.

## Registro e ciclo de decisão

O cenário declara vínculos por IDs e classTypes. No post-load registration, estação
e pontos de despacho se apresentam às operadoras; os registros são idempotentes e
validados contra os vínculos declarados. Composições criadas dinamicamente recebem a
operadora no estado inicial e se apresentam após sua inicialização.

O ACK automático do post-load confirma a execução do hook, não a conclusão arbitrária
de todos os diálogos iniciados nele. Não assumir uma barreira de registro bilateral
que o protocolo atual não oferece: configurar referências essenciais no cenário e
verificar a necessidade de confirmação adicional antes da primeira avaliação.

Em cada avaliação, a operadora:

1. Lê as observações disponíveis e guarda as utilizadas na decisão.
2. Calcula restrições desejadas para suas estações e serviços.
3. Compara com decisões já enviadas/aplicadas e emite apenas alterações necessárias.
4. Conclui o evento e agenda `currentTick + evaluationIntervalTicks`, respeitando o horizonte.

Não usar scheduler de relógio real para esse ciclo. O intervalo já representa atraso
de percepção: mudanças entre consultas são percebidas numa avaliação posterior.
A operadora não espera uma rodada completa de confirmações para encerrar seu ciclo;
resultados dos comandos chegam como interações e atualizam seu estado.

## Contagem no entorno

Pré-calcular por estação o conjunto de links alcançáveis a partir dos seus acessos,
limitando a distância acumulada pela rede ao raio configurado, em metros. Proposta
para o limite: incluir um link se seu ponto mais próximo alcançável estiver no raio;
contar sua quantidade inteira, sem interpolação espacial nesta etapa. Usar conexões
de acesso de pedestres, evitando que o sentido rodoviário de mão única limite o entorno.
Essa convenção de fronteira deve aparecer no contrato do preparador do cenário.

O link publica somente a quantidade que está nele. A estação soma os valores de seu
conjunto de links, cada link uma vez. Não há identificação de manifestação ou grupo.
Uma mesma contagem pode influenciar várias estações, pois cada uma decide sobre seu
próprio entorno.

A origem é `CivilProtestCoupling`: presenças civis em nós são atribuídas a links por
uma configuração que rejeita atribuições duplicadas do mesmo nó. Não se copia o total
de uma região para todos os links. O Link permanece o publicador do seu próprio total,
inclusive zero quando o entorno esvazia ou o período de contagem termina.

Regra acordada: total `>= threshold` ativa o fechamento; total abaixo retira essa
causa no próximo ciclo. Sem histerese ou dados históricos na primeira versão.
Reabrir depende também da ausência de outras causas impeditivas.

## Mensagens propostas

| Mensagem | Direção | Conteúdo ou resultado |
|---|---|---|
| `RegisterRailStation` | Estação → operadora | Identidade, linhas atendidas e papel de responsável/operadora de linha |
| `RegisterRailDispatchPoint` | Estação-garagem → operadora | Serviços e sentidos despachados |
| `RegisterRailVehicle` | Composição → operadora | Identidade, serviço e sentido |
| `SetStationRestriction` | Operadora responsável → estação | Causa, revisão, validade e permissões |
| `SetRailHeadway` | Operadora da linha → ponto de despacho | Serviço/sentido, intervalo e validade |
| `SetDepartureCapacity` | Operadora da linha → ponto de despacho | Capacidade e portas para partidas futuras, com validade |
| `SetTechnicalHold` | Operadora → composição | Causa e intervalo da parada técnica |
| `RailCommandResult` | Alvo → operadora | Aplicado, já aplicado, obsoleto ou rejeitado; revisão e tick de efeito |
| `RailStationVisitRequest/Response` | Composição ↔ estação | Contexto da visita e permissões de desembarque/embarque vigentes |
| Extensão do registro de passageiro | Pessoa ↔ estação | Acesso aceito ou recusado, sem deixar a pessoa em espera fictícia |
| Extensão da consulta de desembarque | Composição → pessoa | Nó, estação, permissão e motivo, preservando resposta obrigatória |

Comandos carregam origem autorizada, alvo, causa, revisão e validade. Identificar a
causa de uma restrição serve para removê-la corretamente; não identifica grupos de
manifestantes. O alvo responde inclusive em rejeições e repetições, e não reaplica
comandos antigos. Distinguir aceitação futura de aplicação efetiva.

Na primeira versão, aplicar ao receber o comando no tempo simulado; períodos futuros
usam início/fim explícitos e agendamento do alvo. O aviso descreve a aplicação efetiva,
não apenas a intenção da operadora. Atrasos adicionais de divulgação ficam fora desta etapa.

## Efeitos operacionais

### Estação e passageiros

O fechamento não esvazia a fila. Registro posterior é recusado e recebe resposta;
duplicatas de um registro anterior não retiram direitos já adquiridos. A fila deve
preservar ordem e identidade sem duplicação.

A composição consulta a estação no início da visita para obter permissões e usa
esse contexto na troca existente de desembarque. A resposta da estação é independente
dos passageiros; não criar um ciclo em que ela precise consultá-los para responder.
Uma visita já iniciada usa a revisão capturada; alterações posteriores valem para a
próxima visita. Essa é uma proposta de ordenação para o caso de eventos no mesmo tick.

Se a pessoa pretendia descer e isso foi impedido, responde imediatamente que permanece
embarcada. Não registra chegada, não avança a perna nem muda sua localização para a
plataforma. Em seguida registra a necessidade de reconsideração a partir da composição
e das estações futuras alcançáveis. A composição não espera o algoritmo de replanejamento.

O algoritmo de escolha permanece em aberto. A recuperação mínima acordada e implementada
é desembarcar na próxima estação permitida e reconsiderar a continuação dali. Sem uma
próxima estação permitida, a pessoa permanece embarcada, inclusive no terminal fechado.
Não se descarta o passageiro nem se inventa desembarque ou conclusão da viagem.

### Intervalo e capacidade

Alterações são por serviço e sentido, executadas pela estação-garagem existente.
Preservar partidas realizadas e não gerar partidas retroativas. Usar última partida
efetiva como referência para o novo intervalo. Sem partida anterior, usar a primeira
partida configurada. O caminho legado prepara composições com `startTick` futuro. O caminho gerenciado
mantém a composição na fila até a saída, de modo que as alterações alcancem todas as
partidas futuras sem duplicar criação.

Capacidade reduzida aplica-se somente antes da partida, com portas coerentes com a
configuração da composição. Não reduzir capacidade de veículo que já leva passageiros.
Ao terminar a restrição, restaurar a configuração base, respeitando outras causas
ativas. Não introduzir gestão completa de vagões físicos ou reposicionamento de frota.

### Parada técnica

Manter passageiros embarcados e preservar o progresso já realizado. Se a falha ocorrer
no meio do trecho, calcular o tempo restante sem contar toda a viagem outra vez.
Despertares de chegada anteriores à falha não podem causar chegada antecipada; usar
correlação/geração do agendamento e conferir o mecanismo existente de reagendamento.
Ao cessar a última causa de parada, retomar o tempo restante. Não perder respostas de
embarque/desembarque em andamento nem iniciar uma segunda rodada da mesma visita.

## Informação compartilhada e aviso global

Separar topologia estática, observações dinâmicas e avisos do serviço. Proposta de
chaves sobre `SharedState`: `rail-environment/link/<id>` para contagem e
`rail-service/station/<id>`, `rail-service/service/<id>` e `rail-service/vehicle/<id>`
para alterações efetivamente aplicadas. Usar codec versionado, publicador único,
versão monotônica, tick e isolamento de execução já existentes.

O dono do estado publica: Link para contagem, estação para permissões, ponto de
despacho para oferta e composição para sua parada. A operadora não concorre como
segundo publicador da mesma chave. Falhas assíncronas voltam ao ator por mensagem;
callbacks não alteram diretamente seu estado.

Consultas usam a informação disponível na réplica local. Não exigir que todas as JVMs
saibam simultaneamente. Registrar quais valores foram observados e tratar ausência
como informação desconhecida, sem confundir com zero. Detalhar a política inicial
para dados ausentes antes da implementação: não reabrir por falta de atualização.

Não adicionar uma barreira global por tick. Para rollback/replay, uma leitura externa
precisa ser registrada, seguindo o padrão de `EventReadJournal` usado nos pesos
dinâmicos; a API atual de `SharedSession.get` não faz isso automaticamente. Também
definir como publicações especulativas serão adiadas até commit nos runtimes otimistas.
Não confundir reexecução de uma observação registrada com determinismo entre execuções
independentes usando transporte de consistência eventual.

A escolha de modo futura poderá consumir `RailStationNotice` na infraestrutura de
aviso compartilhado existente. Isso não dá conhecimento automático a todos os
passageiros nem exige selecionar um algoritmo agora.

## Sequência de implementação proposta

1. Contratos puros, schemas e preparação do cenário: operadoras, vínculos, ranking,
   sentidos e conjuntos de links do entorno; validar referências e autoridade.
2. Ator da operadora nos dois namespaces, post-load registration e ciclo periódico;
   manter cenários antigos funcionando quando não houver operadoras.
3. Origem da contagem por link e sua publicação compartilhada; registrar observações.
4. Fechamento/reabertura, admissão na estação, contexto de visita e desembarque impedido;
   definir a recuperação mínima ainda pendente antes de declarar esse fluxo completo.
5. Intervalo e capacidade futuros no despachante existente, incluindo partidas preparadas.
6. Paradas técnicas e retomada, com progresso e agendamentos correlacionados.
7. Integrar avisos efetivos ao contrato global confirmado e validar execução distribuída,
   replay e métricas nos runtimes declarados como suportados.

## Validação prevista

Testar políticas puras para ranking, alcance, somatório e limiar; uma estação com
várias linhas e operadoras; autorização e idempotência dos comandos; preservação da
fila; recusa de novos acessos; desembarque impedido sem conclusão falsa nem espera
pela reconsideração; reabertura com causas sobrepostas; intervalo sem duplicar
partidas; capacidade só antes da saída; parada no meio do trecho e retomada correta.

Executar cenário pequeno com duas operadoras e estação compartilhada nos modelos
hybrid e mobility, single-node e cluster, verificando espera, embarques, ocupação,
duração, viagens incompletas e ausência de obrigações de resposta abandonadas.
Cobrir limites do horizonte e eventos concorrentes no mesmo tick. Para runtimes
otimistas, validar restauração do estado, leituras reproduzidas e publicação após commit.

Todos os resultados passam por `report()`. Registrar avaliação da operadora,
comando/resultado, mudança efetiva, acesso recusado, desembarque impedido, mudanças
de oferta e início/fim de parada técnica. Não alterar o algoritmo de escolha de modo.
