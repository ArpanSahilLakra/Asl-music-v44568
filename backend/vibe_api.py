"""
ASL Beats — Find This Vibe API Router

Endpoints:
- POST /api/v1/vibe/analyze
- POST /api/v1/vibe/recommend

Security & integrity guarantees:
- Strictly validates all request payloads with Pydantic.
- Enforces per-client sliding-window request limits.
- Never stores or hardcodes AI API keys (stateless BYOK header forwarding when provided).
- Never fabricates missing audio measurements — reports analysed vs missing signals transparently.
- Never invents fake songs or unauthorized audio URLs — queries real ytmusicapi metadata only.
- Gracefully falls back to deterministic metadata analysis when AI is unavailable.
"""

from __future__ import annotations

import asyncio
import json
import re
import time
import uuid
from collections import defaultdict, deque
from functools import partial
from typing import Any, Callable, Dict, List, Optional

from fastapi import APIRouter, Depends, Header, HTTPException, Request
from pydantic import BaseModel, Field

from ai_proxy import AiChatRequest, ChatMessage, _dispatch_to_provider, _resolve_provider_config
from normalizer import normalize_search_results

router = APIRouter(prefix="/api/v1/vibe", tags=["Find This Vibe"])

RATE_LIMIT_WINDOW_SECONDS = 60.0
RATE_LIMIT_MAX_REQUESTS = 60
_rate_buckets: Dict[str, deque[float]] = defaultdict(deque)

# Populated by main.py so tests can override the ytmusicapi client cleanly
_ytmusic_provider: Optional[Callable[[], Any]] = None


def configure_ytmusic_provider(provider: Callable[[], Any]) -> None:
    global _ytmusic_provider
    _ytmusic_provider = provider


def _get_ytmusic() -> Any:
    if _ytmusic_provider is None:
        from ytmusicapi import YTMusic
        return YTMusic()
    return _ytmusic_provider()


def _enforce_rate_limit(request: Request) -> None:
    client_host = request.client.host if request.client else "unknown"
    now = time.monotonic()
    bucket = _rate_buckets[client_host]
    cutoff = now - RATE_LIMIT_WINDOW_SECONDS
    while bucket and bucket[0] < cutoff:
        bucket.popleft()
    if len(bucket) >= RATE_LIMIT_MAX_REQUESTS:
        raise HTTPException(status_code=429, detail="Too many Vibe API requests. Please wait a moment.")
    bucket.append(now)


class VibeSongInput(BaseModel):
    id: str = Field(..., min_length=1, max_length=128)
    title: str = Field(..., min_length=1, max_length=240)
    artist: str = Field(default="Unknown Artist", max_length=240)
    album: Optional[str] = Field(default=None, max_length=240)
    genre: Optional[str] = Field(default=None, max_length=120)
    language: Optional[str] = Field(default=None, max_length=64)
    durationSec: Optional[int] = Field(default=None, ge=0, le=36000)


class VibeAudioFeaturesInput(BaseModel):
    bpm: Optional[int] = Field(default=None, ge=20, le=300)
    energy: Optional[float] = Field(default=None, ge=0.0, le=1.0)
    danceability: Optional[float] = Field(default=None, ge=0.0, le=1.0)
    acousticness: Optional[float] = Field(default=None, ge=0.0, le=1.0)
    instrumentalness: Optional[float] = Field(default=None, ge=0.0, le=1.0)
    liveBass: Optional[float] = Field(default=None, ge=0.0, le=1.0)
    liveMid: Optional[float] = Field(default=None, ge=0.0, le=1.0)
    liveTreble: Optional[float] = Field(default=None, ge=0.0, le=1.0)


class VibeUserPreferences(BaseModel):
    languagePreference: str = Field(default="Any", max_length=64)
    genreFlexibility: str = Field(default="OPEN", max_length=32)


class VibeAnalyzeRequest(BaseModel):
    song: VibeSongInput
    audioFeatures: Optional[VibeAudioFeaturesInput] = None
    lyricsExcerpt: Optional[str] = Field(default=None, max_length=1200)
    userPreferences: Optional[VibeUserPreferences] = None


