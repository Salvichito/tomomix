#include "game.h"

#include <math.h>
#include <stddef.h>
#include <string.h>

#include <algorithm>
#include <type_traits>

#include "gfx.h"

static_assert(offsetof(SaveFile, brain) == 16 && sizeof(SaveFile) == 264, "a pet saved by an older version still fits");
static_assert(std::is_trivially_copyable_v<SaveFile> && std::is_trivially_copyable_v<AlbumEntry>, "saved as they are");

using std::string;

Game game;

namespace {
constexpr double IDLE_CLOSE = 10, STUCK_AFTER = 20;
constexpr int64_t MISSED_EVOLUTION_MS = 2 * 60 * 60 * 1000, SAVE_EVERY_MS = 120000, SETTINGS_HOLD_MS = 1500, DAY_MS = 86400000;
constexpr int WELCOME_PAGES = 4;

string hearts(int level) {
  string t;
  for (int i = 0; i < rules::maxLevel; i++) t += i < level ? "♥" : "♡";
  return t;
}
const char *iconName(Icon i) {
  static const char *const names[] = {"Food", "Light", "Play", "Medicine", "New star", "Clean up", "How it's doing", "Scold", "Album", "Needs you"};
  return names[(int)i];
}
}  // namespace

// ---- moments ----

double Moment::duration() const {
  switch (kind) {
    case eat: return 0.4 + 0.5 * a;
    case refuse: return 1.0;
    case happy: case sad: case clean: case burst: return 1.5;
    case scold: return 2.3;
    case confused: return 2.0;
    case medicine: return FROG_SECONDS;
    case poop: return 1.4;
    case poke: return 0.9;
    case huff: return 0.8;
    case evolve: case depart: return 3.0;
    case birthIntro: return rules::birthIntroSeconds;
    case none: break;
  }
  return 0;
}
double Moment::progress(int64_t at) const { return kind == none ? 1 : std::min(1.0, elapsed(at) / duration()); }
double Moment::whiteout(int64_t at) const {
  const double p = progress(at);
  if (kind == burst)
    return std::max(0.0, 1 - p / 0.6);
  if (kind == evolve)
    return p < 0.2 ? 0 : p < 0.5 ? (p - 0.2) / 0.3 : std::max(0.0, 1 - (p - 0.5) / 0.3);
  return 0;
}

const Moment *Game::activeMoment(int64_t at) const {
  return moment.kind == Moment::none || (moment.over(at) && foodChoiceAfter_ < 0) ? nullptr : &moment;
}

void Game::play(Moment m) {
  moment = m;
  moment.start = now();
  caption.clear();
  captionUntil_ = -1;
}

void Game::endMoment() {
  moment.kind = Moment::none;
  lastInput = now();
  if (happyAfter_) {
    happyAfter_ = false;
    if (pet().canCare() && !pet().asleep) {
      play({Moment::happy});
      beep(Sound::happy);
      return;
    }
  }
  if (foodChoiceAfter_ >= 0) {
    if (pet().canCare() && !pet().asleep && screen == Screen::main) {
      screen = Screen::food;
      choice = foodChoiceAfter_;
    }
    foodChoiceAfter_ = -1;
  }
}

void Game::beep(Sound sound) {
  if (!s.settings.muted)
    board::play(sound);
}

void Game::say(const string &text, double seconds) {
  caption = text;
  captionUntil_ = now() + (int64_t)(seconds * 1000);
}

// ---- start, clock, saving ----

void Game::begin(const SaveFile *saved, const AlbumEntry *entries, size_t count, bool clockLost) {
  album.assign(entries, entries + count);
  if (saved) {
    s = *saved;
  } else {
    s = SaveFile();
    pet() = TomoBrain::fresh(now(), board::dice());
    setOutdoors(true);
  }
  care = s.settings.care;
  frozenAt = paused() ? now() : -1;
  if (pet().phase != TomoBrain::star)
    s.parting = -1;
  if (pet().phase == TomoBrain::gone)
    archive(true);
  lastInput = lastSave_ = now();
  clockLost_ = clockLost;
  if (clockLost)
    askClock();
  else
    update();
}

void Game::save() {
  lastSave_ = s.savedAt = now();
  const Stage stage = stageOf(pet().character);  // children and teens count once seen
  if (stage == Stage::child || stage == Stage::teen)
    s.seenForms |= 1u << pet().character;
  board::save("pet", &s, sizeof s);
}

void Game::suspend() {
  if (screen == Screen::game)
    quitGame();
  if (screen != Screen::main && prompt == Prompt::none)
    close();
  cursor = Icon::none;
  if (prompt == Prompt::startOver)
    prompt = Prompt::none;
  if (!clockLost_)
    save();
}

void Game::wake(bool forCall) {
  lastInput = now();
  heldSince_[0] = heldSince_[1] = heldSince_[2] = -1;
  if (clockLost_)
    return;
  tick();
  if (forCall && pet().attention() && moment.kind != Moment::evolve)
    beep(Sound::call);
}

int64_t Game::nextCall() const {
  if (!s.settings.calls || s.settings.muted || paused() || s.waitingForStar || clockLost_ || pet().phase == TomoBrain::gone)
    return -1;
  TomoBrain copy = s.brain;
  const int64_t from = now();
  copy.advance(from);
  for (int minute = 1; minute <= 48 * 60 && copy.phase != TomoBrain::gone; minute++)
    for (const Event &e : copy.advance(from + minute * 60000LL))
      if (e.kind == Event::callStarted || e.kind == Event::evolved || e.kind == Event::departed)
        return copy.clock;
  return -1;
}

