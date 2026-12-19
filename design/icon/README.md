# Cosys icon

**Concept.** Two discs of frosted glass, one teal and one clear, overlap on a deep-ink background. The lens where they overlap glows warm amber, as if light only shows up where the two systems meet. That lens is the whole idea: Mac and phone are two separate bodies, and where they overlap they work as one. There is no text, no device pictogram, and only one accent colour.

## Palette

| Role | Hex |
|---|---|
| Background, top-left | `#1C4166` |
| Background, bottom-right (ink) | `#071222` |
| Back glass, teal (top / bottom) | `#7FE8DA` / `#1FA394` |
| Front glass, clear (top / bottom) | `#F2FAFF` / `#C4D8EA` |
| Overlap glow (core / mid / edge) | `#FFE6B0` / `#FFAA55` / `#F0563F` |

## Files

- `src/cosys-fullbleed.svg`: master artwork, 1024 full-bleed with no mask. Its layers are commented groups: background, shadows, back-glass, bloom, front-glass, highlights, caustic.
- `src/cosys-macos.svg`: the same art on the macOS grid (824 continuous-corner body, radius about 185, drop shadow).
- `src/cosys-macos-small.svg` and `src/cosys-fullbleed-small.svg`: a hinted variant for 16 and 32 px, with larger and more opaque discs, thick rims and no soft highlights.
- `src/android-*.svg` and `src/statusbar.svg`: SVG mirrors of the Android vector drawables, used only for the preview sheet. **If you edit an Android XML, update its mirror as well** (same coordinates: 108 viewport, or 24 for the status icon).
- `mac/AppIcon.appiconset`: Xcode asset catalog (checked with `actool`).
- `mac/Cosys.icon`: Icon Composer document with three glass layers (overlap, front, back) over a gradient fill. Open it in Icon Composer to tune the Liquid Glass settings.
- `mac/MenuBarIcon.svg` and `menubar_18*.png`: template glyph (two rings with a solid overlap). Set `isTemplate = true`.
- `android/`: adaptive icon (background, foreground, monochrome), `ic_stat_cosys` (24dp white), and the `mipmap-anydpi` wrappers. Checked with `aapt2 compile`. To use it, copy the `drawable` and `mipmap-anydpi` folders into `app/src/main/res/` and set `android:icon="@mipmap/ic_launcher"` and `android:roundIcon="@mipmap/ic_launcher_round"`.
- `raycast/icon.png`: 512 px squircle.
- `preview.png`: contact sheet.

## Re-render

```sh
brew install librsvg imagemagick   # once
zsh design/icon/render.sh          # rebuilds every PNG and preview.png from the SVGs
```

Render the Icon Composer document (needs Xcode 26 or later):

```sh
"/Applications/Xcode.app/Contents/Applications/Icon Composer.app/Contents/Executables/ictool" \
  design/icon/mac/Cosys.icon --export-image --output-file /tmp/cosys.png \
  --platform macOS --rendition Default --width 1024 --height 1024 --scale 1
```
