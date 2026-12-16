# Contratos da extensão civil sobre a mobilidade

Data: 2026-12-15. Decisões técnicas para o desenho inicial, a validar nos
incrementos abaixo. Não são autorização para modificar as regras dos artigos.
Após autorização de início, C0/C1 têm primeira implementação isolada no
[núcleo espacial](CIVIL_SPATIAL_KERNEL.md). Hooks e integração de atores evoluem
nos incrementos C2/C3; os contratos abaixo não devem ser lidos como todos já disponíveis.
Incrementos disponíveis: [caminhada e transferência pedestre](CIVIL_SPATIAL_WALKING.md)
e [corredor compartilhado Car/pedestre de uma faixa](CIVIL_SPATIAL_SHARED_ROAD.md),
com [transferência atômica pelo Node](CIVIL_SPATIAL_ATOMIC_JUNCTION.md).
Geometrias gerais, múltiplas faixas e outros tipos veiculares continuam
pendentes; C2/C3 não estão concluídos integralmente.

Complementa a [revisão de viabilidade](CIVIL_PLANNING_REVIEW.md), o
[plano espacial](CIVIL_URBAN_SPACE_IMPLEMENTATION_PLAN.md) e o
[desenho conceitual](CIVIL_ALTERNATIVE_MODELS_DESIGN.md).

## 1. Limite arquitetural

Requisito do pesquisador: civil é extensão da mobilidade, sem transformar
`hybrid` ou `mobility` em implementações dos modelos sociais. A responsabilidade
física do link/node significa execução dentro do ator existente por delegação;
não significa colocar nele legitimidade, adesão, emoções, polícia e organização.

Três conjuntos de código, sem novo framework de plugins:

| Conjunto proposto | Responsabilidade | Dependências permitidas |
|---|---|---|
| `model.spatial` | Contratos físicos neutros, geometria, ocupação, resolução, fronteiras e snapshots | Tipos básicos do engine e matemática; sem civil/hybrid/mobility |
| `model.civil` | Epstein/Lemos/HAR/composição, adesão, legitimidade, percepção social, organização, polícia e intenção de movimento | Contratos espaciais neutros; interfaces de mobilidade |
| `model.civil.coupling.mobility.hybrid` e `.mobility` | Adaptar pessoa/plano/eventos/estado nativos aos contratos comuns | Seu namespace nativo, civil e espacial |

`model.spatial` é um pacote compartilhado pequeno, não um terceiro simulador.
Só extrair operações necessárias ao incremento; não construir abstrações para
plugins hipotéticos, DI genérica ou novo sistema de descoberta/reflexão.
O catálogo existente `mobility`/`civil`/`civil-mobility` continua configurando
instâncias; ele não é hoje um sistema de hooks físicos em atores e não será
apresentado como se já oferecesse essa função.

```mermaid
flowchart TD
  C[model.civil: regras e intenções] --> P[Ports de mobilidade e contratos físicos]
  A[Adaptadores hybrid e mobility] --> P
  A --> N[Pessoa, Link e Node nativos]
  N --> H[Handlers físicos compartilhados de model.spatial]
  H --> S[Estado físico opcional do ator]
```

Não adicionar escolha de Epstein/Lemos/HAR em `Link`, `Node`, estratégias veiculares
ou engine. Para caminhar/seguir/fugir, civil transforma regra social e percepção
em intenção física; o link resolve o que pode ser executado. Componentes boids
do HAR ficam na política civil de movimento, recebendo fotografia de vizinhos
e produzindo direção/velocidade preferidas, sem delegar essa decisão ao veículo.
Eventual cálculo local otimizado usa a mesma política pura da extensão, por porta
estreita explicitamente injetada; não copia boids nem consulta estados emocionais
diretamente no ator nativo. O wiring pertence ao acoplamento, não a um registro
de estratégias sociais no Time Manager.

## 2. Superfície mínima de alteração na mobilidade

