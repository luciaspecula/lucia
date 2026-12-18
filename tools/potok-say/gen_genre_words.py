#!/usr/bin/env python3
"""Словесный датасет для навыка potok-genre (тот же формат текста, что potok-say).

Метка — жанр по каналу и времени суток (как SystemOne.probe v0):
  любопытство → intrigue, тревога → soothe, незаконченное → wake,
  социальное: утро (5–11) → wake, иначе → calm.
"""
import argparse
import json
import random

CHANNELS = ["любопытство", "тревога", "социальное", "незаконченное"]
LEVELS = [
    (0.00, 0.20, "почти отсутствует"),
    (0.20, 0.40, "слабый"),
    (0.40, 0.55, "умеренный"),
    (0.55, 0.70, "сильный"),
    (0.70, 0.85, "очень сильный"),
    (0.85, 1.00, "на пределе"),
]


def level_word(v):
    for lo, hi, w in LEVELS:
        if lo <= v < hi:
            return w
    return LEVELS[-1][2]


def tod_word(hh):
    if 5 <= hh <= 11:
        return "утро"
    if 12 <= hh <= 16:
        return "день"
    if 17 <= hh <= 22:
        return "вечер"
    return "ночь"


def fatigue_word(f):
    if f < 0.25:
        return "почти нет"
    if f < 0.45:
        return "небольшая"
    if f < 0.65:
        return "заметная"
    return "сильная"


def genre(ch, hh):
    if ch == "любопытство":
        return "intrigue"
    if ch == "тревога":
        return "soothe"
    if ch == "незаконченное":
        return "wake"
    return "wake" if 5 <= hh <= 11 else "calm"


TEMPLATES = [
    "Канал «{ch}». Сила влечения: {lvl}. Сейчас {tod}. Усталость: {fat}.",
    "Влечение «{ch}» — {lvl}. {Tod}. Усталость {fat}.",
    "{Tod}. Канал «{ch}», влечение {lvl}, усталость {fat}.",
]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default="train_genre_words.jsonl")
    ap.add_argument("--n", type=int, default=3000)
    ap.add_argument("--seed", type=int, default=1821)
    args = ap.parse_args()
    rng = random.Random(args.seed)
    rows = []
    for _ in range(args.n):
        ch = rng.choice(CHANNELS)
        v = rng.uniform(0.02, 0.99)
        hh = rng.randint(0, 23)
        f = rng.uniform(0.03, 0.70)
        tod = tod_word(hh)
        tpl = rng.choice(TEMPLATES)
        text = tpl.format(ch=ch, lvl=level_word(v), tod=tod, Tod=tod.capitalize(), fat=fatigue_word(f))
        rows.append({"text": text, "label": genre(ch, hh)})
    with open(args.out, "w", encoding="utf-8") as fh:
        for r in rows:
            fh.write(json.dumps(r, ensure_ascii=False) + "\n")
    print("wrote", len(rows), "->", args.out)


if __name__ == "__main__":
    main()
