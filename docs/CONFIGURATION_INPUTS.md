# Entradas de configuração — etapa 1

Data: 2026-12-07. Contratos: `htc.simulation.v2` e
`htc.simulation-settings.v1`.

## Responsabilidades

| Entrada | Responsabilidade |
|---|---|
| `application.conf`, perfil de deployment e envs | Infraestrutura, conexões, identidade dos processos e padrões operacionais |
| `simulation.json` | Experimento, parâmetros globais do modelo e coleta científica |
| `simulation.settings.json` | Quantidades e estratégias de organização da execução |
| Fontes dos atores | Valores individuais de cada entidade |

Os contratos públicos são normalizados para a classe `Simulation` já usada pelo
motor. Não houve troca das equações de tráfego nem migração automática de arquivos
existentes. A integração posterior com HTC View/API da plataforma já reconhece os
dois documentos na edição, gravação e preparação, inclusive para seleção parcial e
modificações. Geradores e outros consumidores Python ainda precisam de adaptação
por fluxo; não houve migração geral dos cenários. O novo leitor é usado no carregamento por arquivo, nos PUTs de
configuração existentes e na descoberta do `ScenarioRegistry`.

## Formato agrupado do cenário

[Exemplo executável](examples/configuration/structured/simulation.json):

```json
{
  "format": "htc.simulation.v2",
  "scenario": {"name": "exemplo", "description": "Cenário agrupado"},
  "clock": {"duration": 3600, "startRealTime": "2025-01-01T00:00:00.000", "tickDuration": 1},
  "random": {"seed": 42},
  "resources": {"cityMapFile": "data/city_map.json", "actorsDataSources": []},
  "population": {},
  "models": {
    "namespace": "hybrid",
    "modeChoice": {"enabled": false},
    "parameters": {"htc.mobility.meso.entry-density": "existing-vehicles"}
  },
  "observations": {"parameters": {"htc.report-manager.kafka.micro-update-report-every": 1}},
  "executionSettingsFile": "simulation.settings.json"
}
```

O trecho acima ilustra a estrutura; use o exemplo completo com atores para executar.

- `scenario`: `id`, `name` e `description`.
- `clock`: início, duração, instante inicial, unidade/passo, duração física do tick
  e extensão do horizonte. O formato novo usa `timeUnit=seconds`, `timeStep=1` e
  defaults de início zero/tick de um segundo. Um `endTick` explícito deve coincidir
  com `startTick + duration`. A validação existente do relógio fracionário continua
  ativa; nem todos os tipos de atores suportam relógios fracionários.
- `random`: seed explícita e obrigatória no formato novo.
- `resources`: mapas, fontes de atores, classes de registro pós-carga e tipos
  criados dinamicamente. Os dados de cada ator permanecem nos arquivos indicados.
- `population`: `partial`, `modifications` e `loadFilter`, com os tipos existentes.
- `models`: namespace requerido, plugins, escolha modal e parâmetros globais.
- `observations`: parâmetros da coleta científica, separados das instâncias e
  destinos dos reporters.

`parameters` usa chaves canônicas `htc.*` planas e valores JSON tipados. O catálogo
restringe quais chaves pertencem a cada bloco; não é um escape para sobrescrever
qualquer opção do HOCON. Relógio, caminhos canônicos, namespace e recortes possuem
campos próprios e não podem ser repetidos em `parameters`.

O namespace declara o requisito do cenário. O processo deve ser iniciado com o
modelo correspondente (`HTC_MODEL_NAMESPACE=hybrid` ou `mobility`). A preparação
rejeita uma incompatibilidade; o cenário não troca o modelo de uma JVM em uso.

## Arquivo de execução

[Exemplo](examples/configuration/structured/simulation.settings.json):

```json
{
  "format": "htc.simulation-settings.v1",
  "synchronization": {
    "timeManagerType": "discrete-event",
    "parameters": {"htc.time-manager.total-instances": 2}
  },
  "reporters": {"parameters": {"htc.report-manager.json.number-of-instances": 1}},
  "allocation": {"parameters": {"htc.load-balance-manager.enabled": false}},
  "execution": {"parameters": {"htc.mobility.landmark-threads": 2}}
}
```

