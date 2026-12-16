# Passagem veicular atômica no cruzamento

Implementação opt-in em `hybrid` e `mobility`, seguindo a decisão do pesquisador
de 2026-12-15: o veículo passa inteiro de um domínio para outro. Não há cauda,
pegada dividida entre Link e Node ou segundo integrador no cruzamento.

O Node reutiliza sinais, conectores, capacidade e filas da mobilidade. Antes de
conceder passagem, verifica se o corredor do conector está livre de pedestres,
reservas de caminhada e outros corredores já reservados. Uma concessão reserva
esse corredor até o conector informar a saída pelo mecanismo existente.
Reserva de admissão não representa uma segunda presença do veículo na malha.

No MICRO, a pegada inteira permanece no Link de origem após chegar ao fim,
parada e sem nova notificação de conclusão, enquanto a passagem não é aceita.
O caminho nativo de admissão libera a origem por inteiro. O mesmo vale para a
saída do conector quando o próximo Link ainda não admite o carro. Não se calcula
quanto da frente ou da traseira entrou no próximo domínio.

O conector continua calculando a cinemática; para a malha espacial, sua travessia
pertence ao Node. O conector não recebe um segundo `spatial` próprio. O Node
reserva o corredor completo de forma conservadora, com capacidade de um carro
por conector. Corredores que se sobrepõem não podem ser concedidos juntos,
mesmo sem uma regra de conflito adicional. Pedestres aguardam fora da reserva.

## Habilitação

O Node recebe `simulationMode="MICRO"`, os `junctionMovements` nativos e
`spatial.config.junction`, uma lista de `{connectorLinkId, envelope}`. `envelope`
é um `VehicleFootprint` retangular no sistema métrico da topologia, cobrindo o
corredor completo. Suas células devem pertencer ao domínio Node. O recurso e o
hash são os mesmos usados pela caminhada.

Cada conector usa capacidade 1, uma faixa, `microEntry.enabled=true`, intervalo
físico total de 1 s e `junctionGeometry.atomicTransfer=true`. Não admite remainder
ou downstream spillback. O registro pós-carga verifica a configuração atômica,
a capacidade e se o caminho nativo está dentro do envelope declarado. O envelope
e sua largura são entradas explícitas do cenário, não geometria inferida.

As ruas antes/depois podem usar os corredores compartilhados MICRO ou MESO de
[C2](CIVIL_SPATIAL_SHARED_ROAD.md). O conector continua MICRO nas duas variantes.
Conectores MESO, múltiplas faixas e geometrias gerais não são validados por este
incremento. Cenários sem a extensão conservam o fluxo anterior.

Pedidos do mesmo tick são fechados na próxima decisão, usando a fila nativa.
Enquanto o espaço está ocupado, a obrigação de resposta permanece nessa fila;
não há nova consulta circular à origem ou timeout de recuperação. Cancelamento
retira o pedido. Contagens e reservas são restauradas pelo snapshot real do Node;
o próximo processamento reconstrói os envelopes a partir de `occupiedConnectors`.

## Reprodução

```bash
sbt 'testOnly org.interscity.htc.model.*.actor.*SpatialAtomicJunctionSpec org.interscity.htc.model.*.actor.*SharedSpatialRoadSpec org.interscity.htc.model.*.support.node.*'
sbt assembly
python3 scripts/validate-spatial-junction.py --jar target/scala-3.3.5/hyperbolic-time-chamber-3.17.3.jar --output-root /tmp/htc-atomic-junction-check
```

O script executa quatro cenários: dois namespaces, com ruas MICRO ou MESO e
conector MICRO. Uma Person atravessa os três domínios; um Car espera a liberação
do Node e completa o trajeto nativo pelo conector. Verifica uma única admissão no
cruzamento, uma única entrada/saída do conector e distâncias acumuladas. Conforme
a ordem de chegada, verifica o carro esperando o pedestre ou o pedestre esperando
fora de um corredor já reservado.

Verificação em 2026-12-15: **417 testes distintos em 35 suítes**, assembly e oito
execuções reais aprovados. Quatro cenários exercitam o cruzamento e quatro
repetem os corredores compartilhados de C2. Em cada passagem pelo cruzamento,
o Car percorreu 50 m e a Person, 53 m, com uma única admissão no conector.
Nos dois namespaces, com ruas MICRO, o carro aguardou e chegou no tick 61;
com ruas MESO, passou antes e o pedestre aguardou fora da reserva. São cenários
sintéticos de ocupação/protocolo, não calibração de tráfego.

Resultados, hashes e escopo dos testes:
[evidência persistente](validation/civil-spatial-atomic-junction-20261215.json).