void Game::askClock() {
  const int64_t minutes = now() / 60000 % 1440;
  clockHour = (int)(minutes / 60);
  clockMinute = (int)(minutes % 60);
  clockField = 0;
  prompt = Prompt::clock;
}

// The board's clock moves; the pet goes with it, so nothing is lived through or lived twice.
void Game::setClock(int64_t to) {
  const int64_t delta = to - now();
  if (!delta)
    return;
  board::setClock(to);
  pet().shiftClock(delta);
  if (s.pausedAt >= 0) s.pausedAt += delta;
  if (s.evolutionShown >= 0) s.evolutionShown += delta;
  if (frozenAt >= 0) frozenAt += delta;
  moment.start += delta;
  lastInput += delta;
  for (Later &l : later_) l.at += delta;
  celebrationUntil_ = 0;
}

void Game::clockChoose() {
  const int64_t of = (clockHour * 60 + clockMinute) * 60000LL;
  prompt = Prompt::none;
  if (clockLost_) {  // it was off: the first time it was that late since then
    int64_t to = s.savedAt ? s.savedAt : now();
    to += ((of - to % DAY_MS) + DAY_MS) % DAY_MS;
    board::setClock(to);
    clockLost_ = false;
    if (!s.savedAt)  // the very first start
      pet() = TomoBrain::fresh(to, board::dice());
    if (paused())
      frozenAt = to;
    lastInput = lastTick_ = to;
  } else {
    int64_t delta = of - now() % DAY_MS;  // the nearest one
    if (delta > DAY_MS / 2) delta -= DAY_MS;
    if (delta < -DAY_MS / 2) delta += DAY_MS;
    if (delta < 0 || delta >= 60000)
      setClock(now() + delta);
  }
  save();
}

// ---- time passing ----

void Game::update() {
  const int64_t t = now();
  // Held buttons: letters and the clock's numbers run on; C opens the settings.
  for (int i = 0; i < 3; i += 2) {
    if (heldSince_[i] < 0)
      continue;
    if ((prompt == Prompt::petName || prompt == Prompt::clock) && t - heldSince_[i] >= 500) {
      heldSince_[i] = t - 500 + (prompt == Prompt::clock && clockField == 1 ? 70 : 150);
      lastInput = t;
      pressPrompt(i);
    }
  }
  if (clockLost_)
    return;
  if (heldSince_[2] >= 0 && !chord_ && t - heldSince_[2] >= SETTINGS_HOLD_MS && prompt == Prompt::none && welcomePage < 0 && screen != Screen::settings) {
    heldSince_[2] = -1;
    if (screen == Screen::game)
      quitGame();
    screen = Screen::settings;
    choice = 0;
    cursor = Icon::none;
    lastInput = t;
    beep(Sound::okay);
  }
  for (size_t i = 0; i < later_.size();) {
    if (t >= later_[i].at) {
      const Sound sound = later_[i].sound;
      later_.erase(later_.begin() + (long)i);
      beep(sound);
    } else {
      i++;
    }
  }
  if (moment.kind != Moment::none && !paused() && moment.over(t))
    endMoment();
  if (screen == Screen::game && next_ != Next::none && t >= nextAt_)
    gameStep();
  if (t - lastTick_ >= 250 || t < lastTick_)
    tick();
}

void Game::tick() {
  const int64_t t = lastTick_ = now();
  const int64_t before = pet().clock;
  std::vector<Event> events;
  if (!s.waitingForStar && !paused())
    events = pet().advance(t);
  handle(events, pet().clock - before <= 180000);
  replayMissedEvolution();
  if (captionUntil_ >= 0 && t >= captionUntil_) {
    caption.clear();
    captionUntil_ = -1;
  }
  if (screen == Screen::game && !pet().canPlay())
    quitGame();
  if (!pet().canCare() && screen != Screen::main && screen != Screen::settings) {
    close();
    cursor = Icon::none;
  }
  if (moment.kind == Moment::none && prompt == Prompt::none && (double)quietMs() >= IDLE_CLOSE * 1000) {
    if (screen == Screen::food || screen == Screen::lights || screen == Screen::status || screen == Screen::newStar)
      close();
    if (screen == Screen::main)
      cursor = Icon::none;
  }
  if ((double)quietMs() >= 30000 && screen == Screen::settings && prompt == Prompt::none)
    close();
  if (s.outdoors && pet().phase == TomoBrain::alive && (pet().asleep || !pet().lightsOn))
    setOutdoors(false);
  if (pet().phase == TomoBrain::alive && !s.named && prompt == Prompt::none && moment.kind == Moment::none && screen == Screen::main) {
    prompt = Prompt::petName;
    renaming = false;
    typed.clear();
    gridAt = 0;
  }
  if (!events.empty() || t - lastSave_ > SAVE_EVERY_MS)
    save();
}

void Game::replayMissedEvolution() {
  if (pet().evolvedAt < 0 || pet().evolvedAt == s.evolutionShown || moment.kind != Moment::none || paused() || s.waitingForStar)
    return;
  s.evolutionShown = pet().evolvedAt;
  if (pet().phase != TomoBrain::alive || pet().asleep || pet().clock - pet().evolvedAt > MISSED_EVOLUTION_MS)
    return;
  foodChoiceAfter_ = -1;
  play({Moment::evolve, false, pet().evolvedFrom, pet().character});
  beep(Sound::fanfare);
}

