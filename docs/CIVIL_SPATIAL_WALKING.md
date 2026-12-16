# Caminhada física: links e cruzamentos

Implementação em `hybrid` e `mobility`, com resolução compartilhada em
`model.spatial.walking`. `Person` mantém identidade, plano e métricas nativos;
`Link` e `Node` mantêm a autoridade física de seus domínios e delegam o processamento ao handler comum.
Epstein, Lemos, HAR e suas regras não são dependências dessa camada.

Sem `spatial.config.road`, a configuração permanece exclusivamente pedestre.
A [extensão de corredor compartilhado](CIVIL_SPATIAL_SHARED_ROAD.md) acrescenta
ocupação veicular no MICRO e uma aproximação conservadora MESO em links retos
de uma faixa. A [passagem veicular atômica](CIVIL_SPATIAL_ATOMIC_JUNCTION.md)
acrescenta reservas no Node e conectores MICRO. **C2/C3 ainda não estão completos**:
geometrias gerais, múltiplas faixas e outros tipos veiculares continuam pendentes.
A parte pedestre de C3 já oferece transferência entre domínios e ocupação do node.

## Habilitação

Um `WalkLeg` sem `spatial` conserva a caminhada mesoscópica atual. A caminhada
física é explícita no plano, inclusive para pessoas comuns, sem trocar sua classe.
Não há conversão automática de rotas legadas em trajetórias métricas.

```json
{
  "kind": "WalkLeg",
  "originNodeId": 10,
  "destinationNodeId": 20,
  "spatial": {
    "linkId": 1,
    "points": [{"x": 0.5, "y": 0.5}, {"x": 4.5, "y": 0.5}],
    "speedMetersPerSecond": 1.0
  }
}
```

O estado do link recebe somente a referência estática e o subestado dinâmico:

```json
{
  "spatial": {
    "config": {
      "topologyId": "walkway",
      "topologySha256": "<hash semântico de 64 caracteres hexadecimais>"
    }
  }
}
```

Sem `road`, o link deve ser MESO, com `lanes=0`, `capacity=0`, calçada habilitada e sem
capacidade MESO separada. Outras combinações são rejeitadas na construção do
estado. Solicitações veiculares a esse link são erros de cenário explícitos.
O relógio externo deve ter um segundo por tick. As extremidades lógicas da
caminhada devem corresponder às do link, em qualquer sentido.

## Rota entre domínios

`spatial.continuation` estende a rota alternando `Node` e `Link`. Cada seção tem
`domain: {kind, id}` e `points` métricos próprios. Exemplo: o link 1 contém os
pontos `(0.5,0.5) → (2.5,0.5)`; o node 20 contém `(3.5,0.5) → (5.5,0.5)`; o link 2
contém `(6.5,0.5) → (8.5,0.5)`. A distância total é 8 m, incluindo as duas pontes
de 1 m entre domínios. Sem `continuation`, o formato anterior permanece válido.

Os três atores recebem `spatial.config` com o mesmo recurso e hash. A topologia
deve atribuir células distintas aos domínios; IDs iguais de Link e Node não
confundem a autoridade. Cada seção é validada pelo solver do seu próprio domínio.
Uma ponte deve ligar células adjacentes por uma face, caber em um segundo à
velocidade da rota e não atravessar uma terceira célula. Links também verificam
as extremidades lógicas da seção recebida. Há até 63 seções e 256 pontos no total.

O Node reutiliza a leitura de sinais e os vínculos de movimentos da mobilidade,
sem consumir capacidade ou criar filas veiculares. Um sinal alterado no próprio
tick de decisão só afeta o próximo fechamento, independentemente da ordem de
entrega. Sem `spatial.config.junction`, o domínio do Node é exclusivamente
pedestre e rejeita pedidos veiculares. A extensão atômica habilita explicitamente
os corredores veiculares do cruzamento.

Na fronteira, a origem pede uma reserva da célula de entrada ao destino. Espaço
ocupado ou vermelho conserva a posição e produz nova tentativa. Após a reserva,
a origem envia a confirmação; sua célula continua bloqueada fisicamente até a
resposta de confirmação. A reserva bloqueia a entrada no destino antes da
admissão. Apenas o destino confirmado integra a próxima seção, começando no
intervalo seguinte. Isso é conservador e acrescenta latência de protocolo;
não representa uma calibração de tempo de travessia.

As chaves de transferência incluem identidade, geração, seção e revisão da
origem. Reservas, fases pendentes, respostas e observações de sinal vivem no
subestado serializável. A correlação de respostas usa as obrigações do runtime.
Destruição da pessoa envia cancelamento aos domínios da rota, removendo também
reservas e impedindo que mensagens tardias ressuscitem a caminhada. Pedidos e
confirmações repetidos retornam o resultado conhecido. Extensão desabilitada,
rota/hash divergente e orçamento esgotado durante uma transferência são erros
explícitos de configuração; não há recuperação automática desses cenários.

Os labels `spatial_transfer_requested`, `spatial_transfer_reserved`,
`spatial_transfer_departed`, `spatial_transfer_committed` e
`spatial_transfer_released` registram as etapas por `report()`.

## Recurso estático

O módulo `mobility` oferece o papel opcional `spatialTopology`, com loader
`spatial-topology` e fonte JSON. No formato corrente, `models[].resources`
associa esse papel ao ID de `resources.globalDataSources`. O arquivo segue
`SpatialTopologyDefinition`, como a fixture de rua/cruzamento existente.
Um recurso pode conter vários domínios; cada link usa apenas suas próprias células.

