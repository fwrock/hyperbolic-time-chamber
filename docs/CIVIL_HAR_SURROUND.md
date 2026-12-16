# HAR: percepção física de cerco

`harRuntime.surround.probeDistanceMeters` habilita a produção do evento Surrounded e da crença correspondente nos dois namespaces. Três ou quatro direções cardeais bloqueadas produzem cerco; duas não produzem. Norte/Leste/Sul/Oeste usam os eixos do sistema métrico local.

Cada direção testa um segmento a partir da posição confirmada do observador, no mesmo tick físico das demais percepções. A distância da sonda é obrigatória e explícita. Ela é uma escolha da adaptação para a grade urbana: a descrição HAR especifica três de quatro direções obstruídas, mas não fixa a distância de inspeção neste incremento.

## Geometria e ocupação

Uma direção é bloqueada por parede quando o segmento deixa a superfície transitável ou cruza uma lacuna da topologia. Superfícies contíguas de Link e Node não criam uma parede artificial na troca de proprietário. Uma borda exterior da topologia é tratada como limite não transitável nesta adaptação.

Quando o segmento é transitável, a direção é bloqueada por policiais visíveis cujas células ocupadas interceptam um trecho de comprimento positivo da sonda. Um toque em um único ponto não basta. A célula é a mesma representação de corpo pedestre usada pelo resolvedor espacial. Civis e outros pedestres não substituem policiais nessa regra. Policiais diagonais, fora do segmento ou além da sonda não são contados como um cerco cardinal.

A visão precisa cobrir a distância da sonda mais a diagonal de uma célula, para que um policial cuja célula intercepta a sonda não seja omitido por estar com seu centro ligeiramente além dela. Configurações que não atendem essa cobertura são rejeitadas na inicialização. A regra usa somente uma observação espacial Complete; informação indisponível não vira parede nem ausência fictícia de policiais.

A auditoria em `har_runtime_step` inclui direções, tipo de obstáculo e identidades dos policiais causais. Cada direção aparece uma vez, e o evento coletivo Surrounded aparece no máximo uma vez por ciclo. O sinal coletivo não atribui hostilidade automaticamente a todos os policiais; os contatos e incursões individuais continuam com seus próprios agentes causais.

## Efeito no núcleo

O resultado alimenta simultaneamente HarFrame.surrounded e HarEventKind.Surrounded. O núcleo aplica a tabela emocional e os ramos já implementados. Em Retreat, o cerco pode levar a Violent mesmo com energia zero. Isso não cria energia nem executa ataque: sem energia positiva, a intenção permanece Hold.

A crença é uma fotografia do ciclo, sem memória permanente de um cerco antigo. Quando deixam de existir três direções bloqueadas, a crença é limpa no frame seguinte. O evento não implica captura, remoção, tentativa de fuga nem prisão de Epstein/Lemos.

A opção é independente de fuga e percepção de equipes. Ausência de `surround` conserva o comportamento anterior. Planejamento de fuga entre domínios continua pendente. ArrestOtherAround pode ser produzido pela [percepção de outra apreensão visível](CIVIL_HAR_OTHER_ARREST.md); boids e contágio emocional estão em [CIVIL_HAR_SOCIAL](CIVIL_HAR_SOCIAL.md) e ataques físicos em [CIVIL_HAR_ATTACK](CIVIL_HAR_ATTACK.md).

## Configuração

```json
{
  "harRuntime": {
    "arrestScale": 2.3,
    "riskFormula": "Continuous",
    "surround": { "probeDistanceMeters": 0.25 }
  }
}
```

Esse trecho pertence a `civil.config`, junto de spatialVision, corpo físico e ciclo descritos em [CIVIL_HAR_RUNTIME](CIVIL_HAR_RUNTIME.md). A escala da sonda deve ser escolhida com a resolução e a interpretação física do cenário; não existe valor universal inferido pelo engine.

## Validação

Os testes cobrem limiar de três direções, contagem por direção em vez de contagem de policiais, diagonais, distância, pedestres comuns, combinação parede/policial, continuidade entre domínios, lacunas internas, limpeza da crença e restauração de um ciclo pendente nos dois atores Civilian.

Os ensaios reais usam corpos estacionários e topologia fixada: três policiais cardeais, dois policiais e um terceiro diagonal, duas paredes com um policial e um recinto de quatro paredes sem policiais. Todos começam em Retreat com energia zero. Apenas os casos de cerco devem mudar para Violent. Os relatórios verificam direções e fontes de cada obstrução, energia constante e conclusão dos planos originais.

```bash
sbt assembly
python3 scripts/validate-har-surround.py \
  --jar target/scala-3.3.5/hyperbolic-time-chamber-3.17.3.jar \
  --output-root /tmp/har-surround --base-port 23500
```

Validação em 2026-12-15: 418 testes Scala em 66 suítes, 23 testes Python de contratos, assembly, oito execuções reais de cerco e quatro controles anteriores aprovados com o mesmo JAR. Nos dois namespaces, três direções policiais, paredes com policial e quatro paredes produziram cerco; duas direções mais um policial diagonal não produziram. Os casos de cerco passaram de Retreat para Violent com energia zero, sem criar energia ou executar ataques. Todos os planos terminaram no tick 25, sem suspensão do ciclo. A validação cobre single-node/discrete-event e restauração local, sem afirmar reprodução quantitativa do HAR completo. [Evidências e hashes](validation/civil-har-surround-20261215.json).
