# HAR: percepção nativa de policiais e equipes

`PoliceTeamState.nativePerception=true`, junto de `physicalOrders=true`, substitui os quadros declarados por consultas aos atores reais. Cada policial precisa de `civilPolice.config.har.nativePerception=true`, da identidade da equipe e de `spatialVision`. O Civilian observado declara `civil.config.harPerception.resistance` e seu estado inicial `civil.harState`.

Este incremento implementa a produção nativa de observações, não a evolução comportamental completa do HAR. O modo pode ser fornecido como estado inicial, ou evoluir pelo [ciclo nativo opcional do Civilian](CIVIL_HAR_RUNTIME.md). Resistência é um parâmetro explícito separado da energia; não se presume uma fórmula nova. As equipes podem agora detectar, selecionar, aproximar-se, contribuir e confirmar a captura sem `PoliceTeamState.observations` pré-carregadas.

## Rodada temporal

No ciclo do TM, PoliceTeam pede uma observação do tick anterior a cada membro. Police usa `SpatialPerception` para consultar posições de Link/Node, aplicar alcance e visibilidade pela geometria e verificar a posição do próprio observador. Só consulta o estado dos Civilian fisicamente visíveis. A posição do alvo vem do domínio; modo e resistência vêm do próprio Civilian, no mesmo instante.

As posições recentes confirmadas do policial ajudam a consultar o recorte anterior mesmo quando chega a resposta de um movimento do tick corrente. Quando não há posição histórica local, a posição mantida é apenas uma candidata: o domínio ainda precisa comprovar que o observador estava ali no tick solicitado. Um observador inconsistente torna a rodada indisponível.

Civilian mantém até duas versões de seus sinais HAR, com início de validade. Mudanças são registradas ao terminar seus eventos. Consultas no mesmo tick de uma mudança leem a versão anterior; mudanças múltiplas no mesmo tick conservam a versão anterior ao tick. A remoção por captura também entra nesse histórico. Depois de descartar uma versão antiga, uma consulta que precise dela retorna Unavailable.

Ausência de configuração HAR em um civil produz NotHar, que não é alvo desse modelo. Configuração presente sem estado HAR, histórico perdido, inconsistência espacial ou orçamento excedido produzem Unavailable. Um quadro indisponível não vira detecção vazia nem TargetLost. Peaceful e Retreat são observados como tais e não entram na seleção de alvos Violent.

## Coordenação e sincronização

A equipe decide somente depois de receber todas as respostas da rodada, inclusive respostas indisponíveis. O conjunto de observações é renovado a cada rodada; publicações legadas `HarOfficerObserved` não alimentam uma equipe em modo nativo. As posições comprovadas pelo domínio também alimentam a verificação física das contribuições.

Se ArrestTeam pedir uma fotografia antes de terminar a rodada daquele tick, PoliceTeam conserva a rota de resposta e responde após a conclusão. A rodada também pode começar por esse pedido, antes do wake da equipe. A decisão é limitada a uma por tick para impedir ordens e despachos duplicados. O encerramento da janela continua tendo precedência e não inicia rodadas novas.

As dependências são acíclicas: equipe → policial → domínio/civil. Nem o domínio nem o civil precisam perguntar à equipe para responder. Todas as consultas críticas têm resposta tipada inclusive em recusas. As fases, respostas recebidas, posições recentes e obrigações de resposta ficam em estado serializável. Não há temporizador externo, watchdog ou espera bloqueante.

Orçamentos vêm de `spatialVision`, `maxObservedCivilians` (até 256 por policial), roster e limite de rotas pendentes por missão. Exceder o orçamento torna a observação indisponível; não trunca silenciosamente o conjunto de alvos.

## Configuração mínima

Na equipe: `nativePerception: true`, `physicalOrders: true`; `confirmCaptures: true` liga também a confirmação/remoção. `observations` pode ser omitido. Os quadros antigos são eliminados na rodada nativa e não alimentam a decisão.

No policial:

```json
{
  "civilPolice": {
    "config": {
      "har": {
        "team": { "id": 1000, "classType": "civil.actor.PoliceTeam" },
        "nativePerception": true,
        "maxObservedCivilians": 256,
        "speedMetersPerSecond": 1
      }
    }
  },
  "spatialVision": {
    "topology": { "topologyId": "har-site", "topologySha256": "<sha256-do-recurso>" },
    "rangeMeters": 7
  }
}
```

No civil, acrescentar `harPerception: {"resistance": 2}` à configuração da [fronteira de captura](CIVIL_HAR_CAPTURE_CONFIRMATION.md). Os corpos físicos e as atividades mantidas continuam sendo necessários. A percepção nativa usa a mesma infraestrutura neutra de Person, com suas consultas iniciadas pela equipe; o policial não inicia uma segunda consulta automática de Person para a mesma decisão.

## Validação

Os testes cobrem histórico temporal, fonte autenticada, restauração entre consultas de domínio e civil, mensagens repetidas, limites, falta de informação e pedidos de captura anteriores ao wake da equipe. Os ensaios reais usam as mesmas identidades físicas nos dois namespaces e não carregam quadros de detecção em PoliceTeam.

```bash
sbt assembly
python3 scripts/validate-har-teams.py \
  --jar target/scala-3.3.5/hyperbolic-time-chamber-3.17.3.jar \
  --output-root /tmp/har-native --base-port 26500 \
  --modes native-capture native-peaceful native-hidden native-unavailable \
          capture-confirmed physical-blocked
```

`native-hidden` coloca o civil e os policiais no mesmo Node, separados por uma faixa não transitável que interrompe a linha de visão. `native-unavailable` declara resistência, mas omite o estado HAR. Esses dois casos distinguem não enxergar um alvo de enxergá-lo sem conseguir ler seu estado. `native-capture` exige que um novo pedestre ocupe a célula liberada após a confirmação. Os controles anteriores mantêm sua configuração sem percepção nativa.

Validação em 2026-12-15: 381 testes Scala em 60 suítes, 23 testes Python de contratos, assembly e 12 execuções reais aprovados com o mesmo JAR. Oito execuções usaram percepção nativa sem quadros de detecção iniciais, e quatro preservaram os controles anteriores. Houve captura e reocupação da célula liberada nos dois namespaces; civis pacíficos, alvos ocultos e estado HAR ausente não geraram equipes de captura. [Evidências e hashes](validation/civil-har-native-perception-20261215.json).

As [atribuições de captura percebidas pelo Civilian](CIVIL_HAR_CAPTURE_EVENTS.md) agora usam consultas próprias aos membros visíveis, preservando o mesmo recorte temporal. A missão pode acompanhar mudanças posteriores de modo quando a política explícita está habilitada.
