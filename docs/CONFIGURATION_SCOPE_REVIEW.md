# Revisão do escopo das configurações do HTC

Data da revisão: 2026-12-04. Retomada prevista: 2026-12-05.

Status: diagnóstico inicial preservado. A divisão aprovada em 2026-12-07 e a implementação da etapa 1 estão registradas nas seções finais; a reorganização completa da plataforma e a API de alteração seguem em etapas posteriores.

## Objetivo

Definir o que pertence a `application.conf`, `simulation.json` e variáveis de ambiente, eliminando sobreposições ambíguas e preservando a reprodução dos experimentos.

A classificação deve seguir o significado de cada parâmetro, independentemente do mecanismo usado para fornecê-lo:

- O cenário define o experimento.
- O HOCON declara padrões e configura a execução do motor.
- As variáveis de ambiente adaptam a execução à máquina ou ao deployment.
- A API é um canal de edição sujeito ao escopo e ao momento de aplicação de cada parâmetro.

## Diagnóstico da revisão

Os seguintes pontos foram observados no código durante a revisão:

1. `ScenarioSettings.read` aceita as chaves conhecidas pelo registry, abrangendo praticamente todas as folhas `htc.*` do HOCON. O seletor `htc.simulation.config-file` é explicitamente proibido, mas não existe uma separação geral entre parâmetros experimentais e infraestrutura. Assim, o cenário pode declarar hosts, portas e credenciais.
2. `SimulatorSettingsRegistry` declara a precedência API > cenário > ambiente > HOCON. Essa precedência depende de o consumidor consultar o registry ou seu overlay. Acessos diretos ao HOCON ou ao ambiente podem seguir outro caminho.
3. Há consumidores com valores capturados em `lazy val`, como em `VehicleSimulationConfig`. Uma alteração aceita pela API não garante que um consumidor já inicializado passe a utilizá-la.
4. `SimulationUtil.installLocalScenarioSettings` projeta duração, duração do tick e caminhos de mapas do cenário para chaves HOCON. `ScenarioSettings` já rejeita valores conflitantes dessas chaves quando o campo canônico está presente.
5. A classificação de configurações que exigem reinicialização usa listas de chaves e prefixos; falta um contrato completo por parâmetro.

Referências de implementação:

- [Simulation.scala](../src/main/scala/core/entity/configuration/Simulation.scala)
- [ScenarioSettings.scala](../src/main/scala/core/util/scenario/ScenarioSettings.scala)
- [SimulationUtil.scala](../src/main/scala/core/util/SimulationUtil.scala)
- [SimulatorSettingsRegistry.scala](../src/main/scala/core/api/SimulatorSettingsRegistry.scala)
- [SettingsRoutes.scala](../src/main/scala/core/api/SettingsRoutes.scala)
- [VehicleSimulationConfig.scala](../src/main/scala/model/hybrid/util/VehicleSimulationConfig.scala)
- [application.conf](../src/main/resources/application.conf)

## Divisão proposta

| Grupo | Destino recomendado | Regra |
|---|---|---|
| Relógio, início, duração e extensão do horizonte | `simulation.json` | Uma representação canônica, com validação de combinações incompatíveis |
| Seed, escolha modal, modelos físicos e comportamentais, `modelPlugins`, parâmetros civis | `simulation.json`, com padrões declarados pelo motor | Valores que alteram o comportamento simulado integram o experimento |
| Mapas, rotas de transporte e fontes de atores | `simulation.json` | Preferir referências relativas ao cenário; o deployment fornece a raiz montada |
| `partial`, `modifications` e filtros que removem ou transformam atores | `simulation.json` | Alteram a população ou as condições do experimento |
| `timeManagerType` | `simulation.json` | Escolha experimental, especialmente ao comparar estratégias de sincronização |
| Runtime `cluster`/`single-node`, pools, workers, dispatchers e sharding | HOCON + envs operacionais | Dependem dos recursos e da topologia de execução |
| Hosts e portas de Kafka, Redis, ClickHouse, API e descoberta do cluster | HOCON + envs | Infraestrutura não deve ser sobrescrita pelo cenário |
| Credenciais | Envs ou mecanismo de secrets | Nunca incluir valores reais no cenário ou em padrões versionados |
| Logs, tracing, métricas e seus intervalos | HOCON + envs; API quando houver suporte dinâmico | Observabilidade operacional |
| Eventos coletados e amostragem científica | `simulation.json` | Definem os dados disponíveis para analisar o experimento |
| Destino dos relatórios, diretório, compressão, batches e instâncias | HOCON + envs | Armazenamento e capacidade operacional |
| Identidade do cenário | `simulation.json` | Separada da identidade de cada execução |
| Identificador da execução | Executor/API/env operacional | Distingue repetições do mesmo cenário |
| Arquivo de cenário a carregar | Argumento/API/HOCON/env de inicialização | Seleciona o cenário; não pertence ao conteúdo do próprio cenário |

