# Fronteiras MICRO/MESO e resolução das interseções

Data: 2026-12-07. Escopo: motor `model.hybrid` e adaptador `model.mobility`.

## Problema e contrato implementado

Antes desta correção, a saída MESO sobrescrevia a velocidade de chegada com zero,
mesmo numa passagem livre. A entrada MICRO lia esse zero. Isso introduzia uma
partida do repouso causada pela mudança de resolução. Entre trechos MICRO a
velocidade já era transportada, mas a admissão limitava principalmente a velocidade
desejada; agora também aplica um limite de segurança relativo ao líder na faixa.

A unidade de `mesoBoundarySpeedMps`, `sumoArrivalSpeed` e `initialVelocity` é m/s.
`LinkState.freeSpeed`, `speedLimit` e a saída do utilitário de velocidade MESO
continuam em km/h. A conversão é feita antes de guardar a estimativa de fronteira.

| Fronteira | Regra |
|---|---|
| MICRO → MESO | O destino calcula o tempo MESO com sua própria relação velocidade/densidade. A velocidade MICRO não altera esse tempo. |
| MESO → MICRO, passagem livre | Transporta a estimativa MESO, calculada na entrada do último trecho e guardada no estado serializável. |
| MICRO → MICRO, passagem livre | Transporta a velocidade final física do trecho anterior. |
| Entrada MICRO | Limita a velocidade transportada pelo limite desejado do veículo no destino e pelo limite seguro Krauss relativo ao líder local. A confirmação informa a velocidade realmente admitida. |
| Parada por vermelho/capacidade | Os handlers de sinal existentes zeram a velocidade de continuação. |
| Fila física de entrada MICRO | Uma admissão postergada para outro tick zera velocidade e resto de passo. |
| Fila de saída MESO do carro | `mesoExitWaitSeconds > 0` produz velocidade zero. Injeção `mesoOriginAtEnd` também parte do repouso. |

A estimativa MESO **não é uma velocidade instantânea reconstruída a partir de uma
trajetória**. Para carro e ônibus usamos a velocidade agregada calculada na entrada;
moto conserva o multiplicador MESO já existente; bicicleta conserva sua velocidade
MESO configurada. Não recalculamos o valor após remover o veículo do registro: isso
mudaria a densidade e faria a fronteira usar um estado diferente do que determinou
a travessia. Uma fila de entrada MESO não implica necessariamente parar na saída,
depois de percorrer o trecho.

A estimativa está em `CarJourneyState`/`BusJourneyState` e em
`BicycleState`/`MotorcycleState`. Não é um cache local do ator. O carro limpa os
metadados MICRO de faixa/resto de passo ao entrar em MESO. A saída MESO do carro
converte ticks para segundos ao calcular a velocidade efetiva dos relatórios.

Na admissão MICRO, o limite do líder é aplicado à posição de inserção usando a
implementação determinística de `KraussModel.calculateSafeVelocity`. Se a posição
precisar ser recuada pelo caminho legado, a velocidade é zero. Snapshots físicos
medidos, explicitamente configurados, conservam sua posição/velocidade: a correção
não altera os dados observados. A segurança de espaço e as filas continuam sob
responsabilidade do Link; esta regra não substitui `microEntry.enabled`.

A reserva física retida em um trecho MICRO com spillback agora é liberada quando
o destino confirma a admissão tanto MICRO quanto MESO. Uma resposta obsoleta não
executa essa liberação.

## Resolução da interseção

`NodeState.simulationMode` é opcional: `"MICRO"`, `"MESO"` ou ausente/null.
As vias de aproximação e saída continuam com modos independentes.

- **MICRO explícito:** exige `junctionMovements`. Cada movimento utilizado precisa
  de um conector compatível com a faixa de aproximação. Os Links conectores devem
  ser MICRO; a física da travessia é executada nesses Links. O Node arbitra sinais,
  conflitos, prioridade e capacidade.
  A saída de um conector conhecido para sua via de destino não exige um segundo
  movimento interno; ela negocia a capacidade da via de saída. A autorização da
  travessia é preservada nessa saída, inclusive em MESO e durante espera por
  capacidade, para não cobrar uma segunda parada se o sinal mudar no intervalo.
- **MESO explícito:** Links conectores, quando declarados, devem ser MESO. Sua
  travessia usa comprimento/velocidade agregada e capacidade, sem passos de física.
  Sinais e exclusão entre conectores conflitantes continuam ativos. Sem conectores,
  mantém o cruzamento agregado legado, sem comprimento interno adicional.