| Arquivo/família, nos dois namespaces | Alteração prevista | O que fica fora |
|---|---|---|
| `Person` | Hook estreito para progresso/transferência espacial e eventos de extensão; defaults inertes | Fórmulas, estados HAR, decisões de adesão |
| `PersonState` | Localização física opcional e progresso serializável; compatibilidade com campos civis existentes | Campos novos por equação ou por artigo |
| `Link` | Instanciar/delegar handler físico quando configurado; combinar próximo wake com o já existente | Handler gigante com regras sociais |
| `LinkState` | Um subestado espacial opcional; não dezenas de maps soltos no estado nativo | População global/atitude/legitimidade |
| `Node`/`NodeState` | Delegação e subestado de ocupação/reservas do cruzamento | Integrador veicular duplicado |
| Adaptadores de MICRO/MESO e caminhada | Traduzir intenção, envelope e resultado; preservar plano e unidade temporal | Nova implementação paralela de Car/Bus |
| Bindings/preflight/schema | Habilitação e validação por capacidade explícita | Dependência civil em `core.actor` ou Time Manager |

Os campos civis já existentes em PersonState permanecem por compatibilidade;
não fazer refatoração geral deles como pré-requisito. Novas regras e armazenamento
específicos ficam encapsulados no subestado civil. Os handlers físicos usam portas
estreitas para ler/atualizar estado, enviar eventos, agendar e reportar. Nenhum
handler mantém obrigação de resposta em var local ou ActorRef serializado.

Cenário sem extensão continua pelo fluxo atual. Não rasterizar toda a cidade,
acordar links vazios ou alocar mapas por pessoa quando o modo espacial não está
habilitado. Não copiar algoritmos entre namespaces: somente adaptação de tipos.

No recebimento, uma única família tipada de eventos físicos delega ao handler;
não adicionar um case por comportamento social no ator nativo. Se a extensão
estiver desabilitada, solicitações que exigem resposta recebem Unsupported/Disabled
tipado, não apenas log de evento desconhecido. Wakes são combinados com os já
existentes pelo menor próximo tick: link com pedestres mas sem carros precisa
continuar processando; link sem trabalho espacial não fica em polling.

Manter métricas de ocupação física separadas do número/velocidade de veículos:
não somar pedestres ao volume veicular BPR nem à média de velocidade dos carros.

## 3. Habilitação de pessoas e configuração

Primeira solução: pessoas elegíveis à adesão são carregadas desde o início com
o adaptador Civilian, mantendo identidade e rotina normais até a decisão. Ser
elegível não significa ser participante, `Active` ou legitimamente contabilizado
na população do protesto. Pessoas não elegíveis podem permanecer `Person` e usar
o contrato físico de caminhada quando atravessarem trechos controlados.

Não trocar a classe do ator durante a execução nem criar um ator social adicional
para cada pessoa. Mobilização prévia é configuração de participação planejada,
não uma classe de pessoa diferente. Adesão usa subestado próprio, separado do
enabled/config legado: preservar a semântica atual de cenários existentes até
que um novo modo de participação seja explicitamente selecionado.

Importância da atividade na primeira versão: associação opcional da extensão
por identidade da ocorrência no plano, não pelo tipo genérico de atividade.
Usar índice estável do plano original e identidade da pessoa; interrupção não
renumera essa referência. Isso evita incluir conhecimento social em `Activity`.
Se configurado o modo de adesão e faltarem importâncias necessárias, falhar na
validação do cenário, em vez de inventar um compromisso sem importância.

Parâmetros novos pertencem à instância civil/civil-mobility do cenário; nomes de
campos são desenho ainda a refletir em schemas, não chaves já disponíveis. Dados
estáticos espaciais são recurso read-only carregado uma vez, com hash/versão.
Não ler arquivo ou banco a cada evento do ator.

## 4. Geometria e endereçamento físico

Usar projeção métrica local explícita, origem e tamanho da célula configurados
por cenário. A primeira implementação suporta corredores/contornos 2D simples;
não inferir overpasses, túneis ou cruzamentos em níveis distintos apenas por
proximidade de latitude/longitude. Essa limitação deve ser validada no recorte.

Gerar células esparsas somente nas superfícies habilitadas. Cada célula tem
identidade estável, dono físico e capacidade de uma pessoa. A dimensão é entrada
obrigatória positiva; não há default empírico acordado. Células de borda que não
comportem a unidade completa ficam indisponíveis na primeira discretização;
registrar perda de área/capacidade por arredondamento.