void Game::handle(const std::vector<Event> &events, bool live) {
  const bool bornNow = !events.empty() && events[0].kind == Event::born;
  for (const Event &e : events) {
    switch (e.kind) {
      case Event::born:
        s.parting = -1;
        setOutdoors(false);
        if (live)
          play({Moment::burst});
        beep(Sound::birth);
        break;
      case Event::evolved:
        foodChoiceAfter_ = -1;
        if (screen == Screen::album)
          loadAlbum();  // grew up with the album open
        if (live) {
          play({Moment::evolve, false, e.a, e.b});
          beep(Sound::fanfare);
          s.evolutionShown = pet().evolvedAt;
          const Stage to = stageOf((TomoCharacter)e.b);
          hint(who() + (to == Stage::child ? " grew into a child!" : to == Stage::teen ? " grew into a teen!" : " is all grown up!"), 5);
        }
        break;
      case Event::pooped:
        if (live && moment.kind == Moment::none)
          play({Moment::poop, false, e.a});
        break;
      case Event::callStarted:
        if (live && bornNow)
          beepAfter(Sound::call, 1.6);
        else if (live)
          beep(Sound::call);
        break;
      case Event::becameOld:
        say(s.settings.hints ? who() + " is getting old… a new star ★ lets " + whom() + " leave happy" : "Getting old", s.settings.hints ? 5 : 2);
        break;
      case Event::careMistake:
        if (live)
          hint(who() + " waited too long… answer calls sooner", 4);
        break;
      case Event::departed:
        archive(true);
        foodChoiceAfter_ = -1;
        next_ = Next::none;
        close();
        cursor = Icon::none;
        if (live)
          play({Moment::depart});
        beep(Sound::farewell);
        break;
      default: break;
    }
  }
}

// ---- the star ----

void Game::catchStar() {
  if (!s.waitingForStar || paused() || prompt != Prompt::none || caught || (skyPanAt >= 0 && (double)(now() - skyPanAt) < SKY_PAN_SECONDS * 1000))
    return;
  const double t = (double)now() / 1000.0;
  for (double lag : {0.0, 0.12, 0.24, 0.36}) {
    scene::Star star, at;
    if (!scene::shootingStar(t - lag, star))
      continue;
    if (scene::shootingStar(t, at))
      star = at;
    caught = true;
    caughtX = star.x;
    caughtY = star.y;
    caughtAt = now();
    beep(Sound::fanfare);
    launchStar();
    return;
  }
}

void Game::launchStar() {
  s.waitingForStar = false;
  const double fall = rules::birthIntroSeconds - 3.5;  // the fall starts 3.5 s into the intro
  pet() = TomoBrain::fresh(now() + (int64_t)(fall * 1000), board::dice());
  setOutdoors(true);
  starTapAt = -1;
  play({Moment::birthIntro});
  moment.start = now() - 3500;
  skyPanAt = -1;
  if (s.parting >= 0)
    beepAfter(Sound::happy, fall + 1.2);
  save();
}

bool Game::tapStar() {
  if (pet().phase != TomoBrain::star || s.waitingForStar || activeMoment(now()) || !pet().hurryStar(now()))
    return false;
  starTapAt = now();
  beep(Sound::click);
  return true;
}

int Game::starCountdown(int64_t at) const {
  const Moment *m = activeMoment(at);
  if (pet().phase != TomoBrain::star || s.waitingForStar || (m && m->kind == Moment::birthIntro))
    return -1;
  const double left = (double)(pet().bornAt - simTime(at)) / 1000.0 - 0.9;  // it bursts 0.9 s before it's born
  return left <= 0 ? -1 : std::max(1, (int)ceil(left));
}

AlbumEntry Game::entry(bool ending) const {
  const TomoBrain &b = pet();
  AlbumEntry e;
  e.born = b.bornAt;
  e.left = b.departedAt >= 0 ? b.departedAt : now();
  e.ageYears = b.ageYears;
  e.character = b.character;
  e.ending = ending;
  memcpy(e.name, s.name, sizeof e.name);
  return e;
}

void Game::archive(bool ending) {
  const TomoBrain &b = pet();
  if (b.phase == TomoBrain::star)
    return;
  for (const AlbumEntry &e : album)
    if (llabs(e.born - b.bornAt) < 1000)
      return;
  album.insert(album.begin(), entry(ending));
  if (album.size() > ALBUM_MAX)
    album.resize(ALBUM_MAX);
  board::save("album", album.data(), album.size() * sizeof(AlbumEntry));
}

// A grown-up of a kind the album doesn't have yet is shown right away, first, while it's still here.
void Game::loadAlbum() {
  const TomoBrain &b = pet();
  albumShown = album;
  albumShowsAlive = b.phase == TomoBrain::alive && stageOf(b.character) == Stage::adult &&
                    std::none_of(album.begin(), album.end(), [&](const AlbumEntry &e) { return e.character == b.character; });
  if (albumShowsAlive)
    albumShown.insert(albumShown.begin(), entry(false));
  missing.clear();
  for (int c = CHILD_GOOD; c < CHARACTERS; c++) {
    bool kept = c < ADULT_1A && (s.seenForms >> c & 1);
    for (const AlbumEntry &e : albumShown) kept |= e.character == c;
    if (!kept)
      missing.push_back((TomoCharacter)c);
  }
}

void Game::newStar() {
  if (pet().phase == TomoBrain::gone || (pet().phase == TomoBrain::alive && stageOf(pet().character) == Stage::adult))
    archive(pet().phase == TomoBrain::gone);
  s.parting = -1;
  s.pausedAt = frozenAt = skyPanAt = endingHintUntil = -1;
  next_ = Next::none;
  foodChoiceAfter_ = -1;
  later_.clear();
  flings.clear();
  pet() = TomoBrain::fresh(now(), board::dice());
  s.waitingForStar = true;
  caught = s.named = false;
  s.name[0] = 0;
  setOutdoors(true);
  prompt = Prompt::none;
  moment.kind = Moment::none;
  caption.clear();
  grumpyStep = 0;
  close();
  cursor = Icon::none;
  save();
}

