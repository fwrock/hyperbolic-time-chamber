# Modelos civis: consolidação e revisão de viabilidade

Revisão: 2026-12-15. Escopo: leitura do código local e das referências, consolidação
dos acordos e organização do trabalho. Nenhum código executável foi alterado;
não houve build, execução de simulação ou benchmark nesta revisão.

Atualização de implementação, posterior à revisão: o pesquisador autorizou C0/C1.
A primeira entrega é o [núcleo espacial puro](CIVIL_SPATIAL_KERNEL.md), com schema,
fixture e testes próprios, sem alterações nos atores de mobilidade. Os achados
abaixo continuam descrevendo a integração existente; C2/C3 ainda não foram implementados.

Este documento é o ponto de entrada do planejamento. O
[desenho detalhado](CIVIL_ALTERNATIVE_MODELS_DESIGN.md) conserva fórmulas e exemplos;
o [plano técnico](CIVIL_URBAN_SPACE_IMPLEMENTATION_PLAN.md) organiza contratos e etapas.
Decisões do pesquisador, achados no código e propostas ainda abertas estão separados.

Após a diretriz explícita de manter civil como extensão da mobilidade, os
[contratos de extensão](CIVIL_EXTENSION_CONTRACTS.md) fecham a separação de código,
portas, autoridade e políticas iniciais. São decisões de desenho; ainda dependem
de implementação e verificação. Não interpretar a tabela de achados como capacidades
já implementadas pelo novo contrato.

## Resultado da revisão

O desenho é compatível com a organização geral do HTC, mas não é uma simples
inclusão de dois comportamentos. As extensões principais são caminhada física
resolvida por link, ocupação compartilhada dos cruzamentos, habilitação civil
de pessoas comuns e percepção em trânsito. O MICRO veicular, o protocolo de
acesso dos nodes, os eventos de restrição viária e o compartilhamento global
fornecem pontos de integração; não oferecem essas capacidades completas hoje.

É possível iniciar implementação por incrementos independentes depois de fechar
os contratos indicados abaixo. Calibração final não é condição para começar;
defaults experimentais devem ser explícitos, versionados e configuráveis.
Não há evidência nesta revisão para prometer desempenho na escala da cidade.

## Decisões fechadas

| Tema | Acordo |
|---|---|
| Perfis | Epstein preservado; Lemos separado; HAR separado; HAR + Lemos selecionável |
| Fidelidade | Preservar regras sociais/policiais dos artigos; explicitar adaptação urbana e composição |
| Espaço | Superfícies de links e nodes, sem toroidalidade e sem camada obrigatória de prédios |
| Células | Uma pessoa por célula utilizável; veículo ocupa várias segundo dimensão/orientação; tamanho determina densidade máxima teórica |
| Movimento | Pessoa mantém intenção; link resolve movimento/ocupação; node coordena superfície compartilhada; conectores representam trajetórias |
| Modularidade | Regras em model.civil; físico compartilhado neutro; hybrid/mobility recebem estado opcional e delegação fina, sem decisões por artigo |
| Visão | Alcance métrico e segmento reto contido na união das superfícies da rede; pré-cálculo por células como otimização |
| Protesto | Concentração + marcha, permanência no local ou marcha + dispersão; trajeto acordado, desvios possíveis |
| Organização | Com ou sem organizadores explícitos; sem simular amizades/redes de conhecidos |
| Público | Mobilizados iniciais definidos pelo cenário e pessoas da rotina que podem aderir; incluir demais usuários da mobilidade |
| Polícia | Planejamento prévio e resposta dinâmica; acompanhamento e bloqueios; elegibilidade/captura seguem cada artigo |
| Viaturas | Transporte de policiais, acompanhamento, bloqueio e velocidade própria; preservar identidade no embarque/desembarque |
| Informação | Reutilizar compartilhamento global; acesso depende do canal/papel, não de conhecimento universal automático |
| Vínculo civil | Começa na adesão aceita, inclusive em deslocamento; mobilizados no início previsto de participação |
| Comportamento em trânsito | Avaliação com posição real; execução física respeita modo e obrigações de mobilidade |
| Referência de legitimidade | Vinculados à manifestação, incluindo capturados removidos; excluir policiais e não participantes |
| Saída voluntária | Configurar exclusão ou retenção; na retenção global, conservar última contribuição e substituir se retornar |

