"""NFR-05: CI turns Gradle build logs into ::error annotations."""

import importlib.util
import pathlib

_SCRIPT = pathlib.Path(__file__).resolve().parents[1] / "gradle_annotations.py"
_spec = importlib.util.spec_from_file_location("gradle_annotations", _SCRIPT)
assert _spec is not None and _spec.loader is not None
gradle_annotations = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(gradle_annotations)
annotations = gradle_annotations.annotations

WS = "/home/runner/work/laivavedyste/laivavedyste"


def test_nfr05_kotlin_compile_error() -> None:
    log = (
        "> Task :learnApp:compileDebugKotlinAndroid FAILED\n"
        f"e: file://{WS}/learnApp/src/X.kt:12:5 Unresolved reference: foo\n"
    )
    assert annotations(log, WS) == [
        "::error file=learnApp/src/X.kt,line=12,col=5::Unresolved reference: foo"
    ]


def test_nfr05_kotlin_compile_error_without_scheme_or_column() -> None:
    log = f"e: {WS}/learnApp/src/Y.kt:3 Expecting ')'\n"
    assert annotations(log, WS) == ["::error file=learnApp/src/Y.kt,line=3::Expecting ')'"]


def test_nfr05_kotlin_warnings_are_ignored() -> None:
    log = f"w: file://{WS}/learnApp/src/X.kt:1:1 Parameter 'x' is never used\n"
    assert annotations(log, WS) == []


def test_nfr05_failing_test() -> None:
    log = (
        "> Task :learnApp:testDebugUnitTest\n"
        "\n"
        "GreetingTest > nfr04_morning FAILED\n"
        "    java.lang.AssertionError: Expected <Good morning>, actual <Good evening>.\n"
        "        at kotlin.test.DefaultAsserter.fail(DefaultAsserter.kt:16)\n"
        "\n"
        "1 test completed, 1 failed\n"
    )
    result = annotations(log, WS)
    assert len(result) == 1
    line = result[0]
    assert line.startswith("::error")
    assert "GreetingTest > nfr04_morning" in line
    assert "java.lang.AssertionError: Expected <Good morning>, actual <Good evening>." in line
    assert "DefaultAsserter" not in line


def test_nfr05_gradle_failure() -> None:
    log = (
        "FAILURE: Build failed with an exception.\n"
        "\n"
        "* What went wrong:\n"
        "Execution failed for task ':learnApp:compileDebugKotlinAndroid'.\n"
        "> A failure occurred while executing KotlinCompileDaemon\n"
        "   > Compilation error. See log for more details\n"
        "\n"
        "* Try:\n"
        "> Run with --stacktrace option to get the stack trace.\n"
    )
    assert annotations(log, WS) == [
        "::error title=Gradle failure::"
        "Execution failed for task ':learnApp:compileDebugKotlinAndroid'.%0A"
        "> A failure occurred while executing KotlinCompileDaemon%0A"
        "   > Compilation error. See log for more details"
    ]


def test_nfr05_gradle_failure_strips_workspace_and_handles_several_blocks() -> None:
    log = (
        "FAILURE: Build completed with 2 failures.\n"
        "\n"
        "1: Task failed with an exception.\n"
        "-----------\n"
        "* Where:\n"
        f"Build file '{WS}/learnApp/build.gradle.kts' line: 7\n"
        "\n"
        "* What went wrong:\n"
        f"Script compilation error in {WS}/learnApp/build.gradle.kts\n"
        "\n"
        "* Try:\n"
        "> Run with --info.\n"
        "==============\n"
        "\n"
        "2: Task failed with an exception.\n"
        "-----------\n"
        "* What went wrong:\n"
        "Second problem\n"
        "* Try:\n"
    )
    assert annotations(log, WS) == [
        "::error title=Gradle failure::Script compilation error in learnApp/build.gradle.kts",
        "::error title=Gradle failure::Second problem",
    ]


def test_nfr05_clean_log() -> None:
    log = (
        "> Task :learnApp:assembleDebug\n"
        "\n"
        "BUILD SUCCESSFUL in 1m 2s\n"
        "42 actionable tasks: 42 executed\n"
    )
    assert annotations(log, WS) == []


def test_nfr05_order_compile_then_tests_then_gradle() -> None:
    log = (
        "* What went wrong:\n"
        "Boom\n"
        "\n"
        "* Try:\n"
        "GreetingTest > nfr04_evening FAILED\n"
        "    java.lang.IllegalStateException: nope\n"
        f"e: file://{WS}/a/B.kt:1:2 Bad\n"
    )
    result = annotations(log, WS)
    assert len(result) == 3
    assert result[0].startswith("::error file=a/B.kt")
    assert "nfr04_evening" in result[1]
    assert result[2].endswith("::Boom")


def test_nfr05_message_specials_are_encoded() -> None:
    log = f"e: file://{WS}/a/B.kt:1:2 50% done\r\n"
    assert annotations(log, WS) == ["::error file=a/B.kt,line=1,col=2::50%25 done"]


def test_nfr05_kotlin_error_without_file() -> None:
    log = "e: java.lang.OutOfMemoryError: Java heap space\n"
    assert annotations(log, WS) == [
        "::error title=Kotlin error::java.lang.OutOfMemoryError: Java heap space"
    ]


def test_nfr05_kts_compile_error_with_colon_after_column() -> None:
    log = f"e: file://{WS}/learnApp/build.gradle.kts:7:5: Unresolved reference: foo\n"
    assert annotations(log, WS) == [
        "::error file=learnApp/build.gradle.kts,line=7,col=5::Unresolved reference: foo"
    ]


def test_nfr05_gradle_failure_keeps_blank_lines_inside_block() -> None:
    log = (
        "FAILURE: Build failed with an exception.\n"
        "\n"
        "* Where:\n"
        f"Build file '{WS}/learnApp/build.gradle.kts' line: 7\n"
        "\n"
        "* What went wrong:\n"
        "Script compilation error:\n"
        "\n"
        "  Line 07:     foo()\n"
        "               ^ Unresolved reference: foo\n"
        "\n"
        "1 error\n"
        "\n"
        "* Try:\n"
        "> Run with --stacktrace option to get the stack trace.\n"
        "\n"
        "BUILD FAILED in 12s\n"
    )
    assert annotations(log, WS) == [
        "::error title=Gradle failure::Script compilation error:%0A"
        "%0A"
        "  Line 07:     foo()%0A"
        "               ^ Unresolved reference: foo%0A"
        "%0A"
        "1 error"
    ]


def test_nfr05_gradle_failure_ends_at_build_failed() -> None:
    log = "* What went wrong:\nBoom\n\nBUILD FAILED in 3s\n"
    assert annotations(log, WS) == ["::error title=Gradle failure::Boom"]


def test_nfr05_gradle_failure_blocks_without_try_section() -> None:
    log = (
        "1: Task failed with an exception.\n"
        "-----------\n"
        "* What went wrong:\n"
        "First\n"
        "\n"
        "==============\n"
        "\n"
        "2: Task failed with an exception.\n"
        "-----------\n"
        "* What went wrong:\n"
        "Second\n"
        "\n"
        "==============\n"
    )
    assert annotations(log, WS) == [
        "::error title=Gradle failure::First",
        "::error title=Gradle failure::Second",
    ]
