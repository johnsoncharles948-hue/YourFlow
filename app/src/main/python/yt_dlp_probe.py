import os
import yt_dlp

# CC0-licensed audio hosted by Wikimedia Commons.
SAMPLE_URL = "https://upload.wikimedia.org/wikipedia/commons/8/89/Thoughtness.ogg"

def download_sample(output_dir):
    os.makedirs(output_dir, exist_ok=True)
    options = {
        "outtmpl": os.path.join(output_dir, "yt-dlp-proof.%(ext)s"),
        "quiet": True,
        "no_warnings": True,
        "noplaylist": True,
        "force_generic_extractor": True,
        "overwrites": True,
    }
    with yt_dlp.YoutubeDL(options) as downloader:
        info = downloader.extract_info(SAMPLE_URL, download=True)
        path = downloader.prepare_filename(info)
    if not os.path.isfile(path) or os.path.getsize(path) <= 1024:
        raise RuntimeError("yt-dlp terminou sem produzir um arquivo de áudio válido.")
    return path
