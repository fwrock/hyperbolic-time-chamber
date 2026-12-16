# HAR: atores coletivos sob o TM — primeiro incremento de coordenação

`civil.actor.PoliceTeam` e `civil.actor.ArrestTeam` agora são atores HTC reais, com estado serializável, mensagens correlacionadas e ciclos agendados pelo Time Manager. PoliceTeam cria ArrestTeam dinamicamente pelo protocolo nativo `spawnDynamicActor`. As regras de coordenação ficam nos helpers civis; não foram acrescentadas decisões HAR ao engine, Link ou Node.

Este incremento implementa coordenação a partir de observações fornecidas, não a execução completa de HAR. A [percepção nativa](CIVIL_HAR_NATIVE_PERCEPTION.md) foi ligada posteriormente; o ciclo comportamental completo ainda está pendente. A [confirmação e remoção física](CIVIL_HAR_CAPTURE_CONFIRMATION.md) foi ligada posteriormente por opção explícita. As [ordens locais de formação/aproximação](CIVIL_HAR_POLICE_MOTION.md) foram ligadas posteriormente por opção explícita. Atingir resistência produz uma proposta de captura, sem registrar uma prisão concluída.

## Entidades, registro e alvo exclusivo

O cenário carrega PoliceTeam e declara `civil.actor.ArrestTeam` em `dynamicActorTypes`. A preparação rejeita uma equipe sem esse tipo dinâmico. Os contratos canônicos de entrada dos dois atores foram acrescentados em `htc-scenarios/schemas/actors` e ao gerador desses contratos.

PoliceTeam registra seus membros no CivilEnvironment. Cada membro é uma `CivilEntityRef` de um Police existente, com uma posição de formação; nenhum novo corpo físico é criado. O registro normaliza aliases de classe e impede que a mesma identidade policial pertença simultaneamente a duas equipes. O incremento mantém uma composição fixa de equipe por execução; troca de equipe e desmobilização do registro ainda não estão implementadas.

CivilEnvironment conserva o registro de equipes, reservas e recibos das operações. Ele não escolhe alvos nem comanda a formação. PoliceTeam escolhe entre alvos Violent observados o mais próximo do centro da equipe, e escolhe os membros livres mais próximos do alvo. `membersPerCapture` e `formationReserve` explicitam quantos policiais podem ser destacados; a interpretação de “membros suficientes” não fica escondida em uma constante.

A equipe solicita uma reserva contendo alvo, geração, membros e identidade do futuro ArrestTeam. O ambiente concede no máximo uma reserva por alvo e impede o uso simultâneo dos membros ou da identidade do ator de captura. Gerações e recibos impedem que uma mensagem antiga, repetida após o encerramento, recrie uma reserva. Uma negação repetida também conserva o resultado original.

Após a reserva aceita, PoliceTeam cria ArrestTeam e aguarda a confirmação nativa de inicialização antes de agendar o próximo ciclo. A faixa `captureActorIdBase + geração` deve ser exclusiva por equipe e não colidir com entidades do cenário. Há limite explícito `maxCaptureActors`; a reserva também detecta colisão de um worker já ativo.

## Observações e contribuições

`HarOfficerObservation` contém identidade do policial, posição, alvos detectados e intervalo inclusivo de validade. Publicações `HarOfficerObserved` só são aceitas quando o remetente corresponde ao membro, a observação não começa no futuro e não contradiz uma publicação já aceita para o mesmo instante. São conservados até dois quadros por membro.

Nos ciclos do TM, a equipe usa o instante anterior ao tick corrente. Quadros ausentes/vencidos produzem Unavailable, sem interpretar ausência de informação como desaparecimento do alvo. Observações conflitantes da mesma identidade também ficam indisponíveis. Quando há informação válida e nenhum membro detecta o alvo como Violent, a missão termina como TargetLost.

ArrestTeam solicita à equipe de origem uma fotografia dos seus membros e alvo. A resposta é imediata e tipada em todos os ramos, sem depender de outro round-trip. Só há contribuição de membros com observação válida, dentro de `captureRangeMeters` do alvo e dentro de `maxFormationDeviationMeters` da sua posição de formação. A distância é métrica e o limite de contato é inclusivo.