### Adesão urbana

A adesão habilita participação na dinâmica civil; não equivale à ativação Epstein
nem a ataque. As condições de participação, comportamento, captura e movimento
coexistem em dimensões próprias.

```text
M = Apoio * (wG*Agravo + wE*Eficacia + wD*Disposicao) / (wG+wE+wD)

RiscoEfetivo = Padesao * AversaoAoRisco
C_sem_medo = (vK*K + vR*RiscoEfetivo) / (vK+vR)
C_com_medo = (vK*K + vR*RiscoEfetivo + vF*Medo) / (vK+vR+vF)
S = M-C

Adere se S > thetaAdesao
Participando, inicia saida se S < thetaSaida
thetaSaida < thetaAdesao; entre os limiares, manter decisao anterior
```

Eficácia é fixa por pessoa/causa; disposição é fixa por pessoa, distinta de energia
e disponibilidade. Agravo vem do perfil; não criar insatisfação duplicada.
Aversão R é compartilhada com o modelo, e tolerância é 1-R. Padesao e o risco
da decisão comportamental são avaliações distintas. Medo explícito na adesão
somente em HAR/HARLemos; sua tradução para escore ainda está aberta.

```text
Padesao = min(1, P0 + DeltaCondicoes + DeltaMemoria)
TempoPretendido = M * max(0, FimPrevistoConhecido - ChegadaEstimada)
K = maior importancia entre atividades atual/proxima afetadas, ou 0 se nenhuma
```

Pesos configuráveis, positivos nos termos usados pelas médias e não negativos
nas contribuições de risco. Importância fixa por atividade/pessoa. Usar estimativa
barata de viagem quando disponível, sem novo atraso somado ao já representado.
Risco usa condições conhecidas e memória calculada nas reavaliações; republicação
não é novo incidente. Manifestação tem intervalo planejado e término efetivo distinto.

Reavaliar ao descobrir o protesto, terminar atividade, conhecer mudança relevante
de risco/bloqueio/horário ou atingir o prazo individual. Prolongamento repete a
mesma avaliação com valores e compromissos prospectivos atualizados. Não contar
novamente viagem já realizada; fuga HAR continua independente da adesão.

Referência experimental para thetaAdesao: 0,1. thetaSaida=0,05 aparece somente
nos exemplos ilustrativos; não é default acordado. Não transferir a calibração
de Epstein para a fórmula ampliada apenas pela mesma faixa numérica.

### Lemos e composição

Implementar as quatro funções de Lemos e os modos None/Global/Agents. Começar
a análise por Global + WeightedAverage, com pesos do artigo. HAR isolado conserva
G fixo; HARLemos usa H amostrado uma vez de U(0,1) e G(t)=H*(1-Lp(t)) em todas
as condições HAR que usam agravo. H e R seguem a inicialização de referência;
L0=0,85/0,87/0,89 são pontos de partida configuráveis discutidos.

| Condição HAR, após separar captura | Contagem para legitimidade da composição |
|---|---|
| Pacífico | quiet |
| Violento | active |
| Captura efetivamente em curso | fighting |
| Capturado removido | jailed |
| Retreat, sem captura em curso | alpha para active, 1-alpha para quiet |

alpha configurável em [0,1], referência inicial 0,5. Contagens ponderadas conservam
N=q+a+f+j; não arredondar antes das funções nem remover seus pisos. O mapeamento
não altera alvos policiais, risco de prisão, ocupação física ou transições HAR.
Influência adicional específica da participação pacífica fica para evolução futura.

## Achados de viabilidade no código

