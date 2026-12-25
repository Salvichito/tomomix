// The pet itself: a minute-by-minute simulation. A line-for-line port of the app's
// TomomixRules.kt and TomomixBrain.kt; the numbers come from Docs/Tomomix/Rulebook.md.
// Change the rulebook and the app first, then this. tools/compare_rules.sh checks the two agree.
#pragma once
#include <stdint.h>

#include <vector>

enum TomoCharacter : int8_t {
  BABY, CHILD_GOOD, CHILD_BAD, TEEN_EXCELLENT, TEEN_GOOD, TEEN_BAD,
  ADULT_1A, ADULT_1B, ADULT_1C, ADULT_1D, ADULT_2A, ADULT_2B, ADULT_2C, ADULT_2D,
  ADULT_3A, ADULT_3B, ADULT_3C, ADULT_3D, CHARACTERS
};
enum class Stage { baby, child, teen, adult };
Stage stageOf(TomoCharacter c);

struct TomoParams {
  int wake, sleep;  // hours; -1: naps only
  int hunger, happy, weightMin, weightMax, doses, healthy, lifetime, bites;
};
const TomoParams &paramsOf(TomoCharacter c);

namespace rules {
constexpr double starPulseSeconds = 15, starHurryFloor = 2.9, birthIntroSeconds = 5;
constexpr int maxLevel = 4, disciplineStep = 10, babyNapAfter = 40, babyNapLength = 5, careDeadline = 30, bedtimeDeadline = 60,
              disciplineDeadline = 30, firstPoop = 15, babyPoopEvery = 25, poopEvery = 180, maxPoop = 8, petsPerHeart = 10,
              sicknessesBeforeCritical = 3, criticalMinutes = 10, emptyMeterDeath = 720, untreatedSicknessDeath = 350,
              oldAgeMistakesDeath = 5, oldAgeIntervalFloor = 10, mistakeCap = 15, minutesPerYear = 240, gameRounds = 5,
              gameWeightPerRound = 2;
constexpr double timerWobble = 0.2, poopSicknessSpeedup = 0.25, snackSicknessPenalty = 15, gameIdleSeconds = 5, gameResultSeconds = 2.5;
constexpr int64_t petHeartCooldownMs = 15 * 60000;
int gameReward(int score);
}  // namespace rules

// SplitMix64, the same as the apps'.
struct TomoRandom {
  uint64_t state = 0;
  uint64_t next();
  double unit();
  int between(int first, int last);
  int wobble(int minutes);
};

struct Care {  // the options that change the simulation
  bool noDeaths = false;
  uint8_t difficulty = 1;  // 0 easy, 1 classic, 2 hard
  double pace() const { return difficulty == 0 ? 1.5 : difficulty == 2 ? 0.75 : 1.0; }
  int paced(int minutes) const;
};
extern Care care;

struct Event {
  enum Kind : uint8_t { born, evolved, callStarted, careMistake, disciplineMistake, pooped, gotSick, becameOld, fellAsleep, wokeUp, departed } kind;
  int8_t a = 0, b = 0;  // evolved: from, to. callStarted: CallKind. pooped: the spot. departed: the cause.
};
enum class CallKind : int8_t { hunger, happiness, bedtime, misbehavior, critical };
enum class DepartureCause : int8_t { neglect, sickness, critical, oldAge };

struct Piles {  // the floor's four spots, right to left: 0 none, 1 small, 2 big (two poops)
  uint8_t at[4] = {0, 0, 0, 0};
  int sum() const { return at[0] + at[1] + at[2] + at[3]; }
};

// Plain data, saved to flash as it is: bump SAVE_VERSION (game.h) when it changes.
// -1 in a countdown means it isn't running. Times are milliseconds of the board's own (local) clock.
struct TomoBrain {
  enum Phase : uint8_t { star, alive, gone };

  TomoRandom rng;
  int64_t clock = 0, bornAt = 0, evolvedAt = -1, departedAt = -1, petHeartAt = -1;
  double starWait = rules::starPulseSeconds, healthyLeft = 45;
  Phase phase = star;
  TomoCharacter character = BABY, evolvedFrom = BABY;
  DepartureCause departureCause = DepartureCause::neglect;
  bool misbehaving = false, sick = false, isOld = false, asleep = false, lightsOn = true, bedtimeMistakeCounted = false, outside = false;
  int32_t ageYears = 0, yearMinutes = 0, weight = 5, hunger = 0, happiness = 0, discipline = 0, careMistakes = 0, disciplineMistakes = 0,
          hungerInterval = 3, happyInterval = 4, hungerCountdown = 1, happyCountdown = 2, careDeadline = -1, misbehaviorCountdown = -1,
          disciplineDeadline = -1, poopCountdown = rules::firstPoop, starTaps = 0, pets = 0, dosesGiven = 0, sicknessesThisForm = 0,
          sickMinutes = 0, criticalLeft = -1, emptyMinutes = 0, lifetimeLeft = 60, oldAgeMistakes = 0, napCountdown = -1, napLeft = -1,
          bedtimeMinutes = 0;
  Piles roomPiles, grassPiles;

  static TomoBrain fresh(int64_t now, uint64_t seed);

  std::vector<Event> advance(int64_t target);
  double sinceLanding(int64_t now) const { return starWait - starTaps - (double)(bornAt - now) / 1000.0; }
  bool hurryStar(int64_t now);
  void skipPause(int64_t to);
  void shiftClock(int64_t deltaMs);
  bool isSleepTime(int64_t at) const;

  bool needsCare() const;
  bool attention() const;
  const Piles &piles(bool outdoors) const { return outdoors ? grassPiles : roomPiles; }
  int poop(bool outdoors) const { return piles(outdoors).sum(); }
  int poop() const { return roomPiles.sum() + grassPiles.sum(); }
  bool canCare() const { return phase == alive && criticalLeft < 0; }
  bool canPlay() const { return canCare() && !asleep && !sick && !misbehaving; }
  bool wantsLightOff() const { return phase == alive && asleep && lightsOn && napLeft < 0; }
  int dosesLeft() const;
  bool petCoolingDown() const { return petHeartAt >= 0 && clock - petHeartAt < rules::petHeartCooldownMs; }

  bool feedMeal();   // false: refused
  bool feedSnack();
  void setLights(bool on);
  bool pet();        // true: this tap filled a heart
  enum class Medicine { notSick, needsMore, cured };
  Medicine giveMedicine();
  bool clean(bool outdoors);
  int cleanPile(int spot, bool outdoors);
  bool scold();      // false: it did nothing wrong
  int finishGame(int score);

 private:
  using Events = std::vector<Event>;
  void beBorn(Events &ev);
  void stepMinute(Events &ev);
  void fallAsleep(Events &ev);
  void wakeUp(Events &ev);
  void sleepMinute(Events &ev);
  void awakeMinute(Events &ev);
  void dropMeter(bool isHunger, Events &ev);
  void countMisbehaviorDrop(Events &ev);
  int rollMisbehavior();
  void addCareMistake(Events &ev);
  void getSick(Events &ev);
  void evolve(Events &ev);
  void depart(DepartureCause cause, Events &ev);
  int clampWeight(int v) const;
  void careAnswered() { if (hunger > 0 && happiness > 0) careDeadline = -1; }
};
