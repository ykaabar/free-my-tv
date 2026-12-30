"""python3 tests/test_tools.py: what tools/picks.py keeps of TMDB's answers."""
import datetime as dt
import pathlib
import sys

sys.path.insert(0, str(pathlib.Path(__file__).parent.parent / "tools"))
import picks  # noqa: E402

today = dt.date(2026, 12, 30)
for name, key in {"Netflix Standard with Ads": "netflix", "HBO Max": "max", "TFOU Max Amazon Channel": None, "Apple TV": "appletv",
                  "Apple TV+": "appletv", "Canal+ Séries": "canal", "TF1+": "tf1", "Arte": None}.items():
    assert picks.service(name) == key, name
film = {"id": 1, "title": "Film", "vote_average": 7.44, "vote_count": 30, "release_date": "2026-12-10", "runtime": 95,
        "genres": [{"name": "Drame"}], "backdrop_path": "/plain.jpg",
        "images": {"backdrops": [{"file_path": "/text.jpg", "width": 1920, "iso_639_1": "fr"}, {"file_path": "/clean.jpg", "width": 3840}]},
        "videos": {"results": [{"site": "YouTube", "key": "en", "type": "Trailer", "iso_639_1": "en"},
                               {"site": "YouTube", "key": "fr", "type": "Trailer", "iso_639_1": "fr"}]},
        "watch/providers": {"results": {"FR": {"flatrate": [{"provider_name": "Netflix"}, {"provider_name": "Netflix with Ads"}]}}}}
t = picks.title("movie", film, today)
assert (t["apps"], t["backdrop"], t["trailer"], t["fresh"], t["rating"]) == (["netflix"], "/clean.jpg", "fr", 1, 7.4), t
assert picks.title("movie", {**film, "watch/providers": {}}, today) is None
season = {"first_air_date": "2020-01-01", "last_episode_to_air": {"episode_number": 1, "season_number": 3, "air_date": "2026-12-20"}}
assert picks.fresh(season, today) == 2 and picks.fresh({"release_date": ""}, today) == 0
assert picks.alternate(["a", "b", "c"], ["x", "a"]) == ["a", "x", "b", "c"]
print("tools: ok")
