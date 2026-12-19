#!/bin/zsh
# Re-renders every PNG in design/icon from the SVG sources.
# Needs: rsvg-convert and magick (brew install librsvg imagemagick).
# Optional: Xcode's ictool for the Icon Composer preview.
set -e
cd "${0:A:h}"
SRC=src; SET=mac/AppIcon.appiconset
r() { rsvg-convert -w $1 -h $1 "$2" -o "$3"; }
# macOS app icon (16 and 32 px use the hinted small variant)
r 16   $SRC/cosys-macos-small.svg $SET/icon_16x16.png
r 32   $SRC/cosys-macos-small.svg $SET/icon_16x16@2x.png
r 32   $SRC/cosys-macos-small.svg $SET/icon_32x32.png
r 64   $SRC/cosys-macos.svg       $SET/icon_32x32@2x.png
r 128  $SRC/cosys-macos.svg       $SET/icon_128x128.png
r 256  $SRC/cosys-macos.svg       $SET/icon_128x128@2x.png
r 256  $SRC/cosys-macos.svg       $SET/icon_256x256.png
r 512  $SRC/cosys-macos.svg       $SET/icon_256x256@2x.png
r 512  $SRC/cosys-macos.svg       $SET/icon_512x512.png
r 1024 $SRC/cosys-macos.svg       $SET/icon_512x512@2x.png
# Raycast
r 512 $SRC/cosys-macos.svg raycast/icon.png
# Menu bar template
r 18 mac/MenuBarIcon.svg mac/menubar_18.png
r 36 mac/MenuBarIcon.svg mac/menubar_18@2x.png

