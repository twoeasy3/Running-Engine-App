# Running Engine

An Android running companion that turns your effort into a video-game engine: the harder you
work, the higher it revs, and it shifts up through an **endless** gearbox. Surge and you can fire
**nitro**, Asphalt-style. It plays on top of your music and gets out of the way of voice prompts.

## Features

- **GPS speed tracking** (fused location, 1 Hz, Doppler speed, dropout handling) in a foreground
  service, so it keeps going with the screen off.
- **Optional heart rate** from any standard Bluetooth LE HR sensor.
- **Relative, calculated effort** (see below) that changes over the course of a run.
- **Engine sound** from your own recordings: several RPM loops cross-faded and pitch-shifted in
  real time, plus shift, downshift, backfire and nitro one-shots. There is a built-in synthesized
  V8, so it works before you add your own sounds.
- **Endless gears**: each gear is a slow RPM sweep ending in an upshift, and they never run out
  (gear 47, gear 112...). Holding a steady pace upshifts about **once a minute** (adjustable; a bit
  sooner when working harder). Speeding up and nitro rip through gears in seconds. Slowing down
  takes **at most two downshifts**, never unwinding the whole stack, and stopping resets to 1st
  with one blip, ready to launch again.
- **Nitro**: a tank that fills as you run. Fire it with the NOS button, automatically when you
  surge, or both. Firing a completely full tank gives a stronger **Shockwave**. Nitro sounds can
  come from the engine folder, from a shared nitro pack, or from the built-in synth.
- **Test drive**: hear and tune everything from the sofa, using a speed slider.

## How effort works

Effort is about 0% standing, 45% at your easy pace, 80% at threshold, and 100%+ flat out. It is made of:

1. **Pace effort**: your speed placed on a curve anchored at *your* easy and threshold paces (Settings).
2. **Heart-rate effort** (optional): % of heart-rate reserve (Karvonen), blended in by a weight you choose.
3. **Fatigue**: the same pace counts as harder later in the run (configurable drift per hour).
   Running faster than threshold drains an "anaerobic reserve" (like W′ balance) that pushes effort up
   until you recover below threshold.
4. **Surge**: how much faster you are going than your own recent baseline (which adapts over about
   1.5 min). Any pick-up revs the engine, whatever your absolute pace, and it fades as you settle.
   After a stop the baseline adapts quickly, so pulling away is a short launch, not a long surge.

## Playing nicely with Garmin and music

- The app **never requests audio focus**, so music keeps playing (the engine mixes on top), and a
  coach or Garmin Connect voice prompt is never blocked or paused.
- It watches other apps' playback and **lowers itself** during voice prompts and notifications
  (adjustable), sits under music at a level you choose, and goes silent during calls.
- It creates **no media session**, so your watch's or headphones' music controls keep going to
  your music app.
- Garmin HR and lap alerts on the watch are untouched. For HR, use a strap that allows two BLE
  connections (e.g. HRM-Pro, HRM-Dual, Polar H10), or turn on "Broadcast Heart Rate" on the watch.

## Adding your engine sounds

Engines tab → **Import folder**, then pick a folder like this (wav, ogg, mp3, m4a, flac...):

```
my-engine/
  loop_1500.ogg     steady loop recorded at 1500 rpm   (the RPM number in the name is what matters)
  loop_4000.ogg     more loops at other RPMs: as many as you like
  loop_7000.ogg
  shift.wav         upshift (gear change / blow-off)            optional
  downshift.wav     downshift blip                              optional
  backfire.wav      pops after some upshifts                    optional
  nitro_start.wav   nitro lit                                   optional
  nitro_loop.wav    while nitro burns (looped)                  optional
  nitro_end.wav     nitro runs out                              optional
  shockwave.wav     full-tank nitro                             optional
  engine.json       optional overrides
```

- Only one loop is required (**Single loop** imports one file). It is pitch-shifted across the RPM
  range. Several loops sound much better: the app cross-fades between them by RPM.
- Loops are made seamless automatically with a short cross-fade, but steady, clean recordings work best.
- Synonyms are recognised: `upshift`, `blip`, `pop`, `nos_on`, `nos`, `nos_off`, `nitro_perfect`...
- `engine.json` (all keys optional):

```json
{
  "name": "Track V10",
  "idleRpm": 1000,
  "redlineRpm": 8500,
  "volume": 1.0,
  "refRpm": 3500,
  "layers": [ { "file": "low.ogg", "rpm": 2500 }, { "file": "high.ogg", "rpm": 6500 } ],
  "shiftUp": "gear.wav", "shiftDown": "blip.wav", "backfire": "pops.wav",
  "nitroStart": "n2o_in.wav", "nitroLoop": "n2o.wav", "nitroEnd": "n2o_out.wav", "shockwave": "boom.wav"
}
```

A separate **nitro sound pack** folder (Engines tab) supplies nitro sounds to every engine that
doesn't have its own.

## Building

Each push is built by GitHub Actions (`.github/workflows/android.yml`): unit tests, then a
debug and an installable release APK (signed with the debug key), uploaded as the
`running-engine-apk` artifact. Locally: `./gradlew assembleDebug` with the Android SDK installed.

Requirements: Android 8.0+ (API 26). Built with Kotlin and Jetpack Compose.

## Code map

| Path | What |
| --- | --- |
| `core/EffortModel.kt` | speed/HR → effort (pace curve, HR reserve, fatigue, reserve, surge) |
| `core/EngineSim.kt` | effort + surge → RPM and the endless gearbox |
| `core/Nitro.kt` | nitro tank, manual/auto activation, shockwave |
| `audio/EngineMixer.kt` | real-time mixer: RPM-crossfaded loops, one-shots, nitro loop |
| `audio/Synth.kt` | built-in procedural engine and effects |
| `audio/EngineLibrary.kt`, `ProfileSpec.kt`, `AudioDecoder.kt` | importing and decoding your sounds |
| `audio/EnginePlayer.kt`, `PlaybackWatcher.kt` | AudioTrack output without focus; self-ducking |
| `hr/HeartRateMonitor.kt` | BLE heart-rate client |
| `run/RunController.kt`, `RunService.kt` | wiring, the 10 Hz loop, the foreground service |
| `ui/` | Compose screens: Run, Engines, Settings |
