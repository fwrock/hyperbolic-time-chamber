# Plano técnico: espaço urbano para os modelos civis

Consolidado em 2026-12-15 após revisão estática do código. Não altera o runtime.
Começar pela [revisão de viabilidade e decisões](CIVIL_PLANNING_REVIEW.md);
consultar o [desenho detalhado](CIVIL_ALTERNATIVE_MODELS_DESIGN.md) para fórmulas.
Esta revisão substitui as propostas anteriores de controlador separado por área,
múltiplas pessoas por célula e geometria obrigatória de prédios.

Estado de execução: C0/C1 têm primeira implementação de contratos, geometria,
ocupação, visibilidade e fixture, documentada em [núcleo espacial](CIVIL_SPATIAL_KERNEL.md).
A primeira integração de C2 liga Person e Link nos dois namespaces para
[caminhada física em corredores exclusivos](CIVIL_SPATIAL_WALKING.md), com
validação por cenários executáveis. A parte pedestre de C3 acrescenta
transferência Link–Node–Link com reserva, confirmação, cancelamento e leitura
dos sinais existentes. O [corredor compartilhado](CIVIL_SPATIAL_SHARED_ROAD.md)
acrescenta Car/pedestre em links retos de uma faixa, com restrições por subpasso
MICRO e reserva conservadora MESO. A [transferência atômica](CIVIL_SPATIAL_ATOMIC_JUNCTION.md)
liga essa ocupação ao Node por reservas do corredor e conectores MICRO nativos.
Geometrias gerais, múltiplas faixas e outros tipos veiculares continuam pendentes;
C2/C3 não estão concluídos integralmente.

A [participação com caminhada física](CIVIL_SPATIAL_PARTICIPATION.md) conecta agora
Civilian à ida, ocupação estacionária do local e retorno nos dois namespaces.
Quem começa comprometido em participar pode partir de outro nó; quem adere durante
a simulação usa o mesmo fluxo. A rota parte do nó físico atual, e a rotina fica
preservada até o retorno. O [movimento local durante a atividade](CIVIL_SPATIAL_SITE_MOTION.md)
acrescenta intenções físicas versionadas e trajetórias explícitas, sem reiniciar
o prazo. A [percepção espacial compartilhada](CIVIL_SPATIAL_PERCEPTION.md) consulta
as posições anteriores ao tick corrente nos domínios e filtra observações civis
e candidatos policiais pela mesma API herdada de Person. As políticas sociais
HAR e a percepção durante deslocamentos continuam pendentes. O perfil
[Lemos2015 independente](CIVIL_LEMOS.md) acrescenta os três modos e as quatro
funções de legitimidade, contagens exclusivas e confronto antes da prisão,
mantendo explícitas as adaptações de tempo e custódia urbana.

A [matriz de entidades](CIVIL_MODEL_ENTITIES.md) explicita os atores existentes
e as entidades coletivas ainda necessárias para HAR. O [núcleo HAR isolado](CIVIL_HAR_CORE.md)
implementa as transições e a tabela emocional em funções puras testadas;
não é ainda um perfil executável nem substitui equipes e captura coletiva.
O [primeiro incremento das equipes](CIVIL_HAR_TEAMS.md) agora carrega PoliceTeam,
cria ArrestTeam dinamicamente pelo TM e coordena reservas/propostas a partir de
observações fornecidas. A [percepção policial nativa](CIVIL_HAR_NATIVE_PERCEPTION.md) também está ligada;
o [ciclo comportamental parcial do civil](CIVIL_HAR_RUNTIME.md) também está ligado;
a [confirmação física opcional da captura](CIVIL_HAR_CAPTURE_CONFIRMATION.md)
foi ligada ao civil, domínio e registro do ambiente. As [ordens físicas opcionais](CIVIL_HAR_POLICE_MOTION.md)
ligam agora a equipe ao movimento local dos policiais, com posição confirmada
pelo domínio como requisito para a contribuição.

Os [contratos da extensão](CIVIL_EXTENSION_CONTRACTS.md) detalham a decisão técnica
de organização: regras em model.civil, físico neutro compartilhado e apenas hooks,
subestado opcional e delegação nos namespaces de mobilidade. Os nomes de APIs deste
plano são conceituais; a arquitetura não cria um framework novo de plugins.

