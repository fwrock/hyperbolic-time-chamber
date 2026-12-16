# HAR: confirmação e remoção física do civil

A confirmação é opcional: `PoliceTeamState.confirmCaptures=true` exige `physicalOrders=true`. O ArrestTeam continua acumulando contribuições de posições físicas confirmadas. Ao superar estritamente a resistência, envia a proposta à equipe e uma solicitação correlacionada ao Civilian. Sem essa opção, permanece o fluxo anterior de proposta, sem remoção.

O Civilian precisa de `civil.config.harCapture.registry` e de um `civil.harState` em modo Violent. O estado HAR usa o mesmo `HarState` do núcleo puro. Neste incremento, ele é fornecido explicitamente no cenário; a [percepção policial nativa](CIVIL_HAR_NATIVE_PERCEPTION.md) foi ligada posteriormente, e o [ciclo periódico opcional](CIVIL_HAR_RUNTIME.md) também está disponível. O comportamento civil legado deve estar desabilitado. Ausência desse estado, modo Peaceful/Retreat, deslocamento em curso, outra operação pendente, quadro antigo ou posição diferente da observada impedem a remoção.

## Protocolo

1. O Civilian confere a identidade do ArrestTeam, o alvo, o tick e sua posição física atual. Solicita ao CivilEnvironment autorização para a reserva exata de equipe, worker, geração, alvo e membros.
2. O ambiente autentica o próprio alvo e fixa a reserva. Enquanto a autorização está ativa, nem equipe nem worker podem liberar a reserva antecipadamente.
3. O Civilian solicita `CancelSpatialWalk` ao Link/Node que mantém sua ocupação. Conserva a cópia da posição até a resposta correlacionada Cancelled. O domínio remove a ocupação pelo protocolo espacial existente; a eventual posição histórica no recibo não representa ocupação ativa.
4. Após o aceite do domínio, o Civilian limpa sua cópia da ocupação e solicita o registro final ao ambiente. Só depois desse aceite responde Captured ao ArrestTeam e emite `har_civil_captured`.
5. O ArrestTeam emite `har_capture_confirmed`, libera a reserva, notifica a equipe e encerra. A equipe pode voltar a comandar os membros livres para a formação. O registro de alvo removido impede nova reserva mesmo com observações antigas.

Se o domínio recusar a liberação, a origem é conservada e o Civilian desfaz primeiro a autorização no ambiente. Só após essa confirmação devolve a rejeição ao worker, que então pode liberar a reserva. As fases são explícitas e não há watchdog, relógio de parede ou espera bloqueante.

O encerramento da janela da equipe não abandona uma confirmação em andamento. O ArrestTeam conserva sua obrigação de resposta e reserva até receber o resultado do alvo. Cancelamentos durante essa etapa são registrados, sem soltar os membros/alvo prematuramente.

Todas as fases, rotas de resposta e recibos ficam em estado serializável. Repetir uma solicitação aceita devolve o recibo sem remover novamente a ocupação. Há até oito rotas simultâneas para a mesma solicitação pendente; pedidos concorrentes diferentes recebem Busy. Recibos de operações autorizadas são conservados por equipe e geração. A restauração testada é de estado e obrigações locais; não afirma validação de migração distribuída em produção.

## Semântica da remoção

O Civilian capturado deixa de executar seu plano e fica logicamente removido, conservando a identidade para responder a repetições. Não é destruído fisicamente como ator Pekko e não emite conclusão normal do plano. Também não é uma prisão Epstein/Lemos: não há duração de cela, soltura, retorno à rotina ou rótulo `civil_detained` nesse fluxo. Não se altera o modo HAR para representar captura; a remoção tem seu próprio estado.

O agente ocupa um único domínio até o aceite da liberação, e nenhum domínio depois dele. Não há cauda nem ocupação compartilhada entre Link e Node.

## Configuração da fronteira

```json
{
  "civil": {
    "config": {
      "enabled": false,
      "harCapture": { "registry": { "id": 900001 } }
    },
    "harState": {
      "config": {},
      "traits": { "grievance": 0.5, "riskAversion": 0.5, "neuroticism": 0.5 },
      "mode": "Violent",
      "energy": 300
    }
  }
}
```

Esse exemplo declara um estado para exercitar a fronteira de captura. Não torna HAR um perfil comportamental executável completo. A resistência da missão continua sendo a observada/registrada no protocolo da equipe; este incremento não define uma nova fórmula de resistência nem a iguala silenciosamente à energia.

## Validação

Os testes cobrem autorização/commit autenticados, reserva fixada, abort, estado pacífico, posição divergente, restauração em cada fase, correlação das respostas, duplicação e cancelamento durante a confirmação, nos dois namespaces.

O validador real `scripts/validate-har-teams.py` acrescenta quatro modos: `capture-confirmed`, `capture-window` (fim da janela durante a liberação), `capture-peaceful` e `capture-moved`. Nos casos aceitos, um segundo pedestre inicia depois da captura e precisa ocupar a mesma célula antes do fim da atividade original. Nos rejeitados, o alvo deve concluir seu plano normalmente. Os modos `physical-approach` e `physical-blocked` continuam exercitando o fluxo anterior sem confirmação.

Nos quatro modos de confirmação, somente a primeira equipe recebe detecção do alvo. Isso isola o instante da proposta e permite exigir que `capture-window` termine exatamente no tick 11, junto com o fim da janela. A exclusividade entre equipes concorrentes continua coberta pelos testes do registro e pelo modo independente `competing`; estes ensaios não demonstram uma política de desempate determinística do runtime.

```bash
sbt assembly
python3 scripts/validate-har-teams.py \
  --jar target/scala-3.3.5/hyperbolic-time-chamber-3.17.3.jar \
  --output-root /tmp/har-confirmation --base-port 24500 \
  --modes capture-confirmed capture-window capture-peaceful capture-moved \
          physical-approach physical-blocked
```

Validação em 2026-12-15: 371 testes Scala em 57 suítes, 23 testes Python de contratos, assembly e 12 execuções reais aprovados com o mesmo JAR. Quatro remoções confirmadas liberaram células reocupadas por novos pedestres antes do prazo original; quatro propostas foram rejeitadas preservando o plano do alvo; quatro controles mantiveram o fluxo anterior sem remoção. Os dois casos de fim de janela confirmaram no tick 11. [Evidências e hashes](validation/civil-har-capture-confirmation-20261215.json).

A [percepção de equipes de captura](CIVIL_HAR_CAPTURE_EVENTS.md) acrescenta `trackModeChanges` nos dois extremos: uma missão selecionada contra Violent pode continuar após uma reação para Retreat, conservando a autorização da reserva e a confirmação física. A opção padrão continua desabilitada.


## Efeitos urbanos após captura

Após o commit da captura, o civil também retira sua presença do ambiente da participação por `CivilPresenceChanged(stationary=false)`, uma única vez. Isso exclui o capturado das contagens viárias e ferroviárias a partir do próximo tick, inclusive com registro de captura e ambiente de participação distintos. A [validação dos efeitos urbanos](CIVIL_HAR_URBAN_IMPACT.md) confirma a queda da população, a liberação viária e a reabertura da estação.