Larguras usam LaneConfig e SidewalkConfig quando fornecidos. Para dados incompletos,
o gerador precisa declarar valores assumidos e sua origem; não deduzir largura
da capacidade veicular. Corredor reto entre extremidades é fallback sintético
explícito, não reconstrução da forma real da rua. Cruzamento simples é polígono
fornecido/gerado e recortado no mesmo sistema métrico. Não exigir prédios.

Particionar células por uma tabela estática de domínio: node tem a área comum;
links recebem seus trechos/faixas/calçadas sem sobreposição. Direções opostas
não duplicam a mesma calçada ou pista. Rotas podem continuar usando links
direcionais, enquanto o domínio físico de uma calçada pode atender caminhada
nos dois sentidos. Tratar ligação de rota e endereço físico como referências
distintas, sem alterar a identidade do link no grafo.

Endereço físico neutro: domínio, célula, posição métrica, revisão de localização
e referência de rota/acesso. Veículo acrescenta pegada orientada e percurso varrido.
O integrador veicular existente continua calculando sua cinemática; o contrato
espacial impõe permissões/restrições físicas e registra o resultado. Nunca
autorizar movimento sobre pedestres e corrigir apenas a visualização depois.
Como a estratégia MICRO atual modifica filas durante a integração, restrições
espaciais precisam ser consultadas antes da efetivação do subpasso. A porta de
restrição fornece envelope/distância permissível, sem tipos civis. Não calcular
trajetória, emitir seus relatórios e depois tentar desfazer o movimento por veto
da malha. O protótipo C2 deve demonstrar esse encaixe antes de ampliar para HAR.

## 5. Intenção e movimento

Intenção física contém destino local/rota, direção/velocidade preferida, tipo de
pegada e revisão/validade. Não contém `legitimacy`, `grievance`, `violent` ou regra
de prisão. Permanecer e esperar também são intenções físicas válidas.

A pessoa envia intenção inicial e revisões relevantes; não precisa conversar
com o link a cada célula. O handler processa os ocupantes locais em lote no
passo físico, com índice espacial. Atualizações para a pessoa ocorrem por marco
de mobilidade, mudança necessária de percepção ou amostragem configurada; não
exigir ack de toda posição intermediária.

Conflitos locais usam ordem determinística documentada, evitando ordem de mailbox.
A regra social de cada artigo conserva sua cadência e RNG; o desempate espacial
é uma regra da adaptação urbana, registrada separadamente. Reserva de posição
final não permite trajetórias que se atravessem. Preservar fluxos simultâneos
compatíveis e testar starvation, sem prometer eliminá-la apenas com desempate.

## 6. Transferências e cruzamento

Decisão do pesquisador em 2026-12-15: transferência atômica entre domínios.
O veículo pertence inteiramente ao domínio atual ou inteiramente ao destino.
Não modelar caudas, pegadas parciais ou ocupação veicular simultânea de Link e
Node. Uma reserva de admissão no destino ainda não é presença do veículo nele.
Até a passagem ser aceita, o veículo conserva sua ocupação na origem; na passagem,
a responsabilidade e a ocupação mudam integralmente, sem duplicar o integrador.
No cruzamento, o node é autoridade de ocupação; link conector continua integrando
a trajetória MICRO sob permissões do node. Não calcular uma segunda trajetória
no node. Para pedestres, o handler espacial do node resolve o movimento local.

Protocolo inicial de transferência, com IDs/revisões persistidos:

1. Origem pede admissão ao domínio seguinte para uma pegada/entrada especificada.
2. Destino decide com seu estado local e responde reserva concedida ou rejeição.
   Não consulta novamente a origem para conseguir responder. Uma fila preserva
   identidade do pedido; não deixa o solicitante sem resultado de admissão.
3. Com reserva válida, origem envia confirmação com estado/localização e versão
   efetiva. Destino confirma recebimento e passa a integrar a partir da fronteira
   efetiva acordada, sem também executar movimento no intervalo já realizado.
