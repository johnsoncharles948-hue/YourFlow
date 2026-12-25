import glob
import json
import os
from urllib.parse import urlparse
import yt_dlp


def _is_youtube_url(url):
    try:
        parsed = urlparse((url or "").strip())
        host = (parsed.hostname or "").lower().rstrip(".")
        allowed_hosts = {
            "youtu.be",
            "youtube.com",
            "www.youtube.com",
            "m.youtube.com",
            "music.youtube.com",
        }
        return (
            parsed.scheme.lower() == "https"
            and host in allowed_hosts
            and parsed.username is None
            and parsed.password is None
            and parsed.port in (None, 443)
        )
    except (TypeError, ValueError):
        return False


def read_playlist(url):
    if not _is_youtube_url(url):
        raise ValueError("Cole um link do YouTube.")
    options = {
        "extract_flat": "in_playlist",
        "skip_download": True,
        "quiet": True,
        "no_warnings": True,
        "ignoreerrors": True,
        "noplaylist": False,
        "playlistend": 300,
        "socket_timeout": 15,
        "retries": 2,
        "extractor_retries": 1,
    }
    with yt_dlp.YoutubeDL(options) as ydl:
        info = ydl.extract_info(url, download=False)
    if not info:
        raise RuntimeError("Não foi possível ler a playlist. Verifique o link e tente novamente.")
    entries = []
    for item in (info.get("entries") or []):
        if not item:
            continue
        video_id = item.get("id")
        if not video_id:
            continue
        entries.append({
            "id": str(video_id),
            "title": item.get("title") or "Faixa sem título",
            "artist": item.get("artist") or item.get("uploader") or item.get("channel") or "Artista desconhecido",
            "duration": item.get("duration") or 0,
            "url": "https://www.youtube.com/watch?v=" + str(video_id),
            "thumbnail": item.get("thumbnail") or "",
        })
    return json.dumps({
        "title": info.get("title") or "Playlist do YouTube",
        "uploader": info.get("uploader") or info.get("channel") or "",
        "thumbnail": info.get("thumbnail") or "",
        "count": len(entries),
        "entries": entries,
    }, ensure_ascii=False)


def download_audio(video_url, output_dir):
    if not _is_youtube_url(video_url):
        raise ValueError("O endereço da faixa não é do YouTube.")
    os.makedirs(output_dir, exist_ok=True)
    options = {
        "format": "bestaudio/best",
        "outtmpl": os.path.join(output_dir, "yourflow_%(id)s.%(ext)s"),
        "noplaylist": True,
        "socket_timeout": 15,
        "retries": 2,
        "extractor_retries": 1,
        "quiet": True,
        "no_warnings": True,
        "overwrites": True,
        # A URL recebida é a de um vídeo individual (watch?v=ID), nunca a URL da playlist.
        # O yt-dlp extrai e grava a miniatura pertencente a esse vídeo.
        "writethumbnail": True,
    }
    with yt_dlp.YoutubeDL(options) as ydl:
        info = ydl.extract_info(video_url, download=True)
        path = ydl.prepare_filename(info)
    if not os.path.isfile(path) or os.path.getsize(path) <= 1024:
        raise RuntimeError("O yt-dlp não produziu um arquivo de áudio válido.")

    base = os.path.splitext(path)[0]
    image_extensions = (".jpg", ".jpeg", ".png", ".webp")
    images = [
        p for p in glob.glob(base + ".*")
        if p != path and os.path.splitext(p)[1].lower() in image_extensions
    ]
    thumb = images[0] if images else ""

    title = info.get("track") or info.get("title") or "Faixa sem título"
    artist = (
        info.get("artist") or info.get("artists") or info.get("creator")
        or info.get("uploader") or info.get("channel") or "Artista desconhecido"
    )
    if isinstance(artist, list):
        artist = ", ".join(str(x) for x in artist)

    # Não usar o nome da playlist como álbum de fallback: isso faz alguns
    # leitores agruparem todas as faixas e exibirem a mesma capa do álbum.
    # Quando não há álbum real, cria um agrupamento exclusivo por faixa.
    album = info.get("album") or ("YourFlow - " + title)

    metadata = {
        "path": path,
        "thumbnail_path": thumb,
        "title": title,
        "artist": artist,
        "album": album,
        "thumbnail": info.get("thumbnail") or "",
        "duration": info.get("duration") or 0,
    }
    return json.dumps(metadata, ensure_ascii=False)
