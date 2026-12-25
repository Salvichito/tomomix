#include "brain.h"

#include <math.h>

#include <algorithm>

using std::max;
using std::min;

Care care;

// Kotlin's Math.round: halves go up.
static int roundUpHalf(double v) { return (int)floor(v + 0.5); }

int Care::paced(int minutes) const { return max(1, roundUpHalf(minutes * pace())); }

Stage stageOf(TomoCharacter c) {
  return c == BABY ? Stage::baby : c <= CHILD_BAD ? Stage::child : c <= TEEN_BAD ? Stage::teen : Stage::adult;
}

const TomoParams &paramsOf(TomoCharacter c) {
  static const TomoParams table[CHARACTERS] = {
      {-1, -1, 3, 4, 5, 5, 2, 45, 60, 4},
      {9, 20, 50, 60, 10, 99, 2, 990, 1380, 4},
      {9, 20, 50, 60, 10, 99, 2, 990, 1380, 4},
      {9, 21, 75, 85, 20, 99, 2, 1656, 2220, 2},
      {9, 21, 75, 85, 20, 99, 2, 1158, 1800, 2},
      {9, 21, 75, 85, 20, 99, 2, 660, 1380, 4},
      {9, 22, 81, 91, 30, 99, 1, 3900, 7560, 2},
      {9, 22, 81, 91, 30, 99, 1, 2808, 5760, 2},
      {11, 23, 55, 65, 30, 99, 1, 2592, 5760, 2},
      {11, 23, 55, 65, 30, 99, 1, 2592, 5760, 2},
      {9, 22, 70, 80, 25, 99, 2, 2535, 5220, 2},
      {9, 22, 70, 80, 25, 99, 2, 1989, 4320, 2},
      {10, 22, 57, 67, 20, 99, 2, 1476, 3660, 2},
      {10, 22, 50, 57, 25, 99, 2, 1626, 4320, 2},
      {9, 22, 60, 70, 20, 99, 2, 1170, 2880, 2},
      {9, 22, 60, 70, 20, 99, 2, 1170, 2880, 2},
      {9, 22, 60, 70, 10, 99, 3, 360, 1440, 4},
      {10, 22, 45, 50, 20, 99, 2, 660, 2880, 2},
  };
  return table[c];
}

namespace rules {
int gameReward(int score) { return score == 5 ? 3 : score >= 3 ? 2 : score >= 1 ? 1 : 0; }

static int tier(int careMistakes) { return careMistakes <= 2 ? 0 : careMistakes <= 5 ? 1 : 2; }
static TomoCharacter teen(int careMistakes) { return (TomoCharacter)(TEEN_EXCELLENT + tier(careMistakes)); }
static TomoCharacter adult(int careMistakes, int disciplineMistakes) {
  const int type = disciplineMistakes <= 1 ? disciplineMistakes : disciplineMistakes <= 3 ? 2 : 3;
  return (TomoCharacter)(ADULT_1A + tier(careMistakes) * 4 + type);
}
static int startingDiscipline(TomoCharacter c, int disciplineMistakes) {
  switch (stageOf(c)) {
    case Stage::teen: return disciplineMistakes <= 2 ? 50 : 0;
    case Stage::adult: {
      static const int byType[4] = {100, 80, 20, 0};
      return byType[(c - ADULT_1A) % 4];
    }
    default: return 0;
  }
}
}  // namespace rules

uint64_t TomoRandom::next() {
  state += 0x9E3779B97F4A7C15ull;
  uint64_t z = state;
  z = (z ^ (z >> 30)) * 0xBF58476D1CE4E5B9ull;
  z = (z ^ (z >> 27)) * 0x94D049BB133111EBull;
  return z ^ (z >> 31);
}
double TomoRandom::unit() { return (double)(next() >> 11) / (double)(1ull << 53); }
int TomoRandom::between(int first, int last) { return first + (int)(next() % (uint64_t)(last - first + 1)); }
int TomoRandom::wobble(int minutes) {
  const double factor = 1 + (unit() * 2 - 1) * rules::timerWobble;
  return max(1, roundUpHalf(minutes * factor));
}

TomoBrain TomoBrain::fresh(int64_t now, uint64_t seed) {
  TomoBrain b;
  b.rng.state = seed;
  b.clock = now;
  b.bornAt = now + (int64_t)(rules::starPulseSeconds * 1000);
  return b;
}

// A tap on the pulsing star: born a second sooner. Not in its last moments, and not before it has landed.
bool TomoBrain::hurryStar(int64_t now) {
  const double left = (double)(bornAt - now) / 1000.0;
  if (phase != star || left <= rules::starHurryFloor || left > starWait)
    return false;
  bornAt -= 1000;
  starTaps++;
  return true;
}

