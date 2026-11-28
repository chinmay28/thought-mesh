package main

import (
	"fmt"
	"image"
	"path"
)

// artPath is the artwork every icon is derived from: the mark the web client
// already shows in its header and as its PWA icon.
const artPath = "apps/web/public/icon.svg"

// res is the Android app's resource directory.
const res = "apps/android/app/src/main/res"

// icon is one derived PNG.
type icon struct {
	path string
	draw func(Art) *image.NRGBA
}

// text is one derived text file.
type text struct {
	path string
	data func(Art) []byte
}

// densities are Android's icon buckets, as multiples of mdpi.
var densities = []struct {
	name  string
	scale int // in quarters: mdpi is 4
}{{"mdpi", 4}, {"hdpi", 6}, {"xhdpi", 8}, {"xxhdpi", 12}, {"xxxhdpi", 16}}

// icons is everything drawn from the artwork:
//
//   - mipmap-*/ic_launcher.png, the 48dp legacy launcher icon, rounded plate
//     on transparency, for launchers that ignore the adaptive icon;
//   - mipmap-*/ic_launcher_foreground.png, the 108dp foreground layer of the
//     adaptive icon: the artwork without its plate, in the 72dp a launcher
//     shows, over a background of the plate colour;
//   - mipmap-*/ic_launcher_monochrome.png, the same layer as a white
//     silhouette, for Android 13's themed icons;
//   - drawable-*/ic_stat_thoughtmesh.png, the 24dp notification icon (the
//     server on the phone's), the silhouette again — Android draws only its
//     alpha;
//   - drawable-nodpi/thoughtmesh_logo.png, the mark on the app's own screens.
func icons() []icon {
	var out []icon
	for _, d := range densities {
		px := func(dp int) int { return dp * d.scale / 4 }
		dir := path.Join(res, "mipmap-"+d.name)
		out = append(out,
			icon{path.Join(dir, "ic_launcher.png"), func(a Art) *image.NRGBA { return a.Render(px(48), 1, Full) }},
			icon{path.Join(dir, "ic_launcher_foreground.png"), func(a Art) *image.NRGBA { return a.Render(px(108), 72.0/108, NoPlate) }},
			icon{path.Join(dir, "ic_launcher_monochrome.png"), func(a Art) *image.NRGBA { return a.Render(px(108), 72.0/108, Silhouette) }},
			// The artwork's nodes reach close to the plate's edge; 26/24
			// lets them fill the 22dp a status-bar icon has to itself.
			icon{path.Join(res, "drawable-"+d.name, "ic_stat_thoughtmesh.png"), func(a Art) *image.NRGBA { return a.Render(px(24), 26.0/24, Silhouette) }},
		)
	}
	return append(out, icon{path.Join(res, "drawable-nodpi/thoughtmesh_logo.png"), func(a Art) *image.NRGBA { return a.Render(288, 1, Full) }})
}

// texts is the adaptive icon that puts the foreground over the plate colour.
func texts() []text {
	return []text{
		// -v26 although every Android this app runs on (29+) has adaptive
		// icons: in mipmap-anydpi, lint objects to the legacy PNGs beside it,
		// which launchers that ignore the adaptive icon still want.
		{path.Join(res, "mipmap-anydpi-v26/ic_launcher.xml"), func(Art) []byte {
			return []byte(`<?xml version="1.0" encoding="utf-8"?>
<!-- Generated from ` + artPath + ` by ` + "`npm run icons`" + `; edit that, not this. -->
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@color/ic_launcher_background" />
    <foreground android:drawable="@mipmap/ic_launcher_foreground" />
    <monochrome android:drawable="@mipmap/ic_launcher_monochrome" />
</adaptive-icon>
`)
		}},
		{path.Join(res, "values/ic_launcher_background.xml"), func(a Art) []byte {
			p := a.Plate()
			return fmt.Appendf(nil, `<?xml version="1.0" encoding="utf-8"?>
<!-- The icon artwork's plate colour. Generated from %s by `+"`npm run icons`"+`. -->
<resources>
    <color name="ic_launcher_background">#%02X%02X%02X</color>
</resources>
`, artPath, p.R, p.G, p.B)
		}},
	}
}
