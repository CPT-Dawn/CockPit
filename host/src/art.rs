//! The track's colours, for the glow of the app's sound deck: two or three dominant colours of its
//! album art, read once per track from the player's `mpris:artUrl` (a local file, or https within
//! a size cap and a time limit); else, without art or when it cannot be read, colours derived from
//! the track itself, so the same track always gets the same ones.

use std::fs::OpenOptions;
use std::io::Read;
use std::os::unix::ffi::OsStringExt;
use std::os::unix::fs::OpenOptionsExt;
use std::path::PathBuf;
use std::sync::{Arc, mpsc};
use std::thread;
use std::time::Duration;

use image::{ImageReader, Limits};
use ureq::tls::RootCerts;

/// The most art the Host reads, from a file or the web: album art is tens or hundreds of KiB.
pub const ART_CAP: u64 = 4 * 1024 * 1024;
/// How long reading and decoding art may take, all told, from a file or the web, before the Host
/// derives the colours instead.
const ART_TIMEOUT: Duration = Duration::from_secs(3);
/// The largest picture the Host decodes, on each side.
const ART_SIDE: u32 = 4096;
/// The side of the sample the colours are counted in.
const SAMPLE: u32 = 48;
/// How far apart, in RGB, two colours must be to both count: closer, they are one colour.
const APART: f64 = 64.0;
/// The least share of the picture a colour other than the first needs to count.
const SHARE: f64 = 0.04;

/// What a track's colours are drawn from: what it is, and where its art is.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Identity {
    pub title: String,
    pub artists: Vec<String>,
    pub album: Option<String>,
    pub art_url: Option<String>,
}

impl Identity {
    /// Whether `other` is the same song, whatever its art.
    pub fn same_song(&self, other: &Identity) -> bool {
        (&self.title, &self.artists, &self.album) == (&other.title, &other.artists, &other.album)
    }
}

/// The track's colours as `#rrggbb`, most dominant first: its art's, else its own. Reads the art,
/// so it may take up to [ART_TIMEOUT]: call it off the Host's main thread.
pub fn colours(track: &Identity) -> Vec<String> {
    let rgb = track
        .art_url
        .clone()
        .and_then(art_colours)
        .unwrap_or_else(|| derived(track));
    rgb.iter()
        .map(|[r, g, b]| format!("#{r:02x}{g:02x}{b:02x}"))
        .collect()
}

/// The dominant colours of the art at `url`, read and decoded within [ART_TIMEOUT]; None when it
/// cannot be, or takes longer. The read runs on a thread of its own, which a file that never
/// answers (a hung mount) leaves behind rather than holding up the colours.
fn art_colours(url: String) -> Option<Vec<[u8; 3]>> {
    let (done, result) = mpsc::channel();
    thread::Builder::new()
        .spawn(move || {
            let _ = done.send(read_art(&url).and_then(|bytes| dominant(&bytes)));
        })
        .ok()?;
    result.recv_timeout(ART_TIMEOUT).ok().flatten()
}

/// The art's bytes, from a file or https, within [ART_CAP]; None for any other scheme or failure.
fn read_art(url: &str) -> Option<Vec<u8>> {
    if let Some(rest) = url.strip_prefix("file://") {
        // file:///path, or file://localhost/path.
        let path = rest.strip_prefix("localhost").unwrap_or(rest);
        if !path.starts_with('/') {
            return None;
        }
        let path = PathBuf::from(std::ffi::OsString::from_vec(percent_decoded(path)?));
        // Opened without waiting, and read only when it is a plain file: a pipe or a device could
        // keep the read waiting forever.
        let file = OpenOptions::new()
            .read(true)
            .custom_flags(libc::O_NONBLOCK)
            .open(path)
            .ok()?;
        if !file.metadata().ok()?.is_file() {
            return None;
        }
        let mut bytes = Vec::new();
        file.take(ART_CAP + 1).read_to_end(&mut bytes).ok()?;
        return (bytes.len() as u64 <= ART_CAP).then_some(bytes);
    }
    if url.starts_with("https://") {
        return fetch(url);
    }
    None
}

/// The body at an https `url`, within [ART_CAP] and [ART_TIMEOUT], from a server whose
/// certificate Mozilla's roots vouch for.
fn fetch(url: &str) -> Option<Vec<u8>> {
    fetch_trusting(url, RootCerts::WebPki)
}