| Área | Evidência local | Consequência para o plano |
|---|---|---|
| Geometria | [LinkState](../src/main/scala/model/hybrid/entity/state/LinkState.scala), [NodeState](../src/main/scala/model/hybrid/entity/state/NodeState.scala), [EdgeGraph](../src/main/scala/model/hybrid/entity/state/model/EdgeGraph.scala) | Links têm comprimento/faixas, nodes coordenadas; não há polígono geral de rua/cruzamento nesses contratos |
| Larguras | [LaneConfig](../src/main/scala/model/hybrid/entity/state/model/LaneConfig.scala), [SidewalkConfig](../src/main/scala/model/hybrid/entity/state/model/SidewalkConfig.scala) | Há largura por faixa e calçada/gap; aproveitar quando configuradas e explicitar fallback para faixas sem configuração |
| Conectores | [JunctionGeometry](../src/main/scala/model/hybrid/entity/state/model/JunctionGeometry.scala) | Shape métrico descreve trajetória de conector, não polígono compartilhado do cruzamento nem forma geral dos links |
| Caminhada | [PersonWalkingTripHandler](../src/main/scala/model/hybrid/support/person/PersonWalkingTripHandler.scala), [TripExecutionState](../src/main/scala/model/hybrid/entity/state/TripExecutionState.scala) | Caminhada mesoscópica calcula rota/distância/chegada a 1,4 m/s; não registra pedestres em células dos links |
| MICRO | [LinkMicroSimulationHandler](../src/main/scala/model/hybrid/support/link/LinkMicroSimulationHandler.scala), [VehicleInLane](../src/main/scala/model/hybrid/entity/state/model/VehicleInLane.scala) | Movimento veicular local por faixa já existe; posição/comprimento não fornecem sozinhos largura/orientação/pegada bidimensional |
| Node | [NodeEventHandler](../src/main/scala/model/hybrid/support/node/NodeEventHandler.scala) | Coordena sinais, capacidade, filas, conflitos e admissões; o movimento dentro dos conectores continua nos links conectores |
| Fronteiras | [MicroBoundarySnapshot](../src/main/scala/model/hybrid/entity/state/model/MicroBoundarySnapshot.scala) | Histórico mantém dois ticks e consultas anteriores ao tick; reutilizar padrão temporal, não chamar isso de histórico arbitrário |
| Civil atual | [CivilianHandler](../src/main/scala/model/civil/support/CivilianHandler.scala), [Civilian adapter](../src/main/scala/model/civil/coupling/mobility/hybrid/Civilian.scala) | Avalia em oportunidades de atividade; active pode iniciar excursão; separar ingresso urbano, decisão social e execução em trânsito |
| Pessoas comuns | [Person](../src/main/scala/model/hybrid/actor/Person.scala), [bindings](../src/main/scala/model/hybrid/HybridModelBindings.scala) | Caminho civil está nos adaptadores Civilian; decidir habilitação por estado/hook ou classe elegível desde carga, sem trocar/duplicar ator em runtime |
| Atividades | [PlanElement](../src/main/scala/model/hybrid/entity/state/plan/PlanElement.scala) | Activity tem tipo, nó e endTime; importância por instância ainda não existe nesse contrato |
| Percepção | [CivilNeighborhood](../src/main/scala/model/civil/support/CivilNeighborhood.scala) | Usa nós e presença estacionária anterior ao tick; não é percepção geométrica nem em trânsito |
| Efeitos viários | [CivilRoadCoupling](../src/main/scala/model/civil/support/CivilRoadCoupling.scala), [CivilProtestCoupling](../src/main/scala/model/civil/support/CivilProtestCoupling.scala) | Eventos reaproveitáveis, contagens atuais ligadas a nós/presença; protest count atual filtra Active, não toda ocupação |
| Estimativas | [GPSUtil](../src/main/scala/model/hybrid/util/GPSUtil.scala) | Caminhada tem cache de rotas e busca estática (useDynamicWeights=false); não há API garantida de ETA pedestre dinâmica O(1) |
| Compartilhamento | [SharedData](../src/main/scala/core/shared/SharedData.scala), [SharedSession](../src/main/scala/core/shared/SharedSession.scala) | Valor versionado por run/publicador com tick; get retorna réplica mais recente, sem seleção automática por tick de leitura |
| Relógio | [SimulationClock](../src/main/scala/core/util/SimulationClock.scala) | Conversão segundos/ticks existe; relógio fracionário hoje restringe fontes a veículos/links/nodes/sinais MICRO, excluindo Person/Civilian |