- `synchronization`: estratégia conservativa (`discrete-event`) ou otimista
  (`time-warp`) e parâmetros de Time Managers/Time Warp. `time-stepped` não é
  anunciado pelo contrato novo: a seleção atual não possui uma implementação
  distinta desse modo.
- `reporters`: instâncias, estratégias de saída, batches, compressão e diretórios.
- `allocation`: organização/balanceamento/migração e seus parâmetros.
- `execution`: recursos auxiliares de roteamento e carregamento, políticas de
  delegação do adaptador mobility, `warmupTargets` e `calculationCache`.

A quantidade relevante de Time Managers depende da estratégia: o runtime
`node-local-tick` usa `htc.time-manager.node-local.workers-per-node`; os pools usam
as quantidades total e por nó. Declarar um número não ativa uma estratégia que não
consome esse número. As restrições de combinação existentes do runtime permanecem.

O arquivo é carregado somente quando referenciado por `executionSettingsFile`.
Não se procura silenciosamente um arquivo com esse nome. Sem referência, os
padrões operacionais do deployment permanecem, e a sincronização usa a estratégia
padrão existente. Uma referência explícita inexistente é um erro.

Hosts, portas, credenciais e identidade da execução não são aceitos nesses blocos.
O catálogo completo de classificação também inclui chaves de infraestrutura e
canônicas, para explicar por que elas não aparecem nos mapas de parâmetros.

## Caminhos e compatibilidade

No formato agrupado, referências aos mapas, fontes, seleção e arquivos de
modificação são relativas ao diretório de `simulation.json`. A referência ao perfil
de execução também parte desse diretório. Diretórios de reporters e de cache são
resolvidos a partir do diretório do arquivo de execução que os declara. Caminhos
absolutos continuam permitidos.

JSON fornecido diretamente à API pode usar o formato agrupado sem referência a
arquivo externo. Para `executionSettingsFile`, use o carregamento baseado em
arquivo: um corpo JSON isolado não fornece uma raiz de resolução de cenário.
O GET existente continua retornando a configuração normalizada do motor, não uma
reconstrução dos dois documentos originais. Os metadados de formato, namespace e
execução são conservados quando essa configuração é serializada entre JVMs.

Os formatos antigos, plano ou com wrapper `{"simulation": ...}`, continuam sendo
lidos. Preservam a interpretação anterior de caminhos e de `settings`, inclusive
sua precedência permissiva. Essa é uma camada de compatibilidade: a separação
estrita se aplica ao formato versionado novo. Não há mistura de campos antigos
soltos com blocos novos no mesmo documento agrupado.

No formato novo, padrões de modelo/coleta vêm das declarações empacotadas do motor,
sem substituições de env. Valores experimentais omitidos, inclusive referências
opcionais nulas, não herdam silenciosamente outro valor do deployment. Os parâmetros
operacionais omitidos continuam seguindo o deployment. A precedência dos overrides
explícitos da API existente permanece; seu controle de ciclo de vida será tratado
na etapa da API de alteração. Esta etapa não afirma mutabilidade em runtime.

Os parâmetros de civil e de comportamento da mobilidade pertencem a
`simulation.json`, em `models.parameters`. Seus defaults são mantidos em
`src/main/resources/config/scenario-defaults.json`, como catálogo interno do motor,
sem includes no `application.conf` e sem substituições de ambiente. O cenário
declara apenas os valores que deseja alterar. Ajustes operacionais da mobilidade,
como workers/landmarks de roteamento e delegação do agendamento, continuam no
contrato de execução de `simulation.settings.json`; seus padrões de deployment
ficam em `config/routing.conf`.

## Schemas e catálogo

Fontes dos contratos: `core/util/ScenarioContracts.scala` e
`core/util/SettingOwnership.scala`. Os schemas são derivados dessas definições:

- Plataforma: `htc-scenarios/schemas/configuration/`.
- Exemplo portátil: `docs/examples/configuration/structured/schemas/`.

```bash
sbt 'runMain org.interscity.htc.core.util.ScenarioContractExport ../htc-scenarios/schemas/configuration'
```

