# Núcleo HAR 2024: primeira implementação pura

O módulo `model.civil.behavior.har` implementa a tabela 1 e o algoritmo 1 do PDF HAR 2024, além do cálculo de atitude por policial e do balanço de energia. O [ciclo nativo do Civilian](CIVIL_HAR_RUNTIME.md) agora pode executá-lo pela opção `harRuntime`; isso não acrescenta um perfil HAR completo a `CivilBehaviorKind` nem altera Epstein/Lemos quando a opção está ausente. O núcleo recebe fatos confirmados e retorna estado/intenção; não cria atores, não move pessoas e não executa ataques.

Essa separação preserva a [matriz de entidades](CIVIL_MODEL_ENTITIES.md): o [primeiro incremento das equipes](CIVIL_HAR_TEAMS.md) agora executa a coordenação sob o TM; a [confirmação física opcional de captura](CIVIL_HAR_CAPTURE_CONFIRMATION.md) também foi ligada aos atores. A [percepção policial nativa](CIVIL_HAR_NATIVE_PERCEPTION.md) também está implementada. Os produtores de eventos descritos no runtime, [boids/contágio](CIVIL_HAR_SOCIAL.md), [fuga local](CIVIL_HAR_RETREAT.md) e [ataques/objetos danificáveis](CIVIL_HAR_ATTACK.md) estão integrados por opções explícitas nos dois namespaces. O núcleo permanece independente dos atores e da resolução espacial. A aplicação periódica do núcleo está descrita em [CIVIL_HAR_RUNTIME](CIVIL_HAR_RUNTIME.md).

## Referência e fidelidade

