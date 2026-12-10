# Modelos, contratos e preparação global

O cenário representa cada instância em `models[]`. A release define o contrato;
não há leitores para entradas de releases anteriores. O [exemplo completo](examples/configuration/structured/simulation.json)
usa o contrato atual e um único schema público.

```json
{
  "format": "htc.simulation",
  "scenario": {"name": "urban"},
  "clock": {"duration": 3600, "startRealTime": "2025-01-01T00:00:00.000"},
  "random": {"seed": 42},
  "resources": {
    "globalDataSources": [{
      "id": "road-network",
      "loader": "road-network",
      "dataSource": {"sourceType": "json", "info": {"path": "data/city_map.json"}}
    }],
    "actorsDataSources": []
  },
  "models": [
    {
      "id": "transport",
      "namespaces": ["mobility"],
      "parameters": {"htc.mobility.meso.bicycle-speed-mps": 6.5},
      "resources": {"roadNetwork": "road-network"}
    },
    {"id": "society", "namespaces": ["civil"], "parameters": {}},
    {
      "id": "civil-transport",
      "namespaces": ["civil-mobility"],
      "parameters": {},
      "bindings": {"civil": "society", "mobility": "transport"}
    }
  ]
}
```

`id` identifica a instância. `namespaces` é sempre um array de nomes registrados
no catálogo; a grafia singular `namespace` é rejeitada nesse formato. Uma
instância pode reunir namespaces com vocabulários de propriedades distintos.
O acoplamento é outra instância de modelo, e seus `bindings` referenciam os IDs
dos modelos participantes. Referências inexistentes, namespaces incompatíveis,
IDs duplicados, papéis desconhecidos e parâmetros fora dos contratos falham na
validação, antes da instalação.

Declarar modelos não gera entidades automaticamente: as fontes em
`actorsDataSources` continuam definindo a população. O catálogo declara a
implementação disponível, suas dependências e seus dados; o comportamento de
comunicação continua pertencendo à implementação dos modelos.

## Dados pequenos e recursos externos

`parameters` contém valores pequenos, validados pelo schema de cada namespace.
Esses valores e seus contratos são instalados em todos os nós antes da carga de
atores. Os adaptadores também instalam a camada inicial dos leitores de
configuração; parâmetros de modelo de outro cenário local não têm precedência.
Módulos ausentes recebem defaults de preparação, evitando herdar um acoplamento
habilitado em outra configuração local. `resources` de cada modelo associa um papel (por exemplo, `roadNetwork`)
a um descritor em `resources.globalDataSources`.

O arquivo grande não é configuração nem payload de mensagem. O descritor contém
identidade, loader, tipo da origem, caminho e opcionalmente `sha256` hexadecimal.
Os caminhos relativos são resolvidos pelo diretório do cenário. Configuração
inline exige caminhos absolutos para esses recursos.

O loader inicial `road-network` aceita JSON e SQLite (`sourceType: "sqlite"`,
com extensão `.db`) e utiliza o carregador de grafo já existente. Cada máquina
precisa enxergar o caminho recebido: arquivo pré-distribuído ou volume central
montado no mesmo caminho. Essa implementação não transfere o arquivo, não faz
broadcast do grafo e não implementa download HTTP/S3. Novas origens e loaders
precisam de implementação própria; o contrato atual de origem é baseado em
arquivo local/montado. Um SHA-256 informado é verificado por streaming em cada
nó antes da leitura pelo loader; use-o para fixar a mesma versão do dataset em
todos os participantes.

Cada nó executa a preparação no `pekko.actor.io-dispatcher`. Enquanto isso, seu
ator de controle continua atendendo mensagens. O coordenador espera todos os
`NodeReady` antes de iniciar os gerenciadores de carga. Falhas de arquivo,
checksum ou loader impedem essa liberação. Não há recuperação por timeout.
O warmup posterior continua responsável por cálculos derivados, como índices de
roteamento. O grafo já pode ser lido durante a inicialização dos atores.