- **Modo omitido:** preserva a representação existente e os modos dos conectores;
  não significa MICRO por padrão. Permite migrar cenários gradualmente.

O modo do Node é um contrato de configuração, não um comando para converter Links
em execução. Para uma interseção MESO com travessia interna não nula, configure os
conectores MESO e seus comprimentos. Para uma interseção MICRO, configure também a
geometria, faixas, parâmetros físicos e os movimentos que se deseja representar.

Exemplo de conteúdo do Node (demais campos omitidos):

```json
{
  "simulationMode": "MICRO",
  "junctionMovements": [
    {"incomingLinkId": 11, "outgoingLinkId": 12, "connectorLinkId": 30}
  ]
}
```

O Link 30 deve ter `simulationMode: "MICRO"`, `from` e `to` iguais ao ID do Node
e, quando houver geometria explícita, `junctionGeometry` consistente com comprimento
e limite de velocidade. Os Links 11 e 12 podem ser MESO ou MICRO. Para usar a
interseção MESO, altere o modo do Node **e** do conector para MESO; não é necessário
mudar o modo das vias externas.

Todos os Links informam o modo no registro pós-carga `RegisterLinkCapacityData`.
O handler do Node rejeita registros de conectores incompatíveis. A opção
`capacityManagedByLink` impede que o Node crie uma segunda reserva de capacidade
para vias que usam o modelo MESO de armazenamento/vazão separados. Esse modelo de
capacidade não é admitido nos conectores: a liberação dos conflitos exige o
contrato Node-managed dos conectores normais. Não habilitar `mesoCapacity` nesses
Links. Isso é validado no registro.

Um Node MESO explícito rejeita `gapAcceptance` baseado em observações MICRO. Não
inventamos um processo agregado de brechas: prioridades e ocupação são suportadas,
mas uma distribuição de brechas MESO exigiria modelo e calibração próprios.

As configurações inválidas produzem erros no estado/registro/uso do movimento;
não há ainda um preflight global que examine todas as combinações do grafo antes
da carga dos atores. O schema editável do Node está em
`htc-scenarios/schemas/actors/Node.schema.json`.

## Trabalhos anteriores e atribuição

Esta alteração não reivindica a invenção da simulação híbrida nem a primeira
solução para suas fronteiras. Busca dirigida realizada em 2026-12-07; não é uma
revisão sistemática ou prova de originalidade.