// Jumps over paused time without living through it, to one minute short of `to`.
void TomoBrain::skipPause(int64_t to) {
  const int64_t target = to - 60000, gap = target - clock;
  if (gap <= 0)
    return;
  clock = target;
  if (phase == star)
    bornAt += gap;
}

void TomoBrain::shiftClock(int64_t deltaMs) {
  clock += deltaMs;
  bornAt += deltaMs;
  if (petHeartAt >= 0) petHeartAt += deltaMs;
  if (evolvedAt >= 0) evolvedAt += deltaMs;
  if (departedAt >= 0) departedAt += deltaMs;
}

void TomoBrain::beBorn(Events &ev) {
  const TomoParams &p = paramsOf(BABY);
  phase = alive;
  character = BABY;
  ageYears = 0;
  yearMinutes = 0;
  weight = p.weightMin;
  hunger = happiness = discipline = 0;
  hungerInterval = p.hunger;
  happyInterval = p.happy;
  hungerCountdown = 1;
  happyCountdown = 2;
  healthyLeft = p.healthy;
  lifetimeLeft = p.lifetime;
  napCountdown = rules::babyNapAfter;
  poopCountdown = rules::firstPoop;
  lightsOn = true;
  ev.push_back({Event::born});
  careDeadline = care.paced(rules::careDeadline);
  ev.push_back({Event::callStarted, (int8_t)CallKind::hunger});
}

std::vector<Event> TomoBrain::advance(int64_t target) {
  Events ev;
  if (phase == star) {
    if (target < bornAt)
      return ev;
    clock = bornAt;
    beBorn(ev);
  }
  if (phase == alive && criticalLeft < 0 && stageOf(character) != Stage::baby) {
    const bool night = isSleepTime(clock);
    if (night && !asleep)
      fallAsleep(ev);
    if (!night && asleep && napLeft < 0)
      wakeUp(ev);
  }
  while (phase == alive && target - clock >= 60000) {
    clock += 60000;
    stepMinute(ev);
  }
  return ev;
}

void TomoBrain::stepMinute(Events &ev) {
  if (yearMinutes + 1 >= rules::minutesPerYear) {
    ageYears++;
    yearMinutes = 0;
  } else {
    yearMinutes++;
  }
  if (criticalLeft >= 0) {
    criticalLeft--;
    if (criticalLeft <= 0)
      depart(DepartureCause::critical, ev);
    return;
  }
  if (stageOf(character) != Stage::baby) {
    const bool night = isSleepTime(clock);
    if (night && !asleep)
      fallAsleep(ev);
    if (!night && asleep)
      wakeUp(ev);
  }
  if (asleep)
    sleepMinute(ev);
  else
    awakeMinute(ev);
}

bool TomoBrain::isSleepTime(int64_t at) const {
  const TomoParams &p = paramsOf(character);
  if (p.wake < 0)
    return false;
  const int hour = (int)((at / 3600000) % 24);  // the board's clock is local time
  return p.sleep > p.wake ? (hour >= p.sleep || hour < p.wake) : (hour >= p.sleep && hour < p.wake);
}

void TomoBrain::fallAsleep(Events &ev) {
  asleep = true;
  bedtimeMinutes = 0;
  bedtimeMistakeCounted = false;
  outside = false;  // it sleeps in the room
  ev.push_back({Event::fellAsleep});
  if (lightsOn)
    ev.push_back({Event::callStarted, (int8_t)CallKind::bedtime});
}

void TomoBrain::wakeUp(Events &ev) {
  asleep = false;
  napLeft = -1;
  lightsOn = true;
  if (isOld) {
    hungerInterval = max(rules::oldAgeIntervalFloor, (int)(hungerInterval - hungerInterval / 4));
    happyInterval = max(rules::oldAgeIntervalFloor, (int)(happyInterval - happyInterval / 4));
  }
  ev.push_back({Event::wokeUp});
  if (lifetimeLeft <= 0) {  // came due during sleep: it happens now
    if (stageOf(character) != Stage::adult) {
      evolve(ev);
    } else if (!isOld) {
      isOld = true;
      ev.push_back({Event::becameOld});
    }
  }
}

void TomoBrain::sleepMinute(Events &ev) {
  if (lifetimeLeft > 0)
    lifetimeLeft--;
  if (napLeft >= 0) {
    if (napLeft <= 1)
      wakeUp(ev);
    else
      napLeft--;
    return;
  }
  if (lightsOn) {
    bedtimeMinutes++;
    if (bedtimeMinutes >= rules::bedtimeDeadline && !bedtimeMistakeCounted) {
      bedtimeMistakeCounted = true;
      addCareMistake(ev);
    }
  }
}

