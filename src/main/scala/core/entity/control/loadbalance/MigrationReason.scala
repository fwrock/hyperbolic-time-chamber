package org.interscity.htc
package core.entity.control.loadbalance

/** Reasons why a migration is triggered. */
enum MigrationReason:
  case PredictiveOverload
  case ReactiveOverload
  case Rebalance
  case NodeJoin
  case NodeLeave
