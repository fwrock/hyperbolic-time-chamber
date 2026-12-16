# Alternativas de violência civil: Lemos, HAR e composição

Status: planejamento em discussão, revisado em 2026-12-15. Este documento
não altera o comportamento executável do HTC. Decisões confirmadas pelo pesquisador:
terceira alternativa HAR + Lemos; primeiro alvo é a adaptação urbana; rua não
toroidal subdividida em células com capacidade e percepção com oclusão, também
para Epstein. Dimensões e políticas numéricas abaixo são propostas de implementação.

O planejamento técnico permanece provisório: a discussão conceitual ainda está
em andamento. Registrar decisões neste documento não autoriza iniciar código.

Após autorização explícita de início, C0/C1 receberam uma primeira implementação
independente de atores, descrita em [núcleo espacial](CIVIL_SPATIAL_KERNEL.md).
Este registro não transforma os demais itens planejados em funcionalidades prontas.

A [consolidação e revisão de viabilidade](CIVIL_PLANNING_REVIEW.md) é o ponto
de entrada: separa decisões fechadas, evidências no código, pendências por
incremento e evoluções futuras. Este documento conserva o detalhamento das
equações e exemplos. O [plano técnico](CIVIL_URBAN_SPACE_IMPLEMENTATION_PLAN.md)
foi consolidado para refletir links/nodes como responsáveis físicos.

Diretriz posterior do pesquisador: civil permanece extensão da mobilidade,
sem concentrar regras em hybrid/mobility. Os
[contratos da extensão](CIVIL_EXTENSION_CONTRACTS.md) definem o núcleo físico
neutro compartilhado, ports/adaptadores e limites verificáveis de dependência.
Responsabilidade do link/node é exercida por delegação; regras de adesão,
legitimidade, emoções, organização e polícia ficam em model.civil.

## Decisões da discussão conceitual

### Organização e percurso

Contemplar três planos coletivos: concentração seguida de marcha para outro
local; permanência no local acordado seguida de dispersão; marcha seguida de
dispersão. Permanência no destino após a primeira modalidade ainda pode ser
configurada/discutida. A marcha tem trajeto previamente acordado e pode desviar
diante de bloqueios. O caminho efetivo não precisa coincidir com o planejado.

Contemplar organização com líderes/organizadores explícitos e sem liderança
explícita. Organização é uma dimensão independente do modelo de violência.
Seguir o grupo, obedecer a uma orientação e escolher um desvio ainda precisam de
regras próprias; não foram definidos pesos ou probabilidades de adesão.
Dispersão prevista, abandono individual e fuga por medo são acontecimentos distintos.

### Polícia e viaturas

Policiais são pessoas individuais, com posição e movimento, coordenáveis em
equipes. Contemplar dispositivos previamente planejados e mudanças reativas.
O plano pode acompanhar a marcha delimitando área permitida, além de bloquear
acessos fixos. Acompanhamento com passagem não equivale a contenção das saídas.

Na primeira versão, preservar as regras de atuação dos modelos de referência.
Advertência, escalada e outras regras alternativas discutidas ficam como variações
futuras, não como etapas obrigatórias inseridas antes da prisão dos perfis originais.
Não presumir que todo protesto ou desvio produz prisão.

Viaturas: transporte de policiais, acompanhamento e bloqueio. Policiais embarcam
e desembarcam sem perder identidade. Transporte de presos fora do escopo inicial.
Velocidade própria configurável por modo de operação; acompanhamento compatível
com a marcha. Avanço prioritário em filas fica como evolução condicionada à passagem
física e reação dos demais motoristas. Contramão e passagem no vermelho não estão
confirmadas para implementação.

### Mobilidade e informações compartilhadas

Incluir pedestres não participantes e demanda urbana normal. A manifestação pode
ocupar pista, calçadas e cruzamentos e interromper circulação veicular.
O objetivo inclui medir impacto na mobilidade; a proposta experimental é comparar
demanda equivalente com e sem manifestação, distinguindo também bloqueio policial
e ocupação por viatura. Métricas candidatas: tempos, esperas, desvios, conclusão
de viagens, filas e efeitos sobre transporte público.

Reutilizar os eventos existentes: `SetLinkProtestCount` publica contagens;
`OwnedDisruptionUpdate`/`OwnedDisruptionAck` aplicam/confirmam restrições, com
fechamento de faixas, entrada, passagem e fator de velocidade. Distinguir os
responsáveis pelas restrições para que retirar uma não apague outra ainda vigente.
As regras que convertem ocupação em restrição continuam por definir.

Reutilizar compartilhamento global para organizadores, veículos de notícia e
variáveis globais dos modelos. Disponibilidade no sistema não implica conhecimento
imediato de todos os agentes. Percepção visual permanece local. O pesquisador
confirmou que atraso de viagem publicado pelo link já participa do cálculo de
rota; aproveitar esse fluxo. Eventual atraso de comunicação de notícias é uma
questão separada, ainda aberta, sem acrescentar um segundo atraso de viagem.

### Adesão individual durante a rotina

Composição inicial definida pelo cenário, conforme acordado:

- Participantes previamente mobilizados, cujo plano já prevê deslocamento à
  concentração ou marcha.
- Pessoas seguindo a rotina, que podem decidir aderir durante a simulação pela
  avaliação de adesão definida nesta seção.

O cenário determina indivíduos/quantidades, planos e parâmetros desses grupos;
não inferir divisão universal nem percentual obrigatório. Mobilização prévia
representa intenção inicial, não presença física antecipada nem estado `Active`
automático. Os previamente mobilizados também reavaliam permanência e saída,
considerando compromissos e condições percebidas. Essa composição permite
representar público inicial e crescimento posterior sem mudar identidade dos atores.

Esclarecimento acordado: adesão significa passar a participar da dinâmica do
modelo civil, preservando a identidade da pessoa e seu plano urbano. Não significa
executar a transição para `Active` de Epstein/Lemos nem tornar-se violento.
São decisões em níveis distintos: ingresso/participação na dinâmica civil e estado
comportamental produzido pela regra do perfil selecionado. Essa distinção conceitual
não obriga trocar a classe do ator durante a execução; o mecanismo de habilitação
de pessoas comuns ainda precisa ser desenhado.

Em Epstein, `Active` representa oposição aberta e já constitui critério social
de elegibilidade à prisão pela regra policial do modelo. O artigo não detalha
ataques físicos; não exigir ataque para tornar um ativo elegível nem introduzir
uma regra nova de violência para completar o modelo. A intenção é aplicar suas
regras ao espaço urbano, com as diferenças espaciais explicitadas. Lemos mantém
a ativação e acrescenta os mecanismos descritos no artigo, incluindo confronto
de captura. HAR possui suas próprias transições e ações.

Ingresso na dinâmica civil não força permanência pacífica nem ativação: estado
inicial e primeira avaliação devem ser coerentes com o perfil. Participação,
ativação, ataque em execução e confronto de captura não são sinônimos.
Neste documento, A continua sendo o símbolo do apoio à causa na fórmula de
adesão; não designa `Active` nem a contagem de ativos das fórmulas dos artigos.

Relação espacial acordada: a pessoa pode aderir enquanto se desloca até a
manifestação, mas só ocupa a superfície/célula onde está fisicamente. A intenção
de chegar não publica presença antecipada no destino. Percepção local, alcance
de interações/prisão e impacto viário usam posição e condições efetivas, não
apenas o destino planejado. Estado social ativo não equivale a ocupação da área
de concentração; a ocupação durante o percurso também precisa ser representada
no espaço efetivamente atravessado.

Foi acordado permitir avaliação comportamental civil durante o deslocamento até
a manifestação, usando as condições locais de onde a pessoa realmente está.
Assim, bloqueio ou confronto encontrado no percurso pode ser percebido antes
da chegada. Aplicar a regra do perfil selecionado; não antecipar observação do
destino nem forçar estado ativo apenas por estar a caminho.

A avaliação respeita a situação de mobilidade, inclusive estar embarcado.
Uma decisão social não executa desembarque, fuga a pé, mudança de rota ou prisão
instantaneamente sem as condições físicas e os contratos correspondentes.
Definir observabilidade durante embarque, origem da posição e execução/deferimento
de intenções conforme o modo, sem inventar percepção perfeita do exterior.
Não criar um segundo controlador concorrente de movimento nem romper obrigações
de resposta da viagem em curso.

Isso amplia a política atual do handler, que limita avaliações a oportunidades
de atividade. A futura implementação terá de separar avaliação social de execução
de ações para oferecer percepção em trânsito sem avançar indevidamente o plano.
Marcos e cadência da avaliação comportamental em viagem continuam a especificar;
não reavaliar adesão urbana em todo passo de movimento por essa decisão.

Pessoas inicialmente fora do protesto podem decidir participar, preservando a
identidade e seu plano urbano. Não pressupor que qualquer pessoa acabará aderindo:
a decisão considera apoio à causa, insatisfação, eficácia percebida da participação,
disposição naquele momento, importância da atividade planejada, tolerância ao
risco, risco percebido e medo. A insatisfação dessa decisão será representada pelo
agravo do modelo, evitando uma segunda variável independente de mesmo significado.
Apoio a uma causa específica continua distinto desse agravo; tolerância ao risco
relativamente estável e medo situacional também são dimensões distintas.

A adesão é uma camada comum da adaptação urbana, separada da ativação de Epstein/
Lemos e das transições comportamentais HAR. Não reinterpretar a regra de ativação
dos artigos como percentual fixo de adesão. A formulação inicial acordada está
abaixo; distribuições, elegibilidade operacional, valores dos pesos/limiares e
correspondência com traços dos artigos ainda precisam ser definidos.

Reconsideração motivada por informação nos canais existentes, encontro com a
manifestação ou mudança de atividade/disponibilidade. Não simular amizades,
pessoas conhecidas ou redes sociais de relacionamento. Não usar sorteio independente
repetido a cada tick que leve à adesão quase inevitável com o tempo.