void TomoBrain::awakeMinute(Events &ev) {
  if (napCountdown >= 0) {
    if (napCountdown <= 1) {
      napCountdown = -1;
      napLeft = rules::babyNapLength;
      asleep = true;
      ev.push_back({Event::fellAsleep});
      return;
    }
    napCountdown--;
  }
  if (--hungerCountdown <= 0) {
    hungerCountdown = rng.wobble(care.paced(hungerInterval));
    dropMeter(true, ev);
  }
  if (--happyCountdown <= 0) {
    happyCountdown = rng.wobble(care.paced(happyInterval));
    dropMeter(false, ev);
  }
  if (careDeadline >= 0) {
    if (hunger > 0 && happiness > 0) {
      careDeadline = -1;
    } else if (careDeadline <= 1) {
      careDeadline = -1;
      addCareMistake(ev);
      if (phase != alive)
        return;
    } else {
      careDeadline--;
    }
  }
  if (misbehaving && disciplineDeadline >= 0) {
    if (disciplineDeadline <= 1) {
      misbehaving = false;
      disciplineDeadline = -1;
      disciplineMistakes = min(rules::mistakeCap, (int)disciplineMistakes + 1);
      ev.push_back({Event::disciplineMistake});
    } else {
      disciplineDeadline--;
    }
  }
  if (--poopCountdown <= 0) {
    poopCountdown = character == BABY ? rules::babyPoopEvery : rules::poopEvery;
    Piles &p = outside ? grassPiles : roomPiles;  // a free spot first (right to left), then a small one turns big
    int spot = -1;
    for (int want = 0; want <= 1 && spot < 0; want++)
      for (int i = 0; i < 4 && spot < 0; i++)
        if (p.at[i] == want)
          spot = i;
    if (p.sum() < rules::maxPoop && spot >= 0) {
      p.at[spot]++;
      ev.push_back({Event::pooped, (int8_t)spot});
    }
  }
  if (hunger == 0 || happiness == 0) {
    if (++emptyMinutes >= rules::emptyMeterDeath) {
      depart(DepartureCause::neglect, ev);
      return;
    }
  } else {
    emptyMinutes = 0;
  }
  if (sick) {
    if (++sickMinutes >= rules::untreatedSicknessDeath) {
      depart(DepartureCause::sickness, ev);
      return;
    }
  } else {
    healthyLeft -= (1 + rules::poopSicknessSpeedup * poop()) / care.pace();
    if (healthyLeft <= 0) {
      getSick(ev);
      if (criticalLeft >= 0)
        return;
    }
  }
  if (--lifetimeLeft <= 0) {
    if (stageOf(character) != Stage::adult) {
      evolve(ev);
    } else if (!isOld) {
      isOld = true;
      ev.push_back({Event::becameOld});
    }
  }
}

void TomoBrain::dropMeter(bool isHunger, Events &ev) {
  int32_t &level = isHunger ? hunger : happiness;
  if (level > 0) {
    level--;
    if (level > 0) {
      countMisbehaviorDrop(ev);
      return;
    }
  }
  if (careDeadline < 0) {
    careDeadline = care.paced(rules::careDeadline);
    ev.push_back({Event::callStarted, (int8_t)(isHunger ? CallKind::hunger : CallKind::happiness)});
  }
}

int TomoBrain::rollMisbehavior() { return stageOf(character) == Stage::adult ? rng.between(6, 8) : rng.between(5, 7); }

void TomoBrain::countMisbehaviorDrop(Events &ev) {
  if (misbehaviorCountdown < 0 || misbehaving || discipline >= 100)
    return;
  int left = misbehaviorCountdown - 1;
  if (left <= 0) {
    misbehaving = true;
    disciplineDeadline = care.paced(rules::disciplineDeadline);
    ev.push_back({Event::callStarted, (int8_t)CallKind::misbehavior});
    left = rollMisbehavior();
  }
  misbehaviorCountdown = left;
}

void TomoBrain::addCareMistake(Events &ev) {
  careMistakes = min(rules::mistakeCap, (int)careMistakes + 1);
  ev.push_back({Event::careMistake});
  if (isOld && ++oldAgeMistakes >= rules::oldAgeMistakesDeath)
    depart(DepartureCause::oldAge, ev);
}

void TomoBrain::getSick(Events &ev) {
  sick = true;
  dosesGiven = 0;
  sickMinutes = 0;
  sicknessesThisForm++;
  ev.push_back({Event::gotSick});
  if (sicknessesThisForm >= rules::sicknessesBeforeCritical && !care.noDeaths) {
    criticalLeft = rules::criticalMinutes;
    ev.push_back({Event::callStarted, (int8_t)CallKind::critical});
  }
}