`ModelCatalog` lê, verifica o hash de arquivo quando declarado e prepara a malha
no dispatcher de preparação. `ChangeSession` compartilha a geometria preparada
somente para leitura e a libera ao encerrar a execução. Não há leitura de arquivo,
rasterização ou consulta ao estado de outro ator durante o movimento. A topologia
não é incluída no snapshot do link ou da pessoa.

`topologySha256` fixa o hash da definição desserializada e reserializada pelo
codec Scala; ele difere do SHA-256 dos bytes de arquivo do descritor global.
Para calculá-lo com o mesmo codec e validar a malha:

```bash
sbt 'runMain org.interscity.htc.model.spatial.walking.SpatialTopologyResources caminho/topologia.json'
```

O catálogo de modelos exportado pelo motor inclui o novo papel. O validador
abaixo exporta os contratos do próprio jar para seu diretório isolado antes
de gerar os cenários.

## Protocolo e tempo

`BeginSpatialWalk` e `CancelSpatialWalk` carregam geração monotônica por pessoa.
O link guarda remetente, sequência, tick e comando no subestado serializável.
Comandos de tick t são fechados a partir de t+1, em ordem reproduzível; uma
mensagem recebida antes/depois do wake do próprio tick não muda esse resultado.

O link integra primeiro o intervalo encerrado no tick, depois aplica comandos
fechados. Admissão não integra movimento retroativo. O primeiro deslocamento
acontece no intervalo seguinte à admissão. A pessoa suspende seu wake de viagem;
ela não usa uma previsão de chegada para concluir a caminhada.

Todos os pedidos recebem resultado tipado: início, conclusão já conhecida,
cancelamento, falta de espaço, extensão desabilitada, rota inválida, geração
obsoleta ou orçamento excedido. Falta de espaço conserva a origem e fornece
tick de nova tentativa. Rejeições permanentes seguem o fluxo nativo de viagem
abortada, sem relatar caminhada concluída. Atualizações de progresso são enviadas
sem criar espera por confirmação da pessoa; apenas a conclusão efetiva avança
o plano e contabiliza a distância.

Uma intenção avança no máximo a velocidade configurada em um segundo. Ao atingir
um waypoint, o saldo daquele intervalo não é usado para fazer outro segmento;
é uma discretização conservadora explícita. O solver testa todo o trajeto varrido
e mantém a posição quando ocupado. Não implementa desvio, escolha social de
trajetória, boids ou obstáculos dinâmicos.

Snapshots incluem ocupação, progresso, fila e resultados por identidade/geração;
a obrigação de resposta da pessoa usa o mecanismo existente do runtime.
Comandos repetidos não reiniciam caminhadas nem ressuscitam gerações concluídas
ou canceladas. O registro retém a última geração por identidade até o limite
configurado (`maxEntities`, padrão 10 mil); a fila tem orçamento separado
(`maxPendingCommands`, padrão 20 mil). São limites de proteção, não capacidade
de escala medida. Uma rota aceita entre dois e 256 pontos.

Wakes físicos são combinados com os wakes já existentes do link. Um link com
pedestres continua trabalhando sem carros; depois da última saída/cancelamento,
não continua em polling por causa da extensão. Pedestres não entram nas contagens
ou nas médias veiculares. Posições, distância e conclusão usam `report()` com
label `spatial_walk_progress`.

## Verificação reproduzível

```bash
sbt 'testOnly org.interscity.htc.model.spatial.* org.interscity.htc.model.*.actor.*NativeSpatialWalkingSpec org.interscity.htc.core.change.SpatialResourceSessionSpec org.interscity.htc.model.*.support.node.*'
sbt assembly
python3 scripts/validate-spatial-walking.py --jar caminho/motor.jar --output-root /tmp/htc-spatial-walking-check
```

O script cria oito execuções single-node isoladas: legado, física em um link,
Link–Node–Link e Link–Node–Link com TrafficSignal em cada namespace, com duas
pessoas e sem veículos. Verifica espera por admissão e sinal, conclusões,
distâncias, posições e confirmação/liberação de cada transferência.
`--modes` e `--namespaces` selecionam um subconjunto.
Resultados e logs ficam no diretório escolhido; serviços compartilhados não
são necessários. Os testes de atores exercitam callbacks e snapshots reais,
com transporte substituído por uma fila de teste; a execução pelo jar verifica
também carregamento, transporte e fechamento do runtime.

Verificação do primeiro incremento em 2026-12-15: 203 testes passaram em 33 suítes, assembly aprovado
e quatro execuções nativas concluídas. Duas caminhadas de 4 m por execução:
chegadas `[4,4]` no legado e `[6,8]` no físico, nos dois namespaces. A diferença
inclui fechamento de lote e espera por admissão, não calibração de tráfego.
Evidência persistente em [validação C2](validation/civil-spatial-walking-20261215.json).

Validação da transferência pedestre em 2026-12-15: 202 testes distintos passaram
em 14 suítes, incluindo regressões de sinais/capacidade/conflitos veiculares do
Node, assembly aprovado e oito execuções reais concluídas. Nos dois namespaces,
as chegadas foram `[4,4]` no legado, `[6,8]` no físico de um link, `[14,19]` na rota
de três domínios e `[22,27]` com vermelho até o tick 12. Cada rota de três domínios
mediu 8 m por pessoa, com quatro confirmações e quatro liberações por execução.
Os testes também cobrem mensagens repetidas, cancelamento em diferentes fases,
restauração do subestado durante a passagem e ordem inversa de wakes dos domínios.
Evidência persistente em [validação da transferência](validation/civil-spatial-transfer-20261215.json).
