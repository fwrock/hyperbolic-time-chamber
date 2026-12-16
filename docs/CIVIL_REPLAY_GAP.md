# Civil no modo replay — lacuna e superfície atual

Status: lacuna documentada. O modo live da UI civil (marcadores + painel) já
consome o canal `civil_*` / `har_*`. O modo replay ainda não tem um canal
equivalente. Este documento registra por quê e quais são as saídas possíveis.

## O que o replay ingere hoje

O ETL de replay (`htc-replay/etl`, `Main.scala`) lê os eventos crus de uma
execução e produz os artefatos consumidos pela UI via
`/api/replay/<scenario>`:

- `link_events` / `emission_events` → segmentos de veículos (camadas de tráfego).
- `person_events.json` — eventos no nível da pessoa para a visão "Pulso":
  `person_activity_start`, `person_trip_started`, `person_walking_start`, e o
  `enter_link` dos carros que carregam uma pessoa (identificados por
  `vehicle_id` no `person_trip_started`). Ver `transform/PersonEvents.scala`.
- `persons.json` — onde cada pessoa começa (primeira atividade). Ver
  `ScenarioReader.readPersonStarts`.

O ETL **não** reconhece nenhum rótulo `civil_*` nem `har_*`
(`civil_participation`, `civil_evaluation`, `civil_transition`,
`civil_social_state_changed`, `civil_police_patrol`, `har_attack_capture`,
`har_retreat`, etc.). O parse é um `when` fechado sobre os rótulos acima; os
eventos civis passam despercebidos e não chegam a nenhum artefato.

Consequência: **o replay não consegue reconstruir a atividade civil** (atores
`Civilian`/`Police`, estado social, avaliação, participação, times HAR). Hoje a
superfície civil é **somente live**, como o próprio resumo do painel já indica.

## Por que o canal não é reusável como está

- O store live (`htc-ui` `civilActivityStore.ts`) chaveia atores por
  `env.entityId`, o `Civilian`/`Police` que reportou. No replay, a reconstrução
  depende de conseguir o mesmo mapeamento de volta a partir do evento cru — os
  rótulos civis em geral **não carregam `id` explícito**, só o `entityId` do
  envelope. O ETL de replay precisaria reter esse envelope (ou o `entityId`)
  para indexar os atores da mesma forma.
- O live ingere envelopes `civil_*`/`har_*` já resolvidos em posição (via
  `node_id`/`link_id` → geometria). O ETL replay resolve geometria de
  veículos/pessoas em `BuildFrames`; para civil seria preciso um caminho
  equivalente que consuma os `node_id`/`link_id` dos eventos civis e produza
  `[lon, lat]` na mesma moldura que os segmentos.

## Saídas possíveis (nenhuma implementada)

1. **Derivar estado civil de eventos de pessoa (menor esforço).** O replay já
   produz `person_events.json`/`persons.json`. A partir deles, a UI pode exibir
   uma aproximação por pessoa — mas isso **não** reflete o modelo civil real
   (comportamento, avaliação, participação, times), só as pessoas que também são
   a base demográfica. Engana ao parecer civil sem ser.
2. **Adicionar ingestão civil ao ETL replay (caminho correto).** Registrar os
   rótulos `civil_*`/`har_*` em `EventDataParser`/`PersonEvents` (ou um novo
   `CivilEvents`), construir `civil_events.json` com `entityId`, `kind`,
   `node_id`/`link_id` resolvidos em posição, e fazer a UI replay consumir esse
   artefato pelo mesmo `civilActivityStore` (monotônico, limitado a 2000
   eventos). É trabalho de ETL + UI, não de motor de simulação.
3. **Manter civil como live-only.** Documentar explicitamente que o replay não
   mostra atividade civil e desativar/omitir o seletor civil no replay-viewer em
   vez de mostrar um painel vazio.

## Decisão tomada para a UI (registro)

Enquanto o item 2 não existir, a visão replay permanece sem civil. A escolha
registrada é **não** criar uma aproximação por pessoa (item 1), para não
apresentar dados de pessoa como se fossem do modelo civil; a superfície civil
fica limitada ao modo live. Quando o ETL replay passar a emitir
`civil_events.json`, a UI reaproveita o store existente sem mudar o modelo.

## Arquivos de referência

- `htc-replay/etl/src/main/scala/htcreplay/Main.scala` — artefatos de saída e
  `hasPersonEvents`/`personCount` no manifest.
- `htc-replay/etl/src/main/scala/htcreplay/transform/PersonEvents.scala` — os
  únicos rótulos de pessoa reconhecidos.
- `htc-ui/apps/web/app/api/replay/[scenario]/route.ts` — como os artefatos são
  servidos; a UI deste caminho não tem rota `civil_events`.
- `htc-ui/apps/web/components/live/live/civilActivityStore.ts` — store que o
  replay reusaria (item 2), hoje alimentado apenas pelo live
  (`useLiveSegments.ts`).
- `docs/CIVIL_RUNTIME_CONFIG_GAP.md` — a lacuna irmã (configuração civil por ator
  em runtime).
