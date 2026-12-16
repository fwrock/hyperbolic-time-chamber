# HAR: ciclo comportamental nativo do Civilian

`civil.config.harRuntime` liga `HarCore.step` ao ciclo do Civilian nos dois namespaces. O núcleo inicializa os traços uma vez, lê percepções físicas do tick anterior e atualiza modo, emoções, crenças suportadas, atitude por policial e intenção. O TM agenda os wakes; não há relógio ou loop externo.

Este é um ciclo comportamental parcial executável, não a implementação completa do HAR 2024. Flock executa [boids](CIVIL_HAR_SOCIAL.md), Attack executa [ataques físicos](CIVIL_HAR_ATTACK.md) e o [contágio emocional](CIVIL_HAR_SOCIAL.md) alimenta o ciclo. Retreat pode executar a [fuga física local opcional](CIVIL_HAR_RETREAT.md). No runtime, `completedAction` permanece None: custos de fuga e ataque são contabilizados nos recibos físicos confirmados, sem segundo débito no HarFrame. Sem ação confirmada não há débito; boids e aproximação de ataque não consomem energia nessa implementação. A caminhada de ida/retorno continua no fluxo de mobilidade existente.

## Entradas produzidas

Person consulta Link/Node pela mesma percepção espacial usada pelos demais pedestres. Civilian lê os sinais dos outros civis visíveis no mesmo tick de referência. Os respondedores servem o histórico anterior imediatamente, mesmo enquanto calculam seu próprio ciclo; dois civis podem consultar-se sem depender da decisão corrente um do outro.

