# macOS icon framing

The installed Dock icon reported on 2026-12-04 shows the EX Pilot artwork inset inside a
second pale rounded square. The pinned EX Brand V2.4 image is not full-bleed: its 384 × 384
canvas has nontransparent bounds `(27, 46)–(357, 338)`, only 330 × 292 pixels. The original
1024-pixel ICNS layer retained the same padding: `(71, 123)–(952, 901)`.

Apple's current [app icon guidance](https://developer.apple.com/design/human-interface-guidelines/app-icons)
specifies square, unmasked layers and a full-bleed opaque background for macOS, with the system
applying the final rounded mask. It also describes automatic foreground/background segmentation
for nonlayered images. The observed inset artwork and transparent margins are consistent with
that treatment; this source inspection alone does not prove which Dock renderer path produced
the user's screenshot.

## Platform export

`assets/ex-brand/macos-icon.svg` is a platform wrapper around the exact approved PNG bytes.
Its square viewBox `(60, 60, 264, 264)` removes the transparent margins and old outer edge chrome
without changing the proportions or colors of the central star and orbit. A background sampled
from the original artwork at `(60, 192)` fills the few fractional-alpha corner pixels, so the
export is opaque to the canvas edge. No new ring, mark, lettering, or glass effect is added.

The locked Tauri icon tool renders the wrapper into the macOS ICNS and an inspection PNG.
The ICNS image chunks are sorted by type after export because Tauri emits them from an unordered
map. This changes only container ordering, not any encoded image bytes, and makes `--check`
reproducible. The inspection PNG is 512 × 512; ICNS representations extend to 1024 × 1024.
The upstream `icon.png` and `master.svg`, as well as all Windows ICO and Linux PNG exports,
keep their original bytes. `source.json` records the source hash, crop, generator and new hashes.
The crop contains 264 × 264 source pixels; larger exports are interpolated, not new high-resolution
artwork. This change does not add Icon Composer layers or require Xcode 26.

Regenerate from the repository root:

```sh
npm ci --prefix apps/desktop
node scripts/generate-macos-icon.mjs
node scripts/generate-macos-icon.mjs --check
```

[Tauri's icon documentation](https://v2.tauri.app/develop/icons/) identifies ICNS as the macOS
bundle input. The application already references `icons/icon.icns`; no bundle identifier or
data-directory change is needed. The new export is a full square for current macOS masking;
the exact appearance on older macOS versions and in default/dark/tinted/clear Dock modes must
be reviewed on those systems. A PNG preview establishes artwork framing, not native Dock rendering.

## Source-level verification

The generation and subsequent `--check` invocation both pass with the locked Tauri CLI 2.13.0.
The SVG's decoded embedded PNG matches the approved source byte for byte, and every file hash
in `source.json` matches its file. The emitted ICNS contains 16/32-pixel legacy image-and-mask
entries plus PNG representations at 32, 64, 128, 256, 512 and 1024 pixels. Every PNG alpha range
and both legacy masks are completely opaque. The 32-, 64- and 128-pixel representations have
been visually reviewed for the retained star and orbit and the removed transparent frame.
Actual macOS Dock appearance is pending a new native package installation.
