# HAR: ataques físicos e objeto danificável

`harRuntime.attack` liga a seleção de alvos e o pedido de ataque de um civil Violent; `civilPolice.config.harImpact` e o ator `civil.actor.DamageableItem` completam o lado que valida e recebe o golpe. As opções são independentes e ausentes por padrão.

## Seleção de alvo

Com `attack` configurado, cada ciclo HAR calcula candidatos entre policiais e objetos danificáveis fisicamente visíveis:

- utilidade `log2(2 + intenções de ataque de civis Violent visíveis que miraram o alvo) / d^2`, onde `d` é a distância ao alvo;
- empates ordenados pela identidade estável do alvo;
- o alvo selecionado é conservado em `harAttack.target` enquanto o civil Violent tiver energia; a intenção permanece durante a aproximação.

Só civis Violent com energia positiva solicitam ataque. A intenção de ataque compartilhada no sinal social é contada apenas para civis visíveis em modo Violent.

## Ataque físico confirmado

O civil emite `HarPhysicalAttack` com sequência, tick de referência anterior, posição do alvo, alcance e dano. O alcance do pedido não pode exceder o `contactRangeMeters` do alvo. O alvo:

1. autentica remetente civil, tick anterior e alcance;
2. reconhece repetições exatas devolvendo o resultado anterior, rejeita sequências antigas como `Stale` e responde `Busy` quando já há outro pedido pendente do mesmo atacante;
3. responde `Disabled` sem `harImpact`/visão/atividade, `Invalid` para tick/alcance inválidos e `BudgetExceeded` acima dos limites de pendências/atacantes;
4. prepara uma observação espacial do tick de referência e consulta os domínios.

A resposta `Hit` só ocorre se a observação estiver `Complete` e o atacante estiver visível nela — verificando o corpo passado do atacante contra a foto espacial autoritativa. O alvo não aceita posição de alvo fabricada no pedido: ele usa o próprio corpo e a evidência de domínio. O dano é somado uma única vez; repetições recebidas depois devolvem o mesmo resultado sem novo dano. O civil só debita `attackEnergyPerSecond` quando o recibo confirma `Hit`; golpes rejeitados não custam energia.

Policiais recebem ataques mas permanecem na simulação; a confirmação não remove o corpo. Objetos danificáveis perdem resistência e são removidos ao ficar abaixo de zero.

A aproximação de ataque usa `MoveSpatialHold` no domínio atual, com colisões e aceite autoritativo. Uma tentativa que atravessa a fronteira é rejeitada preservando a origem. A navegação de aproximação entre domínios não está implementada neste incremento.

## Objeto danificável

`DamageableItem` mantém um corpo físico autoritativo em um domínio (Node ou Link com endpoints), ocupa uma célula e responde a ataques pelo mesmo protocolo de impacto. Ciclo de vida:

- `Waiting`: aguarda o início; ao acordar, solicita admissão `BeginSpatialWalk` com a rota de sua posição e retém o corpo ao final;
- `Admitting`: se a admissão for aceita, torna-se `Active` com `SpatialActivityHold`; ocupação rejeitada volta a `Waiting` e tenta novamente;
- `Active`: aceita golpes; ao receber dano cuja resistência fica `< 0`, solicita `CancelSpatialWalk` e passa a `Releasing`;
- `Releasing`: após a liberação confirmada pelo domínio, passa a `Removed` com `nextWakeTick = tick + respawnDelayTicks`;
- `Removed`: ao acordar, reinicia a admissão com nova geração e resistência restaurada;
- `Closed`: ao atingir `endTick`, libera o corpo se o detiver e permanece como respondedor passivo tipado.

Resistência igual a zero ainda mantém o objeto no espaço; a remoção exige resistência negativa. A recuperação de estados pendentes e respostas repetidas é idempotente.

## Configuração

```json
{
  "harRuntime": {
    "arrestScale": 2.3,
    "riskFormula": "Continuous",
    "attack": { "rangeMeters": 0.5, "damagePerSecond": 1, "approachSpeedMetersPerSecond": 0.25 }
  }
}
```

Para policiais alvo, em `civilPolice.config`:

```json
{ "harImpact": { "contactRangeMeters": 0.5 } }
```

Para um objeto, a fonte de dados declara `civil.actor.DamageableItem` com `DamageableItemState` (domínio/corpo, topologia, `resistance`, `respawnDelayTicks`, `impact.contactRangeMeters`, `endTick`).

## Validação

Os testes cobrem verificação dos dois corpos na observação passada, restauração de obrigações de resposta, aplicação exata uma vez de pedidos repetidos, rejeição de atacante ausente/movido e de posição fabricada, respostas `Disabled`/não civil/`Stale`/fora de alcance, limites de concorrência, cobrança apenas de golpes confirmados e ciclo de vida do objeto (admissão ocupada, retirada, reaparecimento, passividade ao final).

Validação em 2026-12-15: 129 testes Scala nas suítes HAR dos dois namespaces, 24 testes Python de contratos, assembly e 18 execuções reais aprovadas com o mesmo JAR (sha256 `540cc97a…`), 9 modos em cada namespace. Em `attack-item` e `attack-police` cada namespace confirmou 2 golpes com dano 1 e energia [0,5, -0,5]; no objeto, 3 colocações e 2 remoções por resistência negativa com reaparecimento; no policial, o corpo permaneceu e completou o plano. Em `attack-approach` o civil aproximou-se 0,5 m em 2 passos (energia 1,5) e só então atacou, usando a posição da observação do tick de referência; em `attack-disabled` todos os pedidos foram respondidos `Disabled` sem impacto e sem débito de energia. Todos os ciclos registraram `as_of_tick = tick - 1`, sem suspensões. A validação cobre single-node/discrete-event e restauração local; não comprova reprodução quantitativa completa do HAR. [Evidências e hashes](validation/civil-har-actions-20261215.json).

`scripts/validate-har-actions.py` executa, nos dois namespaces, os modos `attack-item`, `attack-police`, `attack-approach` e `attack-disabled`. Confere o resultado de cada golpe, o dano acumulado, a energia por ciclo, o deslocamento de aproximação, a remoção/readmissão do objeto e a permanência do policial.

```bash
sbt assembly
python3 scripts/validate-har-actions.py \
  --jar target/scala-3.3.5/hyperbolic-time-chamber-3.17.3.jar \
  --output-root /tmp/har-actions --base-port 23500 \
  --modes attack-item attack-police attack-approach attack-disabled
```


### Revalidação em 2026-12-16

Passaram novamente 129 testes Scala em **20 suítes HAR**, 24 testes Python de contratos e seis execuções reais: `flock-free`, `contagion-active` e `attack-item` em `hybrid` e `mobility`. O SHA-256 do JAR coincide com o registro das 18 execuções de 2026-12-15. A contagem histórica de 64 suítes no registro anterior não corresponde ao escopo HAR reproduzido; a revalidação registra a contagem efetivamente observada, sem ampliar a cobertura alegada. [Evidências da revalidação](validation/civil-har-completion-review-20261216.json).


## Cenário integrado

A [validação integrada](CIVIL_HAR_INTEGRATED.md) combina ataques e objetos com a viagem até a manifestação, boids/contágio e atuação policial. Em cada namespace, o civil passou de Peaceful para Violent após a chegada, confirmou dois golpes, esgotou a energia e foi capturado; os dois objetos reapareceram e os três policiais retornaram à formação.
