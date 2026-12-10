# ChangeManager — alterações durante a execução

Status: primeira implementação em `core.change`, para execução conservativa.
Integração com Time Warp fica para uma etapa futura e solicitações nesse modo são
rejeitadas explicitamente. A adoção pelos modelos depende do registro dos seus
contratos e handlers; campos existentes não ganham mutabilidade automaticamente.

## Registro e instalação dos contratos

`ModelBindings.changeModels(simulation)` retorna as instâncias `ChangeModel` que
o modelo suporta. Cada declaração contém `id`, `namespaces`, parâmetros iniciais
como objeto JSON, schema desses parâmetros e schemas dos tipos de entidade
alteráveis. O hook retorna descrições pequenas; não deve executar I/O bloqueante
ou carregar datasets. O padrão consulta `modelCatalog.definitions(simulation)`. O catálogo é registrado
pelo adaptador em `ModelBindings.modelModules`; o core não importa tipos dos modelos.

Na preparação, `SimulationManager` cria um `ChangeManager` por execução. Ele
instala os contratos e snapshots iniciais nos nós Up participantes e aguarda todos
os acknowledgements antes de criar os gerenciadores que iniciam a carga dos atores.
O mesmo identificador de execução é usado pelo serviço de compartilhamento eventual
quando este estiver habilitado. O encerramento do manager invalida as sessões locais.

O formato `htc.simulation` conecta `models: [{id, namespaces, parameters,
resources, bindings}]` ao catálogo e à preparação distribuída. Consulte
[MODELS_CONFIGURATION.md](MODELS_CONFIGURATION.md) para o contrato e as limitações
atuais das implementações. As descrições de recursos seguem nos contratos; cada
nó carrega seus próprios arquivos no `io-dispatcher`, sem enviar o dataset por
mensagens. `NodeReady` só é emitido após esse carregamento.

## API e schemas

Os contratos de alteração usam JSON Schema Draft 2020-12, validados com NetworkNT.
Referências devem ser locais (`#...`, `$defs`); referências externas e identificadores
aninhados de schema não são suportados pelo protocolo de alteração, evitando I/O
durante validação em atores. Somente propriedades de primeiro nível marcadas com
`"x-htc-runtime-editable": true` e sem `readOnly: true` podem ser alteradas.
Os schemas não recebem coerção de strings para números ou booleanos.

O patch é um objeto JSON parcial: substitui as propriedades indicadas, preserva
as restantes e valida o candidato completo. Não é JSON Patch RFC 6902 ou Merge
Patch RFC 7396: `null` representa um valor, não uma remoção de propriedade.

```scala
import org.interscity.htc.core.change.*
import org.interscity.htc.core.shared.SharedCodec

val session = ChangeRuntime(context.system).current
val snapshot = session.parameters("society")
val threshold = snapshot.get("threshold", SharedCodec.json[Double]("number.v1"))

session.manager ! ChangeRequest(
  runId = session.runId,
  id = "change-001",
  modelId = "society",
  patch = """{"threshold":0.2}"""
)
```

Adicionar `atTick = Some(1000L)` agenda a aplicação. Adicionar
`entity = Some(EntityTarget(classType, entityId))` seleciona um ator, usando seu
tipo registrado no runtime e ID numérico em formato string. Sem `entity`, a mudança
atinge o snapshot global daquela instância de modelo. A consulta de localização
do ator usa as tabelas dos Time Managers existentes, sem criar um índice central
adicional de milhões de referências. Alvos inexistentes ou terminais são rejeitados.

O solicitante recebe `ChangeWire.Accepted` e, posteriormente, `Applied` ou
`Rejected`. Um comando pode ser rejeitado antes da aceitação. `Applied` significa
que os destinos confirmaram a instalação, não que os leitores já consultaram o
novo valor. As respostas incluem o identificador da execução para correlação.
A interface REST também está disponível; `Submit` retorna apenas a primeira
aceitação ou rejeição, e `GetStatus` consulta o resultado posterior pelo ID.
Clientes por mensagens que enviam `ChangeRequest` diretamente continuam recebendo
aceitação e resultado final.