“Ambos” significa padrão declarado pelo motor e sobrescrita autorizada pelo cenário. Não significa manter duas declarações obrigatórias do mesmo valor. Campos canônicos do JSON não devem ter um segundo mecanismo independente de definição dentro de `settings`.

Os parâmetros individuais de entidades continuam em suas fontes de estado. Esta revisão trata das configurações globais e de seus padrões; não propõe mover todo estado de ator para `simulation.json`.

## Grupos que exigem classificação por chave

### Roteamento e caches

Pesos de congestionamento, políticas e uso de custos dinâmicos pertencem ao experimento. Threads de construção de índices e capacidades de cache pertencem à execução.

Uma estratégia de cache que altera a consistência dos custos observados não pode ser tratada apenas como otimização transparente. Seu efeito precisa ser avaliado, sua classificação decidida e seu valor registrado na execução.

### Tempo e sincronização

Número de workers é operacional. Lookahead, janelas e políticas otimistas precisam ser classificados conforme o efeito sobre a semântica e a finalidade experimental. Não classificar todo o prefixo `htc.time-manager.*` ou `htc.time-warp.*` de uma só vez.

Configurações operacionais também precisam constar no manifesto da execução, sobretudo quando forem variáveis de um benchmark. Ser registrado para reprodução não implica pertencer ao JSON do cenário.

### Seleção de modelo

O namespace do modelo tem efeito experimental, mas hoje é fixado na inicialização da JVM. Decidir como declarar e validar a compatibilidade entre o modelo requerido pelo cenário e o modelo carregado pelo processo, sem prometer troca dinâmica.

## Precedência e ciclo de vida propostos

Não aplicar uma precedência universal a todas as chaves.

| Escopo | Precedência proposta |
|---|---|
| Experimento | Cenário explícito > padrão declarado do motor |
| Operacional | Env autorizada > perfil HOCON de deployment > padrão do motor |

Alterações experimentais feitas pela API antes do início devem integrar o cenário efetivamente executado e ser exportadas com ele. O cenário não deve sobrescrever parâmetros operacionais. Overrides experimentais por env existentes precisam de uma migração explícita para evitar alterações ocultas do experimento.

Cada parâmetro deve declarar quando pode ser aplicado:

- **Inicialização do processo:** exige novo processo/ActorSystem, conforme o consumidor.
- **Preparação do cenário:** pode ser definido antes da criação dos consumidores e fica congelado durante a execução.
- **Execução:** pode mudar durante a simulação somente quando os consumidores oferecem suporte real e consistente.

A API deve rejeitar alterações fora do momento permitido ou informar claramente uma operação pendente que tenha aplicação implementada. Armazenar um override sem efeito e responder como se estivesse aplicado deve ser eliminado. Alterações experimentais durante a execução, se suportadas futuramente, precisam de registro temporal reproduzível.

## Catálogo único de configurações

Evoluir o registry para uma definição por chave contendo, no mínimo:

- Tipo, padrão declarado, descrição, unidade e restrições de valor.
- Escopo: experimento ou operacional.
- Local canônico e possibilidade de sobrescrita por cenário.
- Env permitida, quando aplicável.
- Momento de aplicação e necessidade de reinicialização.
- Sensibilidade do valor e política de exportação.
- Aliases legados e regra de migração.

O catálogo deve orientar a validação do JSON, a API, a documentação e a exportação da configuração efetiva. A leitura dos consumidores deve respeitar o mesmo contrato.

Manter `simulation.json.settings` para parâmetros autorizados do experimento é a direção proposta. Uma lista derivada do catálogo deve restringir seu conteúdo. A estrutura final dos grupos e nomes ainda será definida durante a implementação.

## Sequência para a próxima sessão

