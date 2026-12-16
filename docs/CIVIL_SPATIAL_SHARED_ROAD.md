# Ocupação compartilhada: primeiro corredor veicular de C2

Implementação opt-in em `hybrid` e `mobility`. Amplia a
[caminhada física](CIVIL_SPATIAL_WALKING.md) para coexistência com `Car` em um Link
reto de uma faixa. O integrador veicular permanece o existente. Não acrescenta
equações sociais de Epstein, Lemos ou HAR.

## Configuração suportada

`spatial.config.road` habilita a extensão veicular; sua ausência mantém os
corredores exclusivos já disponíveis. A origem define o ponto de posição
longitudinal zero no centro da faixa, no mesmo sistema métrico da topologia.
Posições crescem no eixo `+x`; largura é um proxy explícito comum aos carros,
sem inferência a partir de capacidade ou comprimento do veículo.

```json
{
  "lanes": 1,
  "length": 40,
  "simulationMode": "MICRO",
  "microEntry": {"enabled": true},
  "microTimeStep": 0.1,
  "microTicksPerGlobalTick": 10,
  "spatial": {
    "config": {
      "topologyId": "walkway",
      "topologySha256": "<hash semântico de 64 caracteres hexadecimais>",
      "road": {
        "origin": {"x": 0, "y": 1.5},
        "vehicleWidthMeters": 2
      }
    }
  }
}
```

A topologia deve cobrir completamente o corredor e sua calçada com células do
Link. A resolução por célula é conservadora: uma célula tocada pela pegada não
pode ser compartilhada por outra pessoa/veículo. Exige-se `minGap` veicular de
pelo menos uma célula, evitando que carros longitudinalmente adjacentes ocupem
a mesma célula. Comprimentos usam `actorSize`/`vehicleLength` nativos.

O relógio externo é de 1 s e a soma dos subpassos MICRO deve ser de 1 s.
São rejeitados múltiplas faixas, mudanças de faixa, geometria de conector,
remainder e downstream lookahead/spillback. A entrada requer fila MICRO.
Outros tipos veiculares e origens MESO no fim do link não são suportados.

## Ordem física no MICRO

1. O Link projeta as posições veiculares atuais em pegadas retangulares.
2. A caminhada consulta essas pegadas antes de resolver suas intenções. Um
   destino livre não permite saltar sobre um veículo no trajeto.
3. As células varridas pelo pedestre e as reservas de fronteira produzem
   intervalos de obstáculo longitudinal, antes de executar a física veicular.
4. O mecanismo existente de obstáculos do MICRO limita a posição em cada
   subpasso, preservando também a distância ao líder. O carro retoma quando
   o caminho fica livre.

As restrições são transitórias, calculadas a partir do subestado físico e
fornecidas ao integrador; não são publicadas como protesto nem inseridas na
lista persistente de interrupções da via. Não há veto após atualizar posições
ou emitir relatórios. A cinemática de Krauss e as métricas veiculares continuam
nativas. Pedestres não entram em `registered`, BPR ou médias de velocidade.

O escalonamento é conservador: primeiro a caminhada contra as pegadas veiculares
do início do intervalo, depois o MICRO contra o envelope de todo esse movimento
pedestre. Não é uma resolução simultânea otimizada. Células varridas continuam
bloqueando carros até o fim do próprio intervalo, mesmo quando a caminhada
terminou ou foi cancelada. O próximo intervalo descarta esse envelope antigo.
Entradas veiculares sobre pessoas/reservas aguardam na fila nativa, mantendo
a sequência da obrigação de resposta.

Na entrada do link só se representa a porção da pegada que já entrou no domínio;
na posição frontal zero não há área interna. Essa projeção local não cria
ocupação no domínio anterior. Para C3, a decisão do pesquisador em 2026-12-15
é transferir o veículo inteiro: enquanto aguarda, pertence à origem; na passagem
aceita, passa integralmente ao destino. Caudas e ocupação parcial entre domínios
foram retiradas do escopo, não são pendências de implementação.

## Aproximação MESO

Exige `mesoCapacity` com vazão e armazenamento explícitos, além de uma faixa.
O carro aguarda na fila de admissão enquanto há pessoa ou reserva na pista.
Enquanto há veículos registrados, um envelope agregado reserva todo o corredor
veicular para a caminhada. A calçada continua utilizável.

Essa exclusão conservadora evita inventar posições individuais que o MESO não
calcula. Não constitui trajetória microscópica MESO nem aplica uma penalidade
de velocidade calibrada. A fila retoma após liberação; apenas veículos alteram
ocupação de armazenamento, crédito de vazão e densidade. Cancelamento e saída
seguem os caminhos nativos.

## Estado e verificação

Pegadas veiculares projetadas e células varridas ficam no subestado opcional
serializável. Reservas e caminhada usam as gerações/revisões anteriores; as
obrigações das filas permanecem nos estados MICRO/MESO nativos. A restauração
reconstrói as pegadas a partir do estado veicular antes de validar ocupação.

```bash
sbt 'testOnly org.interscity.htc.model.spatial.* org.interscity.htc.model.*.actor.*Spatial*Spec org.interscity.htc.model.*.support.link.MicroEntryAdmissionSpec org.interscity.htc.model.*.support.link.LinkMesoCapacityHandlerSpec org.interscity.htc.model.*.support.link.LinkMicroSimulationHandlerSpec org.interscity.htc.model.*.support.link.LinkVehicleFlowHandlerSpec org.interscity.htc.model.*.micro.strategy.DefaultMicroSimulationStrategySpec org.interscity.htc.model.*.micro.strategy.MicroDisruptionPhysicsSpec org.interscity.htc.model.*.actor.LinkMigrationSnapshotSpec org.interscity.htc.core.change.SpatialResourceSessionSpec'
sbt assembly
python3 scripts/validate-spatial-road.py --jar target/scala-3.3.5/hyperbolic-time-chamber-3.17.3.jar --output-root /tmp/htc-shared-road-check
```

O script executa quatro cenários single-node, MICRO e MESO em cada namespace,
com uma Person física e um Car. Verifica parada/espera pela pista, retomada,
conclusões e distância pedestre. Os testes de atores também cobrem veto de
travessia sobre pegadas, espera por admissão, cancelamento e snapshots reais,
incluindo o envelope de uma caminhada recém-concluída. Geometrias gerais,
outros veículos e geometrias gerais continuam pendentes; C2/C3 não são declarados
integralmente concluídos. A [passagem atômica no Node](CIVIL_SPATIAL_ATOMIC_JUNCTION.md)
acrescenta o controle espacial do cruzamento usando conectores MICRO nativos.

Verificação em 2026-12-15: **269 testes em 27 suítes**, assembly e oito execuções
reais aprovados. Quatro execuções são compartilhadas (MICRO/MESO nos dois
namespaces) e quatro repetem as transferências pedestres com/sem sinal.
No corredor compartilhado, a pessoa percorreu 3 m e concluiu no tick 32; a pista
ficou livre no tick 17. O carro percorreu 40 m, concluindo no tick 22 no MICRO
e 21 no MESO; a admissão MESO aconteceu no tick 18. O MICRO registrou nove
amostras parado antes da retomada. Os dois namespaces reproduziram esses
resultados. São verificações sintéticas de protocolo/ocupação, não calibração.

Resultados, hashes e escopo dos testes estão na
[evidência persistente](validation/civil-spatial-shared-road-20261215.json).