/// The body at an https `url`, as [fetch] reads it, from a server `roots` vouch for. Only the
/// tests trust any other roots.
fn fetch_trusting(url: &str, roots: RootCerts) -> Option<Vec<u8>> {
    // ring, which builds with no C toolchain beyond cc: album art is public, so its lack of
    // post-quantum key exchange costs nothing here.
    #[allow(deprecated)]
    let crypto = rustls::crypto::ring::default_provider();
    let tls = ureq::tls::TlsConfig::builder()
        .provider(ureq::tls::TlsProvider::Rustls)
        .unversioned_rustls_crypto_provider(Arc::new(crypto))
        .root_certs(roots)
        .build();
    let agent: ureq::Agent = ureq::Agent::config_builder()
        .tls_config(tls)
        .https_only(true)
        .proxy(None)
        .timeout_global(Some(ART_TIMEOUT))
        .max_redirects(3)
        .build()
        .into();
    let mut response = agent.get(url).call().ok()?;
    response
        .body_mut()
        .with_config()
        .limit(ART_CAP)
        .read_to_vec()
        .ok()
}

/// `text` with its %XX escapes undone; None for a broken escape.
fn percent_decoded(text: &str) -> Option<Vec<u8>> {
    let bytes = text.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'%' {
            let hex = std::str::from_utf8(bytes.get(i + 1..i + 3)?).ok()?;
            out.push(u8::from_str_radix(hex, 16).ok()?);
            i += 3;
        } else {
            out.push(bytes[i]);
            i += 1;
        }
    }
    Some(out)
}

/// The picture's two or three dominant colours, most dominant first; None when it cannot be
/// decoded. Its opaque pixels are counted in buckets of similar colour; a bucket counts when it
/// holds enough of the picture and lies apart from those before it.
fn dominant(bytes: &[u8]) -> Option<Vec<[u8; 3]>> {
    let mut reader = ImageReader::new(std::io::Cursor::new(bytes))
        .with_guessed_format()
        .ok()?;
    let mut limits = Limits::default();
    limits.max_image_width = Some(ART_SIDE);
    limits.max_image_height = Some(ART_SIDE);
    limits.max_alloc = Some(128 * 1024 * 1024);
    reader.limits(limits);
    let picture = reader.decode().ok()?;
    // Nearest neighbours: a sample never blends two colours into a third the art does not have.
    let sample = picture
        .resize_exact(SAMPLE, SAMPLE, image::imageops::FilterType::Nearest)
        .to_rgba8();
    let mut buckets: std::collections::HashMap<(u8, u8, u8), ([u64; 3], u64)> = Default::default();
    let mut counted = 0u64;
    for pixel in sample.pixels() {
        let [r, g, b, a] = pixel.0;
        if a < 128 {
            continue;
        }
        counted += 1;
        let (sum, count) = buckets.entry((r >> 5, g >> 5, b >> 5)).or_default();
        for (total, value) in sum.iter_mut().zip([r, g, b]) {
            *total += value as u64;
        }
        *count += 1;
    }
    let mut buckets: Vec<_> = buckets.into_iter().collect();
    // Largest first; a tie goes to the bucket's place, so the same art always gives the same.
    buckets.sort_by(|a, b| b.1.1.cmp(&a.1.1).then(a.0.cmp(&b.0)));
    let mut chosen: Vec<[u8; 3]> = Vec::new();
    for (_, (sum, count)) in buckets {
        if !chosen.is_empty() && (count as f64) < SHARE * counted as f64 {
            break;
        }
        let colour = sum.map(|total| (total / count) as u8);
        if chosen.iter().all(|c| distance(*c, colour) >= APART) {
            chosen.push(colour);
        }
        if chosen.len() == 3 {
            break;
        }
    }
    let first = *chosen.first()?;
    if chosen.len() == 1 {
        // Art of one colour glows in it and a deeper shade of it.
        chosen.push(first.map(|c| (c as f64 * 0.55) as u8));
    }
    Some(chosen)
}

fn distance(a: [u8; 3], b: [u8; 3]) -> f64 {
    a.iter()
        .zip(b)
        .map(|(&a, b)| (a as f64 - b as f64).powi(2))
        .sum::<f64>()
        .sqrt()
}