Marcos de reavaliação acordados:

- Descoberta da manifestação por percepção ou informação compartilhada.
- Término de uma atividade do plano.
- Conhecimento de mudança relevante no risco, em bloqueios ou no horário previsto
  da manifestação.
- Chegada do horário individual previsto para encerrar a participação.

Não reavaliar a cada tick nem por mera republicação de informação inalterada.
A memória remanescente é calculada nesses marcos, sem exigir wakes apenas para
decrementá-la. Reavaliação oferece oportunidade de decidir; não implica adesão,
permanência ou saída automática. Mudança relevante precisa ter identidade/versão
e significado para o indivíduo; critérios de relevância, consolidação de avisos
simultâneos e tratamento de versões atrasadas ainda precisam ser especificados.
Esses marcos não substituem o passo de movimento nem os ciclos de comportamento
dos modelos: HAR pode atualizar emoções e ações sem refazer a decisão de adesão
urbana em todos os ciclos. Fuga e obrigações de mobilidade continuam com seus
próprios contratos de execução.

Participação pode abranger um trecho da marcha ou período da concentração; não
exige permanência até o encerramento. Compromissos seguintes continuam existindo.
Reavaliar continuidade, saída para retomar rotina e fuga, mantendo essas decisões
distintas. A intenção de aderir não implica presença instantânea: chegada depende
da mobilidade, acesso e capacidade efetivos. Tratamento de compromissos perdidos,
tempo de reconsideração e regras de retorno permanecem abertos.

#### Formulação inicial acordada para a adesão

Escolha conceitual: apoio à causa multiplica gradualmente a motivação, em vez de
entrar como mais um termo aditivo ou depender de um corte mínimo de apoio.
Usar inicialmente decisão por limiar, sem sorteio de probabilidade por avaliação.
Esta é uma hipótese da adaptação urbana HTC, não uma equação dos artigos.

Revisão acordada após comparar com Epstein: usar o agravo G na posição antes
denominada insatisfação I. Em Epstein/Lemos, G = H * (1 - Lp), com H representando
hardship e Lp a legitimidade disponível ao indivíduo. H pode permanecer constante
em uma simulação curta; G acompanha Lp quando a política de legitimidade é dinâmica.
No HAR isolado, usar o G individual fixo do artigo; no HARLemos, usar o G calculado
pela composição. A camada de adesão consome o agravo sem alterar essas regras.
Não adicionar legitimidade como outro termo motivacional quando seu efeito já
está em G. A participação na adaptação urbana e a ativação dos artigos continuam
decisões distintas, mesmo compartilhando traços e valores de entrada.

A necessidade de A depende do cenário: mantê-lo para representar concordância
com reivindicações específicas. Para oposição geral ao governo, foi sugerido
avaliar uma versão simplificada com A=1, sem inventar uma segunda medida de apoio.
Essa simplificação ainda é uma opção de cenário, não uma escolha obrigatória.
Definir acesso à legitimidade/percepção antes da adesão para pessoas ainda fora
da área; ausência de informação não deve ser interpretada automaticamente como Lp=0.

Reutilização de traço acordada: a aversão ao risco R pertence à pessoa e é
compartilhada pelas decisões. Tolerância é derivada como T=1-R, não amostrada
independentemente. Assim, P*(1-T) equivale a P*R. Não confundir R com resistência
física à captura ou resistência de objetos do HAR.

Também foi acordado separar o risco percebido de ingresso/participação na dinâmica
civil (Padesao) do risco usado na decisão comportamental do perfil (Pativacao,
na notação desta discussão). Em Epstein/Lemos, isso se refere à ativação e não
implica modelar um ataque físico. Ambos usam a aversão
individual R, mas podem avaliar perigos diferentes. Pativacao segue a formulação
do perfil escolhido; Padesao ainda precisa de uma definição operacional e não
será automaticamente igual à probabilidade de prisão do artigo. Informações sobre
bloqueios, confrontos e ações policiais poderão influenciar Padesao; fórmula,
pesos, valores iniciais e canais de observação continuam abertos. O uso de [0,1]
não implica que esse escore já seja uma probabilidade empiricamente calibrada.

Refinamento acordado para Padesao: partir de risco inicial configurado no cenário,
compartilhável pelos canais de informação existentes, e permitir atualização por
acontecimentos conhecidos pela pessoa. O valor inicial numérico, eventos, efeitos,
agregação e atualização temporal ainda precisam ser definidos. Não atribuir ao
indivíduo conhecimento imediato de todos os acontecimentos da simulação.

Presença policial ou existência de bloqueio, isoladamente, não implicam aumento
automático de Padesao. Diferenciar acompanhamento da marcha, restrição de trânsito
e impedimento de dispersão. Discutir primeiro o significado/direção de cada efeito
antes de escolher fórmula ou pesos. Manter esse escore distinto de Pativacao e
do medo emocional dos perfis HAR.

Efeitos qualitativos acordados para acontecimentos conhecidos pela pessoa:

| Condição/acontecimento | Efeito sobre Padesao |
|---|---|
| Acompanhamento policial sem confronto | Sem aumento automático |
| Bloqueio de entrada de veículos | Sem aumento automático |
| Fechamento de saídas para pedestres | Aumenta risco percebido associado à contenção |
| Confronto ou agressão nas proximidades | Aumenta risco percebido |
| Prisão nas proximidades | Depende das circunstâncias percebidas; regra específica em aberto |
| Reabertura de saídas | Reduz componente associado à contenção |
| Fim de confronto | Permite redução gradual, sem apagar imediatamente o ocorrido |

São hipóteses da adaptação urbana para investigação, não relações empíricas
calibradas. O alcance de 'proximidades', efeitos de notícias sobre eventos distantes,
pesos, memória e taxa de redução continuam abertos. Aplicar atualizações conforme
percepção/informação efetivamente disponível.

Foi acordado não acumular risco por mensagens repetidas da mesma condição: um
bloqueio persistente constitui uma condição, não um novo incidente a cada publicação.
Separar identidade/revisão da condição de incidentes distintos; republicação não
deve renovar artificialmente memória nem multiplicar a contribuição ao risco.
O fechamento pode mudar a passagem física e o risco percebido em instantes
distintos, conforme quando a pessoa fica sabendo.

Estrutura acordada: Padesao combina risco inicial do cenário, contribuições de
condições atuais conhecidas e memória de incidentes. O resultado deve permanecer
em [0,1]. Reabertura de saída retira/reduz a contribuição correspondente à
contenção; não apaga memória de confrontos nem contribuições de outras condições.
A memória tem redução gradual. A agregação inicial acordada é a soma limitada
definida abaixo; pesos, contribuições e duração da memória permanecem por definir.
Não inferir independência probabilística dos componentes.

Execução acordada conceitualmente: guardar estado e referência temporal suficientes
para calcular a memória remanescente na próxima avaliação relevante, sem enviar
mensagens ou acordar todas as pessoas a cada tick apenas para decrementar memória.
Definir transição entre incidente em curso e memória residual para não contar
duas vezes o mesmo efeito. A atualização recebida precisa distinguir horário do
acontecimento, vigência da condição e horário de conhecimento pelo indivíduo.

#### Formulação inicial acordada para o risco de adesão

```text
Padesao = min(1, P0 + DeltaCondicoes + DeltaMemoria)
```

P0 é o risco inicial configurado no cenário, em [0,1]. DeltaCondicoes representa
contribuições de condições atuais conhecidas, e DeltaMemoria representa o efeito
remanescente de incidentes conhecidos. Ambos são finitos e não negativos, com
pesos configuráveis. Assim, Padesao permanece em [P0,1], contido em [0,1].
O resultado é um escore de risco percebido para a decisão urbana, não uma
probabilidade de prisão ou uma estimativa probabilística empiricamente calibrada.

Quando as condições desaparecem e a memória diminui, o risco retorna gradualmente
a P0. A primeira formulação não produz valores abaixo desse patamar: reabertura
de saídas retira contribuições, não subtrai risco indefinidamente. Manter P0 como
referência inicial; qualquer futura atualização desse patamar exige regra explícita.
Saturação em 1 não descarta os componentes: eles precisam continuar disponíveis
para recalcular o risco corretamente quando uma condição é retirada.

A memória será calculada quando houver reavaliação, usando o tempo transcorrido
e as referências temporais armazenadas. Isso não exige atualizar cada pessoa a
cada tick. A função de redução (por exemplo, linear ou exponencial) e sua duração
ainda não foram escolhidas. Também permanecem abertos a agregação de incidentes
distintos, os pesos e a tradução de observações/informações em contribuições.
Publicações repetidas da mesma condição não são incidentes novos nem reiniciam
automaticamente sua memória.

#### Pesos configuráveis na primeira versão

Foi acordado deixar os pesos configuráveis inicialmente, sem fixar valores
universais. A configuração do cenário deve explicitar os pesos da motivação
(wG, wE, wD), do custo (vK, vR e vF nos perfis com medo) e das contribuições de
risco que vierem a ser definidas. Registrar os valores efetivos nos experimentos
para permitir reprodução e análise de sensibilidade. Configurabilidade não
significa que já exista calibração empírica.

Pesos devem ser finitos e obedecer às restrições da fórmula: positivos nos
termos usados pelas médias, com denominadores válidos, e não negativos nas
contribuições adicionais ao risco. A ausência do termo de medo em Epstein/Lemos
continua sendo uma diferença de formulação, com o denominador correspondente,
e não um valor omitido que o carregador deve inventar.

Valores iguais nas médias podem servir de referência experimental proposta;
não foram acordados defaults numéricos para os pesos. Pesos das contribuições
de risco e constantes temporais não ganham valores por essa decisão. Para os
limiares, a referência inicial discutida posteriormente está na seção de
permanência e saída, sem implicar calibração dos demais parâmetros.

