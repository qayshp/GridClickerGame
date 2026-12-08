package game.shared

import upickle.default.*

/** Progress counters for the current run, shared by the engine and the HUD. */
case class RunStats(
  pellets: Int = 0,
  upgradesBought: Int = 0,
  maxCombo: Int = 0,
  wave: Int = 1,
  dashes: Int = 0
) derives ReadWriter

/** One run objective: how it is measured and what it pays. */
case class ObjectiveSpec(
  id: String,
  label: String,
  target: Int,
  reward: Int,
  progress: RunStats => Int
)

object Objectives:
  val all: Vector[ObjectiveSpec] = Vector(
    ObjectiveSpec("pellets20", "Team eats 20 pellets",  20, 10, _.pellets),
    ObjectiveSpec("combo6",    "Team reaches a 6 combo", 6,  15, _.maxCombo),
    ObjectiveSpec("wave5",     "Survive to wave 5", 5, 20, _.wave),
    ObjectiveSpec("shop4",     "Team buys 4 upgrades",  4,  15, _.upgradesBought),
    ObjectiveSpec("dash10",    "Team dashes 10 times",   10, 10, _.dashes)
  )

  def forStats(stats: RunStats): List[Objective] =
    all.toList.map { spec =>
      val progress = spec.progress(stats).max(0).min(spec.target)
      Objective(spec.id, spec.label, progress, spec.target, spec.reward, progress >= spec.target)
    }
