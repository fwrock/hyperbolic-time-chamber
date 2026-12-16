# HAR: captura, efeitos viários e estações

Este incremento liga a remoção física de um capturado HAR à presença usada pelas políticas urbanas. Estende o [cenário integrado](CIVIL_HAR_INTEGRATED.md) com um carro, uma via afetada, uma operadora e uma estação. O mesmo ensaio compara efeitos habilitados e controle nos dois namespaces e nos modos veiculares MESO/MICRO.

## Retirada da presença após captura

O civil já conserva uma presença no ambiente responsável por sua participação. Antes deste incremento, a captura HAR removia o corpo e interrompia as ações, mas não retirava essa presença; as políticas podiam continuar contando o capturado como participante.

Após a confirmação final do protocolo de captura, `Civilian` publica `CivilPresenceChanged(stationary=false)` no `civil.config.environment`. Esse ambiente pode ser diferente do registro configurado em `harCapture.registry`. A atualização não cria custódia legada, não altera os modos HAR nem exige um novo contador paralelo.

A publicação ocorre uma vez após o commit. Autorização, liberação ainda pendente, resposta forjada, negativa ou repetição não produzem uma nova retirada. O histórico mantém a presença anterior no mesmo tick; consultas que usam o ciclo anterior passam a excluir o capturado no próximo tick. Os testes dos dois adaptadores verificam esse limite tanto para `CivilRoadCoupling` quanto para `CivilProtestCoupling`, incluindo restauração do estado pendente.

## Cadeia executada

1. Três civis têm participação urbana registrada no Node da manifestação. Um já está no local; dois viajam pela rede. O HAR continua executando boids, contágio, fuga, ataques e captura reais.
2. `CivilRoadCoupling` conta participantes presentes e estacionários no sentido de atividade urbana, incluindo os que se movem localmente. Com três participantes, envia `OwnedDisruptionUpdate` à via autorizada, fechando sua entrada. Com dois, retira a restrição.
3. `CivilProtestCoupling` publica a população atribuída à via, sem atribuir o mesmo nó a vários links. O Link publica `RailProtestObservation` em SharedState/Kafka.
4. A operadora lê a observação e aplica `SetStationRestriction` por causa `Protest` à estação gerenciada. O limiar é três no caso acoplado; o controle usa quatro para a mesma população máxima de três. A lista de links do entorno está explicitamente preparada para este ensaio.
5. A captura retira um dos três civis. A contagem cai a dois, a estação reabre e a via libera a entrada. A saída dos outros participantes posteriormente leva a contagem a zero.
6. O carro tem entrada recusada no caso acoplado, aguarda conforme o comportamento existente, retoma e conclui a viagem. O controle mantém a regra viária desabilitada e a estação aberta, preservando a população, as contagens e o comportamento HAR.

As decisões viárias usam limiares configurados, atraso de ativação/liberação e leases renováveis. Não são inferidas automaticamente da emoção ou do ataque de um único civil. A contagem trata presença urbana; não equipara `HarMode.Violent` a `CivilStatus.Active`.

O carro é autônomo para este ensaio, com rota fixa de 20 m. A configuração existente reavalia uma recusa após 60 ticks. Por isso, retirar a restrição no tick 38 não implica entrada imediata do carro nesse tick. O validador exige recusa real, conclusão posterior à liberação, atraso frente ao controle e conclusão antes do vencimento anunciado pelo lease. Esse atraso não é uma calibração empírica de tráfego.

## Reprodução

Requer Kafka/Redpanda acessível e isolado dos demais ensaios. O script cria tópicos distintos por caso e diretório de saída; não inicia nem reinicia serviços compartilhados.

```bash
python3 scripts/validate-har-urban-impact.py \
  --jar target/scala-3.3.5/hyperbolic-time-chamber-3.17.3.jar \
  --output-root /tmp/har-urban-impact \
  --broker 127.0.0.1:29993 \
  --base-port 26500
```