Todas as entradas são finitas e normalizadas em [0,1]. Um valor nessa faixa é
uma intensidade, não necessariamente uma probabilidade.

| Símbolo | Entrada | Interpretação de valores altos |
|---|---|---|
| A | Apoio à causa da manifestação | Maior concordância com a reivindicação |
| G | Agravo fornecido pelo modelo | Maior descontentamento resultante da formulação escolhida |
| E | Eficácia percebida, fixa por pessoa e causa | Maior crença de que participar pode produzir resultado |
| D | Disposição individual fixa | Maior vontade de participar, sem representar disponibilidade na agenda |
| K | Importância fixa por atividade e pessoa | Maior custo de interromper o compromisso considerado na decisão |
| R | Aversão ao risco, compartilhada com o modelo | Maior resistência à exposição ao perigo |
| T=1-R | Tolerância derivada, sem parâmetro independente | Maior aceitação de exposição ao perigo |
| Padesao | Risco percebido de participar pacificamente | Maior perigo identificado nessa decisão |
| F | Medo | Maior resposta emocional à situação |

Esses símbolos são locais à adesão. Por exemplo, E não é a energia do HAR e Padesao
não é automaticamente sua probabilidade estimada de prisão. Qualquer associação
com traços ou saídas dos modelos precisa ser explicitada, sem criar valores
independentes para a mesma característica por acidente.

```text
T = 1 - R
RiscoEfetivo = Padesao * R

MotivacaoBase = (wG * G + wE * E + wD * D) / (wG + wE + wD)
M = A * MotivacaoBase

C = (vK * K + vR * RiscoEfetivo + vF * F) / (vK + vR + vF)

Saldo = M - C
IntencaoDeAderir = Saldo > theta
```

Nos perfis sem medo explícito, usar a versão de custo definida abaixo.
Pesos dos termos usados são positivos e garantem denominadores válidos. M e C ficam em [0,1]; o saldo
fica em [-1,1] e não precisa ser convertido em probabilidade. Para a primeira
formulação, considerar theta não negativo: apoio zero implica M=0 e impede adesão
pela regra estrita, mesmo quando C=0. O valor de theta ainda não foi escolhido.
Empate não gera adesão. Apoio positivo permite motivação, mas não garante adesão.

Para MotivacaoBase=0,8, o efeito do apoio é:

| A | M |
|---|---|
| 0 | 0 |
| 0,25 | 0,20 |
| 0,75 | 0,60 |
| 1 | 0,80 |

Aumentar A, G, E ou D não reduz M; aumentar K, Padesao ou F não reduz C; aumentar R
não reduz o custo do risco (equivalentemente, aumentar T não aumenta esse custo).
Essas relações descrevem a fórmula mantendo as
demais entradas constantes, não as dependências causais entre variáveis.
Com custo positivo, o limiar pode gerar um mínimo de apoio efetivo que depende
da situação, mesmo sem um corte fixo de apoio explicitamente configurado.

Pesos iguais são uma referência experimental proposta, não calibração empírica.
Antes de fixar parâmetros, avaliar perfis contrastantes e sensibilidade aos pesos,
theta e distribuições. Verificar se medo e risco percebido trazem informações
distintas para evitar dupla contagem. A fórmula permite influência independente
dos dois, mas a forma como F e Padesao são obtidos ainda está aberta.

#### Intervalo planejado e tempo pretendido de participação

Foi acordado representar a manifestação por um intervalo inicial planejado,
com início e encerramento previstos. Início/término efetivos são distintos:
a manifestação pode encerrar antes ou se prolongar. O encerramento previsto
usado por uma pessoa é o que ela conhece pelos canais disponíveis, não o término
futuro real conhecido antecipadamente pelo simulador.

O tempo pretendido individual será ligado à motivação M já calculada, evitando
uma preferência de duração independente. Formulação inicial acordada:

```text
TempoRestantePrevisto = max(0, FimPrevistoConhecido - ChegadaEstimada)
TempoPretendido = M * TempoRestantePrevisto
```

Usar chegada estimada quando disponível a baixo custo; para quem já está no
local, a referência é o instante da avaliação. Como hipótese inicial, a posição
atual da marcha pode servir à estimativa, sem prever toda a trajetória futura.
Conversão da duração para ticks e tratamento de intenção com duração zero ainda
precisam ser definidos. M perto de 1 permite intenção de ficar até perto do fim
previsto; não obriga permanência nem impede saída por risco, medo ou compromissos.

Ordem de avaliação: calcular M; derivar duração; verificar compromissos afetados
e obter K; calcular C e decidir adesão. Não derivar duração do saldo M-C, pois
isso criaria dependência circular entre duração, compromissos afetados e custo.
Tempo efetivo de participação resulta da execução; não é imposto por essa conta.

Priorizar estimativas de deslocamento já disponíveis/armazenadas e avaliações
motivadas por eventos relevantes. Não exigir cálculo completo de rota nem nova
rodada de mensagens por pessoa a cada tick. Viabilidade e precisão das consultas
baratas ainda precisam ser conferidas no código. Definir política explícita para
estimativa ausente ou desatualizada antes de implementar.

Revisões conhecidas do horário podem motivar nova avaliação, sem obrigar quem
participa a aceitar uma extensão. Encerramento antecipado, dispersão, decisão
individual de sair e fuga continuam distintos. Como anunciar revisões, quando
encerrar efetivamente e como tratar extensão sem novo horário previsto permanecem
regras abertas; não tratar a expiração do horário inicial como encerramento físico
automático de um protesto que continua ocorrendo.

#### Eficácia percebida e disposição: valores fixos iniciais

Foi acordado manter E fixo por pessoa e causa durante a simulação. Atualizações
de eficácia a partir de informações, tamanho do protesto ou resultados percebidos
ficam para evolução futura. E representa crença subjetiva, não a eficácia real
medida pelo simulador nem a legitimidade do governo.

Também foi acordado manter D fixo por pessoa na primeira versão, representando
vontade individual de participar. A disponibilidade concreta decorre do plano e
do custo K da atividade; D não acumula esse mesmo efeito. Disposição não é energia
física HAR, que tem dinâmica própria. Faixas distributivas, correlações com outros
traços e valores individuais ainda precisam ser definidos no cenário.

Essas escolhas refinam a descrição inicial de 'disposição no momento': na versão
inicial ela não oscila durante os acontecimentos. A decisão de adesão ainda pode
mudar por agravo, compromisso, risco e, nos perfis HAR, medo.

#### Importância dos compromissos no plano

Foi acordado atribuir importância à atividade concreta do plano de cada pessoa,
permitindo valores diferentes mesmo entre atividades de igual tipo. Trabalho,
consulta ou lazer não recebem obrigatoriamente um peso universal por categoria.
Na primeira versão, essa importância é fixa para aquela atividade e pessoa;
não modelar urgência crescente ou consequências complexas de ausência.

K considerado na decisão muda com a atividade relevante na agenda. Assim, uma
pessoa pode avaliar adesão de maneira diferente após terminar um compromisso,
sem alterar sua disposição D. Escala [0,1], com valores maiores representando
maior custo de interrupção. Distribuições e valores por atividade ainda serão
configurados; não foram escolhidos pesos numéricos.

Foi acordado considerar atividade atual e próximo compromisso, incluindo o tempo
de deslocamento. Essa janela evita decidir apenas pelo intervalo atual e ignorar
uma atividade importante próxima. Não avaliar toda a agenda nem modelar consequências
complexas de faltar na primeira versão. A importância de cada atividade permanece
fixa, mas sua interferência com a participação depende da situação temporal.

Regra de agregação acordada: K é a maior importância entre os compromissos
afetados, limitados à atividade atual e à próxima. Não calcular uma média que
dilua um compromisso importante com outro pouco importante. O próximo só entra
quando participação e deslocamento puderem comprometer seu horário; se houver
tempo suficiente, sua importância não penaliza a adesão. Uma atividade que não
seria interrompida também não entra automaticamente só por constar nessa janela.

```text
Afetadas = atividades da janela {atual, proxima} prejudicadas pela participacao
K = max(importancia(a) para a em Afetadas), ou 0 se Afetadas estiver vazio
```

Ainda definir duração prevista de participação, estimativa de deslocamento
disponível à pessoa, referência temporal do próximo compromisso e ausência de
atividade seguinte. O deslocamento deve aproveitar as estimativas de rota
existentes, sem criar um segundo atraso. Definir também o tratamento de término
de atividade sem horário fixo e a margem para incerteza de viagem. Esses detalhes
não foram implicitamente decididos pela escolha da agregação por máximo.

O plano continua existindo após aderir; esta definição não autoriza descartar
compromissos seguintes nem interromper viagens com obrigações pendentes.

#### Medo na adesão: diferença acordada entre perfis

Risco percebido é avaliação do perigo; medo é resposta emocional. Para a primeira
versão de adesão urbana em Epstein e Lemos, usar risco e aversão sem acrescentar
uma dinâmica emocional de medo. Nesses dois perfis:

```text
C = (vK * K + vR * Padesao * R) / (vK + vR)
```

Não manter vF no denominador atribuindo artificialmente F=0: isso reduziria o
custo dos outros termos apenas por o perfil não modelar medo. Para comparação
entre perfis, registrar os componentes e pesos utilizados; custos normalizados
com conjuntos distintos de termos não são automaticamente equivalentes.

Em HAR e HARLemos, o medo explícito pode participar do custo pela expressão com
vF, aproveitando a dinâmica emocional HAR. Ainda é necessário definir como suas
emoções/crenças produzem F em [0,1], inclusive para pessoas antes da adesão; o
artigo não fornece automaticamente esse escore escalar para a nova decisão urbana.
Não converter silenciosamente a presença de `fear`/`fearConfirmed` em intensidade
contínua nem presumir emoções avaliadas somente após chegar ao protesto.

