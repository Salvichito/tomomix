// What lies over the scene: the icons, captions, menus and questions. The board's version of the
// app's TomomixScreen.kt, plus the screens a phone would do itself (typing, the clock, settings).
#include <string.h>

#include <algorithm>
#include <atomic>

#include "game.h"
#include "gfx.h"

using namespace gfx;
using std::string;

namespace {

// Words and what they're on: the other way round in dark mode, which leaves the pet's room as it is.
std::atomic<bool> darkMode{false};  // two tasks may be drawing
uint32_t ink() { return darkMode ? 0xF3F0FF : INK; }
uint32_t paper() { return darkMode ? 0x17122E : WHITE; }

constexpr float MID = SIDE / 2.f;
constexpr uint32_t ORANGE = 0xFFA322, YELLOW = 0xFFEA60, BLUE = 0x5989A3;

void card(float w, float h) { roundRect(MID - w / 2, MID - h / 2, w, h, 16, paper(), 0.94f); }
void footer(const char *s) { text(11, MID, 226, s, ink(), 0.6f); }

// Breaks text into lines no wider than room; returns how many (at most max; the last takes the rest).
int wrap(int px, const string &s, float room, string *lines, int max) {
  int n = 0;
  string line;
  for (size_t at = 0; at < s.size();) {
    size_t end = s.find(' ', at);
    if (end == string::npos)
      end = s.size();
    const string word = s.substr(at, end - at), longer = line.empty() ? word : line + " " + word;
    if (!line.empty() && n + 1 < max && textWidth(px, longer.c_str()) > room) {
      lines[n++] = line;
      line = word;
    } else {
      line = longer;
    }
    at = end + 1;
  }
  lines[n++] = line;
  return n;
}

void paragraph(int px, float middle, const string &s, float room, float alpha = 1) {
  string lines[4];
  const int n = wrap(px, s, room, lines, 4);
  const float step = px * 1.25f;
  for (int i = 0; i < n; i++) text(px, MID, middle + ((float)i - (n - 1) / 2.f) * step + px * 0.35f, lines[i].c_str(), ink(), alpha);
}

// On the floor in front of the tomomix, just above the bottom icons.
void captionPill(const string &s) {
  string lines[2];
  constexpr int px = 13;
  constexpr float room = 212, step = 15;
  int n = wrap(px, s, room, lines, 2);
  if (n == 2)  // about as long as each other
    for (float narrow = 100; narrow < room; narrow += 8) {
      string even[3];
      if (wrap(px, s, narrow, even, 3) == 2 && textWidth(px, even[1].c_str()) <= narrow) {
        lines[0] = even[0], lines[1] = even[1];
        break;
      }
    }
  int size = px;
  float w = std::max(textWidth(px, lines[0].c_str()), n > 1 ? textWidth(px, lines[1].c_str()) : 0);
  if (w > room + 8) {
    size = 11;
    w = std::max(textWidth(size, lines[0].c_str()), n > 1 ? textWidth(size, lines[1].c_str()) : 0);
  }
  const float h = (float)n * step + 5, top = 201 - h;
  roundRect(MID - w / 2 - 8, top, w + 16, h, 10, paper(), 0.88f);
  for (int i = 0; i < n; i++) text(size, MID, top + 14 + (float)i * step, lines[i].c_str(), ink());
}

void icons(const Game &g, int64_t ms, bool darkTop, bool darkBottom) {
  float shown = 1;
  if (g.brain().phase == TomoBrain::gone && !g.s.waitingForStar)
    return;  // room for the goodbye's words
  if (g.s.waitingForStar) {  // they fade as the view tilts up
    if (g.skyPanAt < 0 || ms - g.skyPanAt > 500)
      return;
    shown = 1 - (float)(ms - g.skyPanAt) / 500;
  }
  const Icon blinking = ms / 500 % 2 == 0 ? g.suggestedIcon() : Icon::none;
  for (int i = 0; i <= (int)Icon::attention; i++) {
    const Icon icon = (Icon)i;
    const bool lit = (icon == Icon::attention ? g.brain().attention() : g.cursor == icon) || icon == blinking;
    const float alpha = lit ? 1 : icon == Icon::star && !g.canCatchNewStar() ? 0.14f : 0.32f;
    const bool top = i < 5;
    stencil(A_ICON_FOOD + (i == 8 ? 9 : i == 9 ? 8 : i), 9.6f + 44.16f * ((float)(i % 5) + 0.5f), top ? 19 : SIDE - 19, (top ? darkTop : darkBottom) ? WHITE : INK, alpha * shown);
  }
}

void choices(int chosen, int art0, const char *name0, int art1, const char *name1, float y) {
  for (int i = 0; i < 2; i++) {
    const float x = MID + (i ? 45.6f : -45.6f);
    if (i == chosen)
      sprite(A_SELECTION, x, y);
    const int art = i ? art1 : art0;
    if (art >= 0) {
      sprite(art, x, y);
    } else if (i == 0) {  // a tick
      line(x - 13, y + 1, x - 4, y + 10, 6, GREEN);
      line(x - 4, y + 10, x + 14, y - 10, 6, GREEN);
    } else {
      line(x - 11, y - 11, x + 11, y + 11, 6, RED);
      line(x + 11, y - 11, x - 11, y + 11, 6, RED);
    }
    text(13, x, y + 53, i ? name1 : name0, ink());
  }
}

void meter(int art, float y, int level, int of) {
  static const uint32_t steps[4] = {RED, ORANGE, YELLOW, GREEN};
  stencil(art, 50, y, ink());
  const float gap = of > 5 ? 2 : 3, w = (132 - gap * (float)(of - 1)) / (float)of;
  for (int i = 0; i < of; i++) {
    const bool on = i < level;
    roundRect(70 + (float)i * (w + gap), y - 5, w, 10, 2.5f, !on ? ink() : of > 5 ? BLUE : steps[i & 3], on ? 1 : 0.12f);
  }
}

void status(const Game &g) {
  card(192, 140);
  const TomoBrain &b = g.brain();
  if (g.s.name[0])
    text(20, MID, 75, g.s.name, ink());
  const float up = g.s.name[0] ? 0 : 10;
  meter(A_METER_HUNGER, 95 - up, b.hunger, rules::maxLevel);
  meter(A_METER_HAPPY, 121 - up, b.happiness, rules::maxLevel);
  meter(A_METER_DISCIPLINE, 147 - up, b.discipline / rules::disciplineStep, 100 / rules::disciplineStep);
  const string about = std::to_string(b.weight) + " kg, " + (b.ageYears == 1 ? "1 year old" : std::to_string(b.ageYears) + " years old");
  text(13, MID, 179 - up, about.c_str(), ink());
}

void dots(int count, int at, float y) {
  for (int i = 0; i < count; i++) disc(MID + ((float)i - (float)(count - 1) / 2) * 10, y, 2.5f, ink(), i == at ? 0.8f : 0.2f);
}

void album(const Game &g) {
  card(224, 160);
  const int kept = (int)g.albumShown.size(), total = kept + (int)g.missing.size(), pages = g.albumPages();
  if (!total) {
    text(16, MID, 112, "No one here yet", ink());
    paragraph(13, 142, "Every tomomix that leaves is kept here.", 190, 0.6f);
    return;
  }
  for (int k = 0; k < 4 && g.choice * 4 + k < total; k++) {
    const int i = g.choice * 4 + k;
    const float x = k % 2 ? 122 : 12, y = k < 2 ? 80 : 146;
    if (i >= kept) {
      stencil((int)A_SMALL_BABY + (int)g.missing[(size_t)(i - kept)], x + 26, y, darkMode ? ink() : 0, 0.18f);
      text(16, x + 54, y + 6, "???", ink(), 0.3f, Align::left);
      continue;
    }
    const AlbumEntry &e = g.albumShown[(size_t)i];
    sprite(A_SMALL_BABY + e.character, x + 26, y);
    if (i == 0 && g.albumShowsAlive) {  // still here: no badge
    } else if (e.ending) {  // a little moon
      disc(x + 48, y - 21, 5, ink(), 0.4f);
      disc(x + 50.5f, y - 22.5f, 4, paper());
    } else {
      sprite(A_STAR_BADGE, x + 48, y - 21);
    }
    const char *name = e.name[0] ? e.name : "Tomomix";
    text(textWidth(13, name) > 54 ? 11 : 13, x + 53, y + 2, name, ink(), 1, Align::left);
    text(11, x + 53, y + 16, ("Age " + std::to_string(e.ageYears)).c_str(), ink(), 0.7f, Align::left);
  }
  if (pages > 1 && pages <= 16)
    dots(pages, g.choice, 191);
}

void arrows(const FollowMe &f) {
  for (int right = 0; right < 2; right++) {
    const bool lit = f.lit == right;
    const float s = lit ? 1.18f : 1;
    sprite(A_ARROW, right ? SIDE - 34 : 34, MID, {.sx = right ? -s : s, .sy = s, .alpha = lit ? 1 : 0.6f});
  }
}

void welcome(const Game &g) {
  static const int pictures[4][2] = {{A_ICON_FOOD, A_ICON_GAME}, {A_ICON_CLEAN, A_ICON_MEDICINE}, {A_ICON_LIGHT, A_ICON_ATTENTION}, {-1, -1}};
  const string name = g.welcomeName();
  const string words[4] = {"Feed " + name + " and play together to fill the hearts.", "Clean up the poop, and give medicine when " + name + " is sick.",
                           "Turn off the light at bedtime. When this icon lights up, " + name + " needs you.",
                           "Hold C for the settings: sound, brightness, the clock and more. A and C together turn the sound off."};
  card(214, 160);
  const int page = std::clamp(g.welcomePage, 0, 3);
  const bool art = pictures[page][0] >= 0;
  for (int i = 0; i < 2 && art; i++) stencil(pictures[page][i], MID + (i ? 24 : -24), 66, ink());
  paragraph(art ? 16 : 13, art ? 118 : 104, words[page], 190);
  dots(4, page, 170);
  text(11, MID, 190, page < 3 ? "Press B to continue" : "Press B to start", ink(), 0.6f);
}

void key(const Box &b, const char *label, int px, bool on, float alpha = 1) {
  if (on)
    roundRect(b.x + 1, b.y + 1, b.w - 2, b.h - 2, 7, ink());
  else
    roundRect(b.x + 1, b.y + 1, b.w - 2, b.h - 2, 7, ink(), darkMode ? 0.13f : 0.07f);
  text(px, b.x + b.w / 2, b.y + b.h / 2 + (float)px * 0.35f, label, on ? paper() : ink(), on ? 1 : alpha);
}

void deleteSign(const Box &b, uint32_t c, float alpha) {  // an arrow to the left with a cross in it
  const float x = b.x + b.w / 2, y = b.y + b.h / 2;
  line(x - 9, y, x - 4, y - 6, 1.8f, c, alpha);
  line(x - 9, y, x - 4, y + 6, 1.8f, c, alpha);
  line(x - 4, y - 6, x + 9, y - 6, 1.8f, c, alpha);
  line(x - 4, y + 6, x + 9, y + 6, 1.8f, c, alpha);
  line(x + 9, y - 6.9f, x + 9, y + 6.9f, 1.8f, c, alpha);
  line(x - 0.5f, y - 2.8f, x + 5.1f, y + 2.8f, 1.6f, c, alpha);
  line(x + 5.1f, y - 2.8f, x - 0.5f, y + 2.8f, 1.6f, c, alpha);
}

void nameQuestion(const Game &g, int64_t ms) {
  fill(paper());
  text(13, MID, 21, g.renaming ? "Its name" : "Name your baby", ink(), 0.7f);
  const string shown = g.typed;
  text(20, MID, 48, shown.empty() ? "…" : shown.c_str(), ink(), shown.empty() ? 0.3f : 1);
  if ((int)shown.size() < MAX_NAME && ms / 500 % 2 == 0)
    rect(MID + (shown.empty() ? 12 : textWidth(20, shown.c_str()) / 2 + 2) + (!shown.empty() && shown.back() == ' ' ? 4 : 0), 32, 2, 18, ink(), 0.7f);
  rect(50, 55, 140, 1.5f, ink(), 0.3f);
  const bool capital = shown.empty() || shown.back() == ' ';
  for (int i = 0; i < GRID_LETTERS; i++) {
    const char letter[2] = {gridLetter(i, capital), 0};
    key(gridBox(i), letter, 16, g.gridAt == i);
  }
  const float usable = shown.empty() ? 0.35f : 1;
  key(gridBox(GRID_DELETE), "", 13, g.gridAt == GRID_DELETE);
  deleteSign(gridBox(GRID_DELETE), g.gridAt == GRID_DELETE ? paper() : ink(), g.gridAt == GRID_DELETE ? 1 : usable);
  key(gridBox(GRID_SKIP), g.renaming ? "Cancel" : "Skip", 13, g.gridAt == GRID_SKIP);
  key(gridBox(GRID_SPACE), "space", 13, g.gridAt == GRID_SPACE);
  key(gridBox(GRID_OK), "OK", 13, g.gridAt == GRID_OK, usable);
  footer("A next    B choose    C down");
}

void clockQuestion(const Game &g) {
  fill(paper());
  text(20, MID, 48, "What time is it?", ink());
  char t[8];
  snprintf(t, sizeof t, "%d", g.clockHour % 12 ? g.clockHour % 12 : 12);
  key(clockBox(0), t, 30, g.clockField == 0);
  snprintf(t, sizeof t, "%02u", (unsigned)g.clockMinute % 60);
  key(clockBox(1), t, 30, g.clockField == 1);
  text(30, (clockBox(0).x + clockBox(0).w + clockBox(1).x) / 2, 120, ":", ink());
  key(clockBox(2), g.clockHour < 12 ? "AM" : "PM", 20, g.clockField == 2);
  key(clockBox(3), "OK", 16, g.clockField == 3);
  footer("A later    B next    C earlier");
}

void settings(const Game &g) {
  fill(paper());
  text(16, MID, 26, "Settings", ink());
  const int first = firstSetting(g.choice);
  for (int i = 0; i < SETTING_LINES; i++) {
    const Box b = settingBox(i);
    const int row = first + i;
    const bool on = row == g.choice;
    if (on)
      roundRect(b.x, b.y + 1, b.w, b.h - 2, 9, ink());
    const uint32_t c = on ? paper() : ink();
    text(16, b.x + 10, b.y + b.h / 2 + 5.5f, settingName(row).c_str(), c, 1, Align::left);
    text(13, b.x + b.w - 10, b.y + b.h / 2 + 5, settingValue(g, row).c_str(), c, 0.75f, Align::right);
  }
  rect(231, settingBox(0).y + (float)first * 34 * SETTING_LINES / SETTING_ROWS, 2, 34.f * SETTING_LINES * SETTING_LINES / SETTING_ROWS, ink(), 0.25f);
  footer("A next    B change    C close");
}

}  // namespace