void TomoBrain::evolve(Events &ev) {
  const TomoCharacter from = character;
  TomoCharacter next;
  switch (stageOf(from)) {
    case Stage::baby: next = careMistakes == 0 ? CHILD_GOOD : CHILD_BAD; break;
    case Stage::child: next = rules::teen(careMistakes); break;
    case Stage::teen: next = rules::adult(careMistakes, disciplineMistakes); break;
    default: return;
  }
  const TomoParams &p = paramsOf(next);
  character = next;
  hungerInterval = p.hunger;
  happyInterval = p.happy;
  weight = clampWeight(weight);
  discipline = rules::startingDiscipline(next, disciplineMistakes);
  careMistakes = 0;  // mistakes count per stage
  disciplineMistakes = 0;
  lifetimeLeft = p.lifetime;
  sicknessesThisForm = 0;
  if (!sick)
    healthyLeft = p.healthy;
  napCountdown = -1;
  if (misbehaviorCountdown < 0 || stageOf(from) == Stage::teen)
    misbehaviorCountdown = rollMisbehavior();
  evolvedAt = clock;
  evolvedFrom = from;
  ev.push_back({Event::evolved, (int8_t)from, (int8_t)next});
}

void TomoBrain::depart(DepartureCause cause, Events &ev) {
  if (care.noDeaths) {
    switch (cause) {
      case DepartureCause::neglect:
        emptyMinutes = 0;
        if (!sick)
          getSick(ev);
        break;
      case DepartureCause::sickness: sickMinutes = 0; break;
      case DepartureCause::oldAge: oldAgeMistakes = 0; break;
      case DepartureCause::critical: criticalLeft = -1; break;
    }
    return;
  }
  phase = gone;
  departureCause = cause;
  departedAt = clock;
  criticalLeft = -1;
  careDeadline = -1;
  misbehaving = false;
  ev.push_back({Event::departed, (int8_t)cause});
}

bool TomoBrain::needsCare() const {
  return phase == alive && (careDeadline >= 0 || criticalLeft >= 0 || (asleep && lightsOn && napLeft < 0) ||
                            (!asleep && (hunger == 0 || happiness == 0)));
}
bool TomoBrain::attention() const { return needsCare() || (phase == alive && misbehaving); }

int TomoBrain::dosesLeft() const { return sick ? max(0, paramsOf(character).doses - (int)dosesGiven) : 0; }

int TomoBrain::clampWeight(int v) const {
  const TomoParams &p = paramsOf(character);
  return min(p.weightMax, max(p.weightMin, v));
}

bool TomoBrain::feedMeal() {
  if (!canCare() || asleep || sick || misbehaving || hunger >= rules::maxLevel)
    return false;
  hunger++;
  weight = clampWeight(weight + 1);
  careAnswered();
  return true;
}

bool TomoBrain::feedSnack() {
  if (!canCare() || asleep || sick || misbehaving)
    return false;
  if (happiness >= rules::maxLevel)
    healthyLeft -= rules::snackSicknessPenalty;
  else
    happiness++;
  weight = clampWeight(weight + 2);
  careAnswered();
  return true;
}

void TomoBrain::setLights(bool on) {
  if (phase != alive)
    return;
  lightsOn = on;
  if (!on)
    outside = false;  // lights out: it goes in
}

bool TomoBrain::pet() {
  if (!canCare() || asleep || sick || misbehaving || petCoolingDown())
    return false;
  if (pets + 1 < rules::petsPerHeart) {
    pets++;
    return false;
  }
  pets = 0;
  if (happiness >= rules::maxLevel)
    return false;
  happiness++;
  petHeartAt = clock;
  careAnswered();
  return true;
}

TomoBrain::Medicine TomoBrain::giveMedicine() {
  if (!canCare() || asleep || !sick)
    return Medicine::notSick;
  if (++dosesGiven < paramsOf(character).doses)
    return Medicine::needsMore;
  sick = false;
  dosesGiven = 0;
  sickMinutes = 0;
  healthyLeft = paramsOf(character).healthy;
  return Medicine::cured;
}

bool TomoBrain::clean(bool outdoors) {
  if (!canCare() || asleep || poop(outdoors) <= 0)
    return false;
  (outdoors ? grassPiles : roomPiles) = Piles();
  return true;
}

int TomoBrain::cleanPile(int spot, bool outdoors) {
  Piles &p = outdoors ? grassPiles : roomPiles;
  if (!canCare() || asleep || spot < 0 || spot > 3)
    return 0;
  const int n = p.at[spot];
  p.at[spot] = 0;
  return n;
}

bool TomoBrain::scold() {
  if (!canCare() || asleep || !misbehaving)
    return false;
  misbehaving = false;
  disciplineDeadline = -1;
  discipline = min(100, (int)discipline + rules::disciplineStep);
  return true;
}

int TomoBrain::finishGame(int score) {
  if (!canPlay())
    return 0;
  const int reward = rules::gameReward(score);
  happiness = min(rules::maxLevel, (int)happiness + reward);
  weight = clampWeight(weight - rules::gameWeightPerRound * max(0, score));
  careAnswered();
  return reward;
}