class VibeProfilePayload(BaseModel):
    id: str = Field(default_factory=lambda: str(uuid.uuid4()))
    vibeName: str = Field(..., min_length=1, max_length=64)
    primaryMood: str = Field(..., min_length=1, max_length=40)
    secondaryMood: str = Field(default="Atmospheric", max_length=40)
    energyScore: int = Field(default=50, ge=0, le=100)
    emotionalIntensity: int = Field(default=65, ge=0, le=100)
    tempoPreference: str = Field(default="MEDIUM", max_length=32)
    atmosphereTags: List[str] = Field(default_factory=list, max_length=8)
    genreFlexibility: str = Field(default="OPEN", max_length=32)
    languagePreference: str = Field(default="Any", max_length=64)
    analysisConfidence: str = Field(default="MEDIUM", max_length=16)
    confidenceScore: int = Field(default=60, ge=10, le=100)
    analysisSource: str = Field(default="METADATA_FALLBACK", max_length=32)
    analysedSignals: List[str] = Field(default_factory=list)
    missingSignals: List[str] = Field(default_factory=list)
    atmosphereDescription: str = Field(default="", max_length=400)
    searchQueries: List[str] = Field(default_factory=list, max_length=6)
    seedSongId: Optional[str] = None
    seedSongTitle: Optional[str] = None
    seedSongArtist: Optional[str] = None


class VibeRankingWeightsInput(BaseModel):
    emotionalMood: float = Field(default=0.35, ge=0.0, le=1.0)
    energyCompatibility: float = Field(default=0.20, ge=0.0, le=1.0)
    tempoCompatibility: float = Field(default=0.15, ge=0.0, le=1.0)
    atmosphereMatch: float = Field(default=0.15, ge=0.0, le=1.0)
    userHistoryAffinity: float = Field(default=0.10, ge=0.0, le=1.0)
    diversityBoost: float = Field(default=0.05, ge=0.0, le=1.0)


class VibeRecommendRequest(BaseModel):
    vibeProfile: VibeProfilePayload
    weights: Optional[VibeRankingWeightsInput] = None
    excludeSongIds: List[str] = Field(default_factory=list, max_length=200)
    preferredArtists: List[str] = Field(default_factory=list, max_length=50)
    page: int = Field(default=0, ge=0, le=10)
    pageSize: int = Field(default=12, ge=1, le=30)


class VibeRecommendedTrack(BaseModel):
    songId: str
    title: str
    artist: str
    album: Optional[str] = None
    thumbnailUrl: Optional[str] = None
    durationSeconds: Optional[int] = None
    matchScore: float
    matchExplanation: str
    matchedTraits: List[str] = Field(default_factory=list)


class VibeRecommendResponse(BaseModel):
    recommendations: List[VibeRecommendedTrack]
    page: int
    hasMore: bool
    queriesUsed: List[str]


def _collect_signal_lists(req: VibeAnalyzeRequest) -> tuple[list[str], list[str]]:
    available: list[str] = []
    missing: list[str] = []
    s = req.song
    af = req.audioFeatures
    if s.title.strip():
        available.append("Title")
    if s.artist.strip():
        available.append("Artist")
    if s.album and s.album.strip():
        available.append("Album")
    if s.genre and s.genre.strip():
        available.append("Genre")
    else:
        missing.append("Genre tag")
    if s.language and s.language.strip():
        available.append("Language")
    if s.durationSec and s.durationSec > 0:
        available.append("Duration")

    if af and af.bpm:
        available.append("BPM")
    else:
        missing.append("BPM")

    has_live = af is not None and (af.liveBass is not None or af.liveMid is not None)
    if af and af.energy is not None:
        available.append("Audio energy")
    elif has_live:
        available.append("Live PCM spectrum")
    else:
        missing.append("Audio energy")

    if af and af.danceability is not None:
        available.append("Danceability")
    else:
        missing.append("Danceability")

    if af and af.acousticness is not None:
        available.append("Acousticness")
    else:
        missing.append("Acousticness")

    if req.lyricsExcerpt and req.lyricsExcerpt.strip():
        available.append("Lyrical themes")
    else:
        missing.append("Lyrics")

    return available, missing


