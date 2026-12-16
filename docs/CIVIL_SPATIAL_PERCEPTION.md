# Percepção espacial compartilhada por Person, Civilian e Police

`Civilian` e `Police` herdam diretamente de `Person`, em cada namespace (`hybrid` e `mobility`). A consulta de posição, alcance e visibilidade foi implementada na base `Person`. As especializações usam seu resultado sem duplicar o cálculo geométrico: Civilian filtra a observação social; Police filtra os candidatos à captura.

## Habilitação

Configure `spatialVision` no `PersonState`, no mesmo nível de `originalPlan`, `civil` e `civilPolice`:

```json
{
  "spatialVision": {
    "topology": {
      "topologyId": "walkway",
      "topologySha256": "<hash semântico de SpatialTopologyResources>"
    },
    "rangeMeters": 7,
    "maxDomains": 64,
    "maxEntities": 10000,
    "maxCells": 100000
  }
}
```

A opção permanece ausente por padrão, preservando a observação legada por vizinhança de nós. Para perceber fisicamente, o observador precisa ter uma posição confirmada e mantida por um domínio (`spatialActivityHold`). Isso vale igualmente para uma pessoa comum, um civil ou um policial. Um WalkLeg físico com `holdAtDestination: true` pode estabelecer essa posição antes da atividade. Não se presume que toda pessoa no mesmo nó esteja no mesmo ponto métrico.

O primeiro incremento consulta durante os wakes existentes de uma atividade com ocupação mantida. Ele não cria um relógio de percepção independente e não consulta durante uma caminhada em curso ou enquanto a pessoa está embarcada. A cadência vem do plano e das regras existentes. Polícia patrulhando por caminhada legada não ganha automaticamente uma posição métrica; precisa de ocupação física para usar essa opção.

## Consulta e fotografia temporal

Ao acordar no tick `t`, Person consulta os domínios presentes nas células da caixa de alcance e solicita a fotografia de `t-1`. Todos os Node/Link consultados respondem explicitamente, inclusive quando não têm a extensão espacial habilitada. A pessoa valida remetente, domínio, ID de observação, tick e sequência da interação. A última resposta retoma o mesmo wake, antes das decisões sociais e de mobilidade; não avança a atividade por conta própria.

Node/Link continuam sendo as autoridades físicas. Antes de processar seu lote de caminhada/movimento local, conservam uma fotografia das posições anteriores e seu intervalo de validade. São retidos até dois intervalos históricos; períodos ociosos representam ocupação inalterada. A consulta anterior ao lote e a consulta posterior ao lote retornam a mesma fotografia de `t-1`. Estado, histórico, respostas recebidas e obrigações pendentes são serializados.

Só registros com posição autoritativa (`Started`, `AtBoundary`, `Holding`) fornecem pessoas observáveis. Reservas de entrada, a cópia de uma transferência em curso e projeções de veículos não são pessoas adicionais. Duplicação de identidade entre respostas torna o resultado inconsistente. A posição histórica do próprio observador deve coincidir com a origem informada; não se mistura uma origem mais recente com vizinhos anteriores.

Após reunir as respostas, a consulta exclui o observador, aplica distância métrica e testa se o segmento entre posições permanece dentro da união das superfícies da rede. Uma conexão no grafo não torna alguém visível depois de uma esquina. Não há oclusão entre pessoas, campo angular ou prédios externos à geometria preparada neste incremento.

O resultado é `Complete`, `Disabled`, `HistoryUnavailable`, `BudgetExceeded`, `InvalidObserver` ou `Inconsistent`. Um domínio ausente/desabilitado, história descartada, mistura de ticks ou orçamento excedido não se transforma em uma lista vazia bem-sucedida. A observação parcial não é usada para decisões. Os limites de células, domínios e entidades são explícitos; a acumulação na pessoa também respeita o orçamento total de entidades.

## Uso nas especializações

Civilian envia as identidades visíveis ao CivilEnvironment. O ambiente continua fornecendo estado social e legitimidade, usando a história de presenças anterior ao tick corrente, mas suas contagens locais ficam restritas a essas identidades. Uma pessoa visível em outro nó pode ser contada; outra no mesmo nó, porém fora do alcance ou atrás de uma esquina, não é. O observador continua excluído da contagem de *outros* ativos; a fórmula de Epstein mantém sua própria inclusão prospectiva.

Policiais agregados em `policeDeployments`, sem posição individual, não entram na observação física. Policiais individuais precisam publicar sua presença de serviço e possuir ocupação física visível. A legitimidade global e sua programação não são limitadas pela visão.

Police envia as identidades visíveis junto do pedido de captura. O coordenador mantém os filtros de estado ativo, presença estacionária, custódia e reservas, além de `requireSameNode`/`CoLocated` quando configurados. Visibilidade não concede captura à distância nem substitui a validação do alvo. Este incremento não implementa aproximação automática, captura cooperativa ou formação HAR.

Quando a visão está habilitada e indisponível, Civilian adia a avaliação; Police abandona aquela tentativa sem emitir uma captura. Ambos reportam a indisponibilidade, preservando o agendamento existente. Não usam silenciosamente as contagens legadas por nó. O comportamento sem `spatialVision` conserva as regras anteriores.

Relatórios: `person_spatial_observation` inclui tick, `as_of_tick`, estado e número de entidades visíveis; `civil_spatial_observation_unavailable` e `police_spatial_observation_unavailable` identificam decisões adiadas.

## Validação

Os testes cobrem alcance, exclusão do observador, esquinas, ordem de resposta, fotografia antes/depois do lote, períodos ociosos, história indisponível, limites, duplicação, respostas forjadas/repetidas e restauração de consultas pendentes em Civilian e Police dos dois namespaces. Outros casos verificam os filtros de contagem civil e seleção policial, incluindo pessoas em nós distintos.

```bash
sbt assembly
python3 scripts/validate-civil-spatial-participation.py \
  --jar target/scala-3.3.5/hyperbolic-time-chamber-3.17.3.jar \
  --output-root /tmp/civil-spatial-vision --spatial-vision --base-port 28500
```

A fixture adiciona dois policiais com posições distintas no mesmo Node. Somente um fica ao alcance do manifestante. Tanto o civil quanto os policiais usam a consulta herdada de Person. A polícia usa probabilidade de prisão zero nessa execução para isolar a percepção; a restrição de candidatos de captura é exercitada nos testes do coordenador.

Validação em 2026-12-15: 344 testes em 43 suítes, assembly e oito execuções reais aprovados (quatro com visão espacial e quatro controles sem a opção). Nos quatro casos espaciais, o civil contou exatamente um dos dois policiais no local; ambos os policiais também produziram observações completas. A rotina foi concluída no tick 110 em todos os cenários. [Evidências](validation/civil-spatial-perception-20261215.json).

Lemos, HAR e HARLemos continuam como políticas sociais posteriores. Esta camada fornece posições observadas e filtra as decisões atuais; não altera suas equações nem implementa emoções, confronto ou legitimidade endógena.