4. Na fronteira efetiva acordada, a origem libera a ocupação inteira e o destino
   assume o veículo inteiro. Não há liberação posterior de cauda nem células
   veiculares residuais no domínio anterior.

Antes de confirmar, uma reserva pode ser cancelada explicitamente; depois de
confirmada, não pode desaparecer silenciosamente por novo bloqueio. Pedidos e
confirmações duplicados devolvem o mesmo resultado. Rejeição conserva origem.
Mensagens atrasadas não recuperam autoridade antiga. Todo ramo de interação
consistency-critical responde; não usar timeout/watchdog como correção de protocolo.

Não segurar locks distribuídos enquanto se espera outra reserva. Uma vez no
cruzamento, negar saída significa permanecer ocupando espaço e produzir fila;
isso pode ser congestionamento físico válido. Ordem/capacidade de admissão deve
evitar conceder trajetórias mutuamente incompatíveis. A prevenção de bloqueio
mútuo e a transferência integral sem duplicação são critérios do protótipo, não uma
propriedade garantida só por escrever esse protocolo.

## 7. Tempo, fotografias e estado compartilhado

Configuração inicial de integração: relógio externo de 1 segundo por tick,
compatível com Person/Civilian hoje. HAR avalia comportamento em seu passo de
1 segundo; adesão urbana apenas nos marcos acordados. Passo físico local pode
subdividir o intervalo, alinhado ao MICRO configurado. Não alterar a whitelist
de relógio fracionário nem introduzir um Time Manager civil.

Preservar a convenção do MICRO de intervalo encerrado no tick: intenções/restrições
efetivas na fronteira valem para o intervalo seguinte, sem reescrever movimento
já executado. A integração precisa testar as combinações atuais de subpassos;
não prometer que recursos que exigem um passo físico por tick sejam compatíveis
automaticamente com essa configuração inicial. Falhar cedo em combinação não suportada.

Fotografias de observação têm tick/ciclo explícito; atualizações do mesmo ciclo
não mudam retroativamente a observação que produziu uma decisão. Usar fechamento
posterior de lote, como o padrão do NodeEventHandler, sem barreira por pessoa.
Intenções recebidas fora da janela não são inseridas no passado; retornar estado
ou reagendar segundo revisão efetiva, com regra reproduzível.

CivilEnvironment agrega contribuições por ID/revisão e publica legitimidade em
versões fechadas. Geometria e dados globais read-only podem ser compartilhados;
ocupação mutável pertence ao ator. Não acessar diretamente estado de outro ator.
SharedSession é transporte/réplica, não garantia de snapshot por tick: o leitor
seleciona a versão exigida, nunca o futuro. Se a versão não estiver na réplica,
usar consulta correlacionada ao responsável; indisponibilidade adia a avaliação,
sem converter ausência em zero ou fazer polling dentro de receive.

Snapshot/rollback deve transportar intenções, reservas, fila, revisões, localização,
vínculo civil e obrigações de resposta. Índices estáticos podem ser reconstruídos.
Esse contrato não reativa migração/rebalance desabilitados no projeto.

## 8. Políticas técnicas para casos de borda

| Caso | Desenho inicial |
|---|---|
| População global N=0 | Manter último Lp global válido; antes de existir, L0. Não avaliar divisões por zero |
| População local sem outros visíveis | Incluir observador elegível em sua categoria; se conjunto aplicável ainda vazio, usar L0 e diagnóstico |
| Preso removido/saída retida | Conta no registro global; não é presença visual nem ocupante local. Não criar visibilidade de ausentes |
| Retorno de pessoa retida | Nova contribuição substitui registro antigo pela identidade/revisão |
| ETA barato indisponível | Adesão que depende dessa comparação retorna Deferred(MissingETA), conserva rotina e tenta no próximo marco |
| ETA conhecido | Reutilizar rota/estimativa fornecida pelo cenário ou já armazenada, com origem/destino e versão; não somar atraso duas vezes |
| Rotas pedestres estáticas | Identificar limitação; invalidar estimativas/rota quando restrição conhecida afetar o percurso |
| Prazo de permanência | Recalcular M, duração e K prospectivos; wake seguinte estritamente futuro e com intervalo mínimo configurável |
| Prolongamento sem novo fim conhecido | Usar horizonte de extensão configurado no cenário; sem ele, não presumir tempo adicional infinito |
| Risco e memória | Mesma condição não acumula por publicação; calcular redução somente na avaliação. Lei/tau como parâmetros explícitos antes de ativar esse mecanismo |
| HAR 2024 vs código posterior | O PDF fornecido define o perfil inicial; divergências de 2025 não substituem regras silenciosamente |