bool Game::canCatchNewStar() const {
  return pet().canCare() && stageOf(pet().character) == Stage::adult && !pet().asleep && !pet().sick && pet().lightsOn && !pet().misbehaving;
}

void Game::answerNewStar(bool yes) {
  close();
  cursor = Icon::none;
  if (!yes || !canCatchNewStar())
    return;
  archive(false);
  const TomoCharacter leaving = pet().character;
  newStar();
  s.parting = leaving;
  skyPanAt = now();
  save();
}

// ---- buttons ----

void Game::press(int button) {
  heldSince_[button] = lastInput = now();
  if (prompt != Prompt::none) {
    pressPrompt(button);
    return;
  }
  if (welcomePage >= 0) {
    beep(Sound::click);
    if (button == 2 || ++welcomePage >= WELCOME_PAGES) {
      welcomePage = -1;
      s.tips |= tipWelcome;
      save();
    }
    return;
  }
  if (screen != Screen::settings) {
    if (heldSince_[0] >= 0 && heldSince_[2] >= 0) {  // A and C together
      chord_ = true;
      if (pet().phase == TomoBrain::gone) {
        newStar();
      } else if (screen == Screen::main) {
        s.settings.muted = !s.settings.muted;
        say(s.settings.muted ? "Sound off" : "Sound on");
        save();
      }
      return;
    }
    chord_ = false;
    if (paused()) {
      if (button == 1)
        togglePause();
      return;
    }
    if (s.waitingForStar) {
      if (button != 2)  // C may be on its way to the settings
        catchStar();
      return;
    }
    if (pet().phase == TomoBrain::star) {
      tapStar();
      return;
    }
    if (pet().phase == TomoBrain::gone) {
      if (button == 1)
        tapScreen();
      return;
    }
  }
  beep(Sound::click);
  if (foodChoiceAfter_ >= 0 && activeMoment(now())) {
    if (button == 2)
      foodChoiceAfter_ = -1;
    endMoment();
    return;
  }
  if (button == 0)
    pressA();
  else if (button == 1)
    pressB();
  else
    pressC();
}

void Game::release(int button) { heldSince_[button] = -1; }

void Game::pressA() {
  switch (screen) {
    case Screen::main:
      if (!pet().canCare())
        return;
      cursor = (Icon)(((int)cursor + 1) % SELECTABLE_ICONS);
      hint(iconName(cursor), 1.5);
      break;
    case Screen::food: case Screen::lights: case Screen::newStar: choice = 1 - choice; break;
    case Screen::status: close(); break;
    case Screen::game: gameInput(false); break;
    case Screen::album: choice = (choice + 1) % albumPages(); break;
    case Screen::settings: choice = (choice + 1) % SETTING_ROWS; break;
  }
}

void Game::pressB() {
  switch (screen) {
    case Screen::main:
      if (cursor != Icon::none)
        open(cursor);
      else
        toggleOutdoors();
      break;
    case Screen::food: giveFood(choice == 1); break;
    case Screen::lights: setLights(choice == 0); break;
    case Screen::newStar: answerNewStar(choice == 0); break;
    case Screen::status: close(); break;
    case Screen::game: gameInput(true); break;
    case Screen::album: choice = (choice + 1) % albumPages(); break;
    case Screen::settings: changeSetting(); break;
  }
}

void Game::pressC() {
  if (screen == Screen::main)
    cursor = Icon::none;
  else if (screen == Screen::game)
    quitGame();
  else
    close();
}

// ---- touches ----

void Game::tap(float x, float y) {
  using gfx::SIDE;
  lastInput = now();
  if (prompt == Prompt::petName) {
    for (int i = 0; i < GRID_ALL; i++)
      if (gridBox(i).has(x, y)) {
        gridAt = i;
        pressPrompt(1);
        return;
      }
    return;
  }
  if (prompt == Prompt::clock) {
    for (int i = 0; i < 4; i++)
      if (clockBox(i).has(x, y)) {
        const bool again = clockField == i;
        clockField = i;
        if (i >= 2)
          pressPrompt(i == 3 ? 1 : 0);
        else if (again)
          pressPrompt(0);
        else
          beep(Sound::click);
        return;
      }
    return;
  }
  if (prompt == Prompt::startOver) {
    choice = x < SIDE / 2 ? 0 : 1;
    pressPrompt(1);
    return;
  }
  if (welcomePage >= 0) {
    press(1);
    release(1);
    return;
  }
  if (screen == Screen::settings) {
    for (int i = 0; i < SETTING_LINES; i++)
      if (settingBox(i).has(x, y)) {
        beep(Sound::click);
        choice = firstSetting(choice) + i;
        changeSetting();
        return;
      }
    close();
    return;
  }
  if (paused()) {
    togglePause();
    return;
  }
  if (s.waitingForStar) {
    catchStar();
    return;
  }
  if (pet().phase == TomoBrain::star && tapStar())
    return;
  if (pet().phase == TomoBrain::alive) {
    if (y < SIDE * 0.16f || y >= SIDE * 0.84f) {
      const int column = std::clamp((int)((x - SIDE * 0.04f) / (SIDE * 0.92f / 5)), 0, 4);
      tapIcon((Icon)(column + (y > SIDE / 2 ? 5 : 0)));
      return;
    }
    if (tapPanel(x, y))
      return;
    const double t = (double)now() / 1000.0;
    const int spot = scene::poopHit(pet().piles(s.outdoors), x, y);
    if (spot >= 0 && tapPoop(spot))
      return;
    if (scene::petHit(pet(), t, x, y, grumpyStep) && tapPet(x < scene::petCenterX(pet(), t, grumpyStep)))
      return;
  }
  tapScreen();
}

