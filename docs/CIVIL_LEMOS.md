# Lemos2015 independente

O perfil selecionável `Lemos2015` integra as funções de legitimidade, ativação e confronto descritas nos [contratos do projeto](CIVIL_ALTERNATIVE_MODELS_DESIGN.md#lemos-regras-a-preservar), usando os adaptadores Civilian/Police de `hybrid` e `mobility`. A implementação permanece em `model.civil`; não há regras de Lemos em Person, Link, Node ou no engine.

## Configuração civil

Dentro de `PersonState.civil.config`:

```json
{
  "enabled": true,
  "behavior": "Lemos2015",
  "environment": { "id": 900000001 },
  "destinationNodeId": 1,
  "evaluationIntervalTicks": 1,
  "evaluationEndTick": 3600,
  "lemos": {
    "initialLegitimacy": 0.85,
    "mode": "Global",
    "function": "WeightedAverage",
    "individual": {
      "hardship": 0.9,
      "riskAversion": 0.4,
      "threshold": 0.1,
      "arrestScale": 2.302585092994046,
      "seed": 42
    }
  }
}
```

`None`, `Global` e `Agents` são os três modos de legitimidade. As quatro funções são `WeightedAverage`, `GeometricMean`, `SystemSupport` e `Justification`. O padrão do novo perfil é Global + WeightedAverage com L0=0,85. A opção `lemos` é configuração por ator. Selecionar `htc.civil.behavior=Lemos2015` em parâmetros globais usa esses padrões; este incremento não acrescenta chaves globais para cada parâmetro Lemos.

Se H/R não forem informados, são amostrados uma vez em [0,1] usando identidade e seed, e persistem em `lemosTraits`. O perfil Epstein mantém seus próprios traços e sua fórmula anterior. Em Lemos, a probabilidade de prisão sempre usa o piso, mesmo que `individual.riskFormula` tenha outro valor no objeto compartilhado de parâmetros. Não há segunda amostragem ao restaurar estado.

O vínculo com a rotina, a participação planejada, a caminhada física opcional, o movimento local e a visão espacial continuam disponíveis. Participação planejada pode iniciar a ida sem uma decisão de ativação anterior; depois da chegada, o perfil Lemos controla as avaliações sociais. A cadência vem de `evaluationIntervalTicks`; a execução mantém a ordem temporal do HTC, sem uma permutação aleatória sequencial de toda a população por ciclo.

## População e legitimidade

As categorias exclusivas são `Inactive → q`, `Active → a`, `Fighting → f` e `Detained → j`. Para Lemos, N=q+a+f+j. A população global deste perfil independente é a coorte dos civis registrados com `behavior=Lemos2015`. Policiais, pedestres comuns e outros perfis civis não entram no denominador. Ela inclui civis em rotina, deslocamento e retorno: não é a política de adesão à manifestação proposta para uma futura composição HARLemos.

O ambiente conserva as presenças publicadas por identidade. A coorte permanece representada por seu último estado, inclusive após terminar a rotina; não é apagada porque alguém deixou de ocupar uma célula. Esse registro não cria uma pessoa visível ou um alvo. Não foi acrescentada a política configurável de retenção/exclusão após saída da futura composição. Para controlar exatamente a população no primeiro ciclo, o cenário pode fornecer presenças iniciais em `members`, com o perfil e tick -1; publicações do próprio tick só afetam o seguinte.

No modo Global, CivilEnvironment calcula uma fotografia por tick usando somente publicações anteriores ao tick corrente e a reutiliza entre observadores. Se N=0, conserva a última população global não vazia para reproduzir o último resultado válido; antes da primeira população válida, usa L0. Cada indivíduo aplica à mesma fotografia sua configuração de L0/função, que deve ser uniforme quando o experimento exigir uma legitimidade global comum.

No modo Agents, usa as presenças locais dos demais civis Lemos e acrescenta uma vez o próprio observador elegível no estado anterior à decisão. Com `spatialVision`, somente identidades fisicamente percebidas entram; sem a opção, usa a vizinhança legada de nós. Registros globais retidos não são projetados automaticamente na visão local. Presos mantidos fisicamente no local podem ser percebidos nesta adaptação; não existe visibilidade de presos removidos que não tenham posição local.

As equações implementadas são:

```text
Lleg = Lconsent = q/N
S = 1 - exp(-(ln(2)/2) * floor(N/(a+f+j+1)))
Ljust = 0.5*(1-(a+f)/N) + 0.5*S
Lwa = L0*(0.25*(Lleg+Lconsent) + 0.5*Ljust)
Lgm = L0*cbrt(Lleg*Ljust*Lconsent)
Lss = L0*S
Lj = L0*Ljust
```

A ativação é H(1-Lp)-R·P>T, com P=1-exp(-k·floor(C/(A+1))). A contém apenas outros ativos Lemos percebidos e C conta policiais disponíveis; o +1 representa o candidato ativo. Confrontos e presos não são contados como ativos. A avaliação é conservada antes de mudar o estado social, evitando recalcular o próprio denominador com o estado recém-alterado. `None` usa L0 sem consultar as funções dinâmicas.

## Confronto e prisão

Dentro de `PersonState.civilPolice.config`, habilite a doutrina Lemos:

```json
{
  "enabled": true,
  "environment": { "id": 900000001 },
  "minimumJailTicks": 5,
  "maximumJailTicks": 5,
  "lemos": { "confrontationCycles": 4, "cycleTicks": 1 }
}
```

Fd é `confrontationCycles * cycleTicks`; ambos os atores usam esse intervalo físico. O policial Lemos seleciona apenas civis Lemos ativos, respeitando a visibilidade e as demais regras de captura. O coordenador reserva o alvo, solicita a confirmação do civil e responde imediatamente ao policial. Não mantém uma interação pendente até terminar Fd.

Quando a confirmação é aceita, o civil entra em Fighting e o policial fica ocupado até `confrontationUntilTick`. Ambos conservam a posição e não iniciam outro movimento/atividade durante o confronto. O coordenador rejeita novas operações desse policial enquanto ocupado; repetições da operação original recebem o mesmo resultado. O policial ocupado também deixa de contribuir como disponível na percepção social, a partir da fotografia seguinte.

No fim de Fd, o civil passa a Detained por J ticks e o policial volta a ficar disponível. A reserva de custódia impede outra captura do mesmo civil. Os tempos de confronto/custódia, a resposta original e os wakes persistem em estado serializável. O plano suspenso e a ocupação física são preservados. O prazo da atividade segue a política existente `KeepDeadline` ou `PauseActivity`; a pausa inclui os dois intervalos de imobilização.

Fd=0 inicia prisão imediatamente. O perfil policial Lemos permite J=0, amostrado em um intervalo inteiro fechado de ticks. Nesse caso, não há permanência em prisão: no fim do confronto, a transição e a soltura ocorrem no mesmo tick. Com Fd=J=0, a confirmação e a soltura são imediatas, e qualquer novo wake ocorre no mínimo no tick seguinte. Epstein e o perfil policial legado continuam exigindo J≥1. Durações que excedam o limite do civil ou causem overflow são rejeitadas.

Esta discretização inteira de J e o uso de ticks são escolhas explícitas da adaptação. A custódia urbana conserva a pessoa na posição atual, diferindo da remoção/reinserção espacial do modelo de referência. Os testes não demonstram reprodução quantitativa do artigo; não foi acrescentada uma segunda dinâmica de deslocamento social.

## Relatórios e validação

`civil_lemos_decision` registra modo, função, legitimidade, q/a/f/j/N, agravo, risco e decisão. `civil_confrontation_started`, `civil_detained`, `civil_released`, `police_confrontation_started` e `police_confrontation_finished` permitem verificar as fronteiras temporais. Os relatórios e regras de Epstein são preservados.

```bash
sbt assembly
python3 scripts/validate-lemos.py \
  --jar target/scala-3.3.5/hyperbolic-time-chamber-3.17.3.jar \
  --output-root /tmp/lemos-validation --base-port 30500
```

O validador usa dois civis Lemos (um ativo e um observador quieto) e um policial. O observador verifica N=q+a+f+j e as categorias f/j durante a captura do outro civil. Global/None mantêm N=2 nessa fixture; Agents pode ter N=1 quando o outro civil está fora do conjunto local elegível durante o deslocamento. Os casos cobrem os três modos, confronto imediato/positivo e prisão zero/positiva, em ambos os namespaces. As quatro funções também têm casos numéricos e testes do piso, população vazia, inclusão própria, perfis misturados e restauração.

A integração com caminhada física e visão pode ser reproduzida separadamente:

```bash
python3 scripts/validate-civil-spatial-participation.py \
  --jar target/scala-3.3.5/hyperbolic-time-chamber-3.17.3.jar \
  --output-root /tmp/lemos-spatial --lemos --spatial-vision --base-port 27500
```

Os controles de Epstein usam o mesmo comando sem `--lemos`. As [evidências](validation/civil-lemos-20261215.json) registram o executável e os cenários usados.

Validação em 2026-12-15: 358 testes em 45 suítes, assembly e 16 execuções reais aprovados com o mesmo JAR: oito de confronto/prisão Lemos, quatro de caminhada e percepção Lemos e quatro controles de Epstein. Com Fd=4/J=5, captura, prisão e soltura ocorreram nos ticks 40/44/49; com Fd=J=0, captura e soltura ocorreram no tick 40, sem novo wake nesse mesmo tick.