Fonte principal: [artigo HAR](https://doi.org/10.1007/978-3-031-84595-6_3), seções 3.1–3.4, tabela 1 e algoritmo 1, conferidos no [PDF local](</home/dean/Downloads/HAR2024 (1).pdf>), SHA-256 `4ad06fec7eb60115af1ebd70d32d38fbabdd76aa84dbcfa6dcc15d2a9bb2010b`.

O código VEP/JFSMA 2025 identificado na [revisão](CIVIL_PLANNING_REVIEW.md) tem transições diferentes e não foi usado para substituir o algoritmo do PDF. A [documentação BEN 1.9.3](https://gama-platform.org/wiki/1.9.3/Using-BEN-simple-bdi) descreve a arquitetura de emoções, mas não confirma a parametrização exata do HAR fornecido. Não foi implementado um BEN completo. O contágio integrado usa presença de emoções, carisma, receptividade e limiar explicitamente configurados; não calcula intensidade ou decaimento BEN geral nem herda parâmetros do código posterior como se fossem a parametrização comprovada do HAR 2024.

## Estado e entradas

`HarInitialization.initialize(config, entityId)` amostra uma vez G, R e neuroticismo, uniformemente em [0,1] se não informados. G permanece fixo no HAR independente; não é recalculado como H(1-L). O limiar padrão é 1, kL=8,5e-4 e o passo padrão é 1 s. Energia inicial 300 e custo 1 unidade/s são uma normalização explícita para os cinco minutos de corrida descritos no artigo; não são apresentados como unidades físicas de energia.

`HarState` contém modo Peaceful/Violent/Retreat, energia, crenças, emoções correntes, atitude por identidade de policial, última observação e avaliação. Ele é serializável. Não confunde Retreat com Returning do plano urbano, nem Violent com a custódia/confronto de Lemos.

`HarFrame` fornece probabilidade de prisão, policiais encontrados, eventos policiais confirmados, emoções percebidas admitidas pela camada externa, cerco, prisão de outro ao redor, tentativa de retirada e a ação efetivamente concluída desde o ciclo anterior. O núcleo não calcula P. O [runtime](CIVIL_HAR_RUNTIME.md) produz P com fórmula explicitamente selecionada e reúne os fatos físicos, incluindo eventos da [percepção nativa das equipes de captura](CIVIL_HAR_CAPTURE_EVENTS.md), sem deduzir intenção de captura pela simples proximidade.

As observações usam ticks consecutivos depois da primeira, com uma duração `stepSeconds` declarada. A primeira observação pode começar em qualquer tick não negativo, mas não aceita uma ação concluída antes da inicialização. Uma repetição idêntica do mesmo tick devolve o mesmo estado; observação conflitante, antiga ou que pula um ciclo é rejeitada. O Civilian vincula esses ciclos ao TM pelo runtime; o helper não agenda sua própria execução.

## Emoções e crenças

A tabela de eventos preserva os três estados. Em Peaceful, sentir-se alvo de captura ou estar sendo capturado produz FearConfirmed e Anger; os demais eventos produzem Fear. Em Violent, somente a captura direta confirma o medo nessa tabela. Em Retreat, os cinco eventos produzem FearConfirmed.

Os eventos são identificados. Emoções diretas e percebidas do mesmo tipo e causa são deduplicadas antes da atualização de liking; fontes distintas não multiplicam a mesma emoção. Causas distintas podem produzir emoções separadas do mesmo tipo. O estado retém apenas emoções fornecidas/produzidas no ciclo atual: um evento que permanece ativo deve ser informado de novo; quando deixa de ocorrer, sua emoção desaparece. Isso não implementa a formação/extinção geral de todas as crenças BEN.

Emoções percebidas externamente sofrem apenas a conversão explicitada pelo HAR: FearConfirmed percebido por um observador Violent vira Fear. A camada de [contágio](CIVIL_HAR_SOCIAL.md) admite emoções de civis fisicamente visíveis no tick anterior, com produto positivo de carisma e receptividade que alcance o limiar configurado. A integração trabalha com presença de emoções; intensidade e decaimento BEN geral não são calculados. Um evento coletivo sem policial causal identificado pode produzir medo, mas não atribui hostilidade a cada policial automaticamente.

As crenças de cerco e prisão de outro são fotografias do ciclo. TriedRetreat é memória persistente no estado do núcleo, marcada por um sinal confirmado ou por uma ação de retirada concluída. Sua política de esquecimento não está especificada neste incremento; não foi inventado um prazo e apresentado como parâmetro do artigo. A duração dessa memória deve ser fechada na integração BEN/lifecycle.

## Transições, energia e atitudes

O algoritmo preserva a ordem dos ramos, comparações estritas e histerese. Peaceful avalia ativação violenta antes de FearConfirmed. Violent tenta retirar-se por medo antes da condição de retorno ao pacífico, que exige presenciar outra prisão e ficar abaixo de metade do limiar. Em Retreat, medo confirmado com E<0, ou cerco, leva a Violent; E=0 não satisfaz E<0. Ausência de medo permite retornar a Peaceful quando o ramo anterior não se aplica.

`HarCompletedAction` representa uma ação física já confirmada na integração, nunca uma ação inferida somente da intenção. Attack exige estado anterior Violent e energia positiva; Retreat exige estado anterior Retreat e energia positiva. O custo é debitado pelo intervalo concluído antes de avaliar o novo estado. Energia não recarrega e pode ficar negativa. Um civil Violent sem energia retorna intenção Hold e não pode executar um novo ataque. O núcleo não seleciona nem verifica a existência de alvos. A [integração física](CIVIL_HAR_ATTACK.md) seleciona alvos visíveis e o receptor confirma os corpos/alcance na observação autoritativa antes de aplicar dano. No runtime, custos de ataque e fuga são debitados pelos recibos confirmados, mantendo `completedAction=None` no frame para impedir um segundo débito.

Para cada policial conhecido, a atualização usa kL·(1−N)·(nPos−nNeg)·(1−|liking|)·h. Joy/Hope contam positivamente; Fear/FearConfirmed/Anger/Sadness, negativamente. A média policial inclui todos os policiais encontrados anteriormente, mesmo fora da observação atual. Um sinal com causa policial desconhecida é rejeitado. Não se descarta memória social porque alguém saiu do campo visual.

O fator é f(x)=1−0,5|x| para x<0 e f(x)=1 nos demais casos. Passos configurados que tornem a integração de liking instável são rejeitados; não há saturação silenciosa que substitua a equação. Existem limites explícitos de contatos e sinais para evitar crescimento irrestrito.

## Integração atual e limites

O núcleo está conectado a percepções nativas, Civilian e report()/TM pelo [runtime opcional](CIVIL_HAR_RUNTIME.md), incluindo os eventos policiais suportados, equipes/captura coletiva, boids, contágio por presença, fuga local, seleção de alvos, ataques e objetos danificáveis. Isso conclui o incremento de ações físicas e contágio nos dois namespaces. Permanecem a navegação das ações HAR entre domínios, um BEN geral, a equivalência do agendamento/calibração ao artigo e a reprodução quantitativa. A composição HAR+Lemos permanece posterior e separada.

Os testes verificam todos os 15 casos da tabela, ramos/limiares do algoritmo, E=0/E<0, ações sem energia, memória de policiais, desaparecimento de emoções, serialização, repetição idempotente e rejeições explícitas.

Validação histórica do primeiro incremento puro, em 2026-12-15: 384 testes em 46 suítes e assembly aprovados, incluindo 26 testes novos do núcleo. Não foram executados cenários HAR nem criados novos atores neste incremento. [Evidências](validation/civil-har-core-20261215.json).


Revalidação da integração em 2026-12-16: 129 testes Scala em 20 suítes HAR, 24 testes Python de contratos e seis execuções reais aprovados com o mesmo JAR das 18 execuções do incremento de ações/contágio. [Evidências atuais](validation/civil-har-completion-review-20261216.json).
