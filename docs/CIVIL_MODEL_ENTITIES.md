# Entidades por modelo e responsabilidade temporal

Este inventário distingue a representação atual de entidades, os atores ainda necessários e os comportamentos já integrados. Uma regra matemática pronta não significa que todas as entidades ou interações de um modelo já estejam integradas ao simulador.

## Inventário

| Entidade ou papel | Epstein | Lemos2015 implementado | HAR 2024 | Representação HTC e estado atual |
|---|---|---|---|---|
| Pessoa urbana comum | Contexto urbano | Contexto urbano | Contexto urbano | `hybrid.actor.Person` / `mobility.actor.Person`, existentes; plano e identidade física únicos |
| Civil/manifestante | Quieto/ativo/preso | Quieto/ativo/em confronto/preso | Pacífico/violento/em retirada; captura separada | `Civilian` herda de Person em cada namespace. Epstein/Lemos integrados. Ciclo HAR opcional integrado por `harRuntime`, com boids, contágio emocional, fuga local, aproximação/ataques e captura física. Movimentos HAR entre domínios e reprodução quantitativa completa continuam fora do escopo validado |
| Policial individual | Captura | Confronto e captura | Detecção, formação, perseguição e contribuição para captura coletiva | `Police` herda de Person. Atuação Epstein/Lemos existente; ordens HAR locais de formação/aproximação implementadas por opção explícita; detecção nativa e recepção de ataques HAR implementadas. Golpes confirmados acumulam dano sem remover o policial; reprodução quantitativa completa ainda não comprovada |
| Ambiente/população | Presenças e observação | Coorte e fotografia de legitimidade | Informações de contexto; não substitui equipes | `civil.actor.CivilEnvironment`, existente. Não representa mídia nem comando policial |
| Equipe policial | Não exigida pelo perfil atual | Não exigida pelo perfil atual | Entidade coletiva explícita | `civil.actor.PoliceTeam` implementado para registro, seleção e despacho. Ordens físicas locais opcionais implementadas; percepção nativa opcional implementada |
| Equipe de captura | Não exigida pelo perfil atual | Não exigida pelo perfil atual | Entidade coletiva explícita e temporária | `civil.actor.ArrestTeam` criado dinamicamente, com alvo exclusivo e contribuição por observações válidas. Confirmação/remoção física opcional implementada com aceite do próprio civil, domínio e ambiente |
| Objeto danificável | Fora do perfil atual | Fora do perfil atual | Entidade física com resistência, remoção e eventual reaparecimento | `civil.actor.DamageableItem` implementado: corpo em Node ou Link com endpoints, resistência, remoção confirmada pelo domínio e readmissão após o prazo configurado |
| Paredes e prédios | Geometria urbana | Geometria urbana | Entidades físicas no cenário do artigo | A adaptação acordada usa superfícies de Link/Node e espaço não transitável. Não há atores autônomos de prédio/parede. A aproximação deve acompanhar os cenários |
| Organizador/líder ou comando da manifestação | Extensão urbana | Extensão urbana | Extensão urbana independente do perfil de violência | Previsto no desenho urbano; ator e regras ainda pendentes |
| Mídia/notícias | Depende da variante | Não é ator do Lemos selecionado | Não é ator do HAR fornecido | Extensão urbana futura, com canal informativo próprio; ainda não implementada |
| Link e Node | Infraestrutura | Infraestrutura | Infraestrutura compartilhada | Atores existentes, autoridades da ocupação e das transferências. Não contêm decisões Epstein/Lemos/HAR |