Inspecionados também os caminhos correspondentes em `model.mobility`; os dois
namespaces precisam da mesma definição de contrato e regressão. Há alterações
preexistentes em fontes de mobilidade no workspace; elas não foram revertidas
nem editadas nesta revisão.

### Pontos que precisam de contrato antes do incremento correspondente

| ID | Pendência necessária | Fechar antes de |
|---|---|---|
| P1 | Derivar geometria métrica/IDs físicos de links direcionais e nodes; dimensões de célula, bordas, largura de veículos e pegadas | Dados e ocupação física |
| P2 | Integrar autoridade do node e integrador dos links conectores com uma só resolução por veículo, sem cópias de células | Cruzamento compartilhado |
| P3 | Entrada/saída, reservas, transferência atômica do veículo inteiro, cancelamentos e decisão reproduzível de conflitos | Transferências físicas |
| P4 | Caminhada controlada por link, estratégia do pedestre, cadência física/social e conversão de tempo; definir comportamento MESO/fora da área | Movimento de pessoas |
| P5 | Elegibilidade/habilitação civil sem trocar ator; vínculo, planos, importância da atividade, continuidade e compromissos perdidos | Adesão de pessoas comuns |
| P6 | Origem/cache/validade do ETA; política quando ausente; intervalo mínimo de prorrogação e atualização de duração | Avaliação de agenda |
| P7 | Fotografia de contagens por ciclo; agregador de legitimidade e publicação; versão que cada leitor pode consumir | Feedback global |
| P8 | N=0, ingresso/saída, capturas e retenção global; contagens locais de capturados/retidos | Legitimidade correspondente |
| P9 | Completar semântica HAR/BEN contra PDF e código versionado; escore de medo para adesão; alvos, energia e contágio | Perfil HAR/composição |
| P10 | Mapeamento de ocupação real para restrições/faixas/movimentos sem dupla contabilização ou dois controladores de bloqueio | Impacto viário |

Propostas a avaliar, não decisões novas: para N=0 usar L0/último valor definido
em vez de dividir por zero; ETA inicialmente por rota já conhecida/cache estático
com limitações declaradas; invariantes em cenários sintéticos antes de importação
de rua real. Não rejeitar toda simulação só porque antes da adesão N é zero.

### Encaminhamento técnico após consolidação

Os contratos de extensão adotam as seguintes soluções iniciais. Isso substitui
o status de proposta das políticas N=0/ETA no parágrafo anterior; a leitura
estática e as pendências de comprovação continuam válidas.

| Pendências | Contrato adotado | Validação ainda necessária |
|---|---|---|
| P1 | Dados métricos de extensão, células esparsas e inteiras, tabela única de domínio físico | Casos reais de largura/forma e perda de área de borda |
| P2–P3 | Node arbitra ocupação; conector continua integrando veículo; admissão/confirmação e transferência integral com revisão, sem cauda | Protótipo de transferência, concorrência, filas e nenhum ciclo de espera |
| P4 | Handler físico neutro executado no ator; intenção civil separada; relógio externo inicial de 1 s | Caminhada física, interoperabilidade MICRO/MESO e capacidades aceitas |
| P5 | Elegíveis carregados no adaptador Civilian, identidade preservada; importância associada à ocorrência original da atividade | Carga/schema, planos interrompidos, retenção e dois namespaces |
| P6 | Cache/estimativa fornecida pelo cenário; ausência barata retorna Deferred(MissingETA) | Validade/invalidação e custo efetivo do cache; não confundir com nova API já disponível |
| P7 | Legitimidade por versão fechada; leitura exige tick/revisão; fallback por pedido correlacionado | Fechamento temporal/replay e atraso de réplica nos runtimes suportados |
| P8 | N global vazio conserva último valor válido ou L0; ausentes do espaço não viram visíveis locais | Casos numéricos e ligação aos eventos de captura/saída |
| P9 | HAR 2024 como referência; divergências de código posterior explicitadas | Tradução BEN/medo e demais detalhes do artigo antes do perfil HAR |
| P10 | Identidade de origem e handler físico único; eventos existentes traduzem restrições/efeitos | Não duplicar impedimento nem atraso ao combinar célula, MICRO e roteamento |

