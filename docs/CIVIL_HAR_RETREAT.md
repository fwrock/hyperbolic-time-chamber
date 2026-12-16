# HAR: fuga física local em Retreat

`harRuntime.retreat.speedMetersPerSecond` habilita uma primeira regra física de fuga no Civilian dos dois namespaces: mover-se na direção oposta ao policial fisicamente visível mais próximo. Empates usam identidade estável. A direção usa a percepção confirmada do ciclo; a ocupação atual e a resolução ficam no domínio espacial.

A regra é uma adaptação urbana explícita para concretizar a intenção Retreat. O HAR descreve fuga dos policiais enquanto há energia; não se apresenta esta escolha local de direção como reprodução de um algoritmo de navegação detalhado do artigo. Busca de saída e planejamento de fuga entre domínios continuam pendentes; [boids](CIVIL_HAR_SOCIAL.md) são um movimento coletivo separado, em Peaceful.

## Movimento e energia

Após uma decisão HAR em Retreat com energia positiva, o civil solicita um único `MoveSpatialHold` ao Link/Node que já mantém sua atividade física. O resolvedor existente verifica revisão, velocidade, caminho varrido, colisão e domínio. O civil conserva a posição até a resposta autenticada/correlacionada. Uma resposta repetida não reaplica distância nem energia.

O custo é debitado no aceite do resultado físico: `retreatEnergyPerSecond * distânciaConfirmada / velocidadeConfigurada`. Um movimento completo de um passo custa um segundo; um deslocamento parcial custa a fração efetivamente percorrida. Energia pode ficar negativa após um último passo iniciado com energia positiva, como permite o núcleo. Zero/negativa impede iniciar nova fuga.

A memória TriedRetreat é marcada somente quando houve deslocamento positivo confirmado. Uma rejeição Occupied mantém posição, distância e energia. Um destino em outro domínio ou fora da superfície é recusado antes de enviar o comando, com `har_retreat_blocked: DomainBoundary`. Não existe teleporte, cauda nem ocupação simultânea em Link e Node.

O recibo físico faz o débito imediatamente e uma única vez. O HarFrame seguinte conserva `completedAction=None`, porque a ação já foi contabilizada; não há segundo débito pelo núcleo. `har_retreat_result` registra intervalo, distância, energia anterior/final e posições para reconciliar esse balanço com `har_runtime_step` e o total da pessoa. Os próximos ramos do núcleo veem a energia e a memória atualizadas.

A velocidade configurada precisa respeitar a rota que admitiu o corpo na atividade mantida; o domínio rejeita velocidades superiores. Não há ataque nem gasto por intenção Attack neste incremento.

## Sincronização

A solicitação e o recibo ficam em estado serializável. Enquanto o domínio deve uma resposta, não se inicia uma segunda observação/movimentação da pessoa. Após o retorno no próximo tick, a observação é retomada com a posição que o civil ocupava no tick de referência anterior. Isso evita consultar o passado usando a posição recém-alterada, o que produziria InvalidObserver.

A reavaliação HAR continua em ticks consecutivos. A fuga não é iniciada se seu próximo intervalo alcançaria o fim da janela HAR ou o prazo da atividade. O prazo original e o retorno ao plano salvo continuam pertencendo ao fluxo de participação. Uma captura recebida durante movimento físico encontra a fronteira Busy e não remove uma posição obsoleta.

A fuga é local ao domínio ocupado. Destinos além da fronteira não acionam rotas ou transferências implícitas. Sem policial visível não se inventa uma direção. As políticas de contorno e busca de caminho devem ser acrescentadas como incrementos explícitos.

## Configuração

```json
{
  "harRuntime": {
    "arrestScale": 2.3,
    "riskFormula": "Continuous",
    "retreat": { "speedMetersPerSecond": 0.25 }
  }
}
```

Esse trecho pertence a `civil.config`, junto da configuração do ciclo e da visão já descrita em [CIVIL_HAR_RUNTIME](CIVIL_HAR_RUNTIME.md). Ausência de `retreat` conserva o comportamento anterior, em que Retreat produz somente intenção.

## Validação

Os testes cobrem direção local, ausência de débito antes do aceite, bloqueio, fronteira, fração de intervalo, energia esgotada, prazo da atividade, resposta falsa/repetida e restauração de movimento pendente. Os testes de ator nos dois namespaces conferem também a origem temporal da observação após o deslocamento.

`scripts/validate-har-retreat.py` executa fuga livre, destino ocupado, fronteira do domínio e energia inicial zero com corpos físicos reais. Confere sequência de decisões, cada resultado físico, soma de distância, energia por ciclo e conclusão dos planos originais.

```bash
sbt assembly
python3 scripts/validate-har-retreat.py \
  --jar target/scala-3.3.5/hyperbolic-time-chamber-3.17.3.jar \
  --output-root /tmp/har-retreat --base-port 22500
```

Validação em 2026-12-15: 412 testes Scala em 65 suítes, 23 testes Python de contratos, assembly, oito execuções reais de fuga e quatro controles anteriores aprovados com o mesmo JAR. Nos dois namespaces, a fuga livre percorreu 0,5 m em dois passos e encerrou com energia −0,5; ocupação e fronteira preservaram energia 1,5 e distância zero; energia inicial zero não gerou comandos. Todos os planos originais dos cenários de fuga terminaram no tick 25, sem suspensão do ciclo HAR. [Evidências e hashes](validation/civil-har-retreat-20261215.json).
