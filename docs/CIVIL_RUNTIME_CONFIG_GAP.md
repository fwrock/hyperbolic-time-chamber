# Configuração civil por ator em runtime — lacuna documentada

Status: lacuna confirmada (não é bug de UI). Este documento descreve exatamente o
que o motor permite alterar durante a execução, o que ele mantém apenas na
preparação, e o que precisa ser adicionado para que a edição por ator civil
exista em runtime. É o registro do item "per-actor civil config editing" do
trabalho da interface civil em `fwrock/htc-view.git` (branch `feat/civil-ui`).

## Resumo

O painel de variáveis civis da UI (`LiveVariablesPanel`) tem duas abas:

- **Globais** — edita `htc.civil.*` / `htc.police.*`.
- **Ator** — lista os atores civis reportados e mostra o estado por ator
  (somente leitura).

Ambas esbarram no mesmo limite do motor: **não há caminho de edição em runtime
para a configuração civil por ator**, e a configuração global `htc.civil.*` é de
fase de **preparação**, não de runtime. Detalhes abaixo.

## O que existe hoje

### 1. `/api/v1/settings` (camada legada de configuração)

`SettingsRoutes` expõe `GET`/`PUT`/`DELETE` para qualquer chave `htc.*`. O PUT é
atômico, valida primeiro e grava overrides em `SimulatorSettingsRegistry`.

Limitações que afetam a edição civil:

- O comentário do próprio endpoint (linha 26 de `SettingsRoutes.scala`) diz que
  os overrides valem "para tudo o que o motor ler **depois** da chamada (antes
  de `simulation/start`)". Ou seja, o caminho natural é **preparação**, não
  runtime.
- `SettingOwnership.property` marca toda chave de escopo `Model` com
  `"x-htc-apply-phase": "preparation"` (código em
  `core/util/scenario/SettingOwnership.scala`, linha 115). Como
  `htc.civil.*` é escopo `Model` (`scope()` retorna `Model` para qualquer chave
  `htc.civil.*`), **todas** as chaves civis são declaradas como
  `preparation`, nunca como runtime-editable.
- Durante uma execução já preparada, `SimulatorSettingsRegistry.set/setAll`
  rejeita chaves de modelo:
  `require(!ownedByModel(key), "'$key' belongs to the prepared model; use ChangeManager")`
  (a partir de `installModelParameters`, o conjunto de chaves de modelo fica sob
  a posse da execução). Assim, um `PUT /settings` de `htc.civil.*` com a
  simulação rodando é **recusado**, e aponta para o `ChangeManager`.

### 2. `ChangeManager` (mecanismo de alteração em runtime)

`core/change` coordena alterações de parâmetros globais de instâncias de modelo
e alterações individuais de entidades, via `POST /api/v1/simulation/changes`
com `entity: {classType, entityId}`. Só é editável o que está explicitamente
registrado com `"x-htc-runtime-editable": true`.

O que está registrado hoje (único propósito de `BuiltinModelModules` e dos
handlers):

- Global: **apenas** `htc.mobility.meso.bicycle-speed-mps` (`BicycleSpeed`).
- Entidade: **apenas** `CivilEnvironment.legitimacy`, via
  `CivilEnvironmentChanges` (`EntityChangeHandler[CivilEnvironmentState]`),
  registrado em `CivilEnvironment.entityChangeHandler`.

Não existe:

- Nenhum campo de `CivilConfig`, `PoliceConfig`, `EpsteinConfig`,
  `CivilDeterrence*`, `participationTick` etc. marcado runtime-editable no
  `ChangeManager`.
- Nenhum `EntityChangeHandler` para `Civilian` / `Police` (as entidades que
  carregam `PersonState.civil: CivilState` / `civilPolice: PoliceState`).

Consequência direta: **a configuração civil por ator (o `config` que cada
`CivilState`/`PoliceState` carrega) não é editável em runtime por nenhum
caminho.** Ela é lida na carga/preparação do ator e fixada no estado.

### 3. Configuração por ator na preparação (o caminho que existe)

