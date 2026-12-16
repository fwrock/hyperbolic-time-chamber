# Movimento físico durante a manifestação

Civilian pode mover sua ocupação dentro do Node da manifestação enquanto permanece na mesma atividade `civil_participation`. O movimento não cria uma viagem urbana, não reinicia a duração da manifestação e não altera a rotina suspensa. A integração existe em `hybrid` e `mobility` e permanece desligada por padrão.

Este incremento fornece o gancho físico para as futuras decisões de Lemos/HAR. A seleção de destinos usada na validação é uma trajetória explícita do cenário. Ela não implementa boids, fuga emocional, confronto ou qualquer outra regra desses artigos.

## Configuração da trajetória de validação

Dentro de `civil.config.spatialWalking`, além da configuração de topologia já usada na [participação física](CIVIL_SPATIAL_PARTICIPATION.md):

```json
{
  "siteMotion": {
    "waypoints": [{ "x": 7.5, "y": 2.5 }, { "x": 6.5, "y": 2.5 }],
    "intervalTicks": 1,
    "loop": false
  }
}
```

Os destinos são posições métricas no próprio Node. Cada comando avança, no máximo, `speedMetersPerSecond` metros durante um intervalo físico. Um destino mais distante exige vários comandos. O próximo comando é emitido `intervalTicks` após a confirmação anterior; portanto, esta fixture não reproduz automaticamente a cadência social de 1 s do HAR. São permitidos até 256 destinos. `loop` repete a sequência; sem repetição, o civil permanece na última posição após concluí-la.

## Resolução e continuidade

`CivilMobilityPort.moveAtSite` transmite uma intenção versionada; o Node continua sendo a autoridade física. `MoveSpatialHold` identifica a geração da ocupação, a sequência do movimento e a revisão esperada da posição. O resultado responde à sequência de interação original. O domínio resolve essas intenções no mesmo lote das caminhadas em curso, usando o mesmo cálculo de conflitos, veículos, reservas e trajetória varrida.

Um destino fora do domínio é rejeitado antes do avanço. Obstáculos ou disputas preservam a posição original, e o civil pode tentar novamente em um ciclo posterior. O comando local não atravessa fronteiras: transferências entre domínios continuam usando o protocolo de reserva existente. Não há caminhada paralela ou ocupação dividida.

O registro permanece em `Holding`, agora com a posição atualizada. O domínio retém um resultado por ocupante para responder a repetições sem mover novamente. Um cancelamento no mesmo lote tem prioridade sobre o movimento. Pedidos inválidos, desabilitados ou acima do orçamento recebem resposta explícita.

A pessoa atualiza a cópia da posição somente após a confirmação e acumula a distância local em sua distância total. A fase continua `Present`, a presença civil no local é preservada e a atividade original não é substituída. Enquanto aguarda a decisão física, não inicia retorno nem aceita nova detenção; entre passos, as regras existentes voltam a valer. O prazo original tem prioridade sobre novos movimentos. Uma confirmação no próprio tick de término inicia o retorno naquele tick, a partir da posição confirmada.

A sequência, o próximo destino, a espera por resposta e o resultado físico são serializados. A restauração de um pedido pendente conserva sua correlação e não reaplica a distância duas vezes. A destruição usa o cancelamento da ocupação já existente.

Relatórios novos: `spatial_hold_moved` registra o resultado da resolução física; `civil_site_move_result` registra sua aplicação no civil; `civil_site_move_unavailable` indica que o adaptador não conseguiu emitir uma intenção. Distância local não é reportada como uma nova `person_walking_completed`.

## Validação executável

```bash
sbt assembly
python3 scripts/validate-civil-spatial-participation.py \
  --jar target/scala-3.3.5/hyperbolic-time-chamber-3.17.3.jar \
  --output-root /tmp/civil-site-motion --site-motion --base-port 27500
```

O cenário usa dois passos de 1 m durante a mesma atividade, além da ida e do retorno de 6 m cada. A manifestação começa na chegada física; o prazo permanece o mesmo após os movimentos. A rotina original termina no tick 110, com 14 m acumulados e apenas duas viagens urbanas.

Os testes também exercitam concorrência pela mesma célula, movimento simultâneo com uma caminhada, rejeição de domínio/destino ocupado, cancelamento, pedidos repetidos, restauração durante a espera e término da atividade com confirmação física pendente.

A regressão passou em 327 testes, distribuídos em 40 suítes. As [evidências de execução](validation/civil-spatial-site-motion-20261215.json) registram o JAR, os cenários e os resultados com e sem movimento local nos dois namespaces.

As regras sociais de Lemos/HAR continuam pendentes. A [percepção espacial compartilhada](CIVIL_SPATIAL_PERCEPTION.md) acrescenta fotografias temporais para atividades com posição mantida. Esta interface de movimento recebe destinos; ela não calcula decisões Lemos/HAR a partir da vizinhança.
