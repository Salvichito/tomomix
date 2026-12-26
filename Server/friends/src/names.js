import { isPolite } from "./polite.js";

// What a nickname may be: 1 to 16 characters as a person counts them, on
// one line, in any alphabet.
export const NICKNAME_MAX = 16;
const segmenter = new Intl.Segmenter("en", { granularity: "grapheme" });

// Letters that draw nothing (Hangul fillers, Braille blank).
const BLANK = /[\u115F\u1160\u3164\uFFA0\u2800]/gu;
// Controls, line breaks, and marks that flip the text around them.
const FORBIDDEN = /[\p{Cc}\p{Zl}\p{Zp}\p{Cs}\p{Co}\p{Cn}\u061C\u200E\u200F\u202A-\u202E\u2066-\u2069]/u;

/// The tidy nickname, or null if it can't be used.
export function cleanNickname(value) {
  if (typeof value !== "string" || value.length > 400) return null;
  const name = value.normalize("NFC").trim();
  if (!name || FORBIDDEN.test(name)) return null;
  if (!/[\p{L}\p{N}\p{P}\p{S}]/u.test(name.replace(BLANK, ""))) return null;
  // Letters buried in stacked accents.
  if (/\p{M}{5,}/u.test(name.normalize("NFD"))) return null;
  if ([...segmenter.segment(name)].length > NICKNAME_MAX) return null;
  // One "character" can hide a long run of joined emoji.
  if ([...name].length > 80) return null;
  return isPolite(name) ? name : null;
}
