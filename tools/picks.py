#!/usr/bin/env python3
"""The picks for TVs without a TMDB key: the family edition, a public download (run by .github/workflows/tv.yml).

The same lists as Recs.fetchList, for every service it knows: what's trending and the recent releases ("mix"), and what's
popular on each service ("byApp"). The TV keeps what is on its own apps (Recs.fetchFeed).

  TMDB_KEY=... python3 tools/picks.py out/tv/picks.json
"""
import datetime as dt
import json
import os
import re
import sys
import time
import urllib.error

from tv_tonight import tmdb

REGION = "FR"   # with tv_tonight.tmdb's language, French
# Recs.SERVICES: our key, and how TMDB's provider name (lower case) says it, in the same order.
SERVICES = [("netflix", r"netflix"), ("prime", r"prime video"), ("disney", r"disney"), ("hulu", r"hulu"),
            ("paramount", r"paramount"), ("peacock", r"peacock"), ("globoplay", r"globoplay"), ("max", r"\bmax\b"),
            ("appletv", r"apple tv.*(plus|\+)"), ("canal", r"canal\+"), ("tf1", r"tf1")]


def service(name):
    return next((key for key, words in SERVICES if re.search(words, name.lower())), None)


def ask(path, key, **params):
    for wait in (2, 10, 0):   # TMDB has bad moments, and limits bursts
        try:
            return tmdb(path, key, **params)
        except (urllib.error.URLError, TimeoutError) as e:
            if not wait or getattr(e, "code", 500) in (401, 404):
                raise
            time.sleep(wait)


def fresh(o, today):
    """1 = out in the last 30 days, 2 = a new season in the last 30 days (Recs.freshness)."""
    def recent(s):
        return bool(s) and -1 <= (today - dt.date.fromisoformat(s)).days < 30
    if recent(o.get("release_date") or o.get("first_air_date")):
        return 1
    last = o.get("last_episode_to_air") or {}
    return 2 if last.get("episode_number") == 1 and last.get("season_number", 0) > 1 and recent(last.get("air_date")) else 0


def backdrop(images):
    """No text on it, the closest to 1920 wide, then the best rated (Recs.bestBackdrop)."""
    def score(b):
        w = b.get("width", 0)
        return (0 if b.get("iso_639_1") else 1e7) + min(w, 1920) * 100 - max(0, w - 1920) + b.get("vote_average", 0)
    return max(images, key=score)["file_path"] if images else None


def trailer(videos, lang="fr"):
    """Recs.trailer: a trailer before a teaser, official, in the TV's language."""
    best, found = 3, ""
    for v in videos:
        if v.get("site") != "YouTube" or not v.get("key"):
            continue
        score = {"Trailer": 8, "Teaser": 4}.get(v.get("type"), 0) + 2 * bool(v.get("official")) + (v.get("iso_639_1") == lang)
        if score > best:
            best, found = score, v["key"]
    return found


def title(kind, o, today):
    """One title as the TVs read it, or None when it's on no service we know (or has no picture)."""
    apps = []
    for p in o.get("watch/providers", {}).get("results", {}).get(REGION, {}).get("flatrate", []):
        s = service(p["provider_name"])
        if s and s not in apps:
            apps.append(s)
    image = backdrop(o.get("images", {}).get("backdrops", [])) or o.get("backdrop_path")
    if not apps or not image:
        return None
    genres = o.get("genres") or [{"name": ""}]
    return {"id": o["id"], "kind": kind, "title": o.get("title") or o.get("name") or "", "backdrop": image,
            "rating": round(o.get("vote_average", 0), 1) if o.get("vote_count", 0) >= 30 else 0, "fresh": fresh(o, today),
            "genre": genres[0]["name"], "minutes": o.get("runtime") or 0, "seasons": o.get("number_of_seasons") or 0,
            "trailer": trailer(o.get("videos", {}).get("results", [])), "apps": apps}


def alternate(a, b):
    out = []
    for i in range(max(len(a), len(b))):
        out += a[i:i + 1] + b[i:i + 1]
    return list(dict.fromkeys(out))


def main():
    if len(sys.argv) != 2:
        raise SystemExit(__doc__)
    key = os.environ.get("TMDB_KEY", "").strip()
    if not key:
        raise SystemExit("no TMDB_KEY")
    today = dt.date.today()
    titles = {}

    def add(kind, results):
        refs = []
        for r in results:
            ref = f"{kind}:{r['id']}"
            if ref not in titles:
                try:
                    titles[ref] = title(kind, ask(f"/{kind}/{r['id']}", key, append_to_response="watch/providers,images,videos",
                                                  include_image_language="null,fr,en", include_video_language="fr,en,null"), today)
                except Exception as e:  # noqa: BLE001 - one title less
                    print(f"{ref}: {e}", file=sys.stderr)
                    titles[ref] = None
            if titles[ref]:
                refs.append(ref)
        return refs

    providers = {}
    for p in ask("/watch/providers/movie", key, watch_region=REGION)["results"]:
        s = service(p["provider_name"])
        if s:
            providers.setdefault(s, []).append(p)
    hot = {kind: add(kind, ask(f"/trending/{kind}/week", key)["results"][:20]) for kind in ("movie", "tv")}
    recent, by_app = {"movie": [], "tv": []}, {}
    for s, found in providers.items():
        print(f"{s}: {', '.join(p['provider_name'] for p in found)}")
        common = {"watch_region": REGION, "with_watch_monetization_types": "flatrate", "include_adult": "false",
                  "sort_by": "popularity.desc", "with_watch_providers": "|".join(str(p["provider_id"]) for p in found)}
        new = {"movie": {"vote_count.gte": 30, "primary_release_date.gte": today - dt.timedelta(365), "primary_release_date.lte": today},
               "tv": {"vote_count.gte": 20, "air_date.gte": today - dt.timedelta(90), "air_date.lte": today}}
        for kind in new:
            recent[kind].append(add(kind, ask(f"/discover/{kind}", key, **common, **new[kind])["results"][:8]))
        popular = [add(kind, ask(f"/discover/{kind}", key, **common, **{"vote_count.gte": votes})["results"][:8])
                   for kind, votes in (("movie", 50), ("tv", 30))]
        by_app[s] = alternate(*popular)
    # The recent ones: each service's first, then each one's second...
    turns = {kind: [refs[i] for i in range(8) for refs in lists if i < len(refs)] for kind, lists in recent.items()}
    mix = list(dict.fromkeys(alternate(hot["movie"], hot["tv"]) + alternate(turns["movie"], turns["tv"])))
    if not mix or not by_app:
        raise SystemExit("TMDB returned no picks")
    os.makedirs(os.path.dirname(sys.argv[1]) or ".", exist_ok=True)
    with open(sys.argv[1], "w", encoding="utf-8") as f:
        json.dump({"region": REGION, "made": today.isoformat(), "mix": mix, "byApp": by_app,
                   "titles": {ref: t for ref, t in titles.items() if t}}, f, ensure_ascii=False, separators=(",", ":"))
    print(f"{len(mix)} in the mix, {sum(map(bool, titles.values()))} titles")


if __name__ == "__main__":
    main()