Um ator solicitante não deve manter um evento espontâneo aberto aguardando
`Applied` de uma alteração em um tick futuro: isso impediria o avanço necessário
para aplicá-la. A aceitação do agendamento permite concluir o callback atual;
a aplicação futura é observada em outro processamento.

IDs são idempotentes dentro da execução: uma solicitação idêntica recebe seu
resultado anterior; reutilizar o ID com outro conteúdo é rejeitado. Revisões são
atribuídas na ordem de aplicação, permitindo uma alteração imediata ultrapassar
uma alteração ainda agendada para o futuro. A primeira versão aceita até 10.000
comandos validados por execução e documentos JSON de até 256 KiB.

Para entidades, o ator sobrescreve `entityChangeHandler` com um
`EntityChangeHandler[T]`: identifica o modelo e tipo da entidade, fornece o mesmo
schema registrado, expõe seus parâmetros atuais e transforma o estado local.
Validação e aplicação respondem também em casos de recusa. O candidato é
recalculado na aplicação, preservando os campos não alterados do estado mais
recente. Os handlers devem validar antes de causar efeitos e não podem iniciar
operações assíncronas ou round-trips necessários para concluir a alteração.
O manager não reenvia a fase de aplicação: a deduplicação dos comandos fica no
manager da execução, que falha explicitamente se reiniciar.
O handler não altera o relógio do ator e não agenda nem cancela wakes. Campos que
exijam esses efeitos precisam de um adaptador específico antes de serem declarados
mutáveis nesse contrato.

## Contrato de aplicação

O `ChangeManager` coordena alterações de parâmetros globais de uma instância de
modelo e alterações individuais de entidades. Cada implementação deverá declarar
nos seus schemas quais operações aceita durante a execução e fornecer os handlers
que preservam suas invariantes. Aceitar um campo na configuração inicial não
significa que ele pode ser alterado em runtime.

O agendamento é opcional:

- **Imediato, sem agendamento:** aplicar sem suspender o avanço do Time Manager.
  Atores que consultam novamente o valor percebem a mudança após sua instalação
  local. Não há garantia de um único tick de ativação nem de observação simultânea
  entre nós. Não é uma solicitação implícita de pausa no próximo ponto seguro.
- **Agendado:** registrar a alteração na agenda da simulação, inclusive se não
  houver outro evento naquele tick. A aplicação precede os eventos normais desse
  tick. Um tick já liberado para processamento não deve ser reinterpretado
  silenciosamente como outro; a política inicial proposta é rejeitar a solicitação.

As solicitações têm identidade por execução e por comando, com tratamento
de duplicatas, ordenação por destino e confirmação que distinga aceitação de
aplicação concluída. A ordem dos comandos agendados na mesma fronteira deve ser
definida e registrada.

## Aplicação agendada na execução conservativa

O `ChangeManager` participa do protocolo de agendamento/coordenação com o Time
Manager. A espera suspende a liberação de trabalho lógico, seguindo o princípio de
handshakes usado pelo progressive load e pelo balanceamento; não bloqueia uma
thread. O ponto exato de integração deve respeitar as obrigações do runtime ativo.

1. Validar o comando e preparar os dados necessários nos destinos, antes de
   interromper a liberação de trabalho sempre que possível.
2. O protocolo de tempo deixa de liberar novo trabalho e aguarda a conclusão do
   trabalho já liberado, incluindo interações e mensagens em trânsito contabilizadas
   pelo runtime. Observar mailboxes vazias ou somente eventos espontâneos concluídos
   não demonstra quiescência.
3. Aplicar as alterações nos destinos e aguardar suas confirmações.
4. Liberar a execução somente após todas as confirmações exigidas.