## Contratos acordados

| Responsável | Decisão |
|---|---|
| Pessoa | Identidade, plano, adesão, estado social e intenção de movimento |
| Link | Resolução física, posição e ocupação em seu trecho; reutilizar delegação MICRO |
| Node | Coordenação da superfície compartilhada do cruzamento |
| Conectores | Trajetórias existentes; integrar com a ocupação do node sem duplicar física |
| Ambiente civil | População vinculada, legitimidade e informação social; não segundo controlador de movimento |

Não criar ator por célula. Intenção pode permanecer válida sem mensagem a cada
célula/subpasso. O link conhece seu contexto local, não toda a cidade. Visão,
fronteiras e transferências usam informações versionadas dos domínios vizinhos.

## Geometria e ocupação

Espaço derivado dos links/nodes, em coordenadas métricas, sem toroidalidade.
Link representa corredor e node a superfície de conexão. Não exigir importação
de prédios. Links opostos não podem duplicar capacidade da mesma rua; conectores
sobrepostos não podem manter cópias independentes de células do cruzamento.

Cada célula utilizável comporta uma pessoa, incluindo policial ou pedestre comum.
Veículo ocupa várias células segundo comprimento, largura e orientação. A dimensão
física da célula é configurável e determina a densidade máxima teórica 1/área.
Apenas projetar a área total do carro não basta; validar pegada e espaço varrido.
Célula não é unidade de velocidade: um passo pode percorrer várias células.

Pendências P1 da revisão: transformação métrica, geometria do corredor, uso de
LaneConfig.width/SidewalkConfig, bordas parciais, largura dos veículos, identidade
física compartilhada e regras para giro dentro do domínio. O código atual tem
comprimento e posições por faixa, mas não toda a pegada bidimensional necessária.
O desenho inicial agora usa recurso estático métrico versionado, células esparsas
com unidade inteira e bordas insuficientes indisponíveis; ver os contratos para
tabela única de domínio. A validação geométrica do incremento continua necessária.

## Movimento e integração com MICRO/MESO

Pessoa fornece intenção; handler/estratégia do link calcula movimento efetivo,
com capacidade, obstáculos de ocupação, passagem e regras do perfil. Estratégia
pedestre não é car-following. No HAR, preservar a regra social e os componentes
boids/retirada previstos na referência, explicitando sua aplicação no corredor.
No Epstein/Lemos, adaptar deslocamento à rede sem introduzir ataques físicos.

A [caminhada física](CIVIL_SPATIAL_WALKING.md) já registra a pessoa na ocupação de Link/Node, confirma movimentos e término e preserva o plano nativo e as obrigações de viagem. Pessoas comuns usam a mesma base física sem precisar aderir ao protesto. As transferências de mobilidade conservam o corpo inteiro em um único domínio.

No HAR, [boids/contágio](CIVIL_HAR_SOCIAL.md), [fuga local](CIVIL_HAR_RETREAT.md) e [ataques/objetos](CIVIL_HAR_ATTACK.md) estão integrados nos dois namespaces. Os movimentos dessas ações permanecem dentro do domínio atual; seu planejamento entre domínios continua pendente. [Revalidação de 2026-12-16](validation/civil-har-completion-review-20261216.json).

Veículos MICRO continuam com um só integrador. A malha deve participar da resolução
quando houver conflito real: sobrepor uma projeção gráfica depois de executar o
movimento não impede atropelamento/sobreposição. Fechar como a ocupação pedestre
restringe a estratégia veicular, sem somar o mesmo bloqueio duas vezes via malha
e evento de restrição. Ainda definir aproximação para veículos MESO e retomada
de caminhada fora do trecho controlado.

## Cruzamentos e transferências

A responsabilidade acordada é link -> node -> próximo link. Porém, hoje os
conectores são links físicos e o node arbitra sinais, capacidade e conflitos.
P2 exige integrar essa arquitetura, não executar nova trajetória no node e outra
no conector. Cada posição tem uma autoridade; cada célula física, um registro.