Cada ciclo confirmado soma no máximo uma contribuição por membro. Um membro que ultrapassa o limite da formação deixa de contribuir nessa missão, mesmo que sua posição volte depois. Neste primeiro incremento, a reserva dos membros retirados é conservada até encerrar a missão; ainda não há liberação física individual com confirmação de retorno à formação.

O limiar é estrito: a proposta surge quando a contribuição acumulada é maior que a resistência inicial. Os parâmetros de resistência e contribuição são explícitos; não há ajuste silencioso para obter um tempo de captura particular. `contributionPerCycle` usa o ciclo atual de um tick; a equivalência física deve ser mantida na futura ligação ao passo HAR de 1 s.

## Proposta não é remoção física

Ao superar a resistência, ArrestTeam entra em Ready e envia `HarCaptureReady`. PoliceTeam registra uma proposta em `har_capture_proposed`. O alvo e os membros continuam reservados. Não se chama a prisão de Epstein/Lemos, não se apaga a ocupação do alvo e não se emite um relatório de captura física concluída.

A confirmação do ator-alvo foi acrescentada como [protocolo opcional dessa fronteira](CIVIL_HAR_CAPTURE_CONFIRMATION.md). Hoje, a equipe de origem cancela as missões no fim da sua janela configurada; a missão libera a reserva, notifica o encerramento e termina seu ator. A janela é o período de atuação declarado no cenário, não um watchdog para recuperar mensagens perdidas. Ready não agenda contribuições novas enquanto aguarda essa fronteira.

Alvo perdido, cancelamento e retirada de todos os membros também encerram a missão. A liberação é autenticada por equipe/worker e geração. Repetir encerramento ou enviar uma liberação antiga não remove uma reserva mais recente.

## Configuração mínima

Datasource: `civil.actor.PoliceTeam`, dataType `model.civil.entity.state.PoliceTeamState`. Exemplo de conteúdo (ampliar o roster para o número desejado):

```json
{
  "startTick": 5,
  "endTick": 100,
  "registry": { "id": 900001 },
  "captureActorIdBase": 10000,
  "membersPerCapture": 1,
  "formationReserve": 0,
  "captureRangeMeters": 0.5,
  "maxFormationDeviationMeters": 10,
  "members": [{
    "officer": { "id": 201, "classType": "civil.actor.Police" },
    "formation": { "x": 1.125, "y": 0.875 }
  }]
}
```

Sem observações, a equipe registra seus membros e aguarda informação; não inventa detecções. `observations` pode fornecer quadros iniciais declarados pelo cenário. Um intervalo estendido só é válido quando a posição e os alvos observados forem garantidos constantes durante ele; o futuro produtor nativo precisará atualizar/inutilizar quadros quando o estado físico mudar.

O incremento inicial não modifica PoliceHandler nem injeta comandos nos policiais. A ligação opcional posterior está descrita em [ordens físicas nos policiais](CIVIL_HAR_POLICE_MOTION.md). Os ensaios usam policiais com a atuação legada desabilitada, mantendo seus corpos no domínio espacial. Integrar os dois controladores sem duplicar decisões é parte do próximo encaixe. Também não torna `HAR2024` um perfil selecionável de Civilian.

## Validação

```bash
sbt assembly
python3 scripts/validate-har-teams.py \
  --jar target/scala-3.3.5/hyperbolic-time-chamber-3.17.3.jar \
  --output-root /tmp/har-teams --base-port 30500
```

Os cenários reais carregam seis policiais e um civil físicos, dois PoliceTeam, CivilEnvironment e os ArrestTeam criados durante a execução. Os quadros de detecção são uma fixture declarada de posições estacionárias e modo Violent/Peaceful, não saída do núcleo comportamental HAR. O produtor nativo desse modo ainda está pendente. A validação verifica que as sete identidades físicas ocupam exatamente as posições declaradas e concluem seus planos normalmente, sem uma prisão/remoção fictícia.

São exercitados disputa por alvo, roster duplicado, validade expirada e alvo pacífico, nos dois namespaces. Os testes também cobrem mensagens repetidas, reservas antigas, restauração de estado, retirada por afastamento, contribuição fora do alcance e o limiar estrito de resistência.

Validação em 2026-12-15: 394 testes Scala em 47 suítes, 23 testes Python de contratos, assembly e oito execuções reais em single-node/discrete-event aprovados. As posições das sete pessoas físicas foram verificadas em cada execução. [Evidências](validation/civil-har-teams-20261215.json).
