// Everything around the pet: buttons, menus, animations, the Follow Me game, hints, the album and
// what gets saved. The board's version of the app's TomomixController.kt.
#pragma once
#include <stdint.h>

#include <algorithm>
#include <string>
#include <vector>

#include "brain.h"

enum class Sound : uint8_t { click, call, left, right, fanfare, happy, sad, scary, magic, toot, farewell, gameStart, okay, birth };

// What the game needs from the board (main/) or the computer (host/).
namespace board {
int64_t now();             // the board's clock: local time in ms since 1970
void setClock(int64_t ms);
void play(Sound s);
uint64_t dice();           // a random number
void save(const char *name, const void *data, size_t size);
int battery();             // 0...100, or -1
bool charging();
void turnOff();
}  // namespace board

struct Moment {  // a short animation. Times in ms
  enum Kind : uint8_t { none, eat, refuse, happy, sad, medicine, clean, poop, scold, evolve, birthIntro, confused, burst, depart, poke, huff } kind = none;
  bool flag = false;  // eat: a snack. medicine: cured
  int8_t a = 0, b = 0;  // eat: bites. poop: spot. evolve, huff: from, to
  Piles piles = {};     // clean: what it carries off
  int64_t start = 0;

  double duration() const;
  double elapsed(int64_t at) const { return at < start ? 0 : (double)(at - start) / 1000.0; }
  double progress(int64_t at) const;
  bool over(int64_t at) const { return (double)(at - start) / 1000.0 >= duration(); }
  double whiteout(int64_t at) const;
};

constexpr double FROG_SECONDS = 4.2, FROG_TOOT = 1.8, SKY_PAN_SECONDS = 2.8, FLING_SECONDS = 0.7;

enum class Icon : int8_t { none = -1, food, light, game, medicine, star, clean, status, discipline, album, attention };
constexpr int SELECTABLE_ICONS = 9;

enum class Screen : uint8_t { main, food, lights, status, game, newStar, album, settings };
enum class Prompt : uint8_t { none, clock, petName, startOver };  // a question over everything else

struct FollowMe {
  enum Step : uint8_t { showing, input, result } step = showing;
  bool sequence[rules::gameRounds] = {};
  int round = 1, index = 0, score = 0, reward = 0;
  int8_t lit = -1;  // 0 left, 1 right
  bool intro = true;
  int64_t cheerAt = -1;
};

struct Fling { int8_t spot; bool big, outdoors; int64_t start; };

constexpr uint32_t SAVE_VERSION = 1;
constexpr int MAX_NAME = 10, ALBUM_MAX = 60;

struct Settings {
  Care care;
  bool hints = true, calls = true, flipped = false, muted = false;
  uint8_t volume = 3, brightness = 4;  // 0...5, 1...5
  uint8_t screenOff = 1;               // SCREEN_OFF_SECONDS
  uint8_t dark = 0;                    // DARK_ON, or off. Older saves have a byte nobody set here
};
constexpr uint8_t DARK_ON = 0xDA;
constexpr int SCREEN_OFF_SECONDS[] = {30, 60, 180, 600};

struct SaveFile {
  uint32_t version = SAVE_VERSION;
  Settings settings;
  TomoBrain brain;
  int64_t savedAt = 0, pausedAt = -1, evolutionShown = -1;
  uint32_t tips = 0, seenForms = 0;
  bool waitingForStar = true, outdoors = true, named = false;
  int8_t parting = -1;
  char name[MAX_NAME + 1] = "";
};

struct AlbumEntry {
  int64_t born = 0, left = 0;
  int32_t ageYears = 0;
  int8_t character = 0;
  bool ending = false;  // departed, rather than left with a new star
  char name[MAX_NAME + 1] = "";
};

class Game {
 public:
  // Start. A null save is a first start; clockLost: the board doesn't know the time any more.
  void begin(const SaveFile *saved, const AlbumEntry *entries, size_t count, bool clockLost);
  void update();              // every frame
  void press(int button);     // 0 A, 1 B, 2 C
  void release(int button);
  void tap(float x, float y);
  void suspend();             // the screen goes off
  void wake(bool forCall);    // and back on
  void save();
  int64_t nextCall() const;   // when it next wants something, or -1

  SaveFile s;
  std::vector<AlbumEntry> album;       // who left (saved)
  std::vector<AlbumEntry> albumShown;  // what the open album shows: these, after a new kind of grown-up that's still here
  bool albumShowsAlive = false;        // the first one shown is that grown-up
  std::vector<TomoCharacter> missing;  // forms still to collect

  Screen screen = Screen::main;
  int choice = 0;  // the open menu's row or page
  Prompt prompt = Prompt::none;
  FollowMe follow;
  Icon cursor = Icon::none;
  std::string caption;
  Moment moment;
  int grumpyStep = 0, welcomePage = -1;
  std::vector<Fling> flings;
  bool caught = false;
  double caughtX = 0, caughtY = 0;
  int64_t caughtAt = 0, skyPanAt = -1, starTapAt = -1, endingHintUntil = -1, frozenAt = -1, lastInput = 0;

  // the letter grid and the clock question
  std::string typed;
  int gridAt = 0;
  bool renaming = false;
  int clockHour = 12, clockMinute = 0, clockField = 0;

