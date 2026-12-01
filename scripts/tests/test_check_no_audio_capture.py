"""FR-15: no audio capture code in learnApp."""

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


def _folder(tmp_path: pathlib.Path, name: str, source: str) -> pathlib.Path:
    src = tmp_path / "src"
    (src / "androidMain" / "speech").mkdir(parents=True)
    (src / "androidMain" / "speech" / name).write_text("package x\n\n" + source + "\n", encoding="utf-8")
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
    ],
)
def test_fr15_audio_capture_fails(
    tmp_path: pathlib.Path, capsys: pytest.CaptureFixture[str], name: str, source: str, word: str
) -> None:
    src = _folder(tmp_path, name, source)

    assert main([str(src)]) == 1

    out = capsys.readouterr().out
    assert f"{name},line=3" in out
    assert word in out


def test_fr15_missing_folder_fails(tmp_path: pathlib.Path, capsys: pytest.CaptureFixture[str]) -> None:
    assert main([str(tmp_path / "nope")]) == 1
    assert "does not exist" in capsys.readouterr().out


def test_fr15_speech_text_only_passes(tmp_path: pathlib.Path) -> None:
    src = _folder(
        tmp_path,
        "Speech.kt",
        "val r = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)\n"
        "launcher.launch(Manifest.permission.RECORD_AUDIO)",
    )

    assert main([str(src)]) == 0


def test_fr15_the_app_has_no_audio_capture() -> None:
    assert main([str(_REPO / "learnApp" / "src")]) == 0