A sessão expõe `resource(modelId, role)` para recursos locais; esses valores nunca
são serializados no protocolo de controle. O fim da execução invalida a sessão e
libera seus recursos `AutoCloseable`. Loaders devem fornecer fechamento idempotente
e breve. Recursos que terminam de carregar depois do cancelamento também são
liberados. O encerramento não apaga arquivos de origem.

## Catálogo e schemas

`ModelBindings.modelModules` registra implementações de `core.modelbinding.ModelModule`.
Cada módulo declara schema de parâmetros, defaults, schemas das entidades
alteráveis, papéis de recursos/loaders, papéis de bindings e suporte ou não a
múltiplas instâncias. `validate` verifica dependências da implementação;
`configure` e `initialSettings` fazem a adaptação aos leitores existentes.
O core não referencia classes dos modelos.

Os contratos usam JSON Schema Draft 2020-12. Os schemas dos parâmetros e das
entidades usam referências locais, sem acesso à rede durante validação. Um módulo
isolado pode usar `$defs` e restrições entre campos. Para reunir vários namespaces
em uma instância, seus contratos devem ter propriedades autocontidas e sem nomes
sobrepostos; restrições na raiz que não possam ser compostas são rejeitadas.
Modelos que exigem contratos entre campos mais complexos devem fornecer um módulo
próprio para esse contrato.

Os schemas publicados ficam em [schemas](examples/configuration/structured/schemas/simulation.schema.json)
e [schemas/models](examples/configuration/structured/schemas/models/index.json).
Para regenerar:

```sh
sbt 'runMain org.interscity.htc.core.util.scenario.ScenarioContractExport docs/examples/configuration/structured/schemas'
sbt 'runMain org.interscity.htc.core.modelbinding.ModelCatalogExport docs/examples/configuration/structured/schemas/models'
```

O catálogo também está disponível em `GET /api/v1/models/catalog`. O registro é
explícito em código, não carregamento de classes arbitrárias informado pelo JSON.

## Implementações atuais e limites

Os adaptadores `hybrid` e `mobility` registram os namespaces de domínio `mobility`,
`civil` e `civil-mobility`. A escolha do adaptador continua em
`htc.model.namespace`/`HTC_MODEL_NAMESPACE`, fixada no início da JVM; ela determina
as classes de atores e não equivale aos namespaces declarados em `models[]`.
Apenas um desses adaptadores pode operar por JVM.

O catálogo genérico aceita várias instâncias da mesma implementação quando o
módulo anuncia `multipleInstances=true`. Os modelos existentes ainda usam
utilitários e configurações globais na JVM e anunciam `false`: uma segunda
instância do mesmo namespace é rejeitada, evitando duas instâncias que, na
prática, compartilhassem os mesmos valores. Isolar seus atores, populações e
caches por instância continua necessário para remover esse limite.

O `CityMapUtil` existente fixa o grafo na primeira inicialização. Outra rede na
mesma JVM exige reinício; o loader rejeita uma troca silenciosa de caminho.
O catálogo disponibiliza o papel `roadNetwork`. Os caminhos explícitos
`resources.transitMapFile` e `resources.transitRoutesFile` atendem o transporte
público; sua preparação pelo catálogo ainda precisa de loaders próprios.

Os parâmetros usam os nomes `htc.*`. Os de
`htc.civil.road-coupling.*` pertencem ao namespace `civil-mobility`; os demais de
civil pertencem a `civil`, e os de mobilidade/roteamento a `mobility`.
`modeChoice` e `plugins` ficam dentro de `parameters` da instância de mobilidade.
Na preparação, parâmetros de modelo não podem coexistir com overrides na API antiga de
settings: coloque seus valores em `models[].parameters`. Durante uma execução
preparada, escritas desses parâmetros em `/settings` são rejeitadas; alterações
permitidas seguem pelo `ChangeManager`, e as demais exigem preparar outro cenário.

A leitura durante a execução usa snapshots imutáveis via
`ChangeRuntime(system).current.parameters(modelId)`. Uma leitura captura uma
revisão; campos copiados para caches não são atualizados automaticamente.
A adoção inicial e os endpoints de alteração estão descritos em
[CHANGE_MANAGER.md](CHANGE_MANAGER.md). Time Warp continua sem suporte a
alterações durante a execução.
