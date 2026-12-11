# Entradas de configuração

A release do HTC define o contrato de entrada. O motor lê apenas o contrato
atual: não seleciona leitores por versões históricas nem converte cenários
antigos. Ao atualizar a release, os consumidores devem adaptar suas entradas.
`format` identifica o tipo do documento, sem número de versão.

## Responsabilidades

| Entrada | Responsabilidade |
|---|---|
| `application.conf`, deployment e envs | Infraestrutura, conexões e identidade dos processos |
| `simulation.json` | Experimento, instâncias de modelos, parâmetros, recursos e coleta científica |
| `simulation.settings.json` | Estratégias e quantidades de organização da execução |
| Fontes dos atores | Valores individuais de cada entidade |

O [exemplo completo](examples/configuration/structured/simulation.json) usa
`"format": "htc.simulation"`, `models[]` e descritores em
`resources.globalDataSources`. O catálogo, os bindings e a preparação nos nós
estão descritos em [MODELS_CONFIGURATION.md](MODELS_CONFIGURATION.md).

O leitor público é o mesmo para arquivos e descoberta de cenários pela API.
O PUT de configuração recebe `{ "simulation": <documento>, "executionSettings":
<perfil> }`, usando os mesmos documentos do disco. O perfil é opcional quando
não há `executionSettingsFile`; quando há, seu conteúdo acompanha o pedido.
Esse envelope é um DTO HTTP, não um formato de arquivo. A classe `Simulation` é a representação interna normalizada,
usada entre componentes e nós; seu JSON não constitui outro formato público de
entrada. Nos arquivos, entradas planas, wrappers `simulation`, `models` como objeto e tags de
versões anteriores são rejeitados.

## Organização do cenário

- `scenario`: identidade, nome e descrição.
- `clock`: início, duração e instante inicial; `tickDuration` define os segundos
  por tick. `endTick`, quando presente, deve ser início mais duração.
- `random`: seed do experimento.
- `resources`: fontes dos atores e descritores dos datasets globais.
- `population`: seleção parcial, modificações e filtros.
- `models`: array de instâncias com `id`, `namespaces`, `parameters`, `resources`
  e `bindings`, conforme o catálogo das implementações.
- `observations.parameters`: parâmetros da coleta científica.
- `executionSettingsFile`: caminho relativo ao cenário para o perfil de execução.

Os defaults científicos vêm das declarações do modelo, evitando que configurações
de deployment alterem silenciosamente o experimento. Valores de infraestrutura
não podem aparecer nos parâmetros do modelo ou do perfil de execução. Os
parâmetros são validados com seus tipos JSON, sem coerção de strings para números.

## Perfil de execução

O documento usa `"format": "htc.simulation-settings"` e quatro grupos:

| Grupo | Conteúdo |
|---|---|
| `synchronization` | Time Manager e parâmetros de sincronização |
| `reporters` | Estratégias e quantidades dos reporters |
| `allocation` | Política e parâmetros de distribuição de carga |
| `execution` | Carga progressiva, warmup e cache de cálculos |

As configurações `parameters` de cada grupo obedecem ao catálogo de propriedade.
`execution.warmupTargets` e `execution.calculationCache` são campos explícitos.
Caminhos do perfil são resolvidos pelo diretório do próprio perfil, enquanto
caminhos de recursos e atores são relativos ao cenário. Referências relativas
não são interpretadas sem um diretório de origem.

## Schemas e validação

Os contratos usam JSON Schema Draft 2020-12. Essa identificação é a versão do
padrão JSON Schema, não uma seleção de versões da entrada do HTC. Os arquivos
publicados em [schemas](examples/configuration/structured/schemas/simulation.schema.json)
são gerados das mesmas declarações usadas pelo leitor. Os schemas de entidades
alteráveis e de parâmetros pertencem ao catálogo de cada modelo.

A validação rejeita campos desconhecidos, JSON duplicado, propriedade incorreta,
referências inválidas e divergência entre o adaptador de runtime e as classes dos
atores. A instalação de settings ocorre depois da validação completa, sem
publicar configuração parcial.

[CHANGE_MANAGER.md](CHANGE_MANAGER.md) descreve as alterações permitidas durante
a execução. Os demais campos só podem ser definidos na preparação de um cenário.
Ferramentas e geradores externos devem publicar o contrato da release atual;
não há uma camada de tradução no motor para versões antigas dessas ferramentas.
