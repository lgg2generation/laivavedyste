#!/usr/bin/env python3
"""FR-15 guard: learnApp never captures or stores audio. Stdlib only.

Explain-back speech is recognized by Android's on-device recognizer, which hands the
app text only. Under the scanned folder, every ``.kt``, ``.kts`` and ``.xml`` file
(comments included) fails on:

1. ``MediaRecorder``, ``AudioRecord``, ``EXTRA_AUDIO_SOURCE``,
   ``EXTRA_AUDIO_INJECT_SOURCE`` or ``createSpeechRecognizer`` (the recognizer that may
   send audio to a server), anywhere;
2. ``SpeechRecognizer``, ``RecognizerIntent``, ``ACTION_VOICE_SEARCH_HANDS_FREE`` or
   ``ACTION_WEB_SEARCH`` in any file other than
   ``androidMain/kotlin/lt/ekdev/learnunlock/speech/AndroidSpeechInput.kt`` (the one
   place that may start recognition).

Each build file given with ``--build`` (by default ``learnApp/build.gradle.kts`` and
``gradle/libs.versions.toml``) fails on a known audio-capture or speech library
coordinate (Vosk, Whisper, PocketSphinx, Picovoice, cloud speech SDKs, ...): a new
audio or speech dependency needs a security review and a change of this list.

Usage: check_no_audio_capture.py [src_dir] [--build FILE ...]
With no arguments: learnApp/src and the two default build files. Prints ``::error``
annotations (file, line, word) and exits 1 on any finding or a missing folder or file.
"""

from __future__ import annotations

import pathlib
import re
import sys

DEFAULT_SRC = "learnApp/src"
DEFAULT_BUILD = ("learnApp/build.gradle.kts", "gradle/libs.versions.toml")
SUFFIXES = (".kt", ".kts", ".xml")
SPEECH_FILE = pathlib.PurePosixPath("androidMain/kotlin/lt/ekdev/learnunlock/speech/AndroidSpeechInput.kt")


def _word(word: str) -> re.Pattern[str]:
    return re.compile(rf"(?<![A-Za-z0-9_]){re.escape(word)}")


_BANNED: list[tuple[str, re.Pattern[str]]] = [
    (w, _word(w))
    for w in ("MediaRecorder", "AudioRecord", "EXTRA_AUDIO_SOURCE", "EXTRA_AUDIO_INJECT_SOURCE", "createSpeechRecognizer")
]
# Also inside longer names (android.speech.extra.EXTRA_AUDIO_SOURCE, AudioRecorder).
_BANNED_ANYWHERE: list[tuple[str, re.Pattern[str]]] = [
    (w, re.compile(re.escape(w))) for w in ("MediaRecorder", "AudioRecord", "EXTRA_AUDIO_SOURCE", "EXTRA_AUDIO_INJECT_SOURCE")
]
_SPEECH_ONLY: list[tuple[str, re.Pattern[str]]] = [
    (w, re.compile(re.escape(w)))
    for w in ("SpeechRecognizer", "RecognizerIntent", "ACTION_VOICE_SEARCH_HANDS_FREE", "ACTION_WEB_SEARCH")
]
_LIBRARIES: list[tuple[str, re.Pattern[str]]] = [
    (name, re.compile(pattern, re.IGNORECASE))
    for name, pattern in (
        ("vosk", r"vosk|alphacephei"),
        ("whisper", r"whisper"),
        ("pocketsphinx", r"pocketsphinx|cmusphinx|sphinx4"),
        ("picovoice", r"picovoice|porcupine|rhino-android|cheetah-android|leopard-android"),
        ("deepspeech", r"deepspeech|coqui"),
        ("kaldi", r"kaldi"),
        ("sherpa-onnx", r"sherpa"),
        ("google cloud speech", r"google-cloud-speech|cloud\.speech|com\.google\.cloud:.*speech"),
        ("azure speech", r"cognitiveservices\.speech|microsoft\.cognitiveservices"),
        ("aws transcribe", r"transcribe"),
        ("deepgram", r"deepgram"),
        ("assemblyai", r"assemblyai"),
        ("speech SDK", r"speech-sdk|speechsdk|speech-to-text|speechtotext"),
        ("audio recorder library", r"audio-?recorder|omrecorder|androidaudiorecorder"),
    )
]


def find_source(source: str, rel: pathlib.PurePath) -> list[tuple[int, str]]:
    """Return ``(line, word)`` for each forbidden word in a source file at ``rel`` (relative to the scanned folder)."""
    speech_ok = pathlib.PurePosixPath(*rel.parts) == SPEECH_FILE
    found: set[tuple[int, str]] = set()
    for number, line in enumerate(source.splitlines(), start=1):
        for word, pattern in _BANNED + _BANNED_ANYWHERE:
            if pattern.search(line):
                found.add((number, word))
        if not speech_ok:
            for word, pattern in _SPEECH_ONLY:
                # createOnDeviceSpeechRecognizer contains SpeechRecognizer: still restricted.
                if pattern.search(line):
                    found.add((number, word))
    return sorted(found)


def find_libraries(source: str) -> list[tuple[int, str]]:
    """Return ``(line, library)`` for each audio/speech library coordinate in a build file."""
    found: list[tuple[int, str]] = []
    for number, line in enumerate(source.splitlines(), start=1):
        for name, pattern in _LIBRARIES:
            if pattern.search(line):
                found.append((number, name))
    return found


def _read(path: pathlib.Path) -> str:
    return path.read_text(encoding="utf-8", errors="replace")


def main(argv: list[str]) -> int:
    args = list(argv)
    builds: list[str] = []
    while "--build" in args:
        i = args.index("--build")
        if i + 1 >= len(args):
            print("::error title=Audio capture check::--build needs a file")
            return 1
        builds.append(args[i + 1])
        del args[i : i + 2]
    if not argv:
        builds = list(DEFAULT_BUILD)
    src = pathlib.Path(args[0] if args else DEFAULT_SRC)
    if not src.is_dir():
        print(f"::error title=Audio capture check::folder {src} does not exist (FR-15)")
        return 1
    status = 0
    count = 0
    for path in sorted(p for p in src.rglob("*") if p.is_file() and p.suffix in SUFFIXES):
        count += 1
        for line, word in find_source(_read(path), path.relative_to(src)):
            print(
                f"::error file={path},line={line}::{word}: the app must not capture or store audio; speech is "
                "recognized on the device only, in speech/AndroidSpeechInput.kt (FR-15)"
            )
            status = 1
    for name in builds:
        build = pathlib.Path(name)
        if not build.is_file():
            print(f"::error title=Audio capture check::build file {build} does not exist (FR-15)")
            status = 1
            continue
        for line, lib in find_libraries(_read(build)):
            print(
                f"::error file={build},line={line}::{lib}: audio or speech library; a new audio or speech "
                "dependency needs a security review (FR-15)"
            )
            status = 1
    if status == 0:
        print(f"OK: no audio capture in {count} files under {src} and {len(builds)} build files")
    return status


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