A probabilidade estimada usa `P = 1 - exp(-k * C/A)`, com C igual aos policiais fisicamente visíveis e A igual a um mais o número de outros civis HAR visíveis em modo Violent. O próprio agente conta como potencial ativo, como definido por [Epstein, seção Model I](https://pmc.ncbi.nlm.nih.gov/articles/PMC128592/). O mapeamento urbano dos ativos para Violent é explícito; não se usa CivilStatus.Active nem legitimidade de Lemos para substituir G.

`arrestScale` e `riskFormula` são obrigatórios. Continuous usa C/A; NetLogoFloor usa floor(C/A), como variante explicitamente selecionada, não como equivalência silenciosa ao artigo. Não há escala escondida herdada do controlador legado.

São produzidos dois eventos da seção 3.4 do [HAR](https://doi.org/10.1007/978-3-031-84595-6_3), conferida no PDF local já registrado em [CIVIL_HAR_CORE](CIVIL_HAR_CORE.md):

- SpatialIncursion: um policial visível a distância estritamente menor que 2,1 m, com sua identidade causal.
- Outnumbered: pelo menos três policiais visíveis por manifestante HAR visível, incluindo o próprio civil. Este incremento explicita a comparação inclusiva de 3:1. É um sinal coletivo, sem atribuir automaticamente hostilidade a todos os policiais.

Os contatos conhecidos permanecem na memória de liking conforme o núcleo. A transição usa os modos dos vizinhos no tick anterior, nunca o modo que eles acabaram de calcular no tick corrente.

FeelingArrested e BeingArrested podem agora ser produzidos pela [percepção opcional das equipes de captura](CIVIL_HAR_CAPTURE_EVENTS.md). Surrounded também pode vir da [percepção física de cerco](CIVIL_HAR_SURROUND.md), e a retirada pode usar a fuga local opcional. ArrestOtherAround pode vir da [percepção de outra apreensão visível](CIVIL_HAR_OTHER_ARREST.md). Boids e contágio emocional são descritos em [CIVIL_HAR_SOCIAL](CIVIL_HAR_SOCIAL.md); ataques físicos e objeto danificável em [CIVIL_HAR_ATTACK](CIVIL_HAR_ATTACK.md). Proximidade de policial não é convertida em uma equipe capturando alguém. Esses produtores estão integrados por opções explícitas; a integração não comprova equivalência de agendamento, calibração ou reprodução quantitativa completa do artigo.

## Agenda, atividade e falhas

O início e o fim da janela são explícitos, com ticks de um segundo e `individual.stepSeconds=1`. Cada avaliação usa um HarFrame cujo tick é o tick físico anterior; depois da primeira, as avaliações são consecutivas. Repetir um wake no mesmo tick não avalia novamente.

Em um plano nativo com atividade física mantida, o ciclo intercala wakes sem antecipar o término da atividade. Com participação Scheduled habilitada, ele começa somente em Present: preserva a caminhada até a manifestação, o prazo de permanência e o retorno ao plano salvo. Epstein/Lemos não podem comandar simultaneamente as mesmas decisões HAR. Movimento independente por waypoints durante a atividade é rejeitado nessa configuração para evitar concorrência com as ações físicas comandadas pelo ciclo HAR.

Antes da primeira observação física válida, o estado Waiting aguarda sem avançar o núcleo. A condição inicial permanece conhecida. Depois do início, observação indisponível, salto de tick, orçamento excedido ou rejeição do núcleo suspendem o ciclo explicitamente. Não se repete uma fotografia antiga, não se inventa um frame vazio e não se pula tempo no núcleo. A suspensão é terminal para esse ciclo contínuo; o plano nativo continua e os sinais HAR passam a Unavailable. A recuperação de uma série com lacunas exige um protocolo posterior, não um timeout.

No fim da janela ou ao deixar a atividade de participação, o ciclo passa a Completed, deixa de agendar avaliações e seus sinais tornam-se NotHar. O último HarState é conservado para auditoria; não se inventa uma transição para Peaceful. O incremento cobre um período contínuo de atividade, não uma sequência de saídas/reentradas com reinicialização implícita.

Uma solicitação de captura que chega durante a avaliação tem sua rota conservada em estado, até oito solicitações. Após a decisão atual, a captura é revalidada contra o modo e a posição correntes. Se o ciclo está suspenso ou concluído, a fronteira não aceita uma nova remoção baseada no último modo congelado. Capturas já confirmadas mantêm o fluxo de remoção do incremento anterior.

## Configuração

```json
{
  "civil": {
    "config": {
      "harRuntime": {
        "arrestScale": 2.3,
        "riskFormula": "Continuous",
        "startTick": 4,
        "endTick": 100,
        "individual": {
          "grievance": 0.8,
          "riskAversion": 0.4,
          "neuroticism": 0.5,
          "violenceThreshold": 0.2
        },
        "initialMode": "Peaceful"
      },
      "harPerception": { "resistance": 2 },
      "harCapture": { "registry": { "id": 900001 } }
    }
  }
}
```

O cenário também fornece spatialVision, a topologia fixada e o corpo físico em atividade. O estado HAR é gerado automaticamente por `HarInitialization`; não é necessário preencher `civil.harState`. Se for fornecido, sua configuração individual precisa coincidir com a do runtime. Os traços omitidos são amostrados de modo reproduzível pelo núcleo.

Para combinar com a viagem de participação, usar `enabled=true`, `behavior=Scheduled` e os campos de participação e caminhada já existentes. HAR é habilitado por `harRuntime`; isso não acrescenta um perfil HAR completo ao seletor legado `CivilBehaviorKind` nem altera Epstein/Lemos quando a opção está ausente.

## Validação

Os testes cobrem contagens e variantes de risco, limiares espaciais, agenda, idempotência, energia sem ação física, restauração entre percepção e decisão, suspensão com informação incompleta e captura concorrente com avaliação. Os ensaios de participação nos dois namespaces também executam o ciclo após chegar ao local e verificam prazo e retorno físico.

Os cenários reais acrescentam ativação dinâmica, inibição pelo risco, Retreat → Peaceful → Violent sem policiais visíveis, suspensão por orçamento e dois civis HAR consultando-se no mesmo tick. Os estados são inicializados pelo núcleo a partir de parâmetros, sem frames de entrada ou decisões pré-carregadas.

Civis configurados como provedores HAR conservam um respondedor passivo ao terminar o plano: a ocupação é cancelada, o fim é registrado nos sinais e o ator deixa de agendar wakes. Isso permite responder NotHar a consultas baseadas na fotografia física anterior, sem manter um corpo ocupando a célula nem atrasar o relatório de conclusão normal. O cenário com dois civis termina o plano de um deles no tick 12 enquanto o outro continua avaliando até o fim da janela.

```bash
sbt assembly
python3 scripts/validate-har-teams.py \
  --jar target/scala-3.3.5/hyperbolic-time-chamber-3.17.3.jar \
  --output-root /tmp/har-runtime --base-port 28500 \
  --modes runtime-activate runtime-inhibited runtime-hidden runtime-budget \
          runtime-pair native-capture
```

Validação em 2026-12-15: 395 testes Scala em 63 suítes, 23 testes Python de contratos, assembly e 12 execuções reais aprovados com o mesmo JAR. Dez execuções usaram o ciclo HAR nativo e duas preservaram o controle de percepção/captura anterior. Em cada namespace houve ativação seguida de remoção física, inibição pelo risco, transições sem policiais visíveis, suspensão explícita e continuidade das avaliações após a saída antecipada de um vizinho. A validação cobre single-node/discrete-event e restauração local de estado; não comprova migração distribuída nem reprodução quantitativa do HAR completo. [Evidências e hashes](validation/civil-har-runtime-20261215.json).


Revalidação das ações integradas em 2026-12-16: 129 testes Scala em 20 suítes HAR, 24 testes Python de contratos e seis execuções reais aprovados. As execuções repetem `flock-free`, `contagion-active` e `attack-item` em cada namespace, sem substituir a cobertura histórica dos nove modos por namespace. Boids, aproximação de ataque e fuga permanecem locais ao domínio de ocupação; a caminhada de ida/retorno mantém o protocolo de transferência existente. [Evidências atuais](validation/civil-har-completion-review-20261216.json).


## Cenário integrado

A [validação integrada](CIVIL_HAR_INTEGRATED.md) exercita o runtime durante a participação urbana: dois civis viajam até o local; um passa a Violent por decisão HAR e é capturado, enquanto o outro interage e retorna ao plano salvo. Boids, contágio, fuga, objetos, polícia e captura executam juntos sob o TM. Os ensaios de 2026-12-16 passaram em ambos os namespaces.


## Efeitos urbanos após captura

A [validação de efeitos urbanos](CIVIL_HAR_URBAN_IMPACT.md) confirma a retirada de presença após captura e sua propagação às políticas de tráfego e estação. A presença continua um sinal urbano separado dos modos HAR; o contágio ou a violência não fecham vias/estações automaticamente sem regras configuradas.
