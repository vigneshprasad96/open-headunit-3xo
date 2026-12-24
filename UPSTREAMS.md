# Upstreams

Open Headunit 3XO is built on two projects. It keeps their history so their fixes can be merged in.

This repository is [vigneshprasad96/open-headunit-3xo](https://github.com/vigneshprasad96/open-headunit-3xo),
a GitHub fork of Open Headunit. The app lives on the default branch, `3xo`; the fork's `main` only
follows Open Headunit's `main` (GitHub's "Sync fork" button), so the two can be compared at any time.

| Project | What it gives this app | How it is included | Last merged |
|---|---|---|---|
| [Open Headunit](https://github.com/andreknieriem/open-headunit) (GPL-3.0) | Android Auto, the app itself | Git history (`upstream` remote) | `f9a72d48` (2026-10-24) |
| [DiPlay](https://github.com/shihabal3amri/DiPlay) (GPL-3.0) | The CarPlay engine (`carplay/engine` = DiPlay `shared/`, `carplay/ui` = DiPlay `common/`) | Copied in, with Open Headunit 3XO changes | `1586afea` (0.2.23, 2026-12-22) |

`.github/workflows/upstream-watch.yml` checks both every Monday and opens an issue when either has moved on.

## Merging Open Headunit

```sh
git remote add upstream https://github.com/andreknieriem/open-headunit.git   # once
git fetch upstream
git merge upstream/main          # resolve, build, test in the car
```

## Merging DiPlay

DiPlay is copied in rather than merged, so its changes come in as a patch:

```sh
git clone --filter=blob:none https://github.com/shihabal3amri/DiPlay.git ../DiPlay   # once
cd ../DiPlay && git pull
git diff --binary --relative=shared/ <last-merged> HEAD -- shared/src/main > /tmp/shared.patch
git diff --binary --relative=common/ <last-merged> HEAD -- common/src/main > /tmp/common.patch
cd -
git apply --3way --directory=carplay/engine /tmp/shared.patch
git apply --3way --directory=carplay/ui /tmp/common.patch
```

Files Open Headunit 3XO changed may not apply. For each, a three-way merge with DiPlay's old and new
copies works: `git merge-file <ours> <diplay-old> <diplay-new>`. In 2026-12 that was
`AndroidMediaSink.kt`, `MicrophoneUplink.kt`, `CarPlayController.kt`, `CarPlayHostActivity.kt` and
`AirPlayPersistence.kt`. Then record the new commit in `.github/upstreams.txt`.