O HAR fornecido enumera manifestantes, policiais, objetos danificáveis, paredes e prédios como entidades físicas e acrescenta equipes policiais e equipes de captura como entidades coletivas abstratas. A referência é a seção 3.1, detalhada nas seções 3.2–3.4 do [artigo HAR](https://doi.org/10.1007/978-3-031-84595-6_3), conferido no [PDF local](</home/dean/Downloads/HAR2024 (1).pdf>). Comando da formação pertence à equipe; não é necessário presumir um comando global adicional do artigo.

O Lemos selecionado trata ativação, confronto e legitimidade endógena. A discussão de mídia e memória em sua revisão de literatura não transforma mídia em um ator desse perfil. Os modelos urbanos futuros podem acrescentá-la, com escopo e regras identificados como extensão.

A ligação opcional de PoliceTeam às [ordens físicas dos policiais](CIVIL_HAR_POLICE_MOTION.md) usa as mesmas pessoas e ocupações. A [confirmação opcional pelo civil](CIVIL_HAR_CAPTURE_CONFIRMATION.md) liga a proposta à remoção física após o aceite do domínio e do ambiente. A [percepção nativa de policiais e equipes](CIVIL_HAR_NATIVE_PERCEPTION.md) também está implementada; o [ciclo comportamental periódico parcial](CIVIL_HAR_RUNTIME.md) também está implementado.

## O que o Time Manager orquestra

O TM controla o tempo e o agendamento. No fluxo atual, o Global Time Manager coordena o progresso temporal e o Local Time Manager despacha os eventos dos atores registrados. `SimulationBaseActor`, `scheduleEvent` e `onFinishSpontaneous` conectam os atores a esse fluxo. Interações e respostas usam o protocolo causal e a contabilização do engine.

As decisões permanecem nos modelos. Civilian decide seu comportamento, Police decide sua atuação, CivilEnvironment mantém observações/população, e Link/Node resolvem ocupação. Os helpers como `HarCore`, `CivilianHandler` ou `LemosPopulation` não são atores e não têm agendamento próprio.

Um ator reativo não precisa executar a cada tick. CivilEnvironment, por exemplo, responde a consultas e só agenda ciclos próprios para funcionalidades configuradas que os exigem. PoliceTeam, ArrestTeam e DamageableItem usam esse mesmo ciclo de vida e o TM para sua coordenação e evolução; não têm relógio de parede, loop paralelo ou temporizador externo de simulação.

Agendar um ator no TM não equivale a controlar sua doutrina nem a garantir automaticamente a ordem aleatória sequencial do artigo. O HAR original embaralha os agentes dinâmicos a cada passo. A equivalência dessa política com a sincronização HTC precisa de implementação e validação próprias antes de alegar reprodução quantitativa.

## Critérios para uma integração HAR coesa

- Um policial conserva a mesma identidade como Person, membro de equipe e participante de captura; equipes referenciam pessoas, sem duplicar corpos físicos.
- Cada ocupação pertence a um único Link ou Node, incluindo durante transferências.
- Uma equipe de captura possui um alvo exclusivo; contribuições, desistência e retorno à formação precisam de estado persistente e operações idempotentes.
- Sinais como aproximação de equipe de captura e captura dirigida devem vir das entidades correspondentes. A simples proximidade de um policial não significa que uma equipe esteja capturando alguém.
- Ataques modificam a resistência da entidade-alvo por protocolo; mudar o modo do manifestante para Violent não executa um ataque físico.
- Notícias, observação visual e variáveis globais usam canais distintos. Disponibilidade global não concede conhecimento local automático.
- A presença de equipes, captura coletiva, objetos e suas relações causais precisa ser verificada junto da integração. Esses componentes estão implementados por opções explícitas; sua presença não comprova reprodução quantitativa completa do HAR.

O [primeiro incremento das equipes](CIVIL_HAR_TEAMS.md) executa a coordenação no TM a partir de observações fornecidas. O [núcleo HAR](CIVIL_HAR_CORE.md) está conectado à percepção, aos policiais e à confirmação física de captura pelo runtime opcional nos dois namespaces. Mídia e organização urbana permanecem extensões distintas.

A [percepção das equipes de captura](CIVIL_HAR_CAPTURE_EVENTS.md) liga BeingArrested e FeelingArrested a atribuições e deslocamentos confirmados dos membros visíveis. A opção de acompanhamento preserva a missão quando o alvo reage passando a Retreat.

A [fuga física local em Retreat](CIVIL_HAR_RETREAT.md) liga a intenção ao mesmo corpo de Civilian, com confirmação espacial e gasto pelo deslocamento realizado. Planejamento de fuga entre domínios continua pendente.

A [percepção física de cerco](CIVIL_HAR_SURROUND.md) verifica as quatro direções cardeais contra geometria e células policiais, produzindo Surrounded a partir de três direções bloqueadas.

A [percepção de outra captura](CIVIL_HAR_OTHER_ARREST.md) liga ArrestOtherAround a um membro atribuído e ao outro alvo HAR simultaneamente visíveis, preservando a prioridade dos ramos do núcleo.


## Estado verificado em 2026-12-16

[Boids e contágio emocional](CIVIL_HAR_SOCIAL.md) e [ataques físicos/objetos danificáveis](CIVIL_HAR_ATTACK.md) estão integrados em `hybrid` e `mobility`. As opções são explícitas e desabilitadas por padrão. O incremento está concluído no escopo local: boids, aproximação de ataque e fuga usam o domínio que mantém o corpo; a fronteira é rejeitada preservando a posição. A caminhada de ida/retorno usa as transferências da mobilidade, sem corpos repartidos entre domínios.

A revalidação aprovou 129 testes Scala em 20 suítes HAR, 24 testes Python de contratos e seis execuções reais (boids, contágio e ataque a objeto em cada namespace). O JAR é o mesmo das 18 execuções de 2026-12-15. Permanecem a navegação HAR entre domínios, a validação/calibração quantitativa e as extensões urbanas identificadas no inventário. [Evidências da revalidação](validation/civil-har-completion-review-20261216.json).


## Cenário integrado

A [validação integrada HAR](CIVIL_HAR_INTEGRATED.md) combina viagem, boids/contágio, fuga, ataques, reaparecimento de objetos, captura e retorno à rotina em uma mesma execução por namespace. Em 2026-12-16, os dois cenários passaram com os mesmos resultados funcionais; a captura ocorreu no tick 36 e a rotina do outro viajante terminou no prazo original de 140 ticks.


## Efeitos urbanos após captura

A [integração urbana HAR](CIVIL_HAR_URBAN_IMPACT.md) conecta a retirada do capturado à presença contada pelo CivilEnvironment. Link aplica restrições de via e publica população para a política ferroviária; a operadora fecha/reabre a estação. Oito execuções reais com Kafka verificam essa cadeia nos dois namespaces e modos de tráfego, mantendo os limites documentados.

## Adesão urbana e horários distribuídos

A adesão pode ser configurada separadamente do comportamento Lemos/HAR por `civil.config.adhesion`, preservando o legado quando ausente. O término absoluto usa `eventEndTick`; a preparação dos horários dispõe de normal de chegada e estimativa de distância euclidiana, a partir de janelas da rotina já resolvidas. Detalhes, validação e limites do enriquecedor em [Adesão e horários](CIVIL_ADHESION_TIMING.md).
