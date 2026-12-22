# Sky

`app/src/main/res/raw/firmament.txt` holds the stars and constellation figures Standby draws. It is cut from the data of [d3-celestial](https://github.com/ofrohn/d3-celestial) by Olaf Frohn, under the BSD 3-clause licence in [LICENSE](LICENSE).

- `s <right ascension> <declination> <magnitude> <B-V>` is a star: the first two in hundredths of a degree (epoch J2000), the magnitude in tenths, the colour index in hundredths. The brightest come first, down to magnitude 4.5.
- `c <NAME>|<points>|<points>` is a constellation: each run of points, right ascension and declination in hundredths of a degree, is one line of its figure.