A exportação produz `simulation.schema.json`, `simulation.settings.schema.json` e
`settings-catalog.json`. O catálogo fornece escopo, contrato de tipo e fase de
aplicação; não contém valores de credenciais. Os testes verificam que os schemas
junto ao exemplo correspondem às definições do motor. Após regenerar, atualize
essas cópias a partir dos schemas canônicos.

A validação do leitor usa o vocabulário limitado necessário aos próprios contratos
publicados (tipos, propriedades, campos obrigatórios, enums, constantes e limites).
Não é uma biblioteca geral para schemas arbitrários enviados por clientes. Os
arquivos publicados usam JSON Schema Draft 2020-12 e podem ser validados por
ferramentas externas. Restrições semânticas adicionais, como o quantum do relógio e
as dependências entre parâmetros de um subsistema, continuam nos validadores do
motor/modelo. Arquivos de schema referidos pelo editor não são baixados pelo motor.

## Validação

Resultados de 2026-12-07:

| Verificação | Resultado |
|---|---|
| Testes focados de configuração, modelos e regressão de veículos | 120 testes / 22 suítes passaram |
| Suíte completa, repetição final | 2.226 testes / 395 suítes passaram |
| Testes Python do launcher | 6 passaram |
| Assembly | Passou |
| JSON Schema Draft 2020-12 e exemplos | Validados |
| JVMs reais: legado/agrupado × conservativo/otimista | 4/4 passaram, cada viagem com 420 m |

As contagens de testes Scala se sobrepõem e não devem ser somadas. A comparação
nativa confirmou os mesmos sete eventos de domínio, ticks e velocidades entre os
dois formatos dentro de cada estratégia. Os logs confirmam dois Time Managers
ativos por JVM, acima do padrão de um definido pelo launcher; o arquivo de execução
foi, portanto, aplicado. A velocidade MESO do primeiro trecho foi 36 km/h,
confirmando o parâmetro de modelo `existing-vehicles`.

A primeira execução da suíte completa terminou com um timeout de 10 s no teste
`DelegatedSchedulingCrossOwnerSpec` (2.225 passaram, um falhou). O teste passou
isoladamente (3/3), e a suíte completa passou na repetição sem alterações no código
do scheduler. A causa da ocorrência intermitente não foi determinada; não é
apresentada como corrigida por este trabalho.

Evidência retida: [structured-configuration-20261207.json](validation/structured-configuration-20261207.json).
JAR SHA-256: `f784d6bd446a25ac0b4048cfa73a59931e0d2728e8ff7a4718da95387001dfc1`.
Logs: `/tmp/htc-structured-config-regression.log`,
`/tmp/htc-structured-config-regression-retry.log` e
`/tmp/htc-structured-configuration-20261207/`.

O catálogo contém 290 parâmetros: 65 de modelo, três de coleta científica, 116 de
execução, 91 de infraestrutura e 15 com campo canônico próprio.

Script reproduzível, com diretório de saída novo:

```bash
sbt test assembly
python3 scripts/validate-structured-configuration.py \
  --jar target/scala-3.3.5/hyperbolic-time-chamber-3.17.0.jar \
  --output-root /tmp/htc-configuration-comparison-novo
```

O script valida os exemplos contra os schemas e executa quatro JVMs isoladas: formato antigo equivalente e dois arquivos novos,
cada um com sincronização conservativa e otimista. Confere os
eventos de entrada/saída, velocidades, ticks e a conclusão dos 420 m previstos.
É regressão de configuração, não validação empírica de tráfego.

## Etapas seguintes

A plataforma agora empacota contratos de entrada de atores por cenário, incluindo
tipos dinâmicos declarados e nascimentos conhecidos de transporte público. O catálogo
resolve 33 classes/aliases; campos de estruturas opacas e invariantes do motor não
são apresentados como integralmente validados por JSON Schema. Detalhes na plataforma:
`docs/ACTOR_SCHEMA_PACKAGES.md`.

A descoberta e a aplicação de alterações em execução ainda exigem contratos de
mutabilidade, handlers, invariantes e registro temporal. Os schemas desta etapa
marcam aplicação na preparação, sem prometer edição ao vivo. Consumidores que
capturam valores em `lazy val` ou constroem caches continuam exigindo preparação
antes da inicialização e, quando aplicável, novo processo; não houve uma conversão
geral desses consumidores para reconfiguração dinâmica.
