// The basic word filter for nicknames. Not meant to be perfect: friends
// accept each other, and anyone can block or report.
//
// English goes through "obscenity" (finds words inside others and written
// with look-alikes, and knows Scunthorpe is fine). The other languages use
// the LDNOOBW lists ("naughty-words", CC BY 4.0), whole words only, except
// Japanese, which has no spaces.
import { RegExpMatcher, englishDataset, englishRecommendedTransformers } from "obscenity";
import en from "naughty-words/en.json";
import es from "naughty-words/es.json";
import fr from "naughty-words/fr.json";
import de from "naughty-words/de.json";
import it from "naughty-words/it.json";
import pt from "naughty-words/pt.json";
import ja from "naughty-words/ja.json";

// On the lists, but ordinary words, names, or harmless in another language.
const FINE = new Set(`con mona topa trio pau saco mama bite suce fava biga sega figa guro dvda cul pipi pipì grappa
  カント グロ スリット スラット ディック なめ フック ラバー ローター 女の子 女王様 女子高生 女装 嫌い 支配 縛り しばり いたずら
  両性 拷問 誘惑 人妻 人種 革抑制 毛深い 自己愛性 殺し方`.split(/\s+/));

const LOOKS = { 0: "o", 1: "i", 3: "e", 4: "a", 5: "s", 7: "t", "@": "a", $: "s", "!": "i" };
/// Lower case, no accents, look-alikes undone.
const plain = (text) => text.toLowerCase().normalize("NFKD").replace(/\p{M}/gu, "").replace(/[013457@$!]/g, (c) => LOOKS[c]);

const words = new Set([...en, ...es, ...fr, ...de, ...it, ...pt].filter((word) => !FINE.has(word.toLowerCase())).map((word) => plain(word).replace(/[^\p{L}\p{N}]/gu, ""))
  .filter((word) => word.length > 1));
// NFKC, not plain(): undoing marks would turn ば into は.
const japanese = ja.filter((word) => !FINE.has(word) && word.length > 1 && !/^[\x00-\x7f]+$/.test(word)).map((word) => word.normalize("NFKC"));
const dataset = englishDataset.build();
dataset.whitelistedTerms.push("shiitake", "analia", "anal\u00eda", "pussycat");
const english = new RegExpMatcher({ ...dataset, ...englishRecommendedTransformers });

export function isPolite(name) {
  if (/🖕/u.test(name)) return false;
  const wide = name.normalize("NFKC");
  if (english.hasMatch(wide)) return false;
  if (japanese.some((word) => wide.includes(word))) return false;
  const text = plain(name);
  // Whole words, and everything run together ("f u c k", "p.u.t.a").
  const parts = text.split(/[^\p{L}\p{N}]+/u);
  return ![...parts, parts.join("")].some((word) => words.has(word));
}