Box gridBox(int key) {
  constexpr float w = 23.4f, h = 34, left = MID - 5 * w, top = 62, side = 58;
  if (key < 10)
    return {left + (float)key * w, top, w, h};
  if (key < 19)
    return {left + ((float)key - 9.5f) * w, top + h, w, h};
  if (key < GRID_DELETE)
    return {left + ((float)key - 17.5f) * w, top + 2 * h, w, h};
  if (key == GRID_DELETE)
    return {left + 8.5f * w, top + 2 * h, 1.5f * w, h};
  return {key == GRID_SKIP ? left : key == GRID_SPACE ? left + side : left + 10 * w - side, top + 3 * h, key == GRID_SPACE ? 10 * w - 2 * side : side, h};
}
Box settingBox(int line) { return {9, 36 + (float)line * 34, 219, 34}; }
int firstSetting(int choice) { return std::clamp(choice - SETTING_LINES / 2, 0, SETTING_ROWS - SETTING_LINES); }
Box clockBox(int field) {
  static const Box boxes[4] = {{12, 80, 66, 60}, {90, 80, 66, 60}, {166, 80, 62, 60}, {70, 158, 100, 40}};
  return boxes[field];
}

void drawPanels(const Game &g, int64_t ms, bool darkTop, bool darkBottom) {
  darkMode = g.s.settings.dark == DARK_ON;
  icons(g, ms, darkTop, darkBottom);
  if (!g.panelUp() && g.brain().phase == TomoBrain::alive) {
    const string words = g.caption.empty() ? g.needHint() : g.caption;
    if (!words.empty())
      captionPill(words);
  } else if (!g.caption.empty() && !g.panelUp() && !g.s.waitingForStar) {
    text(13, MID, 226, g.caption.c_str(), WHITE);  // sound on or off, while a star is on its way
  }
  switch (g.screen) {
    case Screen::game: arrows(g.follow); break;
    case Screen::album: album(g); break;
    case Screen::food:
      card(192, 134);
      choices(g.choice, A_MEAL_MENU, "Meal", A_SNACK_MENU, "Snack", 105);
      break;
    case Screen::lights:
      card(192, 134);
      choices(g.choice, A_LIGHT_ON, "On", A_LIGHT_OFF, "Off", 105);
      break;
    case Screen::status: status(g); break;
    case Screen::newStar:
      card(208, 176);
      text(16, MID, 54, "Catch a new star?", ink());
      paragraph(11, 74, g.newStarText(), 190);
      choices(g.choice, -1, "Yes", -1, "No", 134);
      break;
    case Screen::settings: settings(g); break;
    case Screen::main: break;
  }
  if (g.welcomePage >= 0)
    welcome(g);
  if (g.paused() && g.screen != Screen::settings) {
    roundRect(MID - 62, MID - 26, 124, 52, 16, INK, 0.85f);
    text(20, MID, MID + 1, "Paused", WHITE);
    text(11, MID, MID + 17, "Press B to go on", WHITE, 0.75f);
  }
  switch (g.prompt) {
    case Prompt::petName: nameQuestion(g, ms); break;
    case Prompt::clock: clockQuestion(g); break;
    case Prompt::startOver:
      fill(paper());
      text(16, MID, 48, "Start over?", ink());
      paragraph(11, 70, "This tomomix goes and can't come back. The album stays.", 190);
      choices(g.choice, -1, "Yes", -1, "No", 134);
      break;
    case Prompt::none: break;
  }
}