/// Three colours of the track's own: hues spread from one its title, artists and album pick, by a
/// hash that never changes between runs or builds.
fn derived(track: &Identity) -> Vec<[u8; 3]> {
    // FNV-1a, 64 bits, over the fields with a separator no text holds.
    let mut hash: u64 = 0xcbf2_9ce4_8422_2325;
    let mut eat = |text: &str| {
        for byte in text.bytes().chain([0xff]) {
            hash ^= byte as u64;
            hash = hash.wrapping_mul(0x0000_0100_0000_01b3);
        }
    };
    eat(&track.title);
    for artist in &track.artists {
        eat(artist);
    }
    eat(track.album.as_deref().unwrap_or(""));
    let hue = (hash % 360) as f64;
    let spread = 40.0 + ((hash >> 16) % 50) as f64;
    let saturation = 0.55 + ((hash >> 32) % 20) as f64 / 100.0;
    [0.0, spread, 180.0 + spread / 2.0]
        .iter()
        .enumerate()
        .map(|(i, turn)| hsl((hue + turn) % 360.0, saturation, 0.5 - 0.06 * i as f64))
        .collect()
}

/// An HSL colour, hue in degrees and the rest from 0 to 1, as RGB.
fn hsl(hue: f64, saturation: f64, lightness: f64) -> [u8; 3] {
    let chroma = (1.0 - (2.0 * lightness - 1.0).abs()) * saturation;
    let side = hue / 60.0;
    let x = chroma * (1.0 - (side % 2.0 - 1.0).abs());
    let (r, g, b) = match side as u32 {
        0 => (chroma, x, 0.0),
        1 => (x, chroma, 0.0),
        2 => (0.0, chroma, x),
        3 => (0.0, x, chroma),
        4 => (x, 0.0, chroma),
        _ => (chroma, 0.0, x),
    };
    let m = lightness - chroma / 2.0;
    [r, g, b].map(|c| ((c + m) * 255.0).round().clamp(0.0, 255.0) as u8)
}

#[cfg(test)]
mod tests {
    use std::io::Write;
    use std::net::TcpListener;
    use std::path::Path;
    use std::process::Command;

    use rustls::pki_types::{CertificateDer, PrivateKeyDer, PrivatePkcs8KeyDer};
    use ureq::tls::Certificate;

    use super::*;

    const RED: [u8; 3] = [0xe0, 0x10, 0x10];
    const BLUE: [u8; 3] = [0x10, 0x30, 0xe0];

    /// A CA made for one test, and a certificate it signed for 127.0.0.1 with that certificate's
    /// key, each as DER.
    struct Pki {
        ca: Vec<u8>,
        cert: Vec<u8>,
        key: Vec<u8>,
    }

    /// Makes a [Pki] in `dir` with openssl, valid for a day.
    fn pki(dir: &Path) -> Pki {
        let openssl = |args: &[&str]| {
            let made = Command::new("openssl")
                .args(args)
                .current_dir(dir)
                .output()
                .expect("openssl runs");
            assert!(
                made.status.success(),
                "openssl {args:?}: {}",
                String::from_utf8_lossy(&made.stderr)
            );
        };
        let ec = [
            "-newkey",
            "ec",
            "-pkeyopt",
            "ec_paramgen_curve:P-256",
            "-nodes",
        ];
        // Each subject given, so openssl asks nothing.
        let ca = ["-subj", "/CN=CockPit test CA", "-days", "1"];
        openssl(
            &[
                &["req", "-x509"],
                &ec[..],
                &ca[..],
                &["-keyout", "ca.key", "-out", "ca.pem"],
            ]
            .concat(),
        );
        openssl(&["x509", "-in", "ca.pem", "-outform", "DER", "-out", "ca.der"]);
        let leaf = [
            "-subj",
            "/CN=127.0.0.1",
            "-keyout",
            "leaf.key",
            "-out",
            "leaf.csr",
        ];
        openssl(&[&["req", "-new"], &ec[..], &leaf[..]].concat());
        std::fs::write(
            dir.join("leaf.ext"),
            "basicConstraints = CA:FALSE\nsubjectAltName = IP:127.0.0.1\nextendedKeyUsage = serverAuth\n",
        )
        .unwrap();
        openssl(&[
            "x509",
            "-req",
            "-in",
            "leaf.csr",
            "-CA",
            "ca.pem",
            "-CAkey",
            "ca.key",
            "-CAcreateserial",
            "-days",
            "1",
            "-extfile",
            "leaf.ext",
            "-outform",
            "DER",
            "-out",
            "leaf.der",
        ]);
        openssl(&[
            "pkcs8",
            "-topk8",
            "-nocrypt",
            "-in",
            "leaf.key",
            "-outform",
            "DER",
            "-out",
            "leaf.key.der",
        ]);
        let read = |name: &str| std::fs::read(dir.join(name)).unwrap();
        Pki {
            ca: read("ca.der"),
            cert: read("leaf.der"),
            key: read("leaf.key.der"),
        }
    }