1. Inventariar as folhas de `application.conf`, envs, campos de `Simulation`, perfis HOCON e leitores diretos (`ConfigFactory.load`, `system.settings.config`, `sys.env` e valores capturados).
2. Produzir a matriz por chave: escopo, local canônico, padrão, env, ciclo de vida e consumidor. Começar por relógio, recursos, modelos, runtime e reporting.
3. Resolver os casos de roteamento, sincronização e namespace. Definir também a raiz de resolução dos caminhos do cenário.
4. Implementar os metadados no catálogo e restringir as chaves aceitas em `simulation.json.settings`.
5. Unificar os leitores conforme o ciclo de vida, preservando a inicialização anterior à criação dos consumidores em cada JVM.
6. Migrar duplicações e aliases com avisos explícitos e uma política de compatibilidade para cenários e scripts existentes.
7. Exportar a configuração efetiva de cada execução, com origem dos valores, identificação do cenário e da execução, parâmetros operacionais e credenciais removidas.
8. Atualizar exemplos e documentação e executar os testes pertinentes.

## Critérios de conclusão

- Cada chave possui escopo e momento de aplicação explícitos.
- O cenário não consegue sobrescrever infraestrutura ou credenciais.
- Valores experimentais não mudam silenciosamente devido a envs.
- Relógio e recursos possuem campos canônicos e conflitos são rejeitados.
- A API informa o comportamento realmente aplicado e respeita o ciclo de vida.
- Todos os nós usam a mesma configuração experimental efetiva.
- Uma nova execução não herda overrides experimentais da anterior sem uma decisão explícita.
- O manifesto permite inspecionar os valores efetivos e suas origens sem expor credenciais.
- A migração mantém cenários existentes utilizáveis ou apresenta erros/avisos acionáveis.

Validação esperada na implementação: testes de precedência por escopo, rejeição de chaves proibidas, conflitos e aliases; testes do ciclo de vida da API; isolamento entre cenários; exportação sem segredos; e smoke de carregamento em execução local e distribuída conforme os componentes alterados.


## Atualização de escopo acordada — 2026-12-07

Esta seção registra o refinamento aprovado pelo usuário em conversa e prevalece
sobre a classificação inicial de destinos acima. A implementação da configuração
reorganizada ainda não foi feita.

### Responsabilidades acordadas

- `simulation.json`: definição do cenário/experimento, configurações do modelo e
  configurações globais relacionadas ao modelo. Organizar seu conteúdo em blocos.
  Os nomes e os campos exatos desses blocos ainda serão definidos.
- `simulation.settings.json`: organização da execução daquele cenário, incluindo
  quantidades de Time Managers, workers e reporters e estratégias de execução,
  sincronização, distribuição e balanceamento. O efeito semântico de cada opção
  ainda deve ser examinado; o nome de um prefixo não determina seu escopo.
- `application.conf`: inicialização do motor, integração com Pekko, infraestrutura
  e padrões operacionais. Credenciais permanecem externas ao cenário.
- Os valores individuais de cada ator continuam nas fontes de dados de atores.
- Cada cenário deve disponibilizar arquivos de schema de seus tipos de atores,
  em JSON, preparando descoberta e validação dinâmica para uma futura API capaz
  de alterar o modelo global e atores individuais durante a execução.
- O trabalho deve ocorrer por etapas; a API de alteração em tempo de execução é
  uma etapa posterior à definição e organização dos contratos de dados.

### Base existente observada

- `htc-scenarios/schemas/actors/index.json` cataloga sete classes do namespace
  `hybrid`: Node, Link, Car, Bicycle, Motorcycle, Person e TrafficSignal. Há JSON
  Schema Draft 2020-12 com metadados `x-htc-*`. O catálogo não cobre todos os tipos
  declarados no escritor de cenários, nem representa automaticamente mobility.
- `simedape/descriptors.py` lê o catálogo global, com override por
  `HTC_ACTOR_SCHEMAS_DIR`; `simedape/api/modifications.py` expõe `/api/schemas`.
  Essa descoberta não é atualmente selecionada por cenário.
- `x-htc-editable` existe em alguns campos, mas não constitui um contrato de
  aplicação de mudanças em runtime. A API de modifications grava operações de
  entrada; o motor aplica essas operações durante o carregamento.
- O escritor canônico `tools/scenario-db-converter/scenario_output_writer.py`
  empacota `simulation.json`, metadados e dados; não empacota schemas por cenário.