A inclusão no custo de adesão é extensão urbana; as regras comportamentais HAR
continuam próprias do perfil. Testar separadamente o efeito de risco e medo,
pois uma mesma ocorrência pode alimentar ambos. Remover medo da adesão em
Epstein/Lemos não remove o efeito do risco percebido nem introduz fuga emocional
nesses modelos. Uma ablação futura pode comparar HAR com o termo vF desativado,
renormalizando o custo e mantendo suas demais regras explícitas.

Intenção positiva não substitui verificação de elegibilidade, acesso, capacidade
ou execução da viagem. A regra acima decide adesão; saída, continuidade e fuga
precisam de regras próprias. Não usar automaticamente o mesmo limiar para sair,
pois pequenas oscilações poderiam provocar entradas e saídas repetidas.
Transformação logística em probabilidade foi discutida como alternativa futura;
não integra a formulação inicial escolhida.

#### Permanência e saída: dois limiares

Foi acordado usar dois limiares configuráveis para evitar oscilações frequentes
entre entrada e saída por pequenas variações no saldo S=M-C:

```text
thetaSaida < thetaAdesao

Fora do protesto: intencao de aderir se S > thetaAdesao
Participando: intencao de sair se S < thetaSaida
Entre os limiares: manter a decisao anterior
```

thetaAdesao é o theta da formulação inicial de adesão, não um terceiro parâmetro.
Conservar a convenção estrita: igualdade ao limiar não gera a respectiva mudança.
Diretriz posterior acordada: iniciar experimentos com referência nos valores dos
artigos e variá-los depois. Na tabela IV do Lemos (página impressa 119), o limiar
T é 0,1. O Epstein atual do HTC também tem `EpsteinConfig.threshold=0.1` como
default. Usar 0,1 como referência experimental inicial para thetaAdesao, mantendo
o parâmetro configurável. Trata-se de transferência de referência numérica para
uma regra nova: a adesão tem motivação/custos diferentes de G-RP e não herda
automaticamente a calibração ou os resultados do modelo original.

A referência do artigo não fornece um segundo limiar de saída para nossa regra
urbana. thetaSaida continua configurável e com valor inicial por definir,
respeitando thetaSaida < thetaAdesao. Não atribuir ao artigo uma regra de
histerese que ele não especificou para adesão urbana.
Validar ordem, finitude e compatibilidade com o intervalo de saldo [-1,1].
Manter thetaAdesao não negativo na primeira formulação,
conforme a propriedade acordada para apoio zero. Faixa de thetaSaida ainda deve
ser avaliada, pois valores negativos podem permitir permanência com saldo negativo.

Ao atingir o tempo pretendido, a pessoa reavalia: pode prolongar participação ou
iniciar retorno. Intenção de sair não significa remoção instantânea: mobilidade,
portais, capacidade e bloqueios continuam restringindo a saída física.
Fuga por ameaça permanece decisão distinta do comportamento do perfil, não depende
de esperar o próximo marco da avaliação de adesão. Não tratar os limiares como
substitutos das transições HAR nem como alteração das regras A de Epstein/Lemos.

Ainda definir como atualizar o prazo após decidir permanecer, evitando reagendar
avaliações no mesmo tick ou recalcular repetidamente um prazo sem limite operacional.
Na avaliação de permanência, K deve refletir compromissos prospectivamente afetados;
não penalizar indefinidamente uma interrupção passada que já não pode ser evitada.
Esses detalhes de execução e horizonte não foram decididos pela escolha dos limiares.

Refinamento acordado: prolongar usa a mesma avaliação e todas as variáveis da
adesão, atualizadas para o instante da decisão. 'Mesma avaliação' significa a
mesma estrutura M/C, respeitando o limiar de permanência/saída já acordado; não
criar um novo conjunto de motivações para prorrogação. Valores fixos permanecem
fixos; agravo, risco, medo quando aplicável e compromissos seguem o estado atual.

Para a nova duração pretendida, considerar o tempo restante previsto conhecido
a partir de agora, pois a pessoa já participa, e a motivação atual. Calcular o
impacto desse período adicional e do deslocamento até o próximo compromisso
relevante do plano atualizado. Não reutilizar K antigo nem incluir tempo de
chegada ao protesto já realizado. O compromisso relevante pode ser outro após
o avanço da agenda; efeitos de compromissos perdidos ainda exigem política própria.
Aceitar prolongamento atualiza intenção/prazo; não altera automaticamente o fim
coletivo da manifestação nem garante saída física no horário desejado.

#### Exemplos numéricos de adesão, permanência e saída

Exemplos discutidos para verificar a lógica, sem constituir calibração ou defaults
de implementação. Usar a formulação sem medo explícito (Epstein/Lemos), com pesos
iguais nos componentes de motivação e custo. Manter as mesmas características
individuais nos quatro casos e variar apenas compromisso afetado e risco percebido.

| Entrada | Valor ilustrativo |
|---|---|
| Apoio à causa A | 0,9 |
| Agravo G | 0,4 |
| Eficácia percebida E | 0,5 |
| Disposição D | 0,6 |
| Aversão ao risco R | 0,8 |
| thetaAdesao | 0,1, referência experimental discutida |
| thetaSaida | 0,05, apenas hipótese para estes exemplos |

```text
M = 0.9 * (0.4 + 0.5 + 0.6) / 3 = 0.45
C = (K + Padesao * 0.8) / 2
S = M - C
```

| Situação | K | Padesao | C | S | Fora do protesto | Já participando |
|---|---|---|---|---|---|---|
| Disponível, risco baixo | 0 | 0,1 | 0,04 | 0,41 | Adere | Permanece |
| Compromisso importante afetado | 0,9 | 0,1 | 0,49 | -0,04 | Não adere | Inicia saída |
| Disponível, risco elevado | 0 | 0,9 | 0,36 | 0,09 | Não adere | Permanece |
| Compromisso afetado e risco elevado | 0,9 | 0,9 | 0,81 | -0,36 | Não adere | Inicia saída |

'Adere' representa intenção que ainda precisa de viagem/acesso/capacidade;
'inicia saída' não significa remoção instantânea. No terceiro caso, S está entre
os dois limiares: a decisão anterior é preservada. O valor 0,05 não foi escolhido
como default nem é atribuído aos artigos.

Exemplo temporal: se restarem 100 minutos previstos na chegada, a motivação
M=0,45 produz intenção inicial de participar por 45 minutos. Com deslocamento
estimado de 10 minutos até a próxima atividade, a chegada seria após 55 minutos.
Um compromisso daqui a 60 minutos não é prejudicado nessa estimativa simples;
um compromisso daqui a 30 minutos é. Os horários são relativos ao mesmo instante
de referência na chegada, e a conta não inclui margem de incerteza ainda indefinida.
Se não houver outro compromisso afetado na janela atual/próxima, K=0; se o
compromisso afetado tiver importância 0,9, K=0,9.

Questão identificada, ainda aberta: na média ponderada de custos, ausência de
compromisso pode compensar risco elevado. O exemplo de S=0,09 permite permanência
apesar do risco percebido de 0,9. Decidir posteriormente se isso é aceitável
para a adesão/permanência urbana ou se haverá uma condição específica para perigo
extremo. Nenhum veto adicional foi acordado ou incluído na fórmula. Fuga HAR
continua independente dessa discussão e segue suas regras comportamentais.

### Condições simultâneas e influência sobre legitimidade

Condições coexistem em dimensões distintas: participação/adesão; comportamento
pacífico, violento ou em fuga; condição de liberdade, confronto/captura e custódia;
posição e movimento. A enumeração exata ainda é proposta: distinguir dimensões
não significa misturar livremente combinações fisicamente incompatíveis.

Comportamento violento não significa ataque em execução; alguém sem energia pode
estar violento sem atacar. Confronto de captura não é sinônimo de ataque voluntário.
Fugir, dispersar ou deixar o local não restaura apoio ao governo automaticamente.

Revisão de escopo acordada: a influência específica da participação pacífica sobre
legitimidade fica para uma segunda evolução se ampliar a complexidade do encaixe.
Priorizar na primeira composição HAR + Lemos a dinâmica HAR com legitimidade
dinâmica calculada pelas funções de Lemos, sem novo termo para participação
pacífica. Essa postergação substitui a decisão anterior de incluir tal influência
na primeira versão; a distinção entre participação e comportamento permanece.

A correspondência entre estados HAR e contagens de Lemos ainda precisa ser
definida, assim como a população de referência. Não presumir que o encaixe é
direto nem equiparar pacífico/fuga a consentimento político como interpretação
empírica. Não contar automaticamente a mesma pessoa em categorias exclusivas
múltiplas. Tratamento ampliado da participação pacífica é hipótese futura da
combinação; o Lemos separado conserva suas equações e estados do artigo.

## Fontes e escopo

- Lemos, Lopes e Coelho, *On Legitimacy Feedback Mechanisms in Agent-Based Modeling
  of Civil Violence*, DOI 10.1002/int.21747. Copyright/publicação online de 2015;
  volume 31, páginas 106–127, de 2016. Fonte local: `/home/dean/Downloads/lemos2015.pdf`.
  Regras e estados: seção 3.2; legitimidade: equações 6–12; execução: seção 3.4.
- Rosenberger, Saunier e Sabouret, *Multi-agent Simulation of Violence Emergence in
  Protests*, HAR 2024, DOI 10.1007/978-3-031-84595-6_3, HAL hal-04842616v1.
  Fonte local: `/home/dean/Downloads/HAR2024 (1).pdf`.
  Polícia: seção 3.3; manifestantes: algoritmo 1, tabela 1 e seção 3.4;
  parametrização e experimentos: seção 4.

