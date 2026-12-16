# HAR: boids e contágio emocional

`harRuntime.flocking` liga o movimento coletivo de civis em modo Peaceful; `harRuntime.contagion` liga o contágio de emoções entre civis HAR fisicamente visíveis. As duas opções são independentes e ausentes por padrão, preservando o comportamento anterior.

## Sinais e evidência temporal

Cada civil HAR respondedor expõe, no tick de referência, um sinal de presença com a velocidade confirmada no deslocamento anterior, as emoções correntes, o carisma configurado e o alvo de ataque corrente. O sinal é servido do histórico anterior imediatamente, sem perguntar ao vizinho para responder, de modo que dois civis podem consultar-se no mesmo tick sem depender da decisão corrente um do outro.

Leitores usam apenas respostas `Complete` de civis que estejam fisicamente visíveis na observação espacial do ciclo. A forma do corpo e a posição vêm da ocupação física confirmada, nunca do sinal declarado. Orçamento de sinais por entrada é limitado a 256.

## Boids

Em Peaceful, com `flocking` configurado, o civil calcula uma direção de boids sobre os vizinhos visíveis:

- separação: soma inversa do quadrado da distância para vizinhos dentro de `separationMeters`;
- coesão: direção ao centro do grupo;
- imitação: direção da velocidade média dos vizinhos.

Os três termos são normalizados pelo maior peso e combinados com os pesos configurados, resultando em um passo de até `speedMetersPerSecond`. Sem vizinhos dentro de `neighborRangeMeters`, ou com vetor resultante nulo (forças simétricas cancelam deterministicamente), não há movimento.

O passo é um único `MoveSpatialHold` no domínio que já mantém o corpo. Ele passa pelo mesmo resolvedor de colisão e ocupação dos demais deslocamentos: `Occupied` preserva a posição, a direção é verificada contra a fronteira do domínio e a posição física só muda após o aceite. Em `flock-free`, o primeiro passo é aceito e o seguinte é bloqueado pela ocupação do vizinho; em `flock-occupied`, todos os passos são bloqueados. A energia não é debitada por flock (o custo de boids não está definido no HAR).

## Contágio emocional

Em qualquer modo, com `contagion` configurado, o civil recebe emoções dos vizinhos visíveis cujo carisma satisfaz `charisma * receptivity > 0` e `charisma * receptivity >= threshold`. As emoções transmitidas entram no frame do ciclo como percebidas e são integradas pelo núcleo HAR, que decide o efeito sobre modo, emoções e atitudes.

O carisma é um parâmetro explícito do emissor, e receptividade e limiar também são configurados explicitamente. A implementação usa presença de emoções, sem intensidade ou decaimento BEN geral. Uma emoção transmitida por outro civil acerca de um policial que o receptor nunca encontrou permanece sem causa policial atribuída: o contágio espalha o afeto, mas não cria contato conhecido nem relação de liking. Emoções repetidas do mesmo tipo e causa são deduplicadas e eleitas por identidade estável. A conversão de FearConfirmed em Fear para observadores Violent continua no núcleo HAR. Em `contagion-active`, o vizinho que observa o outro em Retreat passa a Retreat após o primeiro sinal; em `contagion-weak`, o limiar mais alto impede o contágio; em `contagion-hidden`, a geometria separa os dois e não há sinal.

## Configuração

```json
{
  "harRuntime": {
    "arrestScale": 2.3,
    "riskFormula": "Continuous",
    "flocking": {
      "speedMetersPerSecond": 0.25,
      "neighborRangeMeters": 3,
      "separationMeters": 0.5,
      "separationWeight": 0,
      "cohesionWeight": 1,
      "imitationWeight": 0
    },
    "contagion": { "charisma": 0.5, "receptivity": 0.5, "threshold": 0.25 }
  }
}
```

Pesos de boids são não negativos e ao menos um é positivo; `separationMeters <= neighborRangeMeters`. Parâmetros de contágio são frações unitárias. Ausência de cada opção conserva o comportamento anterior.

## Validação

Os testes cobrem transmissão sem causa de policial desconhecido, fusão de emoções presenciais e transmitidas, ausência de multiplicação de liking pela multidão, cancelamento simétrico determinístico, restauração de entradas sociais confirmadas e rejeição de parâmetros inválidos.

Validação em 2026-12-15: 129 testes Scala nas suítes HAR dos dois namespaces, 24 testes Python de contratos, assembly e 18 execuções reais aprovadas com o mesmo JAR (sha256 `540cc97a…`), 9 modos em cada namespace. Boids: em `flock-free` o primeiro passo foi aceito e o seguinte bloqueado por ocupação (0,25 m; energia inalterada em 300); em `flock-occupied` todos os passos foram bloqueados pela ocupação. Contágio: em `contagion-active` o sinal do vizinho em Retreat converteu o civil de Peaceful em Retreat a partir do segundo ciclo (7 ciclos com sinal); em `contagion-weak` e `contagion-hidden` não houve sinal nem mudança de modo. Todos os ciclos registraram `as_of_tick = tick - 1`, sem suspensões e sem débito de energia indevido. A validação cobre single-node/discrete-event e restauração local; não comprova reprodução quantitativa completa do HAR. [Evidências e hashes](validation/civil-har-actions-20261215.json).

`scripts/validate-har-actions.py` executa, nos dois namespaces, os modos `flock-free`, `flock-occupied`, `contagion-active`, `contagion-weak` e `contagion-hidden` junto dos cenários de ataque descritos em [CIVIL_HAR_ATTACK](CIVIL_HAR_ATTACK.md). Cada resultado de movimento é conferido contra o comando, a ocupação e a energia (inalterada em flock); cada ciclo registra `contagion_signals`, `flock_neighbors` e o modo resultante.

```bash
sbt assembly
python3 scripts/validate-har-actions.py \
  --jar target/scala-3.3.5/hyperbolic-time-chamber-3.17.3.jar \
  --output-root /tmp/har-actions --base-port 23500 \
  --modes flock-free flock-occupied contagion-active contagion-weak contagion-hidden
```


### Revalidação em 2026-12-16

Passaram novamente 129 testes Scala em **20 suítes HAR**, 24 testes Python de contratos e seis execuções reais: `flock-free`, `contagion-active` e `attack-item` em `hybrid` e `mobility`. O SHA-256 do JAR coincide com o registro das 18 execuções de 2026-12-15. A contagem histórica de 64 suítes no registro anterior não corresponde ao escopo HAR reproduzido; a revalidação registra a contagem efetivamente observada, sem ampliar a cobertura alegada. [Evidências da revalidação](validation/civil-har-completion-review-20261216.json).


## Cenário integrado

A [validação integrada](CIVIL_HAR_INTEGRATED.md) acrescenta boids e contágio à viagem urbana, à fuga e à captura policial no mesmo cenário. As duas execuções de 2026-12-16 passaram, incluindo uma transição Peaceful → Retreat por FearConfirmed percebido sem evento direto de captura naquele frame.
