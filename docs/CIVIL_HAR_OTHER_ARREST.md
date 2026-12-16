# HAR: percepção de outra captura nas proximidades

`harRuntime.otherArrestPerception=true` produz a crença ArrestOtherAround usando o mesmo recorte físico do ciclo HAR. O civil precisa enxergar um policial com atribuição ativa de captura e também o alvo HAR dessa missão. O alvo deve ser outro civil. Proximidade policial, uma reserva global isolada ou uma missão cujo alvo não é visível não bastam.

Neste incremento, “outra captura” significa a apreensão em andamento: uma missão real contra um participante observado. Não exige a remoção já concluída. É uma interpretação explícita da crença usada no ramo Violent do algoritmo HAR; não se apresenta um recibo de prisão concluída como se fosse uma apreensão ainda em curso.

## Evidência e ciclo

A posição e a visibilidade vêm de Link/Node. O estado HAR do outro civil vem do próprio alvo. A atribuição vem do histórico dos policiais visíveis, que só aceitam ordens do seu PoliceTeam. As três leituras correspondem ao tick físico anterior. As respostas são autenticadas e correlacionadas pelos protocolos já existentes.

Para produzir evidência, a resposta do alvo precisa ser Complete, com modo HAR conhecido. NotHar, Removed, alvo oculto ou falta de alvo visível não produzem a crença. Informação necessária indisponível continua suspendendo o ciclo pela política existente, sem ser substituída por uma fotografia vazia.

Há uma evidência por missão, mesmo com vários membros visíveis. A auditoria em `har_runtime_step` registra `arrest_other_around`, `other_arrest_targets` e `other_arrest_workers`. A crença é recalculada a cada frame e desaparece quando a missão termina, o alvo é removido ou a evidência deixa de estar visível. Não é uma memória permanente de todas as capturas.

O recurso pode ser usado independentemente de `captureTeamPerception`. Quando apenas `otherArrestPerception` está habilitado, o civil consulta as missões, mas não gera automaticamente FeelingArrested/BeingArrested. Quando os dois estão habilitados, o núcleo conserva sua prioridade original: medo confirmado pode levar a Retreat antes do ramo de retorno a Peaceful.

## Reação do núcleo

No estado Violent, presenciar outra apreensão permite retornar a Peaceful quando o agravo líquido fica estritamente abaixo de metade do limiar ajustado por liking, conforme o núcleo já implementado. A crença sozinha não garante uma transição: risco, limiar e emoções continuam determinando o ramo aplicado. O civil não é removido por presenciar uma captura, e o recurso não cria gasto de energia.

A opção padrão é desabilitada. Epstein/Lemos e os cenários anteriores permanecem com suas decisões existentes quando ela não está presente. Boids e contágio emocional estão em [CIVIL_HAR_SOCIAL](CIVIL_HAR_SOCIAL.md) e ataques físicos em [CIVIL_HAR_ATTACK](CIVIL_HAR_ATTACK.md); planejamento de fuga entre domínios continua pendente.

## Configuração

```json
{
  "harRuntime": {
    "arrestScale": 2.3,
    "riskFormula": "Continuous",
    "otherArrestPerception": true
  }
}
```

Esse trecho pertence a `civil.config`, junto de visão e ciclo descritos em [CIVIL_HAR_RUNTIME](CIVIL_HAR_RUNTIME.md). Não é necessário habilitar percepção de captura direta só para observar outra apreensão. Se a configuração combinar captura direta com remoção, permanece a política explícita de acompanhamento entre modos descrita em [CIVIL_HAR_CAPTURE_EVENTS](CIVIL_HAR_CAPTURE_EVENTS.md).

## Validação

Os testes verificam presença simultânea de membro e alvo, alvo diferente do próprio observador, não participantes/removidos, ausência de missão, deduplicação, opção desabilitada, retorno Violent → Peaceful, limpeza no ciclo seguinte e restauração de consultas pendentes nos dois namespaces.

Os ensaios reais usam dois civis físicos e policiais existentes. O observador começa Violent com baixo agravo líquido. No caso visível, deve reconhecer a missão contra o outro alvo e retornar a Peaceful; no cancelamento, a crença deve desaparecer após o fim da missão. Sem atribuição ou com alvo oculto, deve permanecer Violent. O caso oculto conserva um membro atribuído visível e separa o alvo por uma lacuna da topologia, verificando que enxergar apenas o policial não basta.

```bash
sbt assembly
python3 scripts/validate-har-other-arrest.py \
  --jar target/scala-3.3.5/hyperbolic-time-chamber-3.17.3.jar \
  --output-root /tmp/har-other-arrest --base-port 24500
```

Validação em 2026-12-15: 423 testes Scala em 67 suítes, 23 testes Python de contratos, assembly, oito execuções reais de percepção de outra captura e quatro controles anteriores aprovados com o mesmo JAR. Nos dois namespaces, apreensão visível produziu a crença e retorno do observador de Violent para Peaceful; cancelamento limpou a crença; ausência de atribuição e alvo oculto impediram sua criação. Todos os observadores concluíram 16 ciclos consecutivos e o plano no tick 25, sem suspensão ou gasto de energia. A validação cobre single-node/discrete-event e restauração local, sem afirmar reprodução quantitativa do HAR completo. [Evidências e hashes](validation/civil-har-other-arrest-20261215.json).