Limiares/pesos e dimensão numérica da célula continuam configuráveis. A criação
de `model.spatial` é organização compartilhada dentro do projeto, não novo namespace
de runtime ou framework de plugins. O civil não deve virar uma sequência de
condicionais em Person/Link/Node para cada modelo social.

Uma fotografia global consistente exige fechar contagens, não apenas ler o valor
mais novo da réplica. O padrão atual de decisão do node usa pedidos anteriores
ao tick, wake posterior e ordem determinística; é um ponto de partida. Confirmar
o protocolo em cada runtime suportado, sem esperar indefinidamente todos os agentes
nem introduzir ciclo link -> node -> destino -> origem para responder.

## Conferência das referências

### HAR 2024 e código relacionado

Fonte principal: PDF local `/home/dean/Downloads/HAR2024 (1).pdf`, seções 3–4.
Foi localizado o [repositório VEP de Rosenberger](https://github.com/julien-rsbrg/ModelViolenceEmergenceInProtests),
consultado no commit `15b38bf462bdfaea4921e01a25e633e708b02bcf`.
O [README](https://github.com/julien-rsbrg/ModelViolenceEmergenceInProtests/blob/15b38bf462bdfaea4921e01a25e633e708b02bcf/README.md)
identifica a apresentação JFSMA 2025. Não foi confirmada uma tag/versão correspondente
ao PDF HAR 2024. Não misturar parâmetros dessas versões como se fossem idênticas.

Diferenças verificadas diretamente, sem depender de alegações de reimplementações:

| Tema | HAR 2024 fornecido | Código VEP consultado |
|---|---|---|
| Intensidade afetiva na transição | Algoritmo 1 usa existência de fearConfirmed | [rioter.gaml](https://github.com/julien-rsbrg/ModelViolenceEmergenceInProtests/blob/15b38bf462bdfaea4921e01a25e633e708b02bcf/models/citizen/rioter.gaml#L697) usa felt_negative_emotions > retreat_threshold |
| Retirada para violento | Medo confirmado com E<0, ou surrounded | [rioter.gaml](https://github.com/julien-rsbrg/ModelViolenceEmergenceInProtests/blob/15b38bf462bdfaea4921e01a25e633e708b02bcf/models/citizen/rioter.gaml#L737) usa condição de agravo/risco modulada por surrounded e energia positiva |
| kL | Seção 4.2: 8,5e-4 | [experimento manual](https://github.com/julien-rsbrg/ModelViolenceEmergenceInProtests/blob/15b38bf462bdfaea4921e01a25e633e708b02bcf/simulations/simulations_kettling/simulation_kettling_manual.gaml#L234) define 0,0017 |
| Vida emocional | Texto adapta BEN para emoção durar durante evento causador | [experimento manual](https://github.com/julien-rsbrg/ModelViolenceEmergenceInProtests/blob/15b38bf462bdfaea4921e01a25e633e708b02bcf/simulations/simulations_kettling/simulation_kettling_manual.gaml#L250) configura decay=step/4; verificar persistência/renovação antes de portar |
| Ordenação | Seção 4.2 descreve embaralhamento dos agentes por passo | [common_global.gaml](https://github.com/julien-rsbrg/ModelViolenceEmergenceInProtests/blob/15b38bf462bdfaea4921e01a25e633e708b02bcf/models/common_global.gaml#L128) embaralha rioter+police_officer e depois agenda team+arrest_team |

A referência inicial continua sendo o artigo fornecido, conforme a decisão de
preservar suas regras. Código posterior serve para esclarecer mecanismos, com
divergências identificadas; adotar uma divergência exige decisão explícita, não
um ajuste silencioso. Registrar perfil/versão antes de alegar reprodução.

A [documentação BEN 1.9.3](https://gama-platform.org/wiki/1.9.3/Using-BEN-simple-bdi)
descreve estados mentais, contágio e atualização temporal, e o
[artigo BEN](https://jasss.soc.surrey.ac.uk/23/4/12.html) apresenta a arquitetura.
São referências de mecanismo; não demonstram por si só qual configuração foi
usada no HAR 2024. Não importar redes de amizade ou todas as funções BEN que o
escopo urbano não exige.

### Lemos e efeito da composição

Fonte principal: `/home/dean/Downloads/lemos2015.pdf`, equações 6–12, tabela IV e
seção 4. Conferidos H/R uniformes, T=0,1, L0=0,85/0,87/0,89 e piso nas funções
de suporte. A seção 4 informa Fd=0 nos experimentos para isolar legitimidade;
Fd>0 permanece parte do modelo, mas não deve ser apresentado como aquele ensaio.
Não foi confirmado código NetLogo versionado específico dessa publicação.

Verificação algébrica da composição: para Lp efetivo=0,85 e H em [0,1], G<=0,15.
No HAR com Tv=1 e atitude em [-1,1], f(atitude)>=0,5; com risco não negativo,
G-RP<=0,15. Portanto a transição pacífico -> violento por esse limiar não ocorre
nessa condição. Isso não exclui outros ramos de transição, como retirada/cerco,
nem prevê toda a trajetória de Lp dinâmico.

Registrar esse efeito esperado nos experimentos. Não reduzir Tv nem elevar G
silenciosamente para produzir violência. Comparar HAR original, versão com G de
Lemos e legitimidade fixa, e composição com feedback dinâmico; assim separa-se
efeito da inicialização do efeito do feedback.

## Primeiros incrementos e evidência de conclusão

| Ordem proposta | Entrega | Verificação necessária |
|---|---|---|
| 0 | Fixar contratos P1–P4 em exemplo mínimo de rua + cruzamento | Documento de fronteiras/autoridade, dados métricos e relógio suportado |
| 1 | Geometria/células/visão como funções independentes | Capacidade, bordas, curvas, pegadas, conservação e visada contra casos conhecidos |
| 2 | Ocupação e pedestres no link, cruzamento coordenado pelo node | Intenções persistentes, espera, transferências e nenhuma sobreposição/duplicação |
| 3 | Epstein urbano e bloqueios com eventos existentes | Mesma regra social; decisão em trânsito; regressão do legado e dois namespaces |
| 4 | Lemos independente, quatro funções e três modos | Valores numéricos, pisos, Fd=0/Fd>0, N=0 e política de população explícita |
| 5 | HAR segundo referência fechada e HARLemos | Todos os ramos, energia, contágio, captura cooperativa e alpha; ablações |
| 6 | Adesão geral, organização, viaturas e métricas integradas | Planos preservados, demanda normal, comparação com/sem protesto |

Essa ordem é proposta técnica, não autorização para iniciar código nem retirada
de funcionalidades do escopo. Fórmulas puras podem ser preparadas independentemente
da integração espacial, depois de seus contratos de entrada serem definidos.

## Parâmetros experimentais e evoluções futuras

Configuráveis sem exigir calibração final agora: pesos, limiares, L0, função/modo
de legitimidade, alpha, dimensão da célula, alcance, horários e composição inicial.
Ainda escolher função de redução da memória, obtenção de Padesao/medo e defaults
reproduzíveis; deixar um peso configurável não define o mecanismo que ele pondera.

Evoluções posteriores: influência adicional da participação pacífica, alterações
das regras policiais, eficácia/disposição dinâmicas, avanço prioritário em filas,
contramão e sinal vermelho, transporte de presos. Importação de prédios e redes
de conhecidos não são requisitos atuais. Contramão/sinal vermelho permanecem
possibilidades, sem compromisso de implementação.

Verificação desta revisão: leitura estática, fontes externas versionadas quando
disponíveis, conferência de equações/exemplos e links locais. Testes do engine e
validação científica pertencem aos incrementos de implementação, não foram executados.
