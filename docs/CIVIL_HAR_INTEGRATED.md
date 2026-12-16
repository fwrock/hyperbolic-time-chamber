# HAR: validação integrada de participação, ações e captura

`scripts/validate-har-integrated.py` monta um único cenário com viagem urbana, decisões HAR, boids, contágio emocional, fuga, ataques, objetos danificáveis, atuação policial e retorno à rotina. O cenário executa os atores reais sob o TM em `hybrid` e `mobility`, em modo single-node/discrete-event, com ticks de um segundo e horizonte de 160 ticks.

## Cenário

A topologia métrica tem malha de 0,25 m, um Node de origem, um Link de acesso e um Node para a manifestação. O Link de volta do grafo é associado ao mesmo domínio físico do corredor. A caminhada de ida/retorno usa cálculo de rota, admissão e transferências nativas; cada corpo permanece inteiro em um domínio.

| Papel | Condição e comportamento verificado |
|---|---|
| Civil que retorna à rotina | Parte da atividade de casa no tick 4, caminha até a manifestação, interage por boids/contágio/fuga, permanece 36 ticks e retorna ao plano salvo. A atividade final conserva o prazo original de 140 ticks. |
| Manifestante que é capturado | Parte de casa no tick 6. Começa Peaceful, passa a Violent por avaliação HAR após chegar, ataca dois objetos e esgota sua energia. Depois é capturado e deixa de executar ações ou retomar o plano. |
| Participante já no local | Usa o mesmo corpo físico de Civilian/Person e participa de boids, contágio e fuga. Mantém o plano até o tick 100. |
| Três policiais e uma PoliceTeam | Detectam o alvo por percepção nativa, despacham uma ArrestTeam dinâmica, aproximam-se, contribuem para a captura e retornam à formação. |
| Dois DamageableItem | Ocupam células fora do acesso de chegada, recebem golpes, são removidos por resistência negativa e reaparecem após o prazo configurado. |
| Pessoa comum de verificação | Começa posteriormente na célula do capturado. Sua admissão física comprova que a ocupação foi liberada. |

A adesão usa o controlador Scheduled para tornar reproduzíveis os horários e exercitar o acoplamento urbano: um civil tem `plannedParticipation=false`, o outro `true`. Isso não é uma calibração de adesão espontânea por emoções nem uma composição HAR+Lemos. Ambos iniciam em Peaceful. A ativação violenta do segundo vem de seus traços HAR explícitos, com grievance=1, riskAversion=0 e violenceThreshold=0,2, no primeiro ciclo elegível após chegar. Nenhum frame, percepção policial ou ordem de captura é pré-carregado.

O runtime inclui `flocking`, `contagion`, `retreat`, percepção de equipes e de outra captura. O civil com traços de ativação também tem `attack`. A equipe inicia seu turno no tick 30, após a chegada dos dois viajantes, e acompanha mudanças de modo do alvo. A captura durante deslocamento de viagem não é validada por este cenário.

## Verificações

O validador exige na mesma execução:

- Conclusão pelo engine, sem falha de runtime, viagem abortada, suspensão HAR, rota indisponível ou captura rejeitada.
- Fases Outbound → Present → Returning → Completed para quem retorna; Outbound → Present e captura para o outro. HAR só avalia os viajantes após a chegada, em ciclos consecutivos com `as_of_tick = tick - 1`.
- Movimento de boids aceito, contágio e uma transição Peaceful → Retreat com FearConfirmed sem evento direto BeingArrested/FeelingArrested naquele frame, além de fuga com deslocamento confirmado.
- Dois golpes confirmados, dois impactos e energia debitada exatamente uma vez por golpe. Golpes rejeitados não debitam energia; boids e aproximação não debitam; fuga debita apenas o intervalo confirmado. Cada frame é confrontado com os recibos.
- Remoção e readmissão dos dois objetos, com nova geração e respeito ao prazo de reaparecimento.
- Um alvo e um worker de captura, três membros distintos, progresso monotônico e contribuição compatível com as posições físicas anteriores, o alcance e a formação. No limite exato do alcance, a checagem admite a diferença de arredondamento entre Python e Scala.
- Retirada do corpo capturado, ausência de ações posteriores, admissão da pessoa comum na célula liberada e retorno dos três policiais à formação por posições confirmadas.
- Pareamento das seis transferências de domínio (quatro do civil que volta e duas do capturado), conclusão dos seis planos restantes e distância final igual à soma das caminhadas e movimentos confirmados.
- Ausência de células compartilhadas nos retratos completos de fim de tick dos corpos mantidos no local, entre a chegada dos dois viajantes e o início do retorno. Essa checagem por relatórios não é uma reconstrução de toda a ocupação durante transferências.

