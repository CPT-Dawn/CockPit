# Bundled fonts

Subsets of OFL-licensed fonts, in `app/src/main/res/font/`. Hinting dropped, layout features and name tables kept. Subset with fontTools (pyftsubset); glyphs a font lacks are skipped.

## Space Grotesk (space_grotesk_light, space_grotesk_medium)
- Source: https://github.com/floriankarsten/space-grotesk, release 2.0.0, static TTFs (Light 300, Medium 500).
- Command: `pyftsubset SRC --unicodes='U+0020-007E,U+00A0-00FF,U+0131,U+0152-0153,U+02C6,U+02DA,U+02DC,U+2009,U+200A,U+2013-2014,U+2018-201E,U+2020-2022,U+2026,U+2030,U+2039-203A,U+2044,U+20AC,U+2122,U+2190-2195,U+2212,U+2215,U+2248,U+2260,U+2264-2265,U+25A0-25FF,U+2600-2605,U+2713-2717' --layout-features='*' --no-hinting --name-IDs='*' --output-file=OUT.ttf`
- Licence: OFL-SpaceGrotesk.txt

## Inter (inter_regular, inter_medium, inter_semibold)
- Source: Inter 4.001 (https://github.com/rsms/inter), the `Inter.ttc` collection as the inter-font package installs it (non-italic, non-Display members Regular, Medium, SemiBold).
- Command: `pyftsubset SRC --unicodes='U+0020-007E,U+00A0-00FF,U+0131,U+0152-0153,U+02C6,U+02DA,U+02DC,U+2009,U+200A,U+2013-2014,U+2018-201E,U+2020-2022,U+2026,U+2030,U+2039-203A,U+2044,U+20AC,U+2122,U+2190-2195,U+2212,U+2215,U+2248,U+2260,U+2264-2265,U+25A0-25FF,U+2600-2605,U+2713-2717' --layout-features='*' --no-hinting --name-IDs='*' --output-file=OUT.ttf`
- Licence: OFL-Inter.txt (the LICENSE.txt Inter ships)

## JetBrains Mono Nerd Font (jetbrains_mono_regular, jetbrains_mono_medium)
- Source: JetBrains Mono 2.304 patched by Nerd Fonts 3.5.1 (https://github.com/ryanoasis/nerd-fonts), `JetBrainsMonoNerdFont-Regular.ttf` and `JetBrainsMonoNerdFont-Medium.ttf` as the ttf-jetbrains-mono-nerd package installs them.
- Command (Medium): `pyftsubset SRC --unicodes='U+0020-007E,U+00A0-00FF,U+0131,U+0152-0153,U+02C6,U+02DA,U+02DC,U+2009,U+200A,U+2013-2014,U+2018-201E,U+2020-2022,U+2026,U+2030,U+2039-203A,U+2044,U+20AC,U+2122,U+2190-2195,U+2212,U+2215,U+2248,U+2260,U+2264-2265,U+25A0-25FF,U+2600-2605,U+2713-2717' --layout-features='*' --no-hinting --name-IDs='*' --output-file=OUT.ttf`
- Command (Regular) also keeps the Nerd Font private-use glyphs: `pyftsubset SRC --unicodes='U+0020-007E,U+00A0-00FF,U+0131,U+0152-0153,U+02C6,U+02DA,U+02DC,U+2009,U+200A,U+2013-2014,U+2018-201E,U+2020-2022,U+2026,U+2030,U+2039-203A,U+2044,U+20AC,U+2122,U+2190-2195,U+2212,U+2215,U+2248,U+2260,U+2264-2265,U+25A0-25FF,U+2600-2605,U+2713-2717,U+E000-F8FF,U+F0001-F1AF0' --layout-features='*' --no-hinting --name-IDs='*' --output-file=OUT.ttf`
- Licence: OFL-JetBrainsMono.txt (the OFL.txt that package ships) and LICENSE-NerdFonts.txt (from https://github.com/ryanoasis/nerd-fonts).
