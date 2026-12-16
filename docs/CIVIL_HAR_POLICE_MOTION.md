# HAR: ordens físicas nos policiais

`PoliceTeamState.physicalOrders=true` liga a coordenação ao corpo dos policiais nos dois namespaces. Cada Police recebe `civilPolice.config.har.team` (identidade da PoliceTeam) e `speedMetersPerSecond`. A atuação autônoma legada deve estar desabilitada: os dois controladores não podem comandar o mesmo policial.

A equipe envia uma ordem por ciclo de um segundo. Membros em missão aproximam-se da última posição observada do alvo, até o alcance de captura. Os demais recebem sua posição de formação como destino. A aproximação fica limitada pelo afastamento máximo da formação. Sem informação válida do alvo, o destino é a formação.

Police autentica o remetente, exige uma ordem do tick corrente e descarta ordens repetidas/antigas. Uma ordem recebida durante um movimento pendente fica em estado serializável; somente a mais recente é conservada. O policial envia `MoveSpatialHold` ao domínio que já ocupa. Link/Node confirma a posição usando o mesmo resolvedor de ocupação dos demais pedestres. Bloqueio mantém a origem, sem contribuição fictícia de distância. Respostas repetidas, de outro domínio ou com correlação incorreta não reaplicam movimento.

As ordens são locais ao domínio ocupado e não substituem o plano nativo. Não calculam rotas entre domínios. Um policial em deslocamento nativo, sem ocupação mantida em atividade, ou em outra operação incompatível não executa a ordem. O domínio também rejeita destinos em outro link/node. O agente permanece inteiro em um único domínio.

Cada resposta publica a posição física confirmada com o tick da integração. PoliceTeam conserva dois quadros por membro e, no modo físico, só seleciona/contribui com amostras do tick anterior exato. As posições declaradas em `HarOfficerObservation` deixam de ser usadas como posição dos policiais. Se falta confirmação, o resultado é Unavailable, não captura nem desaparecimento do alvo. Os quadros físicos e as obrigações pendentes sobrevivem à serialização/restauração de estado; isso não afirma validação de migração distribuída em produção.

Configuração do policial (o `classType` da equipe aceita a forma curta):

```json
{
  "civilPolice": {
    "config": {
      "enabled": false,
      "har": {
        "team": { "id": 1000, "classType": "civil.actor.PoliceTeam" },
        "speedMetersPerSecond": 1
      }
    }
  }
}
```

A PoliceTeam correspondente declara `physicalOrders: true`. O policial precisa já ocupar uma atividade física mantida (`holdAtDestination: true` na rota que a iniciou). A velocidade da ordem deve respeitar a velocidade dessa rota, caso contrário o domínio rejeita o comando. Uma ausência de ocupação válida não inicia uma rota implicitamente.

## Limites

O modo e a resistência do alvo continuam vindo de `HarOfficerObservation`. A [percepção nativa do estado HAR do civil](CIVIL_HAR_NATIVE_PERCEPTION.md) foi ligada posteriormente por opção explícita; o ciclo comportamental completo ainda está pendente. A [confirmação e remoção física](CIVIL_HAR_CAPTURE_CONFIRMATION.md) foi ligada posteriormente por opção explícita. Não se infere Violent de CivilStatus.Active. Sem a opção posterior de confirmação, atingir resistência continua produzindo apenas `har_capture_proposed`.

Este incremento não libera individualmente membros que saíram da formação nem substitui o protocolo de reserva global. Ao fim da janela da equipe, cessam ordens novas e as missões são canceladas. O plano nativo dos policiais continua responsável pelo fim da atividade e pela liberação da ocupação.

## Validação

Os testes de ator cobrem os dois namespaces: autenticação da equipe/domínio, limitação pela formação, repetição, correlação, restauração de movimento pendente, fila de ordens e preservação de posição bloqueada. Os testes da equipe verificam amostras físicas exatas, orçamento do histórico e fim da janela.

`scripts/validate-har-teams.py` inclui `physical-approach` e `physical-blocked`, além dos quatro controles anteriores. Os cenários têm seis Police, um Civilian, duas PoliceTeam e ArrestTeam criado dinamicamente pelo TM. Os estados dos alvos são fixtures estacionárias declaradas. O caso de aproximação exige distância física positiva antes da proposta; o bloqueado exige respostas Occupied, nenhuma distância e nenhuma contribuição/captura. Ambos verificam a conclusão dos sete planos originais.

Validação em 2026-12-15: 361 testes Scala em 54 suítes, 23 testes Python de contratos, assembly e 12 execuções reais aprovados com o mesmo JAR. Os quatro ensaios físicos somam 360 resultados de movimento. Nos dois namespaces, a aproximação produz progresso 0, 0 e 3 antes da proposta; o bloqueio mantém progresso zero em 12 ciclos. [Evidências e hashes](validation/civil-har-police-motion-20261215.json).