// The open menu's own buttons. False: nothing open, or outside it (which closes it).
bool Game::tapPanel(float x, float y) {
  const bool right = x >= gfx::SIDE / 2, inside = x > 20 && x < 220 && y > 48 && y < 192;
  switch (screen) {
    case Screen::game:
      if (follow.step != FollowMe::result) {
        beep(Sound::click);
        gameInput(right);
        return true;
      }
      return false;
    case Screen::food: case Screen::lights: case Screen::newStar:
      if (!inside)
        return false;
      beep(Sound::click);
      choice = right;
      if (screen == Screen::food)
        giveFood(right);
      else if (screen == Screen::lights)
        setLights(!right);
      else
        answerNewStar(!right);
      return true;
    case Screen::album:
      if (!inside || albumPages() == 1)
        return false;
      beep(Sound::click);
      choice = (choice + (right ? 1 : albumPages() - 1)) % albumPages();
      return true;
    default: return false;
  }
}

void Game::tapIcon(Icon icon) {
  if (icon == Icon::attention || !pet().canCare())
    return;
  static constexpr Icon opened[] = {Icon::none, Icon::food, Icon::light, Icon::status, Icon::game, Icon::star, Icon::album, Icon::none};
  const Icon open_ = opened[(int)screen];
  foodChoiceAfter_ = -1;
  beep(Sound::click);
  if (open_ != Icon::none) {
    if (open_ == icon) {
      quitGame();
      return;
    }
    if (screen == Screen::game)
      return;
    close();
  }
  cursor = icon;
  hint(iconName(icon), 1.5);
  open(icon);
}

void Game::tapScreen() {
  if (activeMoment(now())) {
    endMoment();
    return;
  }
  if (!caption.empty()) {
    caption.clear();
    captionUntil_ = -1;
    return;
  }
  if (pet().phase == TomoBrain::gone) {
    if (now() < endingHintUntil)
      newStar();
    else
      endingHintUntil = now() + 2500;
    return;
  }
  if (screen == Screen::main) {
    cursor = Icon::none;
    toggleOutdoors();
  } else {
    quitGame();
  }
}

bool Game::tapPet(bool awayRight) {
  if (!pet().canCare() || screen != Screen::main || pet().asleep || pet().sick)
    return false;
  if (const Moment *m = activeMoment(now()); m && m->kind != Moment::poke && m->kind != Moment::huff)
    return false;
  if (pet().misbehaving) {  // it won't come: an angry head shake, then a hop away from the finger
    int to = grumpyStep + (awayRight ? 1 : -1);
    if (abs(to) > 4)
      to = grumpyStep + (awayRight ? -1 : 1);
    play({Moment::huff, false, (int8_t)grumpyStep, (int8_t)to});
    grumpyStep = to;
    beep(Sound::click);
    return true;
  }
  grumpyStep = 0;
  if (pet().petCoolingDown()) {
    if (now() < celebrationUntil_)
      return true;
    beep(Sound::click);
    say("No more hearts for now");
    return true;
  }
  const bool heart = pet().pet();
  play({Moment::poke});
  if (heart) {
    celebrationUntil_ = now() + 3000;
    beep(Sound::happy);
    hint(who() + " is happy  " + hearts(pet().happiness));
    save();
  } else {
    beep(Sound::click);
  }
  return true;
}

bool Game::tapPoop(int spot) {
  if (screen != Screen::main)
    return false;
  const int64_t t = now();
  if (const Moment *m = activeMoment(t); m && (m->kind == Moment::clean || m->kind == Moment::poop))
    return false;
  const int n = pet().cleanPile(spot, s.outdoors);
  if (!n)
    return false;
  std::erase_if(flings, [t](const Fling &f) { return (double)(t - f.start) > FLING_SECONDS * 1000; });
  flings.push_back({(int8_t)spot, n > 1, s.outdoors, t});
  beep(Sound::click);
  tip(tipPoop);
  if (!pet().poop(s.outdoors) && !activeMoment(t)) {
    play({Moment::happy});
    beep(Sound::happy);
    hint("All clean!");
  }
  save();
  return true;
}

// ---- care ----

string Game::whyNot() const {
  return pet().sick ? who() + " is sick… give medicine first" : pet().misbehaving ? who() + " is being naughty… scold first" : "";
}

string Game::sleepingText() const {
  if (!s.settings.hints)
    return "Shh… sleeping";
  if (pet().napLeft >= 0)
    return who() + " is napping… back soon";
  return who() + " is sleeping until " + clockText(paramsOf(pet().character).wake, 0);
}

