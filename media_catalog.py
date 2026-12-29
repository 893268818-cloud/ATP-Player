import re
import unicodedata
from dataclasses import dataclass


VIDEO_SUFFIXES = {
    ".3gp", ".avi", ".flv", ".m2ts", ".m4v", ".mkv", ".mov", ".mp4",
    ".mpeg", ".mpg", ".mts", ".rmvb", ".ts", ".vob", ".webm", ".wmv",
}
EPISODE_LABEL = re.compile(
    r"^(?P<title>.*?)(?P<episode>第\s*[0-9〇零一二三四五六七八九十百两]+\s*[集话話]"
    r"|(?<![A-Za-z0-9])S\d{1,3}[ ._-]*E\d{1,4}(?:E\d{1,4})?"
    r"|(?<![A-Za-z0-9])EP\d{1,4})(?!\d)",
    re.IGNORECASE,
)
SEASON_DIRECTORY = re.compile(r"^(?:season[ ._-]*\d+|s\d+|第[0-9一二三四五六七八九十]+季)$", re.IGNORECASE)


@dataclass(frozen=True)
class MediaItem:
    title: str
    episode: str
    address: str
    source: str
    kind: str = "media"
    progress_key: str = ""
    previous_addresses: tuple[str, ...] = ()

    @property
    def label(self) -> str:
        return f"{self.title} · {self.episode}" if self.episode else self.title


def normalized(value: str) -> str:
    return unicodedata.normalize("NFKC", value).casefold()


def keyword_terms(query: str) -> list[str]:
    return [term for term in re.split(r"[\s,、;/]+", normalized(query).strip()) if term]


def episode_parts(name: str, fallback: str = "") -> tuple[str, str]:
    match = EPISODE_LABEL.match(name)
    if not match:
        return name.strip(), ""
    title = re.sub(r"[._]+", " ", match["title"]).strip(" -·")
    episode = re.sub(r"\s+", "", match["episode"]).upper()
    return title or fallback or name.strip(), episode


def natural_order(value: str) -> list[tuple[int, int | str]]:
    return [(0, int(part)) if part.isdecimal() else (1, part)
            for part in re.split(r"(\d+)", normalized(value))]