Invariantes exigidos para P3:

- Transferência depende de aceitação de entrada; espera conserva ocupação atual.
- Nenhuma pessoa/veículo desaparece ou é duplicado.
- O veículo pertence inteiro a um único domínio; a passagem aceita transfere toda a ocupação de uma vez, sem cauda.
- Cancelamento e comandos repetidos têm resultado definido e idempotente.
- Retirar um bloqueio não remove restrição de outro responsável.
- Respostas necessárias são produzidas em todos os ramos, sem ciclo de espera.

Ainda definir reserva de saída, espaço varrido, desempate, justiça das filas e
prevenção de bloqueio mútuo. Não assumir que garantir uma vaga no próximo domínio
significa que toda a trajetória até ela está disponível.

## Protocolo e tempo: proposta para fechar antes da integração

| Operação conceitual | Resultado/obrigação |
|---|---|
| Registro/entrada no domínio | Aceitação com posição/versão ou rejeição preservando estado de origem |
| Atualização de intenção | Versão, vigência e substituição/cancelamento explícitos |
| Observação | Fotografia compatível com tick/ciclo, ou indisponibilidade tipada |
| Movimento resolvido | Atualiza autoridade física e cópia confirmada na pessoa |
| Transferência | Correlacionada com origem/destino e ocupação ainda existente |
| Bloqueio | Responsável, revisão, vigência e efeito físico separados de notícia/percepção |

São contratos de projeto, não novas APIs já implementadas. Não criar uma espera
obrigatória em todo comando: distinguir envio sem resposta necessária de operação
cuja consistência exige confirmação. Se houver ack de registro, ele não significa
movimento concluído. Não suspender um evento até outro ciclo sem necessidade.

Comandos/versionamento, retenção de resultados, fechamento do lote e disparo de
wakes ainda precisam de definição. Reaproveitar requestInteraction/replyInteraction,
ordenação causal e o padrão de decisão posterior de NodeEventHandler. Não depender
de ordem de chegada em mailbox nem adicionar watchdog para esconder resposta ausente.

Separar tempo físico, ciclo social dos artigos e marcos de adesão. SimulationClock
converte segundos/ticks, mas relógio fracionário não suporta Person/Civilian hoje.
Configuração inicial de integração definida: tick externo de 1 segundo, sem
ampliar whitelist; passo físico local subdivide o intervalo quando suportado.
Validar combinações MICRO/MESO e recursos que exigem um passo físico por tick,
sem presumir que todos são compatíveis com o cenário inicial.

## Visibilidade

Regra acordada: distância dentro do alcance e segmento reto entre posições contido
na união das superfícies de links/nodes. Conectividade de rota não basta. A rede
é uma aproximação de visibilidade, sem reconstrução de prédios. Restrições opacas
explícitas podem acrescentar oclusão; bloqueio de passagem não implica opacidade.

Pré-calcular relações entre células, mas distinguir visada de centros e posições
reais em esquinas/bordas. Leituras de links vizinhos usam fotografia temporal
compatível; compartilhar geometria estática não autoriza acesso concorrente ao
estado mutável de outro ator. Definir tratamento de posição embarcada. Não presumir
oclusão entre pessoas na primeira versão.

## Adesão e dados globais

Habilitar dinâmica civil sem trocar identidade ou duplicar Person; caminho atual
está nos adaptadores Civilian. Solução inicial: elegíveis carregados nesse adaptador
desde o início e rotina preservada até adesão. Adesão e ativação são decisões
diferentes. Activity não tem hoje importância individual: associar metadado da
extensão por pessoa/ocorrência do plano original, sem incluir regra social no
tipo nativo de atividade. Preservar entradas legadas.

O cache de caminhada oferece reaproveitamento de rota estática, não ETA pedestre
dinâmica pronta. Reutilizar cache/estimativa fornecida pelo cenário; se não houver
estimativa barata para decidir o compromisso, adiar adesão com MissingETA,
preservando rotina e reavaliando no próximo marco. Ainda medir validade/custo e
implementar invalidação, sem repetir A* ou consulta por pessoa por tick.