void Game::open(Icon icon) {
  TomoBrain &b = pet();
  if (!b.canCare())
    return;
  tip(tipControls);
  if (b.asleep && icon != Icon::light && icon != Icon::status && icon != Icon::album) {
    say(sleepingText());
    return;
  }
  choice = 0;
  switch (icon) {
    case Icon::star:
      if (canCatchNewStar()) {
        setOutdoors(true);
        screen = Screen::newStar;
      } else {
        say(stageOf(b.character) != Stage::adult             ? "When it's grown up"
            : s.settings.hints && !whyNot().empty()          ? whyNot()
            : s.settings.hints && !b.lightsOn                ? "Turn the light on first"
                                                             : "Not right now");
      }
      return;
    case Icon::album:
      loadAlbum();
      screen = Screen::album;
      return;
    case Icon::food: screen = Screen::food; break;
    case Icon::light: screen = Screen::lights; break;
    case Icon::status: screen = Screen::status; break;
    case Icon::game:
      if (b.canPlay()) {
        startGame();
      } else {
        play({Moment::refuse});
        hint(whyNot());
      }
      break;
    case Icon::medicine:
      switch (b.giveMedicine()) {
        case TomoBrain::Medicine::notSick:
          play({Moment::refuse});
          hint(who() + " isn't sick");
          break;
        case TomoBrain::Medicine::needsMore: {
          play({Moment::medicine, false});
          beepAfter(Sound::toot, FROG_TOOT);
          const int left = b.dosesLeft();
          hint(left == 1 ? "One more dose…" : std::to_string(left) + " more doses…", 4);
          break;
        }
        case TomoBrain::Medicine::cured:
          play({Moment::medicine, true});
          hint(who() + " is all better!", 4);
          beepAfter(Sound::toot, FROG_TOOT);
          beepAfter(Sound::magic, FROG_TOOT + 0.5);
          beepAfter(Sound::happy, FROG_TOOT + 0.7);
          break;
      }
      break;
    case Icon::clean: {
      Moment sweep{Moment::clean};
      sweep.piles = b.piles(s.outdoors);
      const int n = sweep.piles.sum();
      b.clean(s.outdoors);
      play(sweep);
      if (n > 0) {
        tip(tipPoop);
        happyAfter_ = true;
        hint("All clean!");
      } else if (b.poop(!s.outdoors) > 0) {
        hint(otherPoopText());
      }
      break;
    }
    case Icon::discipline:
      if (b.scold()) {
        grumpyStep = 0;
        play({Moment::scold});
        beep(Sound::scary);
        const bool first = !(s.tips & tipScold);
        tip(tipScold);
        hint(first ? "Good lesson! Scolding fills the discipline meter" : who() + " learned a lesson!", 4);
      } else {
        play({Moment::confused});
        hint(who() + " didn't do anything wrong");
      }
      break;
    default: break;
  }
  save();
}

void Game::giveFood(bool snack) {
  TomoBrain &b = pet();
  const bool tooMany = snack && b.happiness >= rules::maxLevel;
  close();
  if (snack ? b.feedSnack() : b.feedMeal()) {
    play({Moment::eat, snack, (int8_t)paramsOf(b.character).bites});
    if (s.settings.hints) {
      const int level = snack ? b.happiness : b.hunger;
      const Tip t = snack ? tipSnack : tipMeal;
      const bool first = !(s.tips & t);
      tip(t);
      say(tooMany                               ? "Too many snacks can make " + whom() + " sick!"
          : first && snack                      ? "Snacks make " + whom() + " happy  " + hearts(level)
          : first                               ? "Meals fill " + whose() + " tummy  " + hearts(level)
          : !snack && level < rules::maxLevel   ? who() + " is still hungry  " + hearts(level)
          : who() + (snack ? " is happy  " : " is full!  ") + hearts(level), 4);
    }
  } else {
    play({Moment::refuse});
    hint(!snack && !b.sick && !b.misbehaving ? who() + " is full!" : whyNot());
  }
  foodChoiceAfter_ = snack;
  save();
}

void Game::setLights(bool on) {
  pet().setLights(on);
  if (!on)
    s.outdoors = false;
  if (pet().asleep && !on)
    hint("Good night, " + (named() ? string(s.name) : string("little one")));
  close();
  save();
}

void Game::toggleOutdoors() {
  if (pet().phase != TomoBrain::alive || activeMoment(now()))
    return;
  if (pet().asleep) {
    say(sleepingText());
    return;
  }
  if (!pet().lightsOn) {
    say("Lights are off");
    return;
  }
  if (pet().poop(!s.outdoors) > 0)
    tip(tipOtherPoop);
  setOutdoors(!s.outdoors);
  tip(tipOutdoors);
  save();
}

void Game::togglePause() {
  if (paused()) {
    s.pausedAt = -1;
    pet().skipPause(now());
    if (moment.kind != Moment::none && frozenAt >= 0)
      moment.start += now() - frozenAt;
    frozenAt = -1;
  } else {
    s.pausedAt = frozenAt = now();
    if (screen == Screen::game)
      quitGame();
  }
  save();
}

// ---- Follow Me ----

void Game::startGame() {
  follow = FollowMe();
  follow.sequence[0] = board::dice() & 1;
  screen = Screen::game;
  beep(Sound::gameStart);
  gameLater(Next::endIntro, 1.4);
}

void Game::gameStep() {
  FollowMe &g = follow;
  const Next what = next_;
  next_ = Next::none;
  switch (what) {
    case Next::endCheer: case Next::endIntro:
      g.intro = false;
      g.cheerAt = -1;
      g.step = FollowMe::showing;
      g.index = 0;
      gameLater(Next::light, 0.7);
      break;
    case Next::light:
      if (g.index >= g.round) {  // all shown: the player's turn
        g.step = FollowMe::input;
        g.index = 0;
        gameLater(Next::giveUp, rules::gameIdleSeconds);
      } else {
        g.lit = g.sequence[g.index];
        beep(g.lit ? Sound::right : Sound::left);
        gameLater(Next::unlight, 0.55);
      }
      break;
    case Next::unlight:
      g.lit = -1;
      g.index++;
      gameLater(Next::light, 0.2);
      break;
    case Next::cheer:
      g.lit = -1;
      g.cheerAt = now();
      beep(Sound::happy);
      gameLater(Next::endCheer, 1);
      break;
    case Next::giveUp: finishGame(g.round - 1); break;
    case Next::close: close(); break;
    case Next::none: break;
  }
}