O Lemos deste PDF estende a decisão de Epstein com confronto e legitimidade
endógena. Não é o modelo com subtipos de propensão à violência citado pelo HAR.
As equações 3–5 do Lemos descrevem trabalho anterior com mídia e memória;
o alvo principal deste PDF são as equações 6–12, sem aquele mecanismo de memória.

## Alternativas selecionáveis

| Perfil proposto | Decisão social | Legitimidade | Polícia e interação |
|---|---|---|---|
| `Epstein` | Agravo menos risco | Configurada/mudanças exógenas atuais | Regras atuais, com nova percepção urbana |
| `Lemos2015` | Regra A de Epstein | None, Global ou Agents; quatro funções | Confronto por Fd antes da prisão |
| `HAR2024` | Pacífico, violento, retirada; emoções e crenças | G individual amostrado e fixo, como no artigo | Equipes, formação, captura cooperativa, alvos |
| `HARLemos` | Dinâmica do HAR | G_i(t) = H_i (1 - L_i(t)), usando Lemos | Dinâmica do HAR |

Os perfis devem ter configurações e estados próprios, compartilhando funções
puras e serviços. O perfil combinado é uma hipótese nova do HTC e precisa de
avaliação própria. HAR isolado não deve ganhar legitimidade dinâmica implicitamente.

## Preservação das regras e variações futuras

Diretriz expressamente acordada: implementar primeiro as regras dos modelos de
referência e discutir variações comportamentais depois. A adaptação espacial,
a adesão urbana e os mecanismos de mobilidade devem ter suas diferenças
documentadas; não permitem alterar silenciosamente as decisões sociais/policiais.

| Perfil | Regra policial de referência a preservar |
|---|---|
| Epstein | Busca e prisão de civis ativos conforme a regra C, sem exigir ataque físico |
| Lemos | Regra de captura de ativos, com confronto de duração Fd e posterior prisão; Fd=0 permite prisão imediata |
| HAR | Identificação de violentos e captura coordenada por equipes, com suas condições de seleção e resistência |
| HARLemos | Atuação policial HAR; composição com legitimidade mantém-se explicitamente uma extensão HTC |

Coordenação de acompanhamento, posicionamento e bloqueios deve ser distinguida
das regras de elegibilidade e captura. Quando uma ação urbana não estiver
especificada pelo artigo, declarar sua política e avaliar compatibilidade com
o perfil, em vez de apresentá-la como parte da formulação original.

Não introduzir advertência obrigatória, nova sequência de escalada ou exigência
de violência para prisão em Epstein/Lemos na primeira versão. Variações futuras
devem ser selecionáveis e comparáveis com os perfis de referência preservados.
Essa diretriz também se aplica à lógica social: a camada de adesão não substitui
a ativação e as transições próprias de cada artigo.

## O que já existe no HTC

- `CivilBehavior` e `CivilBehaviorKind`: seleção de regra social.
- `CivilianHandler`: execução, participação e retorno; hoje contém caminhos
  específicos de Epstein (`isEpstein`, avaliação e relatório concretos).
- `CivilState`: estado serializável na própria pessoa, sem duplicar o ator.
- `CivilEnvironmentState` / `CivilNeighborhood`: presença por nó, vizinhanças,
  contagens de ativos/policiais e legitimidade exógena.
- `CivilArrestCoordinator` / `PoliceHandler`: reserva de alvo, correlação,
  custódia e liberação; alvos atuais são civis ativos e estacionários.
- Adaptadores de `Civilian` e `Police` para os namespaces `hybrid` e `mobility`.
- Acoplamentos existentes com vias e protestos; saídas passam por `report()`.

Limites relevantes: observação atual não conta todos os estados de Lemos,
não oferece geometria individual no protesto e ignora publicações do mesmo tick.
O histórico de presença mantém apenas dois ticks: não sustenta consultas arbitrárias
ao passado nem, sozinho, uma fotografia global consistente de uma população grande.
Custódia atual mantém o civil no local; isso difere da remoção/reinserção de Lemos
e da remoção definitiva do protesto no HAR.

## Componentes e contratos propostos

Aplicar esta decomposição conforme os [contratos de extensão](CIVIL_EXTENSION_CONTRACTS.md).
Não adicionar ramificações por Epstein/Lemos/HAR em Link/Node ou no engine.
Novos estados físicos são subestados opcionais e novos algoritmos compartilhados
não são copiados entre hybrid e mobility. Campos civis legados não exigem uma
refatoração geral para começar os incrementos.

1. Substituir dependências concretas de Epstein no handler por uma avaliação
   genérica: estado atualizado, decisão/intenção e diagnóstico tipado. O handler
   aplica efeitos de mobilidade e publica relatórios sem recalcular a regra.
2. Separar fase da viagem, participação no protesto, comportamento social e
   custódia. `Active` de Epstein não deve virar sinônimo universal de violência;
   `Retreat` do HAR não equivale a `Returning` do plano urbano.
3. Criar uma política de legitimidade independente, reutilizada por Lemos e
   pelo combinado, com L0 de referência separado do valor calculado L(t).
4. Definir observações versionadas com população elegível, contagens por estado,
   policiais disponíveis/ocupados e, para HAR, posições, obstáculos, emoções
   observáveis e intenções de captura. Observação indisponível não vira zero.
5. Manter traços, emoções, crenças, atitudes por policial, energia, confrontos,
   intenções e obrigações de resposta no estado serializável. RNG explícito por
   semente/identidade/ciclo; desempates determinísticos documentados.
6. Generalizar a elegibilidade de alvos por perfil. HAR requer representar a
   percepção de prisão injusta de pacíficos sem transformar todos em alvos por padrão.
7. Particionar percepção espacial por link/node e índice de células. O ambiente
   civil pode agregar legitimidade/população, sem controlar todo o movimento;
   evitar broadcast ou varredura global por pessoa por segundo.

Organização sugerida: `behavior/lemos`, `behavior/har`, `behavior/composed`,
`legitimacy` e handlers de confronto, emoções, equipes e interação espacial.
Uma interface comum não obriga todos os perfis a carregar todos os estados.

## Espaço urbano compartilhado: decisão confirmada

O grafo continua responsável pelos deslocamentos urbanos. O espaço do protesto
passa a representar a superfície ocupável da rua, em metros, e sua conexão com
calçadas, cruzamentos e saídas. O nó identifica conexões do grafo; não concentra
fisicamente todas as pessoas que chegam à rua.

Refinamento acordado: o domínio físico é derivado dos links e nodes existentes.
Links representam corredores ocupáveis; nodes/cruzamentos, áreas de conexão
ocupáveis. Não exigir uma camada separada de polígonos de prédios na primeira
versão. O espaço fora das superfícies da rede não é automaticamente transitável.

### Geometria e células

Proposta: dividir o corredor da rua em células bidimensionais, recortadas pela
área caminhável. Em ruas estreitas pode haver uma única faixa de células; ruas
largas precisam de várias faixas transversais para distinguir formação policial,
fuga pelas laterais e bloqueio parcial. Praças e cruzamentos podem usar polígonos
conectados ao mesmo conjunto de células. Não existe conexão automática entre
extremos opostos, nem teletransporte quando uma pessoa alcança o limite.

Cada célula deve ter ID estável, polígono, área útil em m², conexões transitáveis,
capacidade, ocupantes e referência à superfície física e aos links associados.
Dentro da célula, cada pessoa mantém posição métrica (x,y), além de célula e
orientação de movimento. A célula organiza ocupação e busca de vizinhos; a posição
permite avaliar as distâncias do HAR sem colapsar todos no centro da célula.
O tamanho das células é configurável; não define sozinho o alcance de percepção.

Trechos direcionais opostos do grafo podem representar a mesma rua física.
Não duplicar sua área/capacidade: usar um identificador de superfície com associação
aos links, distinguindo calçadas e pista quando forem espaços separados.
O comprimento do link sozinho não fornece largura ou polígono da rua. O HTC já
tem `SidewalkConfig.width` e `gap`, úteis para corredores sintéticos de calçada,
mas isso não descreve a superfície completa da manifestação. Larguras e geometria
dos corredores/cruzamentos precisam ser obtidas da rede ou explicitadas no cenário;
valores assumidos devem ser identificados como aproximação. Não acrescentar
importação de prédios como dependência obrigatória.

### Capacidade e movimento

Revisão acordada da discretização: cada célula de ocupação utilizável comporta
uma pessoa; policiais e demais pedestres usam a mesma unidade. Carros e viaturas
ocupam todas as células cobertas por comprimento, largura e orientação, não apenas
uma quantidade calculada pela área total. Ninguém pode ocupar simultaneamente
uma célula comprometida pela pegada física de outro agente/veículo.

```text
capacidadePedestres(celulaUtilizavel) = 1
densidadeMaximaTeorica = 1 / areaDaCelula
```

Dimensão física configurável; o tamanho da célula e a densidade máxima deixam
de ser independentes nesta versão. Isso substitui a proposta anterior de várias
pessoas por célula conforme densidade configurada. Células parciais nas bordas,
pegada ao girar e percurso varrido por veículos ainda precisam de política
geométrica explícita. Não contar só a pegada final e permitir atravessar uma
pessoa no caminho. Capacidade geométrica não é limite de segurança validado.

Movimentos propõem destino e trajetória. O controlador espacial resolve conflitos
por ciclo, considerando saídas, entradas, vagas e desempate reproduzível. Uma
consulta de vagas seguida de movimento independente permitiria sobrelotação;
a transferência precisa ser atômica no domínio responsável ou reservada entre
domínios. Tentativas rejeitadas preservam posição e ocupação originais. A resolução
deve permitir fluxos simultâneos sem bloquear toda uma rua cheia por ordem arbitrária.
Capacidade por célula não substitui separação local: verificar também distância
entre pessoas, obstáculos e travessia das fronteiras ao longo da trajetória.