1. **Burghout, W.; Koutsopoulos, H. N.; Andréasson, I. (2005).** *Hybrid
   Mesoscopic–Microscopic Traffic Simulation*. Transportation Research Record,
   1934(1), 218–225. [DOI: 10.1177/0361198105193400123](https://doi.org/10.1177/0361198105193400123).
   O resumo do editor descreve a integração MITSIMLab/Mezzo e requisitos de
   consistência da rede, escolha de rota e dinâmica nas fronteiras. É antecedente
   direto do problema. Foi consultado o resumo e os metadados; não atribuímos ao
   artigo nossa fórmula de velocidade sem acesso ao método completo.
2. **PTV Vissim 2026, documentação oficial.** [Using hybrid simulation](https://cgi.ptvgroup.com/vision-help/VISSIM_2026_EN-DE/en-us/Content/7_Meso/Meso_Hybridsim_durchfuehren.htm).
   Documenta regiões MICRO/MESO, uso da velocidade do primeiro trecho MESO na
   transição MICRO → MESO e inserção semelhante a entradas de veículos no sentido
   inverso. Também alerta para artefatos junto a trechos curtos e descreve fronteiras
   nos conectores. Sustenta que resolução espacial e condições de transferência
   são práticas anteriores; não demonstra equivalência entre os algoritmos HTC e
   Vissim. O HTC permite configurar a resolução interna do cruzamento separadamente
   das vias, o que não deve ser apresentado como reprodução da regra espacial do
   Vissim.
3. **Schuhmann, F.; Nguyen, N. A.; Schweizer, J.; Huang, W.-C.; Lienkamp, M.
   (2025).** *Creating and Validating Hybrid Large-Scale, Multi-Modal Traffic
   Simulations for Efficient Transport Planning*. Smart Cities, 8(1), 2.
   Publicado online em 2024-12-24.
   [DOI: 10.3390/smartcities8010002](https://doi.org/10.3390/smartcities8010002).
   O resumo descreve uma cadeia para combinar demanda/rede MESO e uma região MICRO,
   com validação contra fluxos e velocidades observadas. É referência para avaliar
   modelos híbridos e comparar resoluções; não é evidência de que nossa transferência
   por mensagens implemente o mesmo acoplamento online.

**Trabalho HTC:** implementação independente do contrato nos atores, persistência
da estimativa no estado, liberação da ocupação na fronteira, validação do modo dos
conectores e testes reproduzíveis. Usamos a velocidade MESO do trecho como aproximação
explícita de fronteira e reutilizamos nosso Krauss para limitar a inserção. São
escolhas de engenharia documentadas, não um novo modelo físico validado.

**Possível contribuição de pesquisa, ainda não demonstrada:** avaliar se este
contrato, na arquitetura distribuída por atores do HTC, mantém conservação,
propagação de filas e qualidade de tempos/velocidades com menor custo. Alegar novidade
exigiria comparação mais ampla e evidência além dos testes de regressão.

## Validação e limites

Os testes cobrem velocidade estimada com checkpoint, parada real versus passagem
livre, limite de velocidade/líder, snapshots medidos, espera de admissão, correlação
de respostas e liberação da ocupação retida. Os testes de Node verificam modos dos
conectores e independência das vias adjacentes nos dois namespaces.

Resultados de 2026-12-07:

| Verificação | Resultado |
|---|---|
| Suíte completa, antes do refinamento final da saída do conector | 2.201 testes / 392 suites, todos passaram |
| Seleção de fronteiras, veículos, admissão e interseção | 225 testes / 24 suites, todos passaram |
| Node após o ajuste final de saída e preservação da autorização | 78 testes / 2 suites, todos passaram |
| Assembly do motor final | Passou |
| JVMs reais, quatro combinações × dois namespaces | 8/8 passaram |
| JVMs reais, quatro combinações mobility com saída MESO controlada pelo Link | 4/4 passaram |
| Schema Node e fixtures JSON | Validados com JSON Schema Draft 2020-12 |

As seleções de testes se sobrepõem; os números não devem ser somados. A suíte
completa não foi repetida após o refinamento localizado do Node: seus testes e
os casos nativos foram executados com o código final.

Evidência retida: [hybrid-boundaries-20261207.json](validation/hybrid-boundaries-20261207.json).
JAR SHA-256: `6a098359f964255c0f358963d4562184f803a0ca67408ff87f53936c9a123344`.
Relatórios completos em `/tmp/htc-hybrid-boundaries-20261207-final/` e
`/tmp/htc-hybrid-boundaries-20261207-link-owned/`.

Todas as viagens concluíram 420 m, com uma travessia por Link/conector esperado,
sem erros do motor. No caso MICRO→MESO→MICRO, a última entrada foi a 4,95 m/s;
no caso totalmente MICRO, a saída do conector e a entrada seguinte foram a 5 m/s.
No caso MESO→MICRO→MESO, o conector admitiu a 5 m/s, respeitando seu limite.
Esses valores são evidência do fixture sintético, não resultados calibrados.

Script reprodutível, executado da raiz do motor:

```bash
sbt test assembly
python3 scripts/validate-hybrid-boundaries.py \
  --jar target/scala-3.3.5/hyperbolic-time-chamber-3.17.0.jar \
  --output-root /tmp/htc-hybrid-boundaries-novo
```

O script cria JVMs isoladas para MESO→MICRO→MESO, MICRO→MESO→MICRO,
MICRO→MICRO→MICRO e MESO→MESO→MESO (via→conector→via). Verifica a conclusão,
a contagem das travessias, a distância de 420 m e velocidades de entrada MICRO.
A regressão nativa usa carros, clock de 1 s e dez subpassos MICRO de 0,1 s,
sem delegação MICRO. A execução padrão usa saída MESO controlada pelo carro;
a execução adicional `--namespaces mobility --link-owned-exit` verifica a saída
controlada pelo Link. Use outro `--output-root` para cada execução.
Não caracteriza desempenho urbano nem acurácia científica.

Limites restantes: a estimativa MESO não modela desaceleração/velocidade de saída
local; a mudança MICRO → MESO descarta a trajetória fina; sinais/filas dependem do
cenário; não há troca automática do modo de Links/Nodes em execução. Continuidade
exata de aceleração e ondas de congestionamento entre resoluções ainda exige
experimentos específicos. Clock fracionário, delegação MICRO e distribuição devem ser
avaliados em campanhas próprias, sem extrapolar a evidência deste smoke test.