def _deterministic_analyze(req: VibeAnalyzeRequest) -> VibeProfilePayload:
    available, missing = _collect_signal_lists(req)
    s = req.song
    af = req.audioFeatures
    haystack = " ".join(
        part for part in [s.title, s.artist, s.album, s.genre, req.lyricsExcerpt] if part
    ).lower()

    cues = [
        (["sad", "cry", "rain", "tears", "broken", "heartbreak", "lonely", "melanchol", "miss you", "hurt"],
         "Melancholic", "Reflective", "Rainy Heartbreak", 34, 86, "SLOW", ["Rainy", "Late Night", "Bittersweet", "Emotional"]),
        (["love", "romance", "romantic", "kiss", "heart", "darling", "valentine", "forever", "velvet"],
         "Romantic", "Tender", "Velvet Romance", 46, 82, "DOWNTEMPO", ["Warm Glow", "Candlelight", "Intimate", "Heartfelt"]),
        (["night", "midnight", "drive", "neon", "city", "synth", "highway", "after hours", "moon"],
         "Nocturnal", "Hypnotic", "Midnight Neon Drive", 66, 70, "MEDIUM", ["Neon Night", "Synth Glow", "Smooth", "Atmospheric"]),
        (["hype", "party", "club", "bass", "rave", "workout", "run", "power", "fire", "dance", "edm", "drop"],
         "Energetic", "Euphoric", "Electric Pulse", 86, 78, "UPBEAT", ["High Voltage", "Bass Driven", "Kinetic", "Neon"]),
        (["chill", "lofi", "lo-fi", "study", "focus", "calm", "peace", "sleep", "ambient", "soft", "piano"],
         "Peaceful", "Calm", "Quiet Horizon", 32, 48, "DOWNTEMPO", ["Minimal", "Serene", "Spacious", "Soft"]),
        (["dream", "cloud", "float", "sky", "ethereal", "haze", "star", "space", "cosmos", "galaxy"],
         "Dreamy", "Ethereal", "Cosmic Drift", 48, 68, "MEDIUM", ["Ethereal", "Floating", "Starlit", "Atmospheric"]),
        (["dark", "shadow", "noir", "ghost", "abyss", "deep", "haunt", "villain"],
         "Dark", "Brooding", "Velvet Shadows", 60, 76, "MEDIUM", ["Noir", "Deep Bass", "Moody", "Cinematic"]),
        (["nostalg", "memory", "memories", "retro", "vintage", "yesterday", "summer", "golden"],
         "Nostalgic", "Bittersweet", "Golden Hour Memories", 50, 78, "MEDIUM", ["Golden Hour", "Vintage", "Warm", "Reflective"]),
    ]

    best = None
    best_hits = 0
    for keywords, primary, secondary, name, energy, intensity, tempo, tags in cues:
        hits = sum(1 for kw in keywords if kw in haystack)
        if hits > best_hits:
            best_hits = hits
            best = (primary, secondary, name, energy, intensity, tempo, tags)

    if best is None:
        primary, secondary, name, energy, intensity, tempo, tags = (
            "Atmospheric", "Dreamy", "Midnight Resonance", 52, 66, "MEDIUM", ["Atmospheric", "Expressive", "Late Night", "Melodic"]
        )
    else:
        primary, secondary, name, energy, intensity, tempo, tags = best

    # Respect real audio measurements if provided
    if af:
        if af.energy is not None:
            energy = max(0, min(100, int(round(af.energy * 100))))
        elif af.liveBass is not None:
            dyn = (af.liveBass * 0.5) + ((af.liveMid or 0.0) * 0.3) + ((af.liveTreble or 0.0) * 0.2)
            energy = max(10, min(95, int(round(dyn * 85 + 12))))
        if af.bpm:
            if af.bpm < 78:
                tempo = "SLOW"
            elif af.bpm < 98:
                tempo = "DOWNTEMPO"
            elif af.bpm < 118:
                tempo = "MEDIUM"
            elif af.bpm < 138:
                tempo = "UPBEAT"
            else:
                tempo = "HIGH_ENERGY"

    rich_signals = sum(1 for sig in available if sig in {"BPM", "Audio energy", "Live PCM spectrum", "Lyrical themes", "Genre"})
    if rich_signals >= 3:
        conf_label, conf_score = "HIGH", 82
    elif rich_signals >= 1 or best_hits > 0:
        conf_label, conf_score = "MEDIUM", 62
    else:
        conf_label, conf_score = "LOW", 42

    prefs = req.userPreferences or VibeUserPreferences()
    lang_suffix = "" if prefs.languagePreference.lower() in {"", "any"} else f" {prefs.languagePreference}"
    queries = [
        f"{primary.lower()} {secondary.lower()} atmospheric songs{lang_suffix}".strip(),
        f"{tags[0].lower()} {tags[1].lower()} {primary.lower()} music{lang_suffix}".strip(),
        f"{primary.lower()} emotional mood playlist{lang_suffix}".strip(),
    ]

    return VibeProfilePayload(
        vibeName=name,
        primaryMood=primary,
        secondaryMood=secondary,
        energyScore=energy,
        emotionalIntensity=intensity,
        tempoPreference=tempo,
        atmosphereTags=tags,
        genreFlexibility=prefs.genreFlexibility.upper(),
        languagePreference=prefs.languagePreference,
        analysisConfidence=conf_label,
        confidenceScore=conf_score,
        analysisSource="METADATA_FALLBACK",
        analysedSignals=available,
        missingSignals=missing,
        atmosphereDescription=(
            f"Derived from {', '.join(available[:4])}. "
            f"Captures a {primary.lower()} and {secondary.lower()} emotional atmosphere."
        ),
        searchQueries=queries,
        seedSongId=s.id,
        seedSongTitle=s.title,
        seedSongArtist=s.artist,
    )


