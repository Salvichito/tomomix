// The board's half of compare_rules.sh. compare_rules.kt does exactly the same steps.
#include <math.h>
#include <stdio.h>

#include "brain.h"

static void piles(const Piles &p) { printf("%d%d%d%d ", p.at[0], p.at[1], p.at[2], p.at[3]); }

int main() {
  for (int life = 0; life < 240; life++) {
    care.difficulty = life % 3;
    care.noDeaths = life % 4 == 0;
    TomoRandom dice{(uint64_t)(life * 1000 + 7)};
    const int careful = life % 6 * 20;
    int64_t now = 1766000000000LL + life * 3333333LL;
    TomoBrain p = TomoBrain::fresh(now, life * 77 + 1);
    int steps = 0;
    while (steps < 2500 && p.phase != TomoBrain::gone) {
      steps++;
      const int kind = dice.between(0, 39);
      now += kind == 0 ? dice.between(100, 700) * 60000LL : kind <= 12 ? dice.between(1, 59) * 1000LL : dice.between(1, 25) * 60000LL;
      if (dice.between(0, 99) == 0) {
        now += dice.between(1, 900) * 60000LL;
        p.skipPause(now);
      }
      if (dice.between(0, 199) == 0) {
        const int64_t evolved = p.evolvedAt;
        p.shiftClock(-3600000);
        p.evolvedAt = evolved;  // the app leaves this one alone
        now -= 3600000;
      }
      const auto ev = p.advance(now);
      int got = 0;
      if (p.phase == TomoBrain::star)
        got += p.hurryStar(now);
      if (dice.between(0, 99) < 3 + careful) {
        if (p.wantsLightOff())
          p.setLights(false);
        while (p.hunger < 4 && p.feedMeal()) got++;
        while (p.happiness < 4 && p.feedSnack()) got++;
        if (p.sick)
          got += (int)p.giveMedicine();
        got += p.clean(dice.between(0, 1) == 1);
        if (dice.between(0, 99) < life % 4 * 33)
          got += p.scold();
      }
      switch (dice.between(0, 9)) {
        case 0: got += 10 * p.finishGame(dice.between(0, 5)); break;
        case 1: {
          const int spot = dice.between(0, 3);
          got += p.cleanPile(spot, dice.between(0, 1) == 1);
          break;
        }
        case 2:
          for (int i = 0; i < 12; i++) got += p.pet();
          break;
        case 3: p.outside = dice.between(0, 1) == 1 && !p.asleep && p.lightsOn; break;
        case 4: got += p.feedSnack(); break;
        case 5:
          if (dice.between(0, 5) == 0)
            p.setLights(!p.lightsOn);
          break;
      }
      printf("%d %d %d %d %d %lld %lld %llu %d ", life, steps, (int)ev.size(), p.character, p.phase, (long long)p.clock, (long long)p.bornAt,
             (unsigned long long)p.rng.state, p.ageYears);
      printf("%d %d %d %d %d %d %d %d ", p.weight, p.hunger, p.happiness, p.discipline, p.careMistakes, p.disciplineMistakes, p.hungerInterval, p.happyInterval);
      printf("%d %d %d %d %d %d ", p.hungerCountdown, p.happyCountdown, p.careDeadline, p.misbehaviorCountdown, p.misbehaving, p.disciplineDeadline);
      printf("%d ", p.poopCountdown);
      piles(p.roomPiles);
      piles(p.grassPiles);
      printf("%lld %d %d ", (long long)floor(p.healthyLeft * 1000 + 0.5), p.sick, p.dosesGiven);
      printf("%d %d %d %d %d %d %d %d ", p.sicknessesThisForm, p.sickMinutes, p.criticalLeft, p.emptyMinutes, p.lifetimeLeft, p.isOld, p.oldAgeMistakes, p.asleep);
      printf("%d %d %d %d %d %lld ", p.lightsOn, p.napCountdown, p.napLeft, p.bedtimeMinutes, p.bedtimeMistakeCounted, (long long)p.evolvedAt);
      printf("%d%d%d%d %d", p.attention(), p.needsCare(), p.petCoolingDown(), p.canPlay(), got);
      if (p.phase == TomoBrain::gone)
        printf(" END %d", (int)p.departureCause);
      printf("\n");
    }
  }
}