- O motor continua lendo `simulation.json.settings`. Não há carregamento do
  arquivo separado `simulation.settings.json` proposto nesta revisão.

### Proposta para a primeira etapa — ainda a detalhar

1. Inventariar e classificar as entradas atuais; definir o contrato versionado dos
   dois JSONs e sua compatibilidade com o formato legado.
2. Definir os schemas de configuração global e de execução, além de completar os
   schemas dos tipos de atores usados por cada modelo.
3. Empacotar um índice e schemas junto ao cenário, incluindo tipos criados
   dinamicamente, vinculando cada contrato à versão compatível do modelo/motor.
4. Validar os dados de entrada contra esses contratos antes de introduzir a API
   de alteração durante a simulação.

Recomendação a discutir: os schemas de cada cenário devem ser snapshots versionados
produzidos a partir dos contratos suportados pelo modelo, evitando cópias editadas
independentemente que aceitem dados que o motor não compreende. Caminhos, nomes de
arquivos, formato do índice e mecanismo de identificação da versão ainda não foram
fixados.

Além de tipo, unidade, limites e obrigatoriedade, a futura capacidade de alteração
precisa indicar o ciclo de vida de cada campo: entrada apenas, preparação, execução
ou leitura apenas. Esses metadados não devem afirmar suporte antes de existir um
handler que aplique a mudança preservando os invariantes e o tempo simulado.
Uma mudança aceita em runtime deverá ser registrada com seu momento de aplicação
para permitir reprodução; o protocolo e os endpoints serão definidos em etapa
posterior.


## Implementação da etapa 1 — 2026-12-07

Implementados os contratos `htc.simulation.v2` e `htc.simulation-settings.v1`, o
leitor agrupado com referência explícita ao perfil de execução, resolução relativa
de caminhos, classificação e validação de parâmetros, conservação do formato
normalizado entre JVMs e compatibilidade com os formatos plano/wrapped anteriores.
O catálogo cobre 290 parâmetros declarados. Schemas gerados ficam na plataforma
e acompanham um exemplo executável dentro do motor.

Detalhes e decisões técnicas em [CONFIGURATION_INPUTS.md](CONFIGURATION_INPUTS.md).
Suite completa final: 2.226/395; regressão nativa: quatro JVMs, mesmos eventos nos
dois formatos para conservativo/otimista e 420 m completos. Um timeout na primeira
suíte foi registrado; passou isolado e na repetição sem alteração do scheduler,
com causa ainda não determinada. Evidência em
[structured-configuration-20261207.json](validation/structured-configuration-20261207.json).

Próxima etapa: completar/versionar os schemas de atores e empacotá-los por cenário,
com a adaptação dos geradores e leitores da plataforma. A API de descoberta e de
alteração durante a execução permanece uma etapa posterior; a presente entrega
não marca parâmetros como editáveis em runtime.


## Integração com editor/API da plataforma — 2026-12-07

HTC View passou a usar os schemas para editar os dois documentos. A API Flask expõe
contratos, valida/grava com duas revisões e produz o transporte normalizado para a
próxima preparação. Seleção parcial e leitura de atores para modificações aceitam
resources.actorsDataSources. Teste HTTP com JVM real confirmou três Time Managers,
420 m completos e origens simulation_json/simulation_settings_json. Sem mutação em
runtime ou migração automática. Documentação/evidência ficam na plataforma em
docs/CONFIGURATION_EDITOR.md e docs/validation/configuration-api-20261207.json.

## Contratos de entrada dos atores por cenário — 2026-12-07

Catálogo da plataforma ampliado para 33 classes/aliases: dois namespaces de 13 tipos
mais ambiente e adaptações civis. Empacotamento por manifesto inclui tipos dinâmicos
declarados e nascimentos conhecidos de veículos de estações. API de descoberta usa
snapshots com hashes e verifica igualdade com contratos instalados. Formulário de
modificações respeita namespace e defaults de classe de estado dos aliases civis.
Cobertura dos campos de construtor auditada nos dois namespaces; estruturas opacas
e invariantes de execução não são anunciadas como integralmente validadas por JSON
Schema. O motor continua com sua desserialização/validação própria; não foi alterado
para mutar atores em runtime. Documentação/evidência na plataforma em
`docs/ACTOR_SCHEMA_PACKAGES.md` e `docs/validation/actor-schema-packages-20261207.json`.