Nos limites: parede impede passagem; saída válida transfere ao espaço/grafo
conectado; contenção policial restringe conexões conforme a configuração. Distinguir
conexão fisicamente inexistente de conexão temporariamente bloqueada. Retirada
do HAR busca uma trajetória realmente disponível, em vez de alterar apenas o estado.

### Percepção no domínio de links e nodes

Usar as superfícies derivadas da rede, sem exigir objetos prédio. Proposta de
consulta em duas fases:

1. Índice de células próximas seleciona candidatos dentro do alcance métrico.
2. Verificar visibilidade entre posições conforme geometria dos corredores e
   cruzamentos, além de restrições opacas explicitamente representadas.

Regra acordada de visibilidade: a outra posição deve estar dentro do alcance
e o segmento reto entre as duas posições deve permanecer contido na união das
superfícies representadas pelos links e nodes. Se o segmento atravessa região
fora dessa união, interromper a visão, sem precisar representar o prédio ali.
Permitir visão ao longo da rua e através de cruzamento aberto quando as duas
condições forem satisfeitas. Limites e tolerância geométrica ainda devem ser definidos.

Conectividade de caminhada, distância percorrida e visibilidade são consultas
diferentes: ligação no grafo não garante visão após uma curva. Distância pela
rota não substitui comprimento do segmento de visada. A regra é uma aproximação
pela geometria da rede, não reconstrução completa das oclusões da cidade.

Pode manter visão de 360 graus; abertura angular é política distinta. Barreira
policial pode impedir passagem sem impedir visão. Não presumir oclusão pela
multidão. Sem geometria detalhada, declarar a aproximação dos links/nodes usada,
sem prometer oclusão exata por edificações ausentes. Pré-calcular candidatos
estáticos pode acelerar consultas; alterações dinâmicas invalidam os resultados
afetados. Foi acordado aproveitar relações pré-calculadas entre células para
reduzir consultas. O detalhamento precisa distinguir testes por posições exatas
de aproximações por centro de célula, especialmente em esquinas e células de borda.
Não tratar o último caso como equivalente sem verificar os erros geométricos.

O serviço atende Epstein, Lemos, HAR e HARLemos. Para Epstein, C e A passam a contar
apenas agentes elegíveis e visíveis; a inclusão do próprio observador na fórmula
permanece explícita. Lemos/Agents usa esse mesmo conjunto percebido. Legitimidade
Global continua global: visibilidade não limita uma variável definida como global.
Informação social não visual, se adicionada depois, deve ter canal próprio.

### Execução e integração propostas

Revisão arquitetural acordada: delegar ao link a resolução física de movimento,
alocação e ocupação em seu domínio, seguindo o padrão MICRO já usado para carros.
A pessoa conserva plano e intenção social/de movimento; o link aplica restrições,
resolve conflitos e informa o resultado efetivo. Isso substitui a proposta de
controlador separado por área de protesto. Não criar ator por célula nem dois
controladores concorrentes de posição. Handlers/estratégias mantêm a lógica física
delegada, seguindo a organização existente de LinkMicroSimulationHandler.

A malha de ocupação integra o contexto do link, incluindo pedestres, policiais,
veículos e restrições. Para veículos MICRO, preservar a estratégia veicular e
relacionar sua geometria à ocupação de células, sem resolver uma segunda trajetória
independente para o mesmo carro. Pedestres têm estratégia física apropriada ao
perfil; usar o mesmo padrão de delegação não significa aplicar car-following a pessoas.
Não exigir mensagens por célula percorrida nem por todo subpasso: manter intenção
válida e processamento local quando possível, respeitando a semântica do engine.

Nos cruzamentos, foi acordado atribuir ao node a coordenação da superfície
compartilhada, enquanto os links controlam seus próprios trechos. Os conectores
de junção representam trajetórias, sem cópias independentes de ocupação do mesmo
espaço. O node atual já coordena acessos; resolver ocupação e movimento nessa
superfície exige extensão e integração, não é uma capacidade assumida como pronta.
Cada célula física tem um único responsável, sem duplicação por links direcionais
ou conectores sobrepostos. Transferências entre domínios conservam pessoa e ocupação, com
solicitação/reserva no estado. O link conhece seu contexto local, mas fronteiras,
visão para trechos vizinhos e transferências exigem informações versionadas dos
domínios adjacentes; não presumir conhecimento global instantâneo.

A leitura, decisão e resolução usam versões explícitas do ciclo espacial. Entrada,
movimento, prisão, saída e publicação de presença precisam concordar sobre a versão
em que têm efeito. Não inserir uma barreira por pessoa no Time Manager; fechar o
passo no link/domínio espacial responsável e preservar o contrato normal dos eventos HTC.
Fora do protesto, manter a mobilidade urbana existente. Dentro dele, o passo local
é independente do modo MICRO/MESO dos veículos. Publicações para vias usam
ocupação efetiva da superfície, inclusive bloqueios parciais, e não só o estado social.

Primeiro cenário proposto: rua sintética não toroidal, com largura explícita,
duas saídas e uma esquina na geometria da rede. Comparar passagem livre, bloqueio
parcial e contenção, usando a mesma geometria para os quatro perfis.

### Cruzamentos, fuga e bloqueio policial

Divisão de responsabilidade acordada: link controla movimento/ocupação de seu
trecho; node coordena ocupação/movimento da superfície compartilhada do cruzamento;
conectores descrevem percursos. Integrar a trajetória MICRO existente sem um
segundo cálculo independente para o mesmo veículo. Não manter vários registros
autoritativos de uma mesma célula só por ela ser atravessada por diferentes conectores.

Fluxo de passagem acordado:

1. Ao alcançar o limite do link, o agente solicita entrada no cruzamento.
2. O node permite ingresso conforme espaço e passagem disponíveis.
3. O agente percorre a superfície compartilhada sob responsabilidade do node.
4. A entrada aceita no próximo link permite transferir responsabilidade para ele.

Enquanto aguarda, conservar ocupação no domínio atual. As transferências não
podem apagar ou duplicar pessoas, veículos ou área física. A ocupação no cruzamento
pode afetar vários acessos; manifestantes, policiais, pedestres e veículos interagem
com a mesma superfície, respeitando suas pegadas e restrições.

Decisão do pesquisador em 2026-12-15: cada veículo pertence inteiramente a um
domínio. A transferência aceita troca ocupação e responsabilidade de uma vez;
enquanto não for aceita, conserva a origem. Não modelar caudas ou ocupação
simultânea entre Link e Node. Detalhes ainda abertos: reserva na entrada,
disponibilidade de saída, prevenção de bloqueio mútuo e prioridade/desempate.
Respostas e transferência devem preservar os contratos de sincronização HTC;
não introduzir espera circular entre link de origem, node e link de destino.

Diretriz discutida com o pesquisador: cruzamentos também podem ter superfície
ocupável. Proposta incremental: um polígono de cruzamento com células e capacidade,
conectado às superfícies das ruas incidentes. O node permanece como referência
topológica; a área do cruzamento representa onde as pessoas realmente estão.
Recortar as superfícies das ruas no limite desse polígono evita contar duas vezes
a mesma área. Começar com cruzamento sintético simples; geometrias complexas e
ilhas/refúgios podem vir depois, sem mudar o contrato de ocupação.

O HAR representa fuga explicitamente pelo estado `retreat`, com deslocamento para
longe da polícia e consumo de energia. Medo confirmado pode provocar retirada;
cerco ou medo confirmado com energia negativa podem levar de retirada a violento,
conforme a ordem dos ramos do algoritmo 1. Se o medo confirmado desaparece,
a pessoa em retirada pode voltar ao estado pacífico. O modelo Lemos deste PDF
não tem estado explícito de fuga: quiet/active/fighting/jailed. Epstein também
não tem a retirada física como estado da regra social implementada. O retorno
ao plano urbano no HTC não equivale à fuga emocional do HAR.

Bloqueio policial faz parte do escopo de implementação. Representar por geometria
ou segmentos de controle associados à formação, com extensão, permeabilidade e
intervalo de vigência. A restrição pode reduzir a passagem ou fechá-la; não excluir
uma célula inteira apenas pela presença de um policial. Resolver quando a pessoa
pode atravessar, observando posição dos policiais e regras da formação.

Separar três consultas: passagem efetivamente disponível, bloqueio que o indivíduo
percebe e teste de cerco do HAR (três de quatro direções cardeais obstruídas por
polícia ou paredes). Não substituir o último por 'nenhuma rota encontrada': uma
rota pode existir mesmo quando o critério local do artigo caracteriza cerco.
Planejamento de fuga usa saídas alcançáveis e obstáculos conhecidos/percebidos;
não fornece conhecimento global perfeito das posições policiais por padrão.

Incremento espacial mínimo: rua + cruzamento simples + saídas. Em seguida,
bloqueio de um acesso, bloqueio parcial e contenção das saídas. Verificar que
manifestantes não atravessam a formação quando ela está fechada, não desaparecem
ao atingir uma saída bloqueada e podem escoar quando uma passagem é aberta.
No HAR/HARLemos, medir retiradas, tentativas frustradas e transições por cerco;
em Epstein/Lemos, o bloqueio tem efeito espacial, sem acrescentar silenciosamente
as transições emocionais do HAR.

Critérios de aceite espacial:

- Conservação de pessoas/vagas em entradas, movimentos concorrentes e saídas;
  capacidade respeitada, incluindo policiais; eventos duplicados não duplicam ocupação.
- Links próximos sem visada na geometria da rede não produzem percepção automática;
  esquinas, cruzamentos abertos e limites de alcance têm casos de teste próprios.
- Sem ligação toroidal, travessia de paredes ou salto sobre células bloqueadas.
- Medir sensibilidade à dimensão da célula, que nesta versão altera a densidade
  máxima teórica por permitir uma pessoa por célula.