void Game::gameInput(bool right) {
  FollowMe &g = follow;
  if (g.step == FollowMe::result) {
    quitGame();
    return;
  }
  if (g.step != FollowMe::input)
    return;
  g.lit = right;
  beep(right ? Sound::right : Sound::left);
  if (g.sequence[g.index] != right) {
    finishGame(g.round - 1);
  } else if (++g.index < g.round) {
    gameLater(Next::giveUp, rules::gameIdleSeconds);
  } else if (g.round == rules::gameRounds) {
    finishGame(rules::gameRounds);
  } else {
    g.sequence[g.round++] = board::dice() & 1;
    g.step = FollowMe::showing;
    gameLater(Next::cheer, 0.25);
  }
}

void Game::finishGame(int score) {
  const int before = pet().weight;
  follow.reward = pet().finishGame(score);
  weightLost_ = before - pet().weight;
  follow.score = score;
  follow.step = FollowMe::result;
  follow.lit = -1;
  beep(score == rules::gameRounds ? Sound::happy : follow.reward > 0 ? Sound::okay : Sound::sad);
  save();
  gameLater(Next::close, rules::gameResultSeconds);
}

// ---- words ----

string Game::gameHint() const {
  const FollowMe &g = follow;
  if (g.intro)
    return "Follow Me! Copy the arrows";
  if (g.cheerAt >= 0)
    return "Well done! Now round " + std::to_string(g.round) + "…";
  if (g.step == FollowMe::showing)
    return "Watch… round " + std::to_string(g.round) + " of " + std::to_string(rules::gameRounds);
  if (g.step == FollowMe::input)
    return "Your turn! A is left, B is right";
  const string of = std::to_string(g.score) + " of " + std::to_string(rules::gameRounds);
  if (!g.reward)
    return of + "… no hearts this time";
  string won;
  for (int i = 0; i < g.reward; i++) won += "♥";
  if (weightLost_ > 0)
    won += " · " + std::to_string(weightLost_) + " kg lighter";
  return (g.score == rules::gameRounds ? "Perfect! " : "") + of + "  +" + won;
}

string Game::needHint() const {
  const TomoBrain &b = pet();
  if (!s.settings.hints || b.phase != TomoBrain::alive || !b.canCare() || paused() || prompt != Prompt::none)
    return "";
  if (screen == Screen::game)
    return gameHint();
  if (screen != Screen::main || activeMoment(now()))
    return "";
  if (b.wantsLightOff())
    return who() + " is sleepy… turn off the light";
  if (b.asleep)
    return "";
  if (b.sick) {
    const int left = b.dosesLeft();
    return left == paramsOf(b.character).doses ? who() + " is sick! Give medicine" : left == 1 ? "One more dose…" : std::to_string(left) + " more doses…";
  }
  if (b.misbehaving)
    return who() + " is being naughty! Scold " + whom();
  if (!b.hunger && !b.happiness)
    return who() + " is hungry and bored!";
  if (!b.hunger)
    return who() + " is hungry! Give a meal";
  if (!b.happiness)
    return who() + " is bored! Play or give a snack";
  if (b.poop(s.outdoors) > 0 && !(s.tips & tipPoop))
    return "Poop can make " + whom() + " sick. Clean it up!";
  if (b.poop(!s.outdoors) > 0 && !(s.tips & tipOtherPoop))
    return otherPoopText();
  if (!(s.tips & tipControls))
    return "Press A to pick an icon and B to choose";
  if (!(s.tips & tipOutdoors))
    return s.outdoors ? "Press B to go back inside" : "Press B to go outside";
  return "";
}

bool Game::panelUp() const { return prompt != Prompt::none || welcomePage >= 0 || (screen != Screen::main && screen != Screen::game); }

Icon Game::suggestedIcon() const {
  const TomoBrain &b = pet();
  if (!s.settings.hints || b.phase != TomoBrain::alive || !b.canCare() || paused() || panelUp() || screen != Screen::main ||
      (double)quietMs() < STUCK_AFTER * 1000 || activeMoment(now()))
    return Icon::none;
  if (b.wantsLightOff())
    return Icon::light;
  if (b.asleep)
    return Icon::none;
  return b.sick ? Icon::medicine : b.misbehaving ? Icon::discipline : !b.hunger ? Icon::food : !b.happiness ? Icon::game : Icon::none;
}

// ---- questions: its name, the time, starting over ----

char gridLetter(int key, bool capital) { return key == GRID_SPACE ? ' ' : (capital ? "QWERTYUIOPASDFGHJKLZXCVBNM" : "qwertyuiopasdfghjklzxcvbnm")[key]; }

int gridBelow(int key) {
  const Box from = gridBox(key);
  const float row = key >= GRID_SKIP ? gridBox(0).y : from.y + from.h;
  int best = 0;
  float nearest = 1e9f;
  for (int i = 0; i < GRID_ALL; i++) {
    const Box b = gridBox(i);
    const float away = fabsf(b.x + b.w / 2 - from.x - from.w / 2);
    if (fabsf(b.y - row) < 1 && away < nearest)
      best = i, nearest = away;
  }
  return best;
}