O que existe de "individual" é a própria origem de dados dos atores: o
`data.content` de cada ator no cenário (ou os arquivos/datasets que o alimentam)
são lidos na preparação e convertidos em `CivilState.config` / `PoliceState.config`
via Kryo/Jackson. A via de API para editar isso é **preparação**, não runtime —
`getScenarioConfig` / `saveScenarioConfig` (simedape) e o editor de cenário,
ambos marcados `runtime_editable: false` no documento de cenário
(`ScenarioConfigDoc.runtime_editable`).

Por isso a aba "Ator" do painel é somente leitura e aponta para o editor de
cenário: não há mapeamento entre o `entityId` reportado em runtime e o ator
numérico do cenário que o motor honraria para um patch em runtime.

## Lacuna real e opções para fechar

Para ter edição civil por ator em runtime, é preciso registrar o contrato no
`ChangeManager`. Não é uma mudança de UI; é uma mudança de motor. Ordem de
esforço sugerida (menor → maior):

1. **Campos globais civis runtime-editable.** Adicionar as chaves desejadas de
   `htc.civil.*` (ex.: `htc.civil.epstein.threshold`,
   `htc.civil.detention.maximum-duration-ticks`) ao `ChangeModel` civil marcando
   `"x-htc-runtime-editable": true`, e um handler que atualize o snapshot global.
   Requer que o leitor consulte o snapshot a cada uso (não em `val` de init) —
   ver "Política de leitura dos parâmetros" em `CHANGE_MANAGER.md`.

2. **Campos por ator (CivilState.config / PoliceState.config).** Registrar um
   `EntityChangeHandler[CivilState]` (e `[PoliceState]`) nas entidades
   `Civilian`/`Police`, expondo o mesmo schema do `CivilConfig` e transformando
   o estado local. É o análogo exato do `CivilEnvironmentChanges` para
   `legitimacy`, mas cobrindo o subconjunto do `CivilConfig` que faz sentido
   alterar em runtime (provavelmente comportamento/traços, não a topologia de
   participação já agendada).

3. **(Se necessário)** Um `modelForNamespace("civil")`/handler que valide os
   efeitos colaterais: campos que exigem reagendar wakes ou invalidar caches
   derivados (adesão, HAR runtime, plano de participação) precisam de um
   adaptador, pois o contrato atual do `ChangeManager` proíbe handlers de
   alterar relógio/agenda do ator (ver `CHANGE_MANAGER.md`, "Contrato de
   aplicação").

## Decisão tomada para a UI (registro)

Enquanto a lacuna do motor existir, a interface civil adota:

- **Globais:** edita `htc.civil.*`/`htc.police.*` via `/settings` como
  configuração de **preparação** (equivalente ao painel Env/Settings do
  simulador), deixando explícito que a aplicação é na próxima execução, não na
  atual.
- **Ator:** somente leitura, listando o estado reportado e apontando mudanças
  estruturais para o editor de cenário (preparação).

Quando os itens 1–3 acima forem implementados no motor, o painel passa a usar
`POST /api/v1/simulation/changes` para os campos civis runtime-editable em vez
de `/settings`.

## Arquivos de referência

- `core/util/scenario/SettingOwnership.scala` — escopos e `x-htc-apply-phase`.
- `core/api/SettingsRoutes.scala` — endpoint `/settings` e o comentário sobre
  "antes de `simulation/start`".
- `core/api/SimulatorSettingsRegistry.scala` — `set/setAll`, `ownedByModel`,
  `installModelParameters` e a rejeição de chaves de modelo durante a execução.
- `core/change/*` — `ChangeManager`, contrato e handlers.
- `model/civil/support/CivilEnvironmentChanges.scala` — o único
  `EntityChangeHandler` civil existente (`legitimacy`).
- `model/configuration/BuiltinModelModules.scala` — `BicycleSpeed` como único
  parâmetro global runtime-editable; `entitySchemas` civil só para
  `CivilEnvironment`.
- `docs/CHANGE_MANAGER.md` — contrato completo de alteração em runtime e a lista
  de campos adaptados.
- `htc-view` `apps/web/components/live/LiveVariablesPanel.tsx` — o painel que
  consome estes limites.
