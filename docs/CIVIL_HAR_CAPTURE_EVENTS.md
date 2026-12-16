# HAR: percepção de equipes de captura

`harRuntime.captureTeamPerception=true` liga FeelingArrested e BeingArrested ao ciclo do Civilian. O civil consulta somente policiais fisicamente visíveis, no mesmo tick de referência da ocupação e dos demais sinais. Os policiais respondem com o histórico da atribuição recebida de PoliceTeam, sem perguntar à equipe para responder.

Uma reserva no CivilEnvironment, sozinha, não gera esses eventos. Depois da criação do ArrestTeam, a equipe inclui sua identidade, geração e alvo nas ordens dos membros. O policial aceita a atribuição apenas do seu PoliceTeam configurado. A atribuição é um vínculo lógico com o corpo existente do policial; não cria um segundo corpo para a equipe.

## Eventos e evidência temporal

BeingArrested ocorre quando há ao menos um membro visível atribuído a uma equipe cujo alvo é o próprio civil. FeelingArrested ocorre quando um membro visível de uma equipe destinada a outro alvo se aproxima fisicamente do observador: sua distância ao observador diminuiu entre dois estados físicos confirmados. Uma ordem de movimento bloqueada não serve como evidência de aproximação.

Se a equipe tem o próprio civil como alvo, BeingArrested tem precedência sobre FeelingArrested para essa equipe. Há no máximo um evento por equipe/geração, mesmo que três membros estejam visíveis. São sinais coletivos, sem atribuir automaticamente hostilidade individual a cada membro; os contatos e as incursões individuais continuam usando a identidade de cada policial.

O histórico conserva duas versões da atribuição e três posições físicas recentes por policial. A terceira posição permite calcular o deslocamento do tick anterior mesmo depois de chegar a resposta do movimento do tick corrente. A leitura não depende da ordem de execução dos atores dentro do tick.

Informação ausente ou histórica descartada produz Unavailable, não a ausência fictícia de uma equipe. Para um observador que não é o alvo, uma atribuição ativa sem posição anterior suficiente também fica indisponível. O próprio alvo pode reconhecer BeingArrested pela atribuição, sem deduzir movimento.

Policiais não afiliados a uma equipe HAR respondem com atribuição vazia. Fonte inválida e tick inadequado recebem resposta tipada. Não há espera bloqueante nem consulta circular à equipe/civil para produzir a resposta.

## Fim da missão e saída de membros

ArrestTeam comunica o fim a PoliceTeam, que limpa a atribuição exata nos membros. Limpezas repetidas ou antigas não removem uma atribuição posterior. Ordens posteriores para formação também conservam atribuição vazia.

Quando um membro deixa de contribuir por afastamento da formação, o worker informa o conjunto restante. PoliceTeam aceita apenas reduções autenticadas da composição, limpa o vínculo dos retirados e passa a enviar-lhes ordens de formação. A fotografia da captura deixa de exigir observações desses membros retirados. A reserva global original continua conservada até o encerramento da missão, sem liberar/reutilizar parcialmente a reserva durante esse retorno.

Policiais HAR também conservam um respondedor passivo ao terminar o plano, liberando a ocupação e limpando a missão. Consultas baseadas na fotografia anterior ainda podem ser respondidas, sem manter o corpo no domínio ou agendar novos wakes.

## Acompanhamento após mudança de modo

A seleção de novos alvos continua restrita a Violent. O novo evento direto pode fazer um alvo já selecionado passar de Violent para Retreat; a perseguição não deve terminar apenas por essa reação.

`PoliceTeamState.trackModeChanges=true` mantém o acompanhamento da identidade reservada, enquanto ela continuar observada como participante HAR, inclusive se seu modo mudar. ArrestTeam e o comando de confirmação recebem essa política. O alvo exige também `civil.config.harCapture.trackModeChanges=true` para aceitar a remoção nessa situação. A autorização da reserva e a liberação física permanecem obrigatórias.

Essa é uma política explícita para continuar uma missão iniciada contra um alvo Violent, baseada na descrição de acompanhamento da seção 3.3 do [HAR](https://doi.org/10.1007/978-3-031-84595-6_3). O texto não detalha todos os casos de mudança posterior de modo; a opção torna a interpretação inspecionável. Não é uma autorização para selecionar um civil inicialmente Peaceful/Retreat como novo alvo. Sem a opção, permanece a regra anterior de encerrar ao perder o modo Violent.

Ativar percepção de equipes em um civil configurado para remoção exige habilitar também a política de acompanhamento na sua configuração de captura. A equipe correspondente deve usar a mesma política; isso evita uma missão que desaparece só porque o alvo percebeu o próprio capturador e passou a Retreat.

## Configuração

```json
{
  "civil": {
    "config": {
      "harRuntime": {
        "arrestScale": 2.3,
        "riskFormula": "Continuous",
        "captureTeamPerception": true,
        "maxObservedPolice": 256
      },
      "harCapture": {
        "registry": { "id": 900001 },
        "trackModeChanges": true
      }
    }
  }
}
```

Na PoliceTeam, habilitar `nativePerception`, `physicalOrders`, `confirmCaptures` e `trackModeChanges`. As demais entradas de geometria, visão, resistência e período do ciclo continuam como descritas no [runtime HAR](CIVIL_HAR_RUNTIME.md).

ArrestOtherAround pode ser produzido pela [percepção de outra apreensão visível](CIVIL_HAR_OTHER_ARREST.md). Surrounded pode ser produzido pela [percepção física de cerco](CIVIL_HAR_SURROUND.md). A [fuga física local opcional](CIVIL_HAR_RETREAT.md) pode deslocar o corpo e consumir energia após o aceite do domínio. Boids e contágio emocional estão em [CIVIL_HAR_SOCIAL](CIVIL_HAR_SOCIAL.md); ataques físicos e objeto danificável em [CIVIL_HAR_ATTACK](CIVIL_HAR_ATTACK.md).

## Validação

Os testes cobrem histórico/restauração, fonte e correlação, aproximação confirmada, ausência de movimento, deduplicação por grupo, medo direto/indireto, acompanhamento de um alvo em Retreat, permissão nos dois extremos, cancelamento e retirada de membros.

Os ensaios reais usam alvo direto, observador de outra captura, cancelamento durante o ciclo e equipe atribuída sem deslocamento. Cada evento é conferido contra o histórico real de atribuições e posições. Os controles anteriores mantêm as opções novas desabilitadas.

```bash
sbt assembly
python3 scripts/validate-har-teams.py \
  --jar target/scala-3.3.5/hyperbolic-time-chamber-3.17.3.jar \
  --output-root /tmp/har-capture-events --base-port 20500 \
  --modes mission-target mission-bystander mission-cancel mission-stationary \
          runtime-activate native-capture
```

Validação em 2026-12-15: 407 testes Scala em 64 suítes, 23 testes Python de contratos, assembly e 12 execuções reais aprovados com o mesmo JAR. Oito execuções cobrem os novos eventos nos dois namespaces e quatro preservam os controles anteriores. Houve reação direta Violent → Retreat com acompanhamento até a remoção, reação de observador à aproximação, limpeza após cancelamento e ausência de medo de aproximação com equipe estacionária. Todos os eventos foram conferidos contra atribuições e deslocamentos registrados. A validação cobre single-node/discrete-event e restauração local; não comprova reprodução quantitativa do HAR completo nem migração distribuída. [Evidências e hashes](validation/civil-har-capture-events-20261215.json).