- Relatórios de célula, densidade, fila, visibilidade e ocupação viária permitem
  verificar os resultados sem depender apenas de uma animação.

## Lemos: regras a preservar

Contagens exclusivas q (quiet), a (active), f (fighting), j (jailed), com
N = q + a + f + j na população de referência. Na política local, explicitar
quem é visível, inclusão do observador e como se contam presos fora do espaço.
Esse último detalhe precisa de confirmação com a implementação de referência.

Transcrição das equações 6–12, conferida visualmente no PDF:

```text
Lleg = Lconsent = q / N
S = 1 - exp(-(ln(2)/2) * floor(N / (a + f + j + 1)))
Ljust = 0.5 * (1 - (a + f)/N) + 0.5 * S
Lwa = L0 * (0.25 * (Lleg + Lconsent) + 0.5 * Ljust)
Lgm = L0 * cbrt(Lleg * Ljust * Lconsent)
Lss = L0 * S
Lj = L0 * Ljust
```

O piso é essencial: o suporte cai em degraus. Não substituir por uma função
contínua. N=0 exige uma política explícita, inclusive antes da primeira adesão:
não avaliar divisões por zero nem rejeitar automaticamente todo cenário que
começa sem participantes. O contrato técnico inicial conserva último valor global
válido ou L0 quando ainda não existe valor. No modo local, observar somente
presenças aplicáveis, incluindo o observador elegível, com fallback L0 se vazio;
não projetar capturados/retidos globais como pessoas visíveis. Validar o tratamento
como política explícita da adaptação. Legitimidade pode diferir de L0
mesmo no estado inicial, conforme função e população.

`None` usa L0; `Global` usa contagens globais; `Agents` usa contagens percebidas
pelo indivíduo. A regra de ativação usa H(1-Lp) - RP > T e a probabilidade da
equação 2, com piso e inclusão do próprio observador como candidato ativo.
Confronto imobiliza cidadão e policial por Fd ciclos, seguido da prisão por J.
Policial ocupado não inicia outro confronto; Fd=0 permite prisão imediata.
Definir a discretização de J e o tratamento de duração zero, incompatível com
o mínimo atual de um tick, antes de alegar reprodução do artigo.

## HAR: regras a preservar e lacunas

Estado em 2026-12-16: o [runtime opcional](CIVIL_HAR_RUNTIME.md) já integra o núcleo, os eventos policiais suportados, equipes/captura, [boids e contágio por presença](CIVIL_HAR_SOCIAL.md), fuga local e [ataques/objetos danificáveis](CIVIL_HAR_ATTACK.md) em ambos os namespaces. As regras abaixo continuam como referência de desenho; sua listagem não indica ausência de implementação. Navegação das ações HAR entre domínios, composição HAR+Lemos e reprodução quantitativa permanecem trabalhos distintos. [Revalidação](validation/civil-har-completion-review-20261216.json).

- Implementar algoritmo 1 respeitando a ordem dos ramos, histerese do limiar
  (metade do limiar para retornar a pacífico) e memória de tentativa de retirada.
- f(x) = 1 - 0.5 |x| para x<0; f(x)=1 nos demais casos.
- Usar a tabela 1 de eventos/emissões emocionais condicionada ao estado.
  Contágio de medo confirmado vira medo para o observador violento, conforme texto.
- Atualizar atitude por policial com kL(1-neuroticismo)(nPos-nNeg)(1-|liking|)h;
  a atitude policial agregada é a média dos policiais encontrados, não só dos visíveis.
- Energia não recarrega; fugir e atacar consomem energia. Estado violento sem
  energia não executa ataque. O algoritmo usa E<0 em uma transição: saturar
  silenciosamente a energia em zero alteraria a regra.
- Movimento pacífico por boids; retirada física, seleção de alvo, ataques e objetos
  danificáveis exigem uma camada espacial local, conectada ao grafo urbano.
- Equipes mantêm formação e criam equipes de captura; contribuição cooperativa
  acumula resistência, com abandono quando o policial se afasta da formação.

Parâmetros de referência: passo de 1 s, duração de 3 h, 200 manifestantes,
10/20/30/40 policiais; praça toroidal 80x80 m e rua 50x20 m com contenção;
visão 7 m, incursão abaixo de 2,1 m, separação/captura 0,5 m, Tv=1,
kL=8,5e-4; G, R e neuroticismo uniformes em [0,1].

Na revisão de 2026-12-15 foi localizado código VEP do autor identificado como
JFSMA 2025, com diferenças frente ao PDF HAR 2024. Ver a matriz de divergências
na [revisão de viabilidade](CIVIL_PLANNING_REVIEW.md). Não tratá-lo como confirmação
automática de uma versão executável idêntica ao artigo fornecido.
Antes de fechar reprodução: conferir essa correspondência e a formulação BEN para
contágio, atualização/extinção das crenças, percepção de equipes e parâmetros não
completamente especificados no PDF. Há erro textual aparente na definição de
nNeg (repete 'positive'); documentar a interpretação. Resolver denominador de
distância zero na utilidade de alvo e verificar fórmula de risco de prisão usada.
Esses detalhes não devem ser inventados e apresentados como regras do artigo.

## Composição: hipótese para discutir

Proposta: preservar o HAR, substituindo apenas G fixo por H(1-Lp(t)).
Atitude em relação aos policiais e legitimidade do governo continuam variáveis
distintas; nenhuma é cópia da outra. A composição cria dois caminhos de feedback,
por legitimidade e por atitude, cuja interação deve ser medida por ablação.

Inicialização de referência acordada: seguir Lemos para H, amostrando hardship
individual uma vez de U(0,1), preservado durante a execução. Calcular G em cada
avaliação como H*(1-Lp), em vez de amostrar adicionalmente o G fixo do HAR no perfil
combinado. O HAR isolado conserva sua própria inicialização. A aversão R também
é U(0,1) nos dois artigos, e permanece o mesmo traço individual já compartilhado
com a adesão. Usar sementes reproduzíveis; não inferir correlações entre traços
que os modelos não especificam.

Lemos usa H e R uniformes na tabela IV e experimenta L0=0,85, 0,87 e 0,89 na
seção 4. Manter esses valores de legitimidade de referência configuráveis e
disponíveis como pontos de partida experimentais; não escolher um deles como
default universal por esta decisão. Separar L0 do Lp efetivo: com feedback,
Lp inicial depende da função, do modo e da população inicial usada nas contagens.
No modo de legitimidade fixa, Lp=L0 e, por exemplo, L0=0,85 limita G a [0,0,15].
Essa distribuição difere do G uniforme em [0,1] do HAR isolado; registrar a
diferença nos experimentos e distinguir efeito de inicialização e feedback.

Reutilizar G(t) em todas as condições HAR que consultam agravo, incluindo a
transição de retorno ao pacífico, sem acrescentar termo separado de legitimidade
às demais equações. Preservar emoções, atitude perante policiais, energia, fuga
e captura do HAR. O mapeamento para contagens Lemos permanece uma escolha de
composição a explicitar, não uma mudança automática dos estados HAR.

O mapeamento de HAR para q/a/f/j é uma hipótese de composição: manifestação pacífica
não implica consentimento ao governo e retirada não implica quietude política.

Correspondência inicial acordada para alimentar exclusivamente as funções de
legitimidade de Lemos na composição:

| Condição HAR | Categoria de contagem Lemos |
|---|---|
| Pacífico, sem captura em curso | quiet |
| Violento, sem captura em curso | active |
| Captura efetivamente em curso | fighting |
| Capturado e removido do protesto | jailed |

Esse é um mapeamento operacional da composição HTC, não equivalência conceitual
demonstrada pelos artigos. Categorias exclusivas: captura em curso prevalece
sobre comportamento pacífico/violento para essa contagem; captura concluída não
permanece simultaneamente em fighting. Despachar uma equipe não significa,
por si só, captura efetivamente em curso. O evento que marca início/fim dessa
condição ainda deve ser fixado no protocolo HAR.

Não aplicar as categorias derivadas à seleção de alvos ou às transições HAR.
Em particular, active nesta tabela é uma entrada das funções de legitimidade,
não uma ordem de prisão conforme a regra C de Epstein. A política configurável
de população e a retenção de capturados são descritas abaixo; não desaparecer
com a contribuição apenas por remover o agente do espaço nem reinseri-lo
automaticamente contrariando o HAR.

Tratamento de retreat posteriormente acordado: distribuir sua contribuição entre
active e quiet com peso alpha configurável em [0,1], usando 0,5 como referência
experimental inicial. Não alterar o estado retreat do HAR nem suas condições
de prisão por essa distribuição. Para contagens exclusivas, primeiro separar
capturas em curso e capturados removidos; depois classificar os demais por
comportamento pacífico, violento ou em fuga.

```text
r = numero em retreat, sem captura em curso
aEfetivo = numero violentos, sem captura em curso + alpha * r
qEfetivo = numero pacificos, sem captura em curso + (1 - alpha) * r
N = qEfetivo + aEfetivo + f + j
```

As duas contribuições de uma pessoa em fuga somam 1: conservar a população de
referência, sem duplicação. f e j permanecem categorias exclusivas de captura
em curso e captura concluída/remoção. O mapeamento para contagens ponderadas
serve somente à legitimidade da composição, não à fórmula de risco de prisão
HAR, seleção de alvos ou publicação de ocupação física.

alpha=0 corresponde à contribuição integral de fuga para quiet; alpha=1, para
active; alpha=0,5 distribui igualmente. Variar o parâmetro nos experimentos.
Não sortear a categoria nem criar meio agente físico: são pesos de agregação.
As funções de Lemos recebem qEfetivo e aEfetivo como contagens reais ponderadas,
sem arredondá-las para inteiros. Preservar os pisos explicitamente presentes
nas funções originais de legitimidade. Por não linearidade e pisos, ponderar
contagens não equivale a calcular a média dos resultados de legitimidade nos
dois extremos. Verificar numericamente os limites e a sensibilidade a alpha.

