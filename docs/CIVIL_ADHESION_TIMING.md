# Adesão urbana e horários de participação

Implementação de 2026-12-16, comum a `hybrid` e `mobility`. A decisão de participar pode ser configurada separadamente do comportamento Lemos/HAR. O planejamento de horários fica na biblioteca compartilhada `htc_locations.civil_timing`; o script de enriquecimento completo de cenários continua pendente.

## Política de adesão

`civil.config.adhesion` é opcional. Ausente, conserva o comportamento anterior, inclusive `plannedParticipation` e a partida implícita de `Scheduled`. Quando presente, não pode coexistir com `plannedParticipation=true`.

| `adhesion.kind` | Decisão enquanto a pessoa está na rotina |
|---|---|
| `Scheduled` | Já aderiu; tenta sair em `participationTick`, no primeiro ponto seguro da atividade. Não implica nascer no local. |
| `Probability` | Elegível; sorteio em cada avaliação civil, com `probabilityPerEvaluation` explícita em `[0,1]`. |
| `Model` | Usa a decisão endógena de Lemos/Epstein. Exige um desses comportamentos. |
| `Never` | Não inicia participação por essa política. |

`Probability` é uma extensão urbana configurável, não uma regra atribuída ao artigo HAR. A probabilidade é por avaliação: mudar `evaluationIntervalTicks` altera a frequência das oportunidades. Não há probabilidade presumida quando esse tipo é escolhido; omiti-la é erro. `Probability=0` permite manter uma pessoa elegível em sua rotina sem adesão garantida.

O sorteio usa seed própria, identidade da pessoa e tick da avaliação. `adhesionSeed` e `adhesionAcceptedTick` ficam no estado serializado. Depois de aceita, a decisão permanece válida durante tentativas de encontrar rota, sem novo sorteio. Após concluir essa participação, a política explícita não inicia uma segunda visita automaticamente. Configurações legadas mantêm suas regras anteriores.

Para Lemos com adesão externa, a política decide a saída da rotina; as avaliações sociais de Lemos continuam no local e podem resultar em retirada. HAR mantém `behavior=Scheduled` como compatibilidade do acoplamento, com `harRuntime` selecionando seu perfil; `adhesion` substitui a decisão implícita de partida. Não se executam regras Lemos junto de HAR.

Exemplo de campos do ator:

```json
{
  "enabled": true,
  "behavior": "Scheduled",
  "destinationNodeId": 9,
  "adhesion": {"kind": "Probability", "probabilityPerEvaluation": 0.05, "seed": 42},
  "evaluationIntervalTicks": 60,
  "evaluationStartTick": 3000,
  "evaluationEndTick": 7200,
  "eventEndTick": 7200
}
```

Os valores são exemplos de configuração, sem calibração científica. Equivalentes globais de preparação: `htc.civil.adhesion.kind`, `.probability-per-evaluation`, `.seed` e `htc.civil.event-end-tick`. Presets de preparação não constituem edição global durante o live.

## Término absoluto

Com `eventEndTick`, a atividade inserida usa `AtTick`, preservando a continuação da rotina e as políticas de retorno existentes. Sem esse campo, continua usando a duração a partir da chegada.

O atraso não estende o evento. Ao chegar em ou após `eventEndTick`, o ator inicia o retorno sem entrar na fase `Present`. Se a rota de retorno estiver indisponível, permanece no local e tenta novamente, sem retomar remotamente a rotina. Não são iniciadas novas partidas depois do encerramento. A retomada respeita respostas físicas pendentes e limites seguros do ator; o término não cancela à força um protocolo em andamento. Custódia com relógio pausado também não prolonga a janela da manifestação.

## Horários distribuídos e estimativa de distância

Para cada pessoa/evento, a preparação sorteia um deslocamento de chegada em uma normal com média/desvio configuráveis. Limites opcionais aplicam truncamento por nova amostragem, sem acumular os valores nas pontas. Desvio zero permite um caso determinístico. A seed de mobilidade não é alterada e a seleção/ordem de outros candidatos não altera a amostra individual.

```text
chegada desejada = início do evento + deslocamento amostrado
tempo estimado = ceil(distância euclidiana × fator de rede / (velocidade × segundos por tick))
partida planejada = chegada desejada − tempo estimado
```

As coordenadas precisam estar em metros no mesmo referencial; o módulo não aceita implicitamente latitude/longitude como distância métrica. Velocidade, duração do tick e fator de rede são parâmetros explícitos. O engine continua calculando e executando a rota pela rede real; a estimativa não garante pontualidade.

A origem é procurada em janelas de atividade resolvidas da rotina. O horário de partida precisa cair na janela correspondente. Origens ambíguas, ausência de uma janela compatível, partida anterior ao horizonte e chegada após o encerramento produzem um resultado sem patch aplicável. Não há seleção automática da residência, teletransporte ou criação de civis. Se houver `decision_tick`, a partida respeita esse limite causal e a chegada estimada pode ficar depois da desejada.

O adaptador que extrai essas janelas dos planos reais ainda será parte do enriquecedor: intervalos de deslocamento e planos com decisões pendentes exigem diagnóstico ou uma estimativa declarada. A atualização de uma atividade já associada ao mesmo evento também continua pendente; o planejador de horários não modifica planos existentes.

Uso a partir da raiz da plataforma:

```bash
python3 htc-scenarios/scripts/scenario/plan_civil_participation.py \
  --input docs/examples/civil/participation-timing-request.json \
  --output /tmp/civil-timing-plan.json
```

O exemplo referencia candidatos fictícios e janelas já resolvidas; não é um cenário executável. A saída `htc.civil-participation-timing.v1` contém parâmetros, hash da entrada normalizada, IDs originais, horários, estimativas e patches de `CivilConfig` para os candidatos viáveis. O comando não transforma um pacote de cenário e recusa sobrescrever o arquivo de saída.

## Validação

O contrato de ciclo de vida roda nos dois namespaces e cobre adesão agendada fora da grade regular de avaliações, elegibilidade sem adesão, janela absoluta, chegada após o término, retorno indisponível, restauração e composição com Lemos. Testes puros cobrem a composição com HAR, aleatoriedade, decisões persistentes e configurações inválidas. Os testes Python cobrem distribuição, causalidade, origem, IDs Long, conservação dos candidatos, contratos e proteção dos arquivos.

O reprodutor `scripts/validate-civil-adhesion.py` usa os atores e o TM reais, aplicando também o oráculo integrado HAR de caminhada, equipes, captura, ataques, contágio e retorno. Em ambos os namespaces, a estimativa produz partida no tick 4 e chegada desejada no 9; a chegada efetiva ocorre no 17 e o retorno começa no término absoluto 53, apesar da duração legada de 9999 ticks usada no teste.

Validação final: 250 testes Scala em 39 suítes, 100 testes Python, assembly e duas execuções reais aprovados. Os resultados e limites da execução ficam em [civil-adhesion-timing-20261216.json](validation/civil-adhesion-timing-20261216.json). Não há alegação de calibração da distribuição, geração automática da topologia de uma cidade ou validação distribuída em múltiplas JVMs.