Essa espera é um estado do protocolo, conduzido por mensagens. Não deve usar
`Await`, bloquear dispatchers ou criar locks aguardados por milhões de atores.
O próprio evento de agendamento do `ChangeManager` não pode formar um ciclo em que
o Time Manager espera seu término enquanto ele espera a quiescência do Time Manager.
Handlers de aplicação devem conseguir concluir sem uma interação que dependa da
retomada dos ticks.

Alterações individuais devem ser aplicadas pelo próprio ator, por sua mailbox e
handler, sem escrita externa direta no seu estado. A fase de controle precisa
permitir o processamento desses comandos enquanto a liberação de trabalho normal
está suspensa. Uma mudança global não exige uma mensagem para cada entidade; os
destinatários da instalação são os nós participantes.

Se uma falha ocorrer após uma aplicação parcial, o motor não poderá retomar com
configurações divergentes. Sem um protocolo de reversão implementado, a execução
deverá ser marcada como falha; um timeout não poderá autorizar sua continuação.

## Aplicação imediata, sem agendamento

Para valores globais, a proposta é construir um snapshot imutável por nó e trocar
sua referência atomicamente, sem pausar o Time Manager ou aguardar o término dos
eventos em execução. Os leitores consultam a referência local sem adquirir um lock
de escrita. Um evento já em execução pode observar a nova configuração na sua
próxima consulta; um snapshot capturado anteriormente continua representando os
valores antigos até o leitor deixá-lo de usar.

Uma operação que precisa de vários parâmetros coerentes deve capturar um snapshot
e usar esse mesmo snapshot até concluir. A troca é atômica em cada nó; a distribuição
entre nós é assíncrona. A confirmação de aplicação em todos os destinos não implica
que os atores já tenham realizado outra leitura, nem exige parar os ticks.

Não é necessário manter uma linha histórica de configurações nesse modo
conservativo. Uma revisão monotônica dos comandos ainda deve impedir que entregas
antigas ou duplicadas sobrescrevam alterações mais recentes.

Para uma entidade individual, a alteração imediata é uma mensagem processada pelo
próprio ator em sua mailbox, preservando a exclusão mútua do ator. Não significa
escrever externamente em seu estado durante o processamento de outra mensagem.

## REST

Com a API habilitada:

- `GET /api/v1/models/catalog`: namespaces implementados, schemas, recursos e bindings.
- `GET /api/v1/simulation/models`: `runId`, instâncias e seus snapshots locais atuais.
- `POST /api/v1/simulation/changes`: submete um comando com ID escolhido pelo cliente.
- `GET /api/v1/simulation/changes/{id}?runId={runId}`: consulta seu resultado no coordenador.

Exemplo de mudança global (substituir `runId` pelo retornado na consulta):

```json
{
  "runId": "execution-uuid",
  "id": "bicycle-speed-001",
  "modelId": "transport",
  "patch": {"htc.mobility.meso.bicycle-speed-mps": 7.5},
  "atTick": 100
}
```

Sem `atTick`, a aplicação é imediata. Para editar uma entidade, inclua
`"entity": {"classType": "civil.actor.CivilEnvironment", "entityId": "123"}`
e use, por exemplo, `"patch": {"legitimacy": 0.6}` com o ID da instância civil.
IDs de entidades são strings; o runtime atual resolve IDs numéricos.

HTTP 202 indica comando pendente/aceito, 200 aplicação confirmada, 409 rejeição
ou execução inválida, 400 JSON inválido e 404 ID desconhecido. Timeout de
confirmação retorna 504 e **não cancela** o comando. Consulte o mesmo ID antes de
repetir; um retry com o mesmo ID e conteúdo é idempotente. Um ID com conteúdo
diferente é rejeitado. Os resultados são mantidos durante a execução, sujeitos
ao limite de 10.000 comandos; não são um histórico persistido após seu término.