O teste falha se algum componente não produzir o efeito esperado. Não basta o engine terminar sem erros.

## Reprodução

Usar o JAR indicado no registro de evidências, cujo hash é conferido na validação:

```bash
python3 scripts/validate-har-integrated.py \
  --jar target/scala-3.3.5/hyperbolic-time-chamber-3.17.3.jar \
  --output-root /tmp/har-integrated \
  --base-port 25700
```

A geração usa os contratos exportados pelo próprio JAR e grava os cenários, a topologia com hash fixado, os parâmetros em `expectations.json`, os relatórios do engine e `outcomes.json`. `--namespaces hybrid` permite uma execução isolada para diagnóstico; a validação de paridade usa os dois namespaces.

## Resultado em 2026-12-16

As duas execuções passaram, com resultados funcionais iguais e o mesmo JAR de SHA-256 `540cc97a76890cd07f6334eb988dfeeb792584727d62d1a71856ca27a4df5878`.

| Marco | Tick/resultado em cada namespace |
|---|---|
| Chegada do civil que retorna | 17 |
| Chegada do futuro capturado | 20 |
| Ativação Peaceful → Violent por decisão HAR | 21 |
| Ataques e objetos | 2 golpes confirmados, 2 impactos, 2 reaparecimentos |
| Captura física | 36; alvo deixa de agir e libera sua célula |
| Retorno dos policiais | 3 retornos confirmados à formação após a captura |
| Início do retorno civil / chegada à origem | 53 / 73 |
| Conclusão da rotina | 140, conservando o prazo original |
| Movimento e emoções | 30 recibos de boids, 18 de fuga e 80 ciclos com contágio |
| Consistência | 111 ciclos HAR, 6 transferências pareadas, 32 retratos de ocupação sem sobreposição |
| Planos restantes | 6 conclusões; o capturado não retoma o plano |

Os contadores de movimento incluem recibos sem deslocamento quando o domínio rejeita ou mantém a posição; os critérios também exigem movimentos efetivamente aceitos. A checagem de energia usa os recibos confirmados e os frames, sem custo por intenção não confirmada e sem recarga após energia negativa.

O script foi compilado pelo Python e o validador completo foi reaplicado aos relatórios das duas execuções. Não houve alteração de código Scala neste incremento. [Evidências, parâmetros e hashes](validation/civil-har-integrated-20261216.json).

## Alcance

Boids, aproximação de ataque e fuga continuam locais ao domínio atual. A ida e a volta atravessam domínios pela mobilidade existente. O cenário é pequeno, determinístico e testa a composição funcional; não comprova escala, migração distribuída, equivalência da ordem de ativação ao artigo ou reprodução quantitativa do HAR. O contágio é por presença de emoções com parâmetros explícitos; não representa BEN completo.


## Efeitos urbanos após captura

A [extensão de impacto urbano](CIVIL_HAR_URBAN_IMPACT.md) acrescenta carro, política viária, operadora, estação e Kafka ao cenário. Em 2026-12-16, oito execuções compararam controle/acoplado, MESO/MICRO e os dois namespaces. A extensão corrige a retirada da presença após captura; o relato acima preserva o escopo do incremento integrado original.
