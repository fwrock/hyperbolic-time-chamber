# Núcleo espacial C0/C1

Primeira implementação independente de atores, em `model.spatial`. É a base da
extensão civil; não altera Person/Link/Node, bindings, Time Managers ou estratégias
veiculares de `hybrid`/`mobility`. Não há regras de Epstein, Lemos ou HAR neste pacote.
Essa descrição se refere à camada geométrica. A integração de caminhada que a
utiliza está documentada em [caminhada física C2](CIVIL_SPATIAL_WALKING.md).

## Conteúdo implementado

| Componente | Responsabilidade |
|---|---|
| `SpatialGeometry` | Posições/poses métricas, patches convexos, intervalos de interseção e pegadas orientadas |
| `SpatialTopology` | Preparar malha esparsa, validar donos físicos e indexar células |
| `SpatialContracts` | Identidade, pegada, localização versionada, snapshot e intenção física |
| `SpatialOccupancy` | Registro/remoção e resolução pura de lotes de trajetórias |
| `SpatialVisibility` | Alcance e segmento contido na união das superfícies; índice opcional de centros |

`SpatialTopologyDefinition` é um recurso estático serializável. A topologia
preparada contém índices derivados e não pertence ao snapshot de cada pessoa.
Nesta versão, a referência declarada usa `local-metric:<identificador>`; coordenadas
geográficas não são transformadas nem aceitas como `EPSG:4326` nessa propriedade.
`SpatialSnapshot` contém somente estado dinâmico: revisão, tick e localizações
com identidade/pegada/revisão. Não guarda ActorRef ou referência a ator nativo.

## Fixture e schema

- [Topologia métrica de rua/cruzamento](examples/civil/spatial/street-junction.json).
- [Schema standalone v1](examples/civil/spatial/topology.schema.json).

A fixture usa metros locais sintéticos, célula de 1 m de lado e quatro superfícies:
rua oeste, cruzamento, rua leste e ramo norte. São 112 células utilizáveis, 16
pertencentes ao node. O tamanho de célula é um valor de teste, não uma calibração
de densidade nem um limite de segurança. Alterar a dimensão altera a capacidade.

Este JSON não é um cenário executável do simulador e ainda não possui loader de
recurso integrado ao catálogo de cenários. O schema verifica estrutura; convexidade,
finitude, propriedade única, tolerância e orçamento são validados pelo núcleo.

## Geometria e ocupação

Superfícies são uniões de patches convexos. A primeira rasterização conserva uma
célula quando um patch a contém inteira. Uma célula repartida entre patches, sem
um patch que a contenha, pode ser descartada conservadoramente mesmo que a união
cubra a área completa. `discardedBorderCells` registra o número de candidatos
descartados; não representa medida exata de área perdida.

Patches do mesmo dono podem se sobrepor sem duplicar células. Node tem precedência
sobre links quando ambos cobrem uma célula inteira. Dois links ou dois nodes
distintos disputando a mesma célula provocam erro de preparação; o cenário precisa
de divisão física explícita. Não há atribuição pelo menor ID nem duplicação de via.

Pedestre ocupa uma célula segundo sua posição, com intervalos espaciais semiabertos
nas fronteiras da malha. Veículo ocupa células com interseção de área positiva
com sua caixa orientada. Tocar uma borda não consome a célula vizinha. Pessoas
de classes diferentes podem compartilhar o mesmo ID numérico sem perder identidade.

Preparação, pegadas e pré-cálculo de visão têm orçamento finito explícito para
evitar rasterização ou matriz de visibilidade sem limite. A malha possui índice
ordenado por coluna/linha para busca local de células, não uma consulta de atores.

## Resolução de movimento

`SpatialOccupancy.resolve` recebe um snapshot válido, intenções e tick de resultado.
Ele devolve outro snapshot, aceitos e rejeitados, sem modificar a entrada. Cada
intenção compara a revisão da localização; repetição após movimento é obsoleta.
Múltiplas intenções para a mesma entidade no lote são rejeitadas, sem escolher a
última mensagem recebida.

