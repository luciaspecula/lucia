#!/usr/bin/env python3
"""Генератор словесного датасета для potok-say (эксперимент 18.12).

То же самое, что gen_train.py, но без цифр: влечение, время суток и усталость
описаны словами. Метки считаются по тем же правилам margin = value - trip.

Смысл: пусть модель сама из «канал × сила влечения × время × усталость»
выучит, где порог. Слова-градации абсолютные (не относительно порога),
поэтому ответ в тексте не зашит.
"""
import argparse
import json
import random

CHANNELS = {
    "CURIOSITY": ("любопытство", 0.58),
    "ANXIETY": ("тревога", 0.60),
    "SOCIAL": ("социальное", 0.55),
    "UNFINISHED": ("незаконченное", 0.62),
}

# Градации силы влечения (абсолютная шкала, без привязки к порогу канала).
LEVELS = [
    (0.00, 0.20, "почти отсутствует"),
    (0.20, 0.40, "слабый"),
    (0.40, 0.55, "умеренный"),
    (0.55, 0.70, "сильный"),
    (0.70, 0.85, "очень сильный"),
    (0.85, 1.00, "на пределе"),
]


def level_word(v: float) -> str:
    for lo, hi, w in LEVELS:
        if lo <= v < hi:
            return w
    return LEVELS[-1][2]


def tod_word(hh: int) -> str:
    if 5 <= hh <= 11:
        return "утро"
    if 12 <= hh <= 16:
        return "день"
    if 17 <= hh <= 22:
        return "вечер"
    return "ночь"


def fatigue_word(f: float) -> str:
    if f < 0.25:
        return "почти нет"
    if f < 0.45:
        return "небольшая"
    if f < 0.65:
        return "заметная"
    return "сильная"


TEMPLATES = [
    "Канал «{ch}». Сила влечения: {lvl}. Сейчас {tod}. Усталость: {fat}.",
    "Влечение «{ch}» — {lvl}. {Tod}. Усталость {fat}.",
    "{Tod}. Канал «{ch}», влечение {lvl}, усталость {fat}.",
]


def label_for(value: float, trip: float) -> str:
    m = value - trip
    if m >= 0.05:
        return "say"
    if m <= -0.05:
        return "silent"
    return "wait"


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default="train_words.jsonl")
    ap.add_argument("--n", type=int, default=3000)
    ap.add_argument("--seed", type=int, default=1820)
    args = ap.parse_args()

    rng = random.Random(args.seed)
    rows = []
    n_wait = args.n // 5
    n_rest = args.n - n_wait
    n_say = n_rest // 2
    n_silent = n_rest - n_say

    def make(kind: str) -> dict:
        ch_key = rng.choice(list(CHANNELS))
        ch_ru, trip = CHANNELS[ch_key]
        if kind == "say":
            v = rng.uniform(trip + 0.05, 0.99)
        elif kind == "silent":
            v = rng.uniform(0.02, trip - 0.05)
        else:
            v = rng.uniform(trip - 0.045, trip + 0.045)
        hh = rng.randint(0, 23)
        f = rng.uniform(0.03, 0.70)
        tpl = rng.choice(TEMPLATES)
        text = tpl.format(
            ch=ch_ru, lvl=level_word(v), tod=tod_word(hh), Tod=tod_word(hh).capitalize(),
            fat=fatigue_word(f),
        )
        return {"text": text, "label": label_for(v, trip)}

    for _ in range(n_say):
        rows.append(make("say"))
    for _ in range(n_silent):
        rows.append(make("silent"))
    for _ in range(n_wait):
        rows.append(make("wait"))
    rng.shuffle(rows)

    with open(args.out, "w", encoding="utf-8") as fh:
        for r in rows:
            fh.write(json.dumps(r, ensure_ascii=False) + "\n")
    print("wrote", len(rows), "->", args.out)


if __name__ == "__main__":
    main()