Essa ponderação é uma extensão explícita de HARLemos; Lemos isolado mantém as
contagens originais inteiras. A política de população de referência é configurável
conforme a definição abaixo, independentemente da escolha de alpha.

### População de referência da legitimidade na composição

Foi acordado manter a política configurável e adotar como referência inicial as
pessoas vinculadas à manifestação, incluindo capturados removidos do espaço.
Policiais e pedestres sem participação não entram nessa população. Não usar
automaticamente toda a cidade como denominador nem perder a contribuição de j
apenas porque a captura removeu fisicamente a pessoa do protesto.

O tratamento de quem encerra voluntariamente a participação será configurável:
remover da população de referência ou manter representado até o fim da
manifestação. Nenhum desses dois modos foi escolhido como default. A política
efetiva deve acompanhar os resultados experimentais, pois muda a legitimidade
mesmo mantendo iguais as regras individuais.

Regra acordada para a opção de retenção após saída voluntária: conservar a última
contribuição conhecida ao cálculo global até o encerramento. Isso não transforma
a pessoa em quiet nem implica recuperação de apoio ao governo. Ao encerrar sua
presença no espaço do protesto, ela deixa de ocupar suas células e de atualizar
comportamento nesse espaço; o registro retido não representa um agente fantasma
visível, um alvo de captura ou um ocupante viário.

Se voltar, substituir a contribuição retida pelo estado atual sem duplicar a
pessoa. Conservar sua identidade e os pesos da contribuição registrada; detalhes
de eventual mudança de alpha durante uma execução ainda devem ser definidos.
Na opção de exclusão, retirar a pessoa de N e do numerador correspondente.
Preservar N=qEfetivo+aEfetivo+f+j em cada fotografia consistente. A inclusão no
conjunto de referência permanece separada de presença física, ocupação viária
e participação corrente. Ainda explicitar o evento que efetiva a saída diante
de intenção de sair, deslocamento e fronteiras da área.

Instante de vinculação acordado: a pessoa entra na população de referência quando
a adesão é aceita e começa a participar da dinâmica civil, inclusive durante
o deslocamento até a manifestação. Não esperar a chegada para esse vínculo.
Para previamente mobilizados, usar o início previsto de sua participação, não
o início universal da simulação. Presença, ocupação e alcance das interações
continuam determinados pela localização real, sem publicação antecipada no destino.

Ainda detalhar o modo individual/local para capturados fora do espaço e o evento
que efetiva o encerramento do vínculo diante de intenção de saída e viagem de
retorno. Retenção global de capturados ou de quem saiu não os torna automaticamente
visíveis a todos. Essas opções são da adaptação/composição urbana; a política
original do Lemos separado deve continuar identificável e selecionável.

Foi acordado separar participação, comportamento e condição física. Após revisão
de escopo, adiar o termo específico de participação pacífica e priorizar o encaixe
das funções originais de legitimidade dinâmica de Lemos. O mapeamento acima ainda
precisa de validação, definição de população e eventos de captura; não habilitar
a composição com esses detalhes implícitos. Se o encaixe exigir nova fórmula, explicitar a necessidade
antes de acrescentá-la. Avaliar depois a influência ampliada da participação pacífica.

## Tempo, execução e integração

### Modos de legitimidade e ordem dos experimentos

Foi acordado manter configuráveis os três modos de legitimidade de Lemos,
disponíveis também para a composição conforme as regras de população discutidas:

- Fixa (`None`): Lp=L0, sem feedback endógeno.
- Dinâmica global (`Global`): calcular pelas contagens globais da população de
  referência vinculada à manifestação.
- Dinâmica individual (`Agents`): calcular pelas contagens percebidas localmente
  por cada indivíduo, respeitando alcance e oclusão no espaço urbano.

Iniciar os experimentos pela dinâmica global, aproveitando o compartilhamento
de informações existente. Isso é ordem de avaliação, não retirada do modo
individual do escopo nem escolha de uma das quatro funções de agregação.
Comparar posteriormente com o modo individual; percepção visual local não
equivale a leitura automática das contagens globais. Ainda definir as contagens
locais de capturados removidos e de pessoas retidas apenas no registro global.

Foi acordado implementar e manter selecionáveis as quatro funções de legitimidade
de Lemos: WeightedAverage, GeometricMean, SystemSupport e Justification.
Começar a análise por Global + WeightedAverage, preservando a fórmula e os pesos
do artigo. Essa ordem de análise não posterga as outras funções para fora do
escopo de implementação nem modifica sua formulação. Comparar depois as funções
mantendo as demais condições experimentais controladas.

### Semântica temporal

Lemos e HAR ativam agentes em ordem aleatória a cada ciclo. O HTC atual consulta
presenças anteriores ao tick; isso é uma diferença de semântica, não um detalhe
de implementação. Escolher e registrar por perfil:

- Adaptação urbana: observação de ciclo fechado anterior, decisão e efeitos para
  o próximo ciclo; reprodutível sob diferentes ordens de entrega.
- Reprodução: ordenação pseudoaleatória reproduzível com efeitos sequenciais
  visíveis no mesmo ciclo, conforme os simuladores de referência.

Não apresentar os dois modos como equivalentes. Fixar conversão ciclo/tick e
passo de integração; o intervalo civil padrão de 60 ticks não reproduz o HAR.
Cada evento espontâneo termina exatamente uma vez. Solicitações têm respostas
em todos os ramos, com correlação/idempotência; nenhuma resposta depende de
nova consulta ao solicitante. Confrontos e equipes não podem criar ciclos de espera.

Entrada e saída de uma área de protesto devem transferir a posição local para
o nó urbano correto, preservando o plano. Revisar regras de ocupação das vias:
pacíficos, violentos e pessoas em retirada têm efeitos configuráveis e separados.
Um estado de violência não implica automaticamente bloqueio viário.

## Incrementos e critérios de aceite

O [plano de execução da camada espacial](CIVIL_URBAN_SPACE_IMPLEMENTATION_PLAN.md)
detalha contratos de dados, protocolo, integração e backlog das primeiras entregas.

| Etapa | Entrega | Evidência necessária |
|---|---|---|
| 0 | Alvo urbano e HAR + Lemos confirmados; fechar mapeamentos e dados geométricos | Decisões registradas e matriz de diferenças |
| 1a | Superfícies, células, capacidade, posição e linha de visada; integrar Epstein | Rua não toroidal, oclusão, conservação e concorrência; regressão do caminho legado |
| 1b | Avaliação genérica e políticas de percepção/legitimidade | Regressão Epstein e Scheduled nos dois namespaces; perfis compartilham percepção espacial |
| 2 | Lemos independente: quatro funções, três modos, confronto | Casos numéricos de piso; exclusão de estados; Fd=0 e Fd>0; polícia ocupada; serialização |
| 3 | HAR: núcleo de emoções, crenças e transições | Todos os ramos do algoritmo/tabela; fronteiras E=0; histerese; contágio; atitudes por identidade |
| 4 | HAR: movimento sobre camada espacial comum, objetos, equipes e captura | Rua/praça não toroidal e contenção executáveis; distâncias e cerco; ausência de alvos duplicados |
| 5 | Composição selecionável | HAR isolado preservado; feedback desligado; legitimidade constante; comparação dos mapeamentos |
| 6 | Cenários, schemas, documentação e relatórios | Configuração validada; smoke MESO/MICRO e ambos namespaces; métricas exportáveis |

Schemas: atualizar fonte geradora e artefatos de `htc-scenarios`, exemplos e
catálogo de configuração. Verificar consumidores de enum/status no replay e UI.
Conservar defaults e entradas antigas; novos parâmetros inválidos falham cedo.

Avaliação científica: seeds pareadas quando as entradas compartilhadas permitirem,
múltiplas replicações e intervalos de incerteza; distinguir reprodução qualitativa
de correspondência quantitativa. Lemos: séries de q/a/f/j e legitimidade, duração
e frequência de surtos. HAR: tempos de primeira fuga/agressão/dano, prisões,
picos de violentos/retirada e mínimo da atitude média. Registrar censura quando
um primeiro evento não ocorrer no horizonte. Composição: medir separadamente
contribuições de legitimidade e emoções, mantendo população, espaço e doutrina.

## Decisões ainda abertas

1. Validar o mapeamento HAR/Lemos e detalhar a política configurável de população:
   evento de saída e contagens locais de capturados ou de quem saiu. O vínculo
   começa na adesão aceita/início da participação, inclusive em deslocamento.
   A retenção global após saída usa a última contribuição conhecida, conforme acordado.
   Influência específica da participação pacífica
   fica para evolução posterior, conforme revisão de escopo.
2. Geometria dos links/nodes, larguras e saídas; definir aproximações e visibilidade
   em curvas/cruzamentos, sem camada obrigatória de prédios.
3. Dimensão inicial da célula de uma pessoa, tratamento das bordas e pegadas de
   veículos; regra de velocidade por ocupação e análise de sensibilidade.
4. Análise inicial acordada: Global + WeightedAverage, com as quatro funções de
   Lemos implementadas e selecionáveis. Definir matriz experimental de comparação
   entre funções e modos de legitimidade.
5. Obter e conferir código original GAMA/NetLogo antes de declarar reprodução.
6. Resposta espacial a bloqueios e adesão às orientações coletivas; ainda sem
   probabilidades, prioridades ou pesos escolhidos. Gatilhos de variações policiais
   ficam para depois da preservação das regras de referência na primeira versão.
7. Conversão de ocupação física em efeitos viários e critérios de avaliação da
   mobilidade, reutilizando os eventos e o cálculo de rota existentes.
8. Parametrização da adesão: pesos, theta, distribuições, obtenção de risco/medo e
   correspondência com traços existentes; regras de continuidade e saída.