A matriz padrão é `hybrid`/`mobility` × MESO/MICRO × controle/acoplado. `--namespaces` e `--road-modes` permitem diagnóstico parcial. O validador reaplica todos os critérios do cenário HAR integrado, além de conferir contagens, efeitos viários, registro da estação, comandos aceitos, publicação compartilhada e viagem do carro. O hash do JAR é fixado no início e conferido após cada execução.

## Resultado em 2026-12-16

Passaram **140 testes Scala em 22 suítes**, assembly e **oito execuções reais**: os dois namespaces, os dois modos de tráfego e controle/acoplado. O JAR está fixado pelo SHA-256 no [registro de evidências](validation/civil-har-urban-impact-20261216.json).

| Efeito | Resultado observado nos casos acoplados |
|---|---|
| Pico de presença no link | 3 participantes no tick 21 |
| Captura física | Tick 36 |
| Exclusão do capturado da contagem | Tick 37, de 3 para 2 |
| Estação | Fecha no tick 21; reabre no tick 37 |
| Via | Ativação efetiva no tick 22; liberação efetiva no tick 38 |
| Carro MESO | Chega no tick 28 no controle e 88 com efeito urbano |
| Carro MICRO | Chega no tick 29 no controle e 89 com efeito urbano |
| Demais comportamentos HAR | Conservam captura, boids/contágio/fuga, ataques, reaparecimento, transferências e conclusão da rotina |

Os resultados foram iguais entre `hybrid` e `mobility`. A diferença de 60 ticks na chegada do carro inclui a cadência de reconsideração existente e não significa que a via permaneceu fechada por 60 ticks.

Um consumidor independente leu do broker os dez registros do caso `hybrid-meso-coupled`: oito publicações da população do link e duas da estação. Foram conferidos os valores 3 no tick 21 e 2 no tick 37, e a mudança de acesso/desembarque proibidos para permitidos. O broker temporário exclusivo foi encerrado e removido após a validação. Os demais serviços permaneceram fora do ensaio.

## Alcance e limitações

O ensaio executa os atores reais e Kafka real em uma JVM single-node/discrete-event. A checagem adicional dos registros Kafka confirma a população publicada e os estados fechado/aberto da estação; não comprova replicação entre JVMs. Não há trens nem passageiros neste cenário: embarque, desembarque e recuperação de rota permanecem cobertos por suas validações ferroviárias específicas, sem alegar aqui uma campanha integrada de passageiros.

O impacto no carro vem da política viária de ocupação, não de uma campanha adicional de colisão física pedestre–veículo. A ocupação compartilhada tem sua própria [validação de corredor](CIVIL_SPATIAL_SHARED_ROAD.md). Boids, aproximação de ataque e fuga continuam locais ao domínio; a viagem cruza domínios pela mobilidade existente. A definição do entorno da estação usa um link explicitamente preparado; a preparação geral por raio de rede é responsabilidade da integração ferroviária existente.

## Próximas etapas acordadas

O próximo mecanismo de preparação será discutido como **enriquecimento de um cenário existente**, preservando identidades, planos e a mobilidade. A conversão seletiva de Person para Civilian mantém o estado PersonState do namespace de origem e acrescenta os modelos civil/civil-mobility, os parâmetros e os vínculos necessários. HAR também exige topologia métrica, visão e ocupação física válidas; trocar apenas a classe do ator não basta. A discussão dos formatos, seleção e geração desses recursos fica para essa etapa.

Na interface, o requisito é uma página própria de parâmetros e o mesmo painel acessível no live. Uma camada global deve influenciar os agentes do modelo, mantendo parâmetros/traços individuais e sobrescritas explícitas quando aplicáveis. Alterações em execução precisam ser versionadas, validadas e aplicadas em um tick definido, com distinção entre solicitado e efetivamente aplicado. Esta etapa não implementa ainda o enriquecedor, a camada global HAR nem os painéis da UI.


O [desenho do enriquecedor](../../docs/CIVIL_SCENARIO_ENRICHMENT_DESIGN.md) detalha os contratos de entrada, a conversão seletiva e as escolhas de topologia/perfil ainda em discussão para a etapa 2.
