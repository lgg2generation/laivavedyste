"""FR-15: no audio capture code in learnApp; speech only in AndroidSpeechInput.kt; no audio libraries."""

import importlib.util
import pathlib

import pytest

_SCRIPT = pathlib.Path(__file__).resolve().parents[1] / "check_no_audio_capture.py"
_spec = importlib.util.spec_from_file_location("check_no_audio_capture", _SCRIPT)
assert _spec is not None and _spec.loader is not None
check_no_audio_capture = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(check_no_audio_capture)
main = check_no_audio_capture.main

_REPO = pathlib.Path(__file__).resolve().parents[2]
_SPEECH_DIR = ("androidMain", "kotlin", "lt", "ekdev", "learnunlock", "speech")


def _folder(tmp_path: pathlib.Path, rel: tuple[str, ...], name: str, source: str) -> pathlib.Path:
    src = tmp_path / "src"
    folder = src.joinpath(*rel)
    folder.mkdir(parents=True)
    (folder / name).write_text("package x\n\n" + source + "\n", encoding="utf-8")
    return src


@pytest.mark.parametrize(
    ("name", "source", "word"),
    [
        ("Rec.kt", "val r = MediaRecorder()", "MediaRecorder"),
        ("Rec.kt", "val a = AudioRecord(source, rate, ch, fmt, size)", "AudioRecord"),
        ("Rec.kt", "intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, pfd)", "EXTRA_AUDIO_SOURCE"),
        ("Rec.kt", 'putExtra("android.speech.extra.EXTRA_AUDIO_INJECT_SOURCE", x)', "EXTRA_AUDIO_INJECT_SOURCE"),
        ("build.gradle.kts", "// MediaRecorder helper", "MediaRecorder"),
        ("rec.xml", "<service android:name=\".AudioRecordService\" />", "AudioRecord"),
        # Even in the one speech file: the network-capable recognizer is banned.
        ("AndroidSpeechInput.kt", "val r = SpeechRecognizer.createSpeechRecognizer(context)", "createSpeechRecognizer"),
    ],
)
def test_fr15_audio_capture_fails_everywhere(
    tmp_path: pathlib.Path, capsys: pytest.CaptureFixture[str], name: str, source: str, word: str
) -> None:
    src = _folder(tmp_path, _SPEECH_DIR, name, source)

    assert main([str(src)]) == 1

    out = capsys.readouterr().out
    assert f"{name},line=3" in out
    assert word in out


@pytest.mark.parametrize(
    ("source", "word"),
    [
        ("val r = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)", "SpeechRecognizer"),
        ("val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)", "RecognizerIntent"),
        ("val i = Intent(RecognizerIntent.ACTION_VOICE_SEARCH_HANDS_FREE)", "ACTION_VOICE_SEARCH_HANDS_FREE"),
        ('val i = Intent("android.speech.action.ACTION_WEB_SEARCH")', "ACTION_WEB_SEARCH"),
    ],
)
def test_fr15_speech_outside_the_speech_file_fails(
    tmp_path: pathlib.Path, capsys: pytest.CaptureFixture[str], source: str, word: str
) -> None:
    src = _folder(tmp_path, ("commonMain", "kotlin", "lt", "ekdev", "learnunlock", "ui"), "Card.kt", source)

    assert main([str(src)]) == 1

    out = capsys.readouterr().out
    assert "Card.kt,line=3" in out
    assert word in out


def test_fr15_speech_in_a_copy_with_another_name_fails(tmp_path: pathlib.Path) -> None:
    src = _folder(tmp_path, _SPEECH_DIR, "OtherSpeech.kt", "SpeechRecognizer.createOnDeviceSpeechRecognizer(c)")

    assert main([str(src)]) == 1


def test_fr15_on_device_speech_in_the_speech_file_passes(tmp_path: pathlib.Path) -> None:
    src = _folder(
        tmp_path,
        _SPEECH_DIR,
        "AndroidSpeechInput.kt",
        "val r = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)\n"
        "val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)\n"
        "launcher.launch(Manifest.permission.RECORD_AUDIO)",
    )

    assert main([str(src)]) == 0


@pytest.mark.parametrize(
    ("line", "lib"),
    [
        ('implementation("com.alphacephei:vosk-android:0.3.47")', "vosk"),
        ('whisper = { module = "io.github.ggerganov:whisper-android", version = "1.0" }', "whisper"),
        ('implementation("edu.cmu.sphinx:pocketsphinx-android:5prealpha")', "pocketsphinx"),
        ('porcupine = { module = "ai.picovoice:porcupine-android", version = "3.0.0" }', "picovoice"),
        ('implementation("com.google.cloud:google-cloud-speech:4.0.0")', "google cloud speech"),
        ('implementation("com.microsoft.cognitiveservices.speech:client-sdk:1.34.0")', "azure speech"),
    ],
)
def test_fr15_audio_libraries_in_build_files_fail(
    tmp_path: pathlib.Path, capsys: pytest.CaptureFixture[str], line: str, lib: str
) -> None:
    src = _folder(tmp_path, ("commonMain",), "A.kt", "val a = 1")
    build = tmp_path / "libs.versions.toml"
    build.write_text("[libraries]\n" + line + "\n", encoding="utf-8")

    assert main([str(src), "--build", str(build)]) == 1

    out = capsys.readouterr().out
    assert "libs.versions.toml,line=2" in out
    assert lib in out


def test_fr15_missing_folder_or_build_file_fails(tmp_path: pathlib.Path, capsys: pytest.CaptureFixture[str]) -> None:
    assert main([str(tmp_path / "nope")]) == 1
    assert "does not exist" in capsys.readouterr().out
    src = _folder(tmp_path, ("commonMain",), "A.kt", "val a = 1")
    assert main([str(src), "--build", str(tmp_path / "missing.toml")]) == 1
    assert "does not exist" in capsys.readouterr().out


def test_fr15_the_app_has_no_audio_capture() -> None:
    assert (
        main(
            [
                str(_REPO / "learnApp" / "src"),
                "--build",
                str(_REPO / "learnApp" / "build.gradle.kts"),
                "--build",
                str(_REPO / "gradle" / "libs.versions.toml"),
            ]
        )
        == 0
    )
