#!/usr/bin/env python3
"""Генератор train.jsonl для навыка potok-say (этап 4.1, шаг 3).

Метки — из правил v0 (SystemOne.probe):
  margin = value - trip
  say    — margin >= 0.05   (влечение заметно выше порога)
  wait   — |margin| < 0.05  (пограничное: решает System Two)
  silent — margin <= -0.05  (ниже порога)

Текст — «ситуация»: канал, влечение, порог, время суток, усталость.
Формат текста ДОЛЖЕН совпадать с тем, что строит SystemOne.situationText()
(см. SystemOne.kt) — иначе модель увидит на инференсе не то, чему училась.

Запуск: python3 gen_train.py [--out train.jsonl] [--n 1500] [--seed 1812]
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

TEMPLATES = [
    "Канал «{ch}»: влечение {v:.2f} при пороге {t:.2f}. Сейчас {hh:02d}:{mm:02d}. Усталость {f:.2f}.",
    "«{ch}» {v:.2f} / порог {t:.2f}. Время {hh:02d}:{mm:02d}. Усталость {f:.2f}.",
    "Сейчас {hh:02d}:{mm:02d}. Влечение «{ch}» {v:.2f}, порог {t:.2f}, усталость {f:.2f}.",
    "Внутреннее состояние: {ch} — {v:.2f} при пороге {t:.2f}; усталость {f:.2f}; время {hh:02d}:{mm:02d}.",
]


def label_for(value: float, trip: float) -> str:
    margin = value - trip
    if margin >= 0.05:
        return "say"
    if margin <= -0.05:
        return "silent"
    return "wait"


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default="train.jsonl")
    ap.add_argument("--n", type=int, default=1500)
    ap.add_argument("--seed", type=int, default=1812)
    args = ap.parse_args()

    rng = random.Random(args.seed)
    rows = []
    # Поровну: say / silent / wait (wait — пограничные, их и в жизни меньше,
    # но без них модель не научится зоне неопределённости).
    n_wait = args.n // 5
    n_rest = args.n - n_wait
    n_say = n_rest // 2
    n_silent = n_rest - n_say

    def make(kind: str) -> dict:
        ch_key = rng.choice(list(CHANNELS))
        ch_ru, trip = CHANNELS[ch_key]
        if kind == "say":
            v = rng.uniform(trip + 0.05, 0.98)
        elif kind == "silent":
            v = rng.uniform(0.05, trip - 0.05)
        else:
            v = rng.uniform(trip - 0.045, trip + 0.045)
        v = round(v, 2)
        hh = rng.randint(0, 23)
        mm = rng.randint(0, 59)
        f = round(rng.uniform(0.05, 0.70), 2)
        text = rng.choice(TEMPLATES).format(ch=ch_ru, v=v, t=trip, hh=hh, mm=mm, f=f)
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
    counts = {}
    for r in rows:
        counts[r["label"]] = counts.get(r["label"], 0) + 1
    print(f"wrote {len(rows)} rows -> {args.out} {counts}")


if __name__ == "__main__":
    main()