Legitimidade global: agregador civil reúne contagens exclusivas/ponderadas, fecha versão
e publica no compartilhamento existente. SharedSession.get lê a réplica mais
recente; versão/tick precisam ser verificados pelo consumidor. Definir N=0,
latência e dados indisponíveis. N=0 conserva último Lp válido ou L0 inicialmente;
não usar ausência de publicação como legitimidade zero. Consultar por versão/tick.

## Bloqueios, prisão e impacto viário

Reutilizar OwnedDisruptionUpdate/Ack e SetLinkProtestCount. Hoje suas contagens
são por nós e presença; um caminho filtra apenas Active. No novo espaço, ocupação
física inclui participantes quietos, polícia, viaturas e demais pedestres.

Separar publicação social da restrição física: quiet pode ocupar a pista, e active
não significa automaticamente via bloqueada. Cruzamento pode afetar vários acessos,
sem multiplicar população nas métricas. Fechar P10: quais células/faixas/movimentos
produzem quais restrições e quem é responsável pela aplicação/retirada.

Preservar elegibilidade e captura do artigo em cada perfil. Contrato atual exige
civil ativo estacionário no nó; captura urbana exige alcance e localização reais.
Lemos tem confronto temporizado; HAR tem equipe e resistência; nenhum é substituído
por bloqueio geométrico. Bloqueios prescritos podem testar a infraestrutura antes
das equipes completas, sem constituir variação da regra policial.

## Etapas propostas e critérios de aceite

| Etapa | Entrega | Evidência |
|---|---|---|
| 0 | Contratos P1–P4 em rua/cruzamento sintéticos | Autoridade, geometria e relógio suportado definidos |
| 1 | Células, pegadas, visão e resolução pura | Conservação, bordas, giros, esquinas e nenhum salto sobre ocupantes |
| 2 | Movimento no link e coordenação no node | Espera/transferência/cancelamento; sem duplicação de integradores |
| 3 | Epstein urbano e restrições | Regra A/C preservada; trânsito/ocupação; testes do legado e dois namespaces |
| 4 | Lemos independente | Quatro funções, três modos, pisos, Fd=0/Fd>0, N=0 tratado explicitamente |
| 5 | HAR e composição | Referência fechada; emoções/energia/captura; alpha e conservação |
| 6 | Integração do cenário completo | Adesão geral, organização, viaturas e avaliação da mobilidade |

Fórmulas puras podem ser trabalhadas independentemente do espaço depois de definir
entradas. Os incrementos C0–C7 dos contratos de extensão detalham responsabilidades
e evidência de conclusão. O início de C0/C1 e as partes pedestres de C2/C3 estão
documentados acima; as demais etapas permanecem planejadas.

## Verificação planejada

Rua aberta; esquina; cruzamento com fluxos conflitantes; célula cheia; passagem
parcial/fechada; liberação; veículo atravessando fronteira; prisão/remoção;
entrada/saída/retorno de participante; informação atrasada e mensagens duplicadas.
Verificar em hybrid e mobility e em integrações veiculares MICRO/MESO suportadas.

Saídas via report(): ocupação por papel, densidade, posições amostradas, fluxos,
rejeições, espera, revisões e restrições aplicadas. Sem IDs individuais em labels
Prometheus. Medir tempo por passo, memória e volume de mensagens por população
antes de prometer escala. Não recalcular visada/global/rota inteira por pessoa
sem índice, reaproveitamento ou cadência definida.

## Ainda aberto e fora da primeira evolução

Pendências necessárias: P1–P10 da revisão, incluindo semântica HAR 2024 versus
código VEP 2025, população local de capturados/retidos, memória/medo de adesão,
fonte de ETA e término/prolongamento sem novo horário. Parâmetros permanecem
configuráveis; defaults e exemplos não são calibração.

Posteriores: variações policiais, termo adicional de participação pacífica,
eficácia/disposição dinâmicas, avanço de viatura em filas; contramão/sinal vermelho
continuam possibilidades. Sem transporte de presos no escopo inicial e sem redes
de conhecidos ou importação obrigatória de prédios.
