# Agent & Developer Guide

This document lists the exact local pre-commit, lint, and test commands that match `.github/workflows/ci.yml`.

## Pre-commit Setup

Install `pre-commit` and enable the repository hooks so `clang-format`, `ruff`, and `shellcheck` run automatically before every commit:

```bash
python3 -m pip install pre-commit
pre-commit install
```

Run all configured hooks across the entire repository:

```bash
pre-commit run --all-files
```

## Lint Checks (Matching CI `lint` Job)

CI installs the following pinned versions:
- `clang-format==18.1.8`
- `ruff==0.17.6`
- `shellcheck-py==0.10.0.1`

Install them locally if you want to invoke the linters directly:

```bash
python3 -m pip install clang-format==18.1.8 ruff==0.17.6 shellcheck-py==0.10.0.1
```

Run the exact CI lint commands from the repository root:

```bash
# C++ formatting (strict check against .clang-format)
find app core data tests -type f \( -name '*.cc' -o -name '*.h' \) -print0 \
  | xargs -0 clang-format --dry-run --Werror --style=file

# Python static lint
ruff check scripts/ tests/

# Shell static lint
shellcheck -x scripts/*.sh
```

To auto-format C++ files in place:

```bash
find app core data tests -type f \( -name '*.cc' -o -name '*.h' \) -print0 \
  | xargs -0 clang-format -i --style=file
```

## Unit Tests & Consistency Checks (Matching CI `build-android-and-linux` Job)

```bash
# Python unit tests
python3 -m unittest discover -s tests -p "test_*.py"

# Holiday config generation consistency
python3 scripts/generate_holiday_config.py --year 2026 -o core/src/assets/holidays_2026.json
python3 scripts/generate_holiday_config.py --year 2027 -o core/src/assets/holidays_2027.json
python3 scripts/generate_holiday_config.py --baseline -o app/res/raw/statutory_holidays_baseline.json
git diff --exit-code core/src/assets/holidays_2026.json core/src/assets/holidays_2027.json app/res/raw/statutory_holidays_baseline.json

# Java policy unit tests (requires JDK 17 via JAVA_HOME)
bash scripts/test_java.sh

# Bazel C++ unit tests (requires Bazelisk / Bazel matching .bazelversion and JAVA_HOME set to JDK 17)
bazel test --keep_going --action_env=JAVA_HOME="${JAVA_HOME}" //...
```