    /// The roots that vouch for `pki`'s server alone.
    fn trusting(pki: &Pki) -> RootCerts {
        RootCerts::new_with_certs(&[Certificate::from_der(&pki.ca).to_owned()])
    }

    /// An https server on 127.0.0.1 with `pki`'s certificate, which answers every request with
    /// `body`; its URL.
    fn serve(pki: &Pki, body: Vec<u8>) -> String {
        #[allow(deprecated)]
        let crypto = Arc::new(rustls::crypto::ring::default_provider());
        let config = rustls::ServerConfig::builder_with_provider(crypto)
            .with_safe_default_protocol_versions()
            .unwrap()
            .with_no_client_auth()
            .with_single_cert(
                vec![CertificateDer::from(pki.cert.clone())],
                PrivateKeyDer::Pkcs8(PrivatePkcs8KeyDer::from(pki.key.clone())),
            )
            .unwrap();
        let config = Arc::new(config);
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let port = listener.local_addr().unwrap().port();
        thread::spawn(move || {
            for stream in listener.incoming().map_while(Result::ok) {
                let Ok(tls) = rustls::ServerConnection::new(config.clone()) else {
                    return;
                };
                let mut tls = rustls::StreamOwned::new(tls, stream);
                // The request's head, through its blank line.
                let mut head = Vec::new();
                let mut byte = [0];
                while !head.ends_with(b"\r\n\r\n") {
                    match tls.read(&mut byte) {
                        Ok(1) => head.push(byte[0]),
                        _ => break,
                    }
                }
                if !head.ends_with(b"\r\n\r\n") {
                    continue;
                }
                let _ = write!(
                    tls,
                    "HTTP/1.1 200 OK\r\nContent-Type: image/png\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                    body.len()
                );
                let _ = tls.write_all(&body);
                tls.conn.send_close_notify();
                let _ = tls.flush();
            }
        });
        format!("https://127.0.0.1:{port}/art.png")
    }

    /// A PNG: its left two thirds `left`, its right third `right`.
    fn png(left: [u8; 3], right: [u8; 3]) -> Vec<u8> {
        let mut bytes = Vec::new();
        image::RgbImage::from_fn(60, 60, |x, _| image::Rgb(if x < 40 { left } else { right }))
            .write_to(
                &mut std::io::Cursor::new(&mut bytes),
                image::ImageFormat::Png,
            )
            .unwrap();
        bytes
    }

    #[test]
    fn art_over_https_gives_its_dominant_colours() {
        let dir = tempfile::tempdir().unwrap();
        let pki = pki(dir.path());
        let url = serve(&pki, png(RED, BLUE));

        let bytes = fetch_trusting(&url, trusting(&pki)).expect("the art");
        assert_eq!(dominant(&bytes), Some(vec![RED, BLUE]));
    }

    #[test]
    fn art_over_https_is_read_up_to_the_size_cap_and_no_further() {
        let dir = tempfile::tempdir().unwrap();
        let pki = pki(dir.path());
        let at_cap = serve(&pki, vec![0; ART_CAP as usize]);
        let past_cap = serve(&pki, vec![0; ART_CAP as usize + 1]);

        let read = fetch_trusting(&at_cap, trusting(&pki)).expect("art at the cap");
        assert_eq!(read.len() as u64, ART_CAP);
        assert_eq!(fetch_trusting(&past_cap, trusting(&pki)), None);
    }

    #[test]
    fn a_server_mozillas_roots_do_not_vouch_for_is_refused() {
        let dir = tempfile::tempdir().unwrap();
        let pki = pki(dir.path());
        let url = serve(&pki, png(RED, BLUE));

        assert_eq!(fetch(&url), None);
    }
}