  const TomoBrain &brain() const { return s.brain; }
  bool paused() const { return s.pausedAt >= 0; }
  int64_t simTime(int64_t at) const { return paused() ? s.pausedAt : at; }
  const Moment *activeMoment(int64_t at) const;
  int starCountdown(int64_t at) const;  // -1: none
  bool panelUp() const;
  bool canCatchNewStar() const;
  Icon suggestedIcon() const;
  std::string needHint() const;
  std::string newStarText() const { return who() + " will go off happily, and a new baby arrives"; }
  std::string welcomeName() const { return named() ? s.name : "your tomomix"; }
  int albumPages() const { return std::max(1, ((int)(albumShown.size() + missing.size()) + 3) / 4); }
  bool clockUnknown() const { return clockLost_; }  // the power was gone and nobody has said what time it is
  int64_t quietMs() const { return now() - lastInput; }

 private:
  enum Tip : uint32_t { tipPoop = 1, tipMeal = 2, tipSnack = 4, tipControls = 8, tipOutdoors = 16, tipOtherPoop = 32, tipScold = 64, tipWelcome = 128 };
  struct Later { int64_t at; Sound sound; };
  enum class Next : uint8_t { none, endIntro, light, unlight, cheer, endCheer, giveUp, close };

  int64_t now() const { return board::now(); }
  TomoBrain &pet() { return s.brain; }
  const TomoBrain &pet() const { return s.brain; }
  void tick();
  void handle(const std::vector<Event> &events, bool live);
  void replayMissedEvolution();
  void play(Moment m);
  void endMoment();
  void beep(Sound sound);
  void beepAfter(Sound sound, double seconds) { later_.push_back({now() + (int64_t)(seconds * 1000), sound}); }
  void say(const std::string &text, double seconds = 2);
  void hint(const std::string &text, double seconds = 3) { if (s.settings.hints && !text.empty()) say(text, seconds); }
  void setOutdoors(bool on) { s.outdoors = on; s.brain.outside = on; }
  void tip(Tip t) { if (s.settings.hints) s.tips |= t; }

  void catchStar();
  void launchStar();
  bool tapStar();
  bool tapPet(bool awayRight);
  bool tapPoop(int spot);
  void tapIcon(Icon icon);
  void tapScreen();
  bool tapPanel(float x, float y);
  void open(Icon icon);
  void giveFood(bool snack);
  void setLights(bool on);
  void toggleOutdoors();
  void answerNewStar(bool yes);
  void newStar();
  void archive(bool ending);
  AlbumEntry entry(bool ending) const;
  void loadAlbum();
  void togglePause();
  void pressA();
  void pressB();
  void pressC();
  void close() { screen = Screen::main; }

  void startGame();
  void gameLater(Next next, double seconds) { next_ = next; nextAt_ = now() + (int64_t)(seconds * 1000); }
  void gameStep();
  void gameInput(bool right);
  void finishGame(int score);
  void quitGame() { next_ = Next::none; close(); }

  void askClock();
  void pressPrompt(int button);
  void gridChoose();
  void answerName(bool skip);
  void clockChoose();
  void setClock(int64_t to);
  void changeSetting();

  bool named() const { return s.name[0] != 0; }
  std::string who() const { return named() ? s.name : "It"; }
  std::string whom() const { return named() ? s.name : "it"; }
  std::string whose() const { return named() ? std::string(s.name) + "'s" : "its"; }
  std::string whyNot() const;
  std::string sleepingText() const;
  std::string gameHint() const;
  std::string otherPoopText() const { return s.outdoors ? "Smell that? There's poop at home" : "Smell that? There's poop outside"; }

  std::vector<Later> later_;
  Next next_ = Next::none;
  int64_t nextAt_ = 0, captionUntil_ = -1, lastSave_ = 0, lastTick_ = 0, celebrationUntil_ = 0, heldSince_[3] = {-1, -1, -1};
  int foodChoiceAfter_ = -1, weightLost_ = 0;
  bool happyAfter_ = false, clockLost_ = false, chord_ = false;
};

extern Game game;

// ---- shared with the drawing ----

enum SettingRow : int { rowSound, rowBrightness, rowDark, rowClock, rowHints, rowDifficulty, rowNoDeaths, rowCalls, rowScreenOff, rowName, rowPause, rowFlip, rowStartOver, rowTurnOff };
constexpr int SETTING_ROWS = rowTurnOff + 1;
std::string settingName(int row);
std::string settingValue(const Game &g, int row);
std::string clockText(int64_t ms);  // 9:05 AM
std::string clockText(int hour, int minute);

// The name question's keys: the letters as on a keyboard, delete after the last one, then a row of wide ones.
constexpr int GRID_LETTERS = 26, GRID_DELETE = 26, GRID_SKIP = 27, GRID_SPACE = 28, GRID_OK = 29, GRID_ALL = 30;
char gridLetter(int key, bool capital);  // or a space
int gridBelow(int key);                  // the nearest key a row down; from the last row, the first

struct Box { float x, y, w, h; bool has(float px, float py) const { return px >= x && px < x + w && py >= y && py < y + h; } };
Box gridBox(int key);
Box settingBox(int line);  // the lines on screen, top to bottom
constexpr int SETTING_LINES = 5;
int firstSetting(int choice);
Box clockBox(int field);   // 0 hour, 1 minute, 2 AM/PM, 3 OK

// ---- birth and wandering, the same sums as TomoScene.kt ----

namespace scene {
struct Star { double x, y; bool leftward; };
bool shootingStar(double t, Star &out);
struct Walk { float x; int depth, jump, heading; };
Walk wander(double t, double jumpChance);
uint64_t shuffle(int64_t n);
float scaleOf(TomoCharacter c);  // how much of its square it fills
int poopHit(const Piles &piles, float x, float y);
bool petHit(const TomoBrain &b, double t, float x, float y, int grumpyStep);
float petCenterX(const TomoBrain &b, double t, int grumpyStep);
}  // namespace scene

void drawAll(const Game &g, int64_t nowMs);