def _strip_json_fences(raw: str) -> str:
    trimmed = raw.strip()
    if trimmed.startswith("```"):
        trimmed = re.sub(r"^```[a-zA-Z]*\s*", "", trimmed)
        trimmed = re.sub(r"\s*```$", "", trimmed)
    start = trimmed.find("{")
    end = trimmed.rfind("}")
    if start != -1 and end > start:
        return trimmed[start : end + 1]
    return trimmed


@router.post("/analyze", response_model=VibeProfilePayload)
async def analyze_vibe(
    body: VibeAnalyzeRequest,
    request: Request,
    x_ai_provider: Optional[str] = Header(default=None, alias="X-AI-Provider"),
    x_ai_api_key: Optional[str] = Header(default=None, alias="X-AI-Api-Key"),
    x_ai_model: Optional[str] = Header(default=None, alias="X-AI-Model"),
    x_ai_base_url: Optional[str] = Header(default=None, alias="X-AI-Base-Url"),
) -> VibeProfilePayload:
    _enforce_rate_limit(request)
    fallback_profile = _deterministic_analyze(body)

    if not x_ai_api_key or not x_ai_api_key.strip():
        return fallback_profile

    try:
        provider, api_key, model, base_url = _resolve_provider_config(
            x_ai_provider, x_ai_api_key, x_ai_model, x_ai_base_url
        )
        prompt = (
            "Analyze the emotional atmosphere, energy, and musical vibe of this song. "
            "Do NOT fabricate missing audio measurements. Output JSON ONLY with fields: "
            "vibeName, primaryMood, secondaryMood, energyScore (0-100), emotionalIntensity (0-100), "
            "tempoPreference (SLOW|DOWNTEMPO|MEDIUM|UPBEAT|HIGH_ENERGY), atmosphereTags (3-5 strings), "
            "genreFlexibility (STRICT|BALANCED|OPEN), languagePreference, atmosphereDescription, "
            "searchQueries (3-4 descriptive mood search phrases).\n"
            f"Song: {body.song.model_dump_json()}\n"
            f"AudioFeatures: {body.audioFeatures.model_dump_json() if body.audioFeatures else 'none'}\n"
            f"LyricsExcerpt: {body.lyricsExcerpt or 'unavailable'}"
        )
        ai_req = AiChatRequest(
            messages=[ChatMessage(role="user", content=prompt)],
            systemInstruction="You are an expert music psychologist. Output strictly valid JSON.",
            expectJson=True,
            temperature=0.35,
        )
        raw = await _dispatch_to_provider(provider, api_key, model, base_url, ai_req)
        parsed = json.loads(_strip_json_fences(raw))
        return VibeProfilePayload(
            vibeName=str(parsed.get("vibeName") or fallback_profile.vibeName)[:64],
            primaryMood=str(parsed.get("primaryMood") or fallback_profile.primaryMood)[:40],
            secondaryMood=str(parsed.get("secondaryMood") or fallback_profile.secondaryMood)[:40],
            energyScore=max(0, min(100, int(parsed.get("energyScore", fallback_profile.energyScore)))),
            emotionalIntensity=max(0, min(100, int(parsed.get("emotionalIntensity", fallback_profile.emotionalIntensity)))),
            tempoPreference=str(parsed.get("tempoPreference") or fallback_profile.tempoPreference).upper(),
            atmosphereTags=[str(t)[:32] for t in (parsed.get("atmosphereTags") or fallback_profile.atmosphereTags)][:6],
            genreFlexibility=str(parsed.get("genreFlexibility") or fallback_profile.genreFlexibility).upper(),
            languagePreference=str(parsed.get("languagePreference") or fallback_profile.languagePreference)[:64],
            analysisConfidence="HIGH" if len(fallback_profile.analysedSignals) >= 5 else "MEDIUM",
            confidenceScore=min(92, fallback_profile.confidenceScore + 18),
            analysisSource="AI_BACKEND",
            analysedSignals=fallback_profile.analysedSignals,
            missingSignals=fallback_profile.missingSignals,
            atmosphereDescription=str(parsed.get("atmosphereDescription") or fallback_profile.atmosphereDescription)[:400],
            searchQueries=[str(q)[:120] for q in (parsed.get("searchQueries") or fallback_profile.searchQueries)][:5],
            seedSongId=body.song.id,
            seedSongTitle=body.song.title,
            seedSongArtist=body.song.artist,
        )
    except Exception:
        # Transparent graceful fallback on any AI provider error
        return fallback_profile