# ---- preview sheet ----
T=$(mktemp -d)
r 1024 $SRC/cosys-macos.svg $T/i1024.png
r 128  $SRC/cosys-macos.svg $T/i128.png
r 32   $SRC/cosys-macos-small.svg $T/i32.png
r 16   $SRC/cosys-macos-small.svg $T/i16.png
# Android: layers are mirrored as SVG in src/android-*.svg (generated from the same data as the XML)
rsvg-convert -w 432 $SRC/android-background.svg -o $T/ab.png
rsvg-convert -w 432 $SRC/android-foreground.svg -o $T/af.png
rsvg-convert -w 432 $SRC/android-monochrome.svg -o $T/am.png
magick $T/ab.png $T/af.png -composite -gravity center -crop 288x288+0+0 +repage $T/a72.png
magick -size 288x288 xc:none -fill white -draw "circle 144,144 144,0" $T/mc.png
cat > $T/ms.svg <<'EOF'
<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 288 288" width="288" height="288"><path d="M288.0 144.0L288.0 169.5L287.9 180.1L287.7 188.2L287.4 195.0L287.1 201.0L286.7 206.3L286.3 211.3L285.7 215.8L285.1 220.1L284.4 224.0L283.7 227.8L282.9 231.4L282.0 234.7L281.0 238.0L279.9 241.0L278.8 243.9L277.6 246.7L276.3 249.4L275.0 252.0L273.5 254.4L272.0 256.7L270.4 259.0L268.7 261.1L266.9 263.1L265.1 265.1L263.1 266.9L261.1 268.7L259.0 270.4L256.7 272.0L254.4 273.5L252.0 275.0L249.4 276.3L246.7 277.6L243.9 278.8L241.0 279.9L238.0 281.0L234.7 282.0L231.4 282.9L227.8 283.7L224.0 284.4L220.1 285.1L215.8 285.7L211.3 286.3L206.3 286.7L201.0 287.1L195.0 287.4L188.2 287.7L180.1 287.9L169.5 288.0L144.0 288.0L118.5 288.0L107.9 287.9L99.8 287.7L93.0 287.4L87.0 287.1L81.7 286.7L76.7 286.3L72.2 285.7L67.9 285.1L64.0 284.4L60.2 283.7L56.6 282.9L53.3 282.0L50.0 281.0L47.0 279.9L44.1 278.8L41.3 277.6L38.6 276.3L36.0 275.0L33.6 273.5L31.3 272.0L29.0 270.4L26.9 268.7L24.9 266.9L22.9 265.1L21.1 263.1L19.3 261.1L17.6 259.0L16.0 256.7L14.5 254.4L13.0 252.0L11.7 249.4L10.4 246.7L9.2 243.9L8.1 241.0L7.0 238.0L6.0 234.7L5.1 231.4L4.3 227.8L3.6 224.0L2.9 220.1L2.3 215.8L1.7 211.3L1.3 206.3L0.9 201.0L0.6 195.0L0.3 188.2L0.1 180.1L0.0 169.5L0.0 144.0L0.0 118.5L0.1 107.9L0.3 99.8L0.6 93.0L0.9 87.0L1.3 81.7L1.7 76.7L2.3 72.2L2.9 67.9L3.6 64.0L4.3 60.2L5.1 56.6L6.0 53.3L7.0 50.0L8.1 47.0L9.2 44.1L10.4 41.3L11.7 38.6L13.0 36.0L14.5 33.6L16.0 31.3L17.6 29.0L19.3 26.9L21.1 24.9L22.9 22.9L24.9 21.1L26.9 19.3L29.0 17.6L31.3 16.0L33.6 14.5L36.0 13.0L38.6 11.7L41.3 10.4L44.1 9.2L47.0 8.1L50.0 7.0L53.3 6.0L56.6 5.1L60.2 4.3L64.0 3.6L67.9 2.9L72.2 2.3L76.7 1.7L81.7 1.3L87.0 0.9L93.0 0.6L99.8 0.3L107.9 0.1L118.5 0.0L144.0 0.0L169.5 0.0L180.1 0.1L188.2 0.3L195.0 0.6L201.0 0.9L206.3 1.3L211.3 1.7L215.8 2.3L220.1 2.9L224.0 3.6L227.8 4.3L231.4 5.1L234.7 6.0L238.0 7.0L241.0 8.1L243.9 9.2L246.7 10.4L249.4 11.7L252.0 13.0L254.4 14.5L256.7 16.0L259.0 17.6L261.1 19.3L263.1 21.1L265.1 22.9L266.9 24.9L268.7 26.9L270.4 29.0L272.0 31.3L273.5 33.6L275.0 36.0L276.3 38.6L277.6 41.3L278.8 44.1L279.9 47.0L281.0 50.0L282.0 53.3L282.9 56.6L283.7 60.2L284.4 64.0L285.1 67.9L285.7 72.2L286.3 76.7L286.7 81.7L287.1 87.0L287.4 93.0L287.7 99.8L287.9 107.9L288.0 118.5Z" fill="#fff"/></svg>
EOF
rsvg-convert $T/ms.svg -o $T/ms.png
magick $T/a72.png $T/mc.png -compose CopyOpacity -composite $T/acircle.png
magick $T/a72.png $T/ms.png -compose CopyOpacity -composite $T/asquircle.png
# themed (monochrome) icon on a tinted circle, as Android 13+ shows it
magick $T/am.png -gravity center -crop 288x288+0+0 +repage -fill '#1F4B5E' -colorize 100 $T/amono.png
magick -size 288x288 xc:none -fill '#CDE7F0' -draw "circle 144,144 144,0" $T/amono.png -composite $T/athemed.png
cp mac/menubar_18.png $T/mb18.png; cp mac/menubar_18@2x.png $T/mb36.png
magick $T/mb18.png -channel RGB -negate +channel $T/mb18w.png
magick $T/mb36.png -channel RGB -negate +channel $T/mb36w.png
half() { # $1 bg colour, $2 out, $3 menubar suffix
  magick -size 2460x1104 xc:"$1" \
    $T/i1024.png -geometry +40+40 -composite \
    $T/i128.png -geometry +1110+40 -composite \
    $T/i32.png  -geometry +1270+88 -composite \
    $T/i16.png  -geometry +1334+96 -composite \
    \( $T/i32.png -filter point -resize 128x128 \) -geometry +1400+40 -composite \
    \( $T/i16.png -filter point -resize 128x128 \) -geometry +1560+40 -composite \
    $T/acircle.png -geometry +1110+260 -composite \
    $T/asquircle.png -geometry +1438+260 -composite \
    $T/athemed.png -geometry +1766+260 -composite \
    $T/mb18$3.png -geometry +1110+640 -composite \
    $T/mb36$3.png -geometry +1150+622 -composite \
    \( $T/mb36$3.png -filter point -resize 216x216 \) -geometry +1220+580 -composite \
    "$2"
}
half '#F3F3F5' $T/light.png ''
half '#1C1C1E' $T/dark.png 'w'
magick $T/light.png $T/dark.png -append preview.png
rm -rf $T
echo done