A consulta de snapshots é local e pode observar a janela de propagação de uma
mudança imediata. O resultado `Applied` é emitido após os acknowledgements de
todos os participantes. O endpoint antigo `/settings` continua representando a
camada de configuração; os valores do `ChangeManager` são consultados em
`/simulation/models`, sem reescrever arquivos. Na preparação, os valores
iniciais também alimentam os leitores de configuração nos nós. Escritas de parâmetros de
modelo pela API antiga de settings são rejeitadas enquanto essa execução está
ativa, evitando contornar o contrato do `ChangeManager`. Overrides de modelo
nessa API devem ser movidos para `models[].parameters` antes da preparação.

Os primeiros campos adaptados são a velocidade MESO das bicicletas (leitura na
entrada de links, em ambos os adaptadores) e a legitimidade de um
`CivilEnvironment` individual. A velocidade nova não recalcula saídas já
agendadas. A legitimidade altera o valor base; eventos existentes em
`legitimacyChanges` continuam tendo precedência conforme seu tick. Os demais
parâmetros dos modelos atuais permanecem definidos apenas na preparação.

## Política de leitura dos parâmetros

O contrato de cada parâmetro precisa identificar se ele:

- É consultado novamente durante a execução e passa a refletir o novo snapshot.
- Exige um handler para atualizar estado ou invalidar um cache derivado.
- Só pode ser definido na preparação.

Um valor copiado para um `val` na inicialização não muda automaticamente quando a
configuração global é substituída. O mecanismo não deve prometer essa propagação
sem suporte explícito do modelo. Arquivos grandes continuam sendo referenciados;
uma troca de recurso exige preparar sua nova versão pela origem de dados, sem
transmitir seu conteúdo pelas mensagens de controle.

## Relação com o compartilhamento eventual

O serviço existente em `core.shared`, documentado em [SHARED_STATE.md](SHARED_STATE.md),
distribui atualizações por Kafka com consistência eventual. Seu `simulationTick` é
metadado. Ele não implementa a fronteira de aplicação descrita aqui e não deve ser
usado como confirmação de que todos os nós aplicaram uma alteração agendada.

## Time Warp — trabalho futuro

A implementação inicial do `ChangeManager` não deve anunciar suporte a Time Warp.
Essa estratégia será considerada em uma etapa posterior, sem tornar histórico de
configurações e suporte a rollback requisitos da primeira versão conservativa.

Uma pausa momentânea não é suficiente no modo otimista: atores podem ter executado
eventos especulativos e depois precisar reexecutar eventos anteriores à alteração.
Ler somente o snapshot atual nessa reexecução pode produzir um resultado incorreto.

Antes de habilitar o mecanismo com Time Warp, será necessário escolher e provar
uma das estratégias:

- Estabelecer uma fronteira consolidada, integrada a GVT e à contabilização do
  runtime, que impeça rollback para antes da alteração e trate corretamente o
  trabalho especulativo já executado.
- Manter versões e registrar as alterações e leituras necessárias para rollback
  e reexecução causalmente corretos.

A futura integração precisará cobrir também estado de entidades, caches derivados,
efeitos produzidos por handlers e comandos recebidos após o avanço especulativo.
Até existir esse protocolo e seus testes, a entrada de alterações por este
mecanismo em Time Warp deverá ser rejeitada explicitamente.

## Validação

Os testes cobrem validação de patches e referências locais de schema, campos
readonly, snapshots imutáveis, idempotência, isolamento por execução, mensagens
CBOR, instalação e aplicação em dois nós, recusa durante Time Warp e falha parcial.
O teste de entidade usa um ator real registrado no runtime conservativo; os testes
do coordenador verificam que uma alteração introduz seu tick e impede a liberação
do lote seguinte até a confirmação.

A regressão ampliada também revelou uma corrida preexistente no agendamento
delegado entre Time Managers: uma conclusão estrangeira podia fechar o trabalho
do solicitante antes do armazenamento do wake delegado. O encaminhamento dessa
conclusão agora aguarda os recibos de armazenamento. Há um teste que atrasa esse
armazenamento; ele reproduz a perda do wake no commit anterior e passa com a
correção, sem watchdog, timeout de recuperação ou segunda barreira global por lote.