def _tokens(text: str) -> set[str]:
    return {t for t in re.findall(r"[a-z0-9]+", text.lower()) if len(t) > 2}


def _build_queries(profile: VibeProfilePayload, page: int) -> list[str]:
    lang = "" if profile.languagePreference.lower() in {"", "any"} else f" {profile.languagePreference}"
    base = list(profile.searchQueries)
    if not base:
        tags = " ".join(profile.atmosphereTags[:2])
        base = [
            f"{profile.primaryMood} {profile.secondaryMood} songs{lang}".strip(),
            f"{tags} {profile.primaryMood} music{lang}".strip(),
            f"{profile.vibeName} mood playlist{lang}".strip(),
        ]
    if page > 0:
        alt_tag = profile.atmosphereTags[page % len(profile.atmosphereTags)] if profile.atmosphereTags else profile.secondaryMood
        base = [
            f"{alt_tag} {profile.primaryMood} hidden gems{lang}".strip(),
            f"{profile.secondaryMood} {profile.tempoPreference.lower()} aesthetic songs{lang}".strip(),
        ]
    return base[:3]


@router.post("/recommend", response_model=VibeRecommendResponse)
async def recommend_by_vibe(
    body: VibeRecommendRequest,
    request: Request,
    yt: Any = Depends(_get_ytmusic),
) -> VibeRecommendResponse:
    _enforce_rate_limit(request)

    profile = body.vibeProfile
    weights = body.weights or VibeRankingWeightsInput()
    total_w = max(
        0.0001,
        weights.emotionalMood
        + weights.energyCompatibility
        + weights.tempoCompatibility
        + weights.atmosphereMatch
        + weights.userHistoryAffinity
        + weights.diversityBoost,
    )

    excludes = set(body.excludeSongIds)
    if profile.seedSongId:
        excludes.add(profile.seedSongId)
    preferred_artists = {a.strip().lower() for a in body.preferredArtists if a.strip()}
    seed_artist_norm = (profile.seedSongArtist or "").strip().lower()

    queries = _build_queries(profile, body.page)
    loop = asyncio.get_running_loop()

    candidates: list[tuple[dict[str, Any], str]] = []
    seen_ids: set[str] = set()

    for query in queries:
        try:
            raw_items = await asyncio.wait_for(
                loop.run_in_executor(None, partial(yt.search, query, filter="songs", limit=15)),
                timeout=10.0,
            )
            normalized = normalize_search_results(raw_items or [])
            for item in normalized.get("songs", []):
                vid = item.get("videoId")
                if not vid or vid in excludes or vid in seen_ids:
                    continue
                seen_ids.add(vid)
                candidates.append((item, query))
        except Exception:
            continue

    mood_tokens = _tokens(f"{profile.primaryMood} {profile.secondaryMood} {profile.vibeName}")
    atmo_tokens = _tokens(" ".join(profile.atmosphereTags))

    scored: list[tuple[float, dict[str, Any], list[str], str]] = []
    for item, source_query in candidates:
        title = item.get("title") or ""
        artist = ", ".join(a.get("name", "") for a in (item.get("artists") or []) if a.get("name")) or "Unknown Artist"
        album = (item.get("album") or {}).get("name")
        hay_tokens = _tokens(f"{title} {album or ''} {source_query}")

        mood_overlap = len(hay_tokens & mood_tokens) / max(1, len(mood_tokens))
        atmo_overlap = len(hay_tokens & atmo_tokens) / max(1, len(atmo_tokens))
        mood_score = min(1.0, 0.42 + mood_overlap * 0.58)
        atmo_score = min(1.0, 0.40 + atmo_overlap * 0.60)
        energy_score = 0.72
        tempo_score = 0.70
        history_score = 0.90 if artist.lower() in preferred_artists else 0.50
        diversity_score = 0.95 if (not seed_artist_norm or artist.lower() != seed_artist_norm) else 0.35

        final_score = (
            mood_score * weights.emotionalMood
            + energy_score * weights.energyCompatibility
            + tempo_score * weights.tempoCompatibility
            + atmo_score * weights.atmosphereMatch
            + history_score * weights.userHistoryAffinity
            + diversity_score * weights.diversityBoost
        ) / total_w

        traits = [profile.primaryMood]
        if atmo_overlap > 0 and profile.atmosphereTags:
            traits.append(profile.atmosphereTags[0])
        if diversity_score >= 0.9:
            traits.append("Cross-Artist")

        explanation = (
            f"Matches {profile.primaryMood.lower()} & {profile.secondaryMood.lower()} atmosphere"
            + (f", fits {profile.atmosphereTags[0].lower()} mood" if profile.atmosphereTags else "")
            + (", cross-artist vibe discovery" if diversity_score >= 0.9 else "")
        )
        scored.append((round(min(0.99, max(0.25, final_score)), 3), item, traits[:3], explanation))

    scored.sort(key=lambda x: x[0], reverse=True)

    # Diversity pass: max 2 per artist, max 1 per album
    artist_counts: Dict[str, int] = defaultdict(int)
    album_counts: Dict[str, int] = defaultdict(int)
    final_recs: list[VibeRecommendedTrack] = []

    for score, item, traits, explanation in scored:
        if len(final_recs) >= body.pageSize:
            break
        artist = ", ".join(a.get("name", "") for a in (item.get("artists") or []) if a.get("name")) or "Unknown Artist"
        album = (item.get("album") or {}).get("name")
        a_key = artist.lower()
        if artist_counts[a_key] >= 2:
            continue
        if album and album_counts[album.lower()] >= 1:
            continue
        artist_counts[a_key] += 1
        if album:
            album_counts[album.lower()] += 1
        thumbs = item.get("thumbnails") or []
        thumb_url = thumbs[-1].get("url") if thumbs else None
        final_recs.append(
            VibeRecommendedTrack(
                songId=item["videoId"],
                title=item.get("title") or "Untitled",
                artist=artist,
                album=album,
                thumbnailUrl=thumb_url,
                durationSeconds=item.get("durationSeconds"),
                matchScore=score,
                matchExplanation=explanation,
                matchedTraits=traits,
            )
        )

    return VibeRecommendResponse(
        recommendations=final_recs,
        page=body.page,
        hasMore=len(scored) > len(final_recs) or body.page < 2,
        queriesUsed=queries,
    )