O caminho inteiro deve permanecer na rede utilizável. O resolvedor compara intervalos
de ocupação por célula no tempo normalizado [0,1], permitindo filas que avançam
simultaneamente e rejeitando trocas frontais/trajetórias incompatíveis. A ocupação
de quem teve movimento rejeitado volta a bloquear dependentes, até estabilizar.
Desempate inicial é por `(classType, id)`, reproduzível sob permutação de entrada;
não constitui garantia de justiça/starvation, que precisa ser avaliada na integração.

Translação de caixas usa intervalos geométricos. Para giro, o envelope cobre o
percurso do centro expandido pelo raio da caixa; é conservador e pode rejeitar
um giro fisicamente viável. O kernel não escolhe aceleração, rota ou modelo de
car-following, não representa ações sociais e não executa transferências entre
atores. Esses contratos entram em C2/C3.

A trajetória do pedestre considera contatos de canto com células ocupadas para
não permitir cortar diagonalmente entre obstáculos. Movimento não equivale a
deslocar uma célula por tick; a intenção pode atravessar várias células.

## Limite de autoridade física

Preparação para C2/C3: `SpatialOccupancy(topology, Some(domain))` limita registro,
validação de snapshots e trajetórias às células do link ou node indicado.
`OutsideDomain` distingue a necessidade de transferência de uma saída da superfície
utilizável (`OutsideSurface`). Toda a pegada e todo o percurso varrido precisam
pertencer ao domínio, mesmo se origem e destino tiverem o mesmo dono mas o caminho
atravessar um cruzamento. Rejeição conserva a localização de origem.

A construção falha se o domínio não tiver células utilizáveis. A identidade inclui
tipo e ID: link e node com o mesmo ID não compartilham autoridade. A forma sem
domínio continua disponível para testes geométricos da rede inteira. A integração
dos atores deverá fornecer o domínio; esta validação ainda não é um protocolo
de transferência nem hook de caminhada dos namespaces. O contrato posterior
adota transferência veicular atômica, sem reserva de cauda entre domínios.

## Visibilidade

A consulta exige posições em células utilizáveis, alcance métrico e cobertura
integral do segmento pela união dos patches. A união é testada por intervalos;
não basta que as duas extremidades estejam na rede. Assim uma esquina pode
ocultar alguém mesmo quando há caminho de caminhada.

`precomputeCellCenters` descreve apenas visibilidade entre centros. Não usar
esse índice como resultado exato para posições arbitrárias dentro das células.
Ele tem orçamento de pares explícito. Oclusão por pessoas, veículos ou obstáculos
dinâmicos não está implementada; a malha usa apenas a geometria estática da rede.

## Verificação

Verificação inicial em 2026-12-15: 30 testes passaram em 4 suítes, com compilação
pelo build existente. Schema Draft 2020-12 e fixture foram validados. Conferência
por assinatura preservou as 1.441 fontes/build preexistentes; somente arquivos
novos do núcleo/testes e documentação foram produzidos nessa etapa.

Retomada em 2026-12-15: a limitação por domínio acrescentou seis testes; 36 testes
passaram em cinco suítes pelo mesmo comando abaixo. Cobrem saída para node,
travessia intermediária de outro domínio, pegada veicular, identidade link/node,
snapshot fora do domínio e domínio inexistente. Não houve execução de cenário
do simulador, teste de integração de atores nem benchmark de escala.

```bash
sbt 'testOnly org.interscity.htc.model.spatial.*'
```

As suítes cobrem geometria válida/inválida, rasterização, propriedade única,
capacidade, identidade de 64 bits, serialização, pegadas, conservação, concorrência,
trajetória varrida, fila simultânea, comandos obsoletos/duplicados e visibilidade.
Uma sequência seeded verifica conservação e resultado independente da ordem das
intenções. Comparação exaustiva em rede pequena verifica o índice de visão.
Translações de caixas orientadas também são comparadas com interseções diretas
em instantes amostrados, usando uma sequência reproduzível de geometrias.

Para continuar: [contratos da extensão](CIVIL_EXTENSION_CONTRACTS.md) e
[plano de integração](CIVIL_URBAN_SPACE_IMPLEMENTATION_PLAN.md). O núcleo pode ser
testado sem habilitar o modelo civil nem mudar o comportamento da mobilidade.
