package org.interscity.htc.model.civil.behavior.har

object HarAppraisal {
  def emotions(mode: HarMode, event: HarEventKind): Vector[HarEmotionKind] = {
    import HarEmotionKind.*
    if (mode == HarMode.Retreat) Vector(FearConfirmed)
    else event match {
      case HarEventKind.FeelingArrested if mode == HarMode.Peaceful => Vector(FearConfirmed, Anger)
      case HarEventKind.BeingArrested => if (mode == HarMode.Peaceful) Vector(FearConfirmed, Anger) else Vector(FearConfirmed)
      case _ => Vector(Fear)
    }
  }
  /** Applies only HAR's stated conversion; admission/intensity of contagion remains a perception concern. */
  def perceivedEmotion(mode: HarMode, signal: HarEmotionSignal): HarEmotionSignal =
    if (mode == HarMode.Violent && signal.kind == HarEmotionKind.FearConfirmed) signal.copy(kind = HarEmotionKind.Fear)
    else signal
}

object HarTransitions {
  def likingFactor(liking: Double): Double = {
    require(liking.isFinite && math.abs(liking) <= 1, "invalid HAR liking")
    if (liking < 0) 1 - 0.5 * math.abs(liking) else 1
  }
  def next(mode: HarMode, netGrievance: Double, threshold: Double, energy: Double,
    fearConfirmed: Boolean, beliefs: HarBeliefs): HarMode = mode match {
    case HarMode.Peaceful =>
      if (netGrievance > threshold && energy > 0) HarMode.Violent
      else if (fearConfirmed) HarMode.Retreat else mode
    case HarMode.Violent =>
      if (fearConfirmed && !beliefs.triedRetreat) HarMode.Retreat
      else if (beliefs.arrestOtherAround && netGrievance < 0.5 * threshold) HarMode.Peaceful else mode
    case HarMode.Retreat =>
      if ((fearConfirmed && energy < 0) || beliefs.surrounded) HarMode.Violent
      else if (!fearConfirmed) HarMode.Peaceful else mode
  }
}

/** Pure HAR 2024 Table 1 / Algorithm 1. No actor, physical move or BEN intensity inference lives here. */
object HarCore {
  def step(state: HarState, input: HarFrame): Either[HarStepRejection, HarState] = {
    import HarStepRejection.*
    val c = state.config
    if (input.events.size.toLong + input.perceivedEmotions.size > c.maxSignals || input.metPolice.size > c.maxPoliceContacts)
      return Left(BudgetExceeded)
    val frame = input.canonical
    if (state.lastFrame.nonEmpty) {
      val previous = state.lastFrame.get
      if (frame.tick < previous.tick) return Left(StaleTick)
      if (frame.tick == previous.tick) return if (frame == previous) Right(state) else Left(ConflictingReplay)
      if (frame.tick - previous.tick != 1) return Left(SkippedCycle)
    }
    val oldContacts = state.policeLiking.map(p => p.officer.key -> p).toMap
    val contacts = frame.metPolice.foldLeft(oldContacts) { (known, officer) =>
      known.updated(officer.key, known.getOrElse(officer.key, HarPoliceLiking(officer, c.initialLiking)))
    }
    if (contacts.size > c.maxPoliceContacts) return Left(BudgetExceeded)
    val direct = frame.events.flatMap(e => HarAppraisal.emotions(state.mode, e.kind).map(HarEmotionSignal(e.id, _, e.officer)))
    val signals = (direct ++ frame.perceivedEmotions.map(HarAppraisal.perceivedEmotion(state.mode, _)))
      .groupBy(e => (e.kind, e.officer.map(_.key))).values.map(_.minBy(_.id)).toVector
      .sortBy(e => (e.id, e.kind.toString, e.officer.map(_.key).getOrElse("")))
    if (signals.size > c.maxSignals) return Left(BudgetExceeded)
    if (signals.flatMap(_.officer).exists(o => !contacts.contains(o.key))) return Left(UnknownCause)
    val grouped = signals.flatMap(e => e.officer.map(o => o.key -> e)).groupMap(_._1)(_._2)
    var unstable = false
    val liking = contacts.values.toVector.sortBy(_.officer.key).map { known =>
      val emotions = grouped.getOrElse(known.officer.key, Vector.empty)
      val positive = emotions.count(e => e.kind == HarEmotionKind.Joy || e.kind == HarEmotionKind.Hope)
      val signed = 2 * positive - emotions.size
      val gain = c.likingRate * (1 - state.traits.neuroticism) * signed * c.stepSeconds
      if (!gain.isFinite || math.abs(gain) > 1) { unstable = true; known }
      else known.copy(value = known.value + gain * (1 - math.abs(known.value)))
    }
    if (unstable) return Left(UnstableLikingStep)
    val action = frame.completedAction
    val validAction = action.kind match {
      case HarActionKind.None => action.seconds == 0
      case HarActionKind.Attack => state.mode == HarMode.Violent && state.energy > 0 && state.lastFrame.nonEmpty && action.seconds > 0
      case HarActionKind.Retreat => state.mode == HarMode.Retreat && state.energy > 0 && state.lastFrame.nonEmpty && action.seconds > 0
    }
    if (!validAction || action.seconds > c.stepSeconds) return Left(InvalidAction)
    val cost = action.kind match {
      case HarActionKind.Attack => c.attackEnergyPerSecond * action.seconds
      case HarActionKind.Retreat => c.retreatEnergyPerSecond * action.seconds
      case HarActionKind.None => 0.0
    }
    val energy = state.energy - cost
    if (!energy.isFinite) return Left(InvalidAction)
    val beliefs = HarBeliefs(state.beliefs.triedRetreat || frame.triedRetreat || action.kind == HarActionKind.Retreat,
      frame.arrestOtherAround, frame.surrounded || frame.events.exists(_.kind == HarEventKind.Surrounded))
    val mean = if (liking.isEmpty) c.initialLiking else liking.map(_.value).sum / liking.size
    val threshold = c.violenceThreshold * HarTransitions.likingFactor(mean)
    val net = state.traits.grievance - state.traits.riskAversion * frame.arrestProbability
    val fear = signals.exists(_.kind == HarEmotionKind.FearConfirmed)
    val mode = HarTransitions.next(state.mode, net, threshold, energy, fear, beliefs)
    val intention = mode match {
      case HarMode.Peaceful => HarIntention.Flock
      case HarMode.Violent if energy > 0 => HarIntention.Attack
      case HarMode.Retreat if energy > 0 => HarIntention.Retreat
      case _ => HarIntention.Hold
    }
    Right(state.copy(mode = mode, energy = energy, policeLiking = liking, beliefs = beliefs, emotions = signals,
      lastFrame = Some(frame), evaluation = Some(HarEvaluation(net, mean, threshold, fear, intention))))
  }
}