Essas políticas fecham interfaces e resultados de erro; não são calibração.
Para ETA, expor consulta de cache limitada não significa executar A* disfarçado.
Estimativas caras ficam fora da avaliação frequente; o cenário pode fornecê-las
offline. Valores/tipos de redução de memória e tradução do medo seguem pendências
do próprio mecanismo, sem bloquear geometria e contratos físicos.

## 9. Limites verificáveis de dependência e tamanho

- Nenhum novo import de `behavior.epstein`, `behavior.lemos`, `behavior.har`, adesão,
  legitimidade ou equipes em arquivos de `hybrid`/`mobility`.
- Nenhum import de `model.civil`, `model.hybrid` ou `model.mobility` no núcleo
  espacial compartilhado. Nenhum import civil em `core.actor`/Time Managers.
- Adaptação dos dois namespaces não duplica fórmula ou algoritmo físico.
- Estado espacial nativo é um subestado opcional; desabilitado preserva caminho
  legado sem acordar domínio por motivos sociais.
- Methods dos atores delegam; regras/loop físico ficam em handlers testáveis.
- Nenhum ActorRef ou obrigação de resposta apenas em var local de helper.
- Mudanças no engine somente se uma limitação concreta for demonstrada; não como
  atalho para acoplar o social à mobilidade.

Não fixar limite artificial de linhas como substituto desses critérios. Revisar
diffs por responsabilidade: se um ator começar a decidir legitimidade, medo,
elegibilidade de prisão ou organização da marcha, o incremento viola o desenho.

## 10. Incrementos e evidência antes de ampliar escopo

| ID | Entrega concreta | Arquivos/responsabilidade | Critério de conclusão |
|---|---|---|---|
| C0 | Tipos neutros, estado opcional e fixtures de rede | `model.spatial` e schemas de extensão | Geometria/IDs, relógio suportado e dados inválidos rejeitados; sem comportamento social |
| C1 | Solver de ocupação e visibilidade | Geometria/resolução compartilhadas | Pessoa/carro, bordas, curva, trajetória varrida e conservação verificadas sem atores |
| C2 | Hook físico do link e pedestres sem protesto | Handler comum + adaptadores finos | Caminhada física e espera; legado inerte; mesmo contrato em hybrid/mobility |
| C3 | Node e conectores com ocupação compartilhada | Handler de cruzamento + fronteiras | Transferência atômica, um domínio por veículo, filas, cancelamento e mensagens repetidas |
| C4 | Epstein urbano e restrições | Civil behavior existente + acoplamento | Fórmulas A/C preservadas, percepção em trânsito e impacto viário real |
| C5 | Lemos independente | `civil.behavior.lemos`/`civil.legitimacy` | Quatro funções, três modos, Fd=0/Fd>0, N=0 e contagens locais |
| C6 | HAR e HARLemos | Políticas civis/emoções/equipes, adaptadas ao físico | Ramo a ramo do artigo, energia/captura, alpha e ablações de inicialização/feedback |
| C7 | Cenários completos e adesão geral | Participação/organização/viaturas/métricas civis | Mesma demanda com/sem protesto, plano preservado, regras de prolongamento e custo medido |

Cada etapa exige revisão de dependências acima e teste do contrato comum nos dois
namespaces; ampliar cenários somente após os critérios pertinentes. Testes do
engine existentes não provam essa integração ainda inexistente. Benchmark mede
tempo/memória/mensagens; não assumir ganho só por reunir movimento no link.

Os nomes de pacotes/tipos propostos serão materializados por incremento, sem criar
pastas/classes vazias apenas para refletir o documento. Variações policiais,
amigos/redes sociais, eficácia dinâmica e novas regras de trânsito não entram
como pretexto para ampliar a primeira interface física.