void Game::pressPrompt(int button) {
  beep(Sound::click);
  if (prompt == Prompt::petName) {
    if (button == 0) {
      gridAt = (gridAt + 1) % GRID_ALL;
    } else if (button == 2) {
      gridAt = gridBelow(gridAt);
    } else {
      gridChoose();
    }
  } else if (prompt == Prompt::clock) {
    if (button == 1) {
      if (clockField == 3)
        clockChoose();
      else
        clockField++;
    } else {
      const int by = button == 0 ? 1 : -1;
      if (clockField == 0)
        clockHour = clockHour / 12 * 12 + (clockHour % 12 + by + 12) % 12;
      else if (clockField == 1)
        clockMinute = (clockMinute + by + 60) % 60;
      else if (clockField == 2)
        clockHour = (clockHour + 12) % 24;
      else
        clockField = button == 0 ? 0 : 2;
    }
  } else if (button == 0) {
    choice = 1 - choice;
  } else {
    prompt = Prompt::none;
    if (button == 1 && choice == 0) {
      newStar();
    } else {
      choice = rowStartOver;
    }
  }
}

void Game::gridChoose() {
  if (gridAt == GRID_DELETE) {
    if (!typed.empty())
      typed.pop_back();
  } else if (gridAt == GRID_SKIP) {
    answerName(true);
  } else if (gridAt == GRID_OK) {
    if (typed.find_first_not_of(' ') != string::npos)
      answerName(false);
  } else if ((int)typed.size() < MAX_NAME) {
    const bool capital = typed.empty() || typed.back() == ' ';
    if (gridAt != GRID_SPACE || !capital)
      typed += gridLetter(gridAt, capital);
    if ((int)typed.size() == MAX_NAME)
      gridAt = GRID_OK;
  }
}

void Game::answerName(bool skip) {
  prompt = Prompt::none;
  if (!skip) {
    while (!typed.empty() && typed.back() == ' ') typed.pop_back();
    snprintf(s.name, sizeof s.name, "%s", typed.c_str());
  }
  s.named = true;
  if (!renaming && s.settings.hints && !(s.tips & tipWelcome))
    welcomePage = 0;
  save();
}

// ---- settings ----

string clockText(int hour, int minute) {
  char t[16];
  snprintf(t, sizeof t, "%d:%02u %s", hour % 12 ? hour % 12 : 12, (unsigned)minute % 60, hour % 24 < 12 ? "AM" : "PM");
  return t;
}
string clockText(int64_t ms) { return clockText((int)(ms / 3600000 % 24), (int)(ms / 60000 % 60)); }

string settingName(int row) {
  static const char *const names[SETTING_ROWS] = {"Sound", "Brightness", "Dark mode", "Clock", "Hints", "Difficulty", "No deaths", "Wake to call", "Screen off", "Name", "Pause", "Flip screen", "Start over", "Turn off"};
  return names[row];
}

string settingValue(const Game &g, int row) {
  const Settings &o = g.s.settings;
  const auto onOff = [](bool on) { return string(on ? "On" : "Off"); };
  switch (row) {
    case rowSound: return o.muted || !o.volume ? "Off" : std::to_string(o.volume);
    case rowBrightness: return std::to_string(o.brightness);
    case rowDark: return onOff(o.dark == DARK_ON);
    case rowClock: return clockText(board::now());
    case rowHints: return onOff(o.hints);
    case rowDifficulty: return o.care.difficulty == 0 ? "Easy" : o.care.difficulty == 1 ? "Classic" : "Hard";
    case rowNoDeaths: return onOff(o.care.noDeaths);
    case rowCalls: return onOff(o.calls);
    case rowScreenOff: {
      const int n = SCREEN_OFF_SECONDS[o.screenOff];
      return n < 60 ? std::to_string(n) + " s" : std::to_string(n / 60) + " min";
    }
    case rowName: return g.s.name[0] ? g.s.name : "–";
    case rowPause: return onOff(g.paused());
    case rowFlip: return onOff(o.flipped);
    case rowTurnOff: {
      const int b = board::battery();
      return b < 0 ? "" : (board::charging() ? "+" : "") + std::to_string(b) + "%";
    }
    default: return "";
  }
}

void Game::changeSetting() {
  Settings &o = s.settings;
  switch (choice) {
    case rowSound:
      o.volume = o.muted ? 1 : (o.volume + 1) % 6;
      o.muted = !o.volume;
      beep(Sound::happy);
      break;
    case rowBrightness: o.brightness = o.brightness % 5 + 1; break;
    case rowDark: o.dark = o.dark == DARK_ON ? 0 : DARK_ON; break;
    case rowClock: askClock(); break;
    case rowHints: o.hints = !o.hints; break;
    case rowDifficulty: o.care.difficulty = (o.care.difficulty + 1) % 3; break;
    case rowNoDeaths: o.care.noDeaths = !o.care.noDeaths; break;
    case rowCalls: o.calls = !o.calls; break;
    case rowScreenOff: o.screenOff = (o.screenOff + 1) % 4; break;
    case rowName:
      if (pet().phase == TomoBrain::alive) {
        prompt = Prompt::petName;
        renaming = true;
        typed = s.name;
        gridAt = 0;
      }
      break;
    case rowPause:
      if (pet().phase == TomoBrain::alive)
        togglePause();
      break;
    case rowFlip: o.flipped = !o.flipped; break;
    case rowStartOver:
      prompt = Prompt::startOver;
      choice = 1;
      return;
    case rowTurnOff:
      save();
      board::turnOff();
      return;
  }
  care = o.care;
  save();
}
