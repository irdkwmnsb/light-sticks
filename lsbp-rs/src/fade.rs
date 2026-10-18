//! Smooth transitions between stick colors, linear in CIELAB.
//!
//! LED channel values drive linear PWM, so 0..=255 is taken as linear
//! light (no sRGB gamma) with sRGB primaries and the D65 white point.

use crate::Rgb;

/// CIELAB color, D65.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Lab {
    pub l: f32,
    pub a: f32,
    pub b: f32,
}

const XN: f32 = 0.950_47;
const YN: f32 = 1.0;
const ZN: f32 = 1.088_83;

const DELTA: f32 = 6.0 / 29.0;

fn f(t: f32) -> f32 {
    if t > DELTA * DELTA * DELTA {
        libm::cbrtf(t)
    } else {
        t / (3.0 * DELTA * DELTA) + 4.0 / 29.0
    }
}

fn f_inv(t: f32) -> f32 {
    if t > DELTA {
        t * t * t
    } else {
        3.0 * DELTA * DELTA * (t - 4.0 / 29.0)
    }
}

impl From<Rgb> for Lab {
    fn from(c: Rgb) -> Self {
        let r = c.r as f32 / 255.0;
        let g = c.g as f32 / 255.0;
        let b = c.b as f32 / 255.0;
        let x = 0.412_456_4 * r + 0.357_576_1 * g + 0.180_437_5 * b;
        let y = 0.212_672_9 * r + 0.715_152_2 * g + 0.072_175_0 * b;
        let z = 0.019_333_9 * r + 0.119_192 * g + 0.950_304_1 * b;
        let (fx, fy, fz) = (f(x / XN), f(y / YN), f(z / ZN));
        Lab {
            l: 116.0 * fy - 16.0,
            a: 500.0 * (fx - fy),
            b: 200.0 * (fy - fz),
        }
    }
}

impl From<Lab> for Rgb {
    /// Out-of-range channels are clamped.
    fn from(lab: Lab) -> Self {
        let fy = (lab.l + 16.0) / 116.0;
        let x = XN * f_inv(fy + lab.a / 500.0);
        let y = YN * f_inv(fy);
        let z = ZN * f_inv(fy - lab.b / 200.0);
        let r = 3.240_454_2 * x - 1.537_138_5 * y - 0.498_531_4 * z;
        let g = -0.969_266 * x + 1.876_010_8 * y + 0.041_556_0 * z;
        let b = 0.055_643_4 * x - 0.204_025_9 * y + 1.057_225_2 * z;
        let channel = |v: f32| libm::roundf(v * 255.0).clamp(0.0, 255.0) as u8;
        Rgb::new(channel(r), channel(g), channel(b))
    }
}

impl Lab {
    /// Linear interpolation, `t` in `0.0..=1.0`.
    pub fn lerp(self, to: Lab, t: f32) -> Lab {
        Lab {
            l: self.l + (to.l - self.l) * t,
            a: self.a + (to.a - self.a) * t,
            b: self.b + (to.b - self.b) * t,
        }
    }
}

/// A transition from one color to another over a fixed time.
#[derive(Clone, Copy, Debug)]
pub struct Fade {
    from_rgb: Rgb,
    to_rgb: Rgb,
    from: Lab,
    to: Lab,
    start_ms: u64,
    duration_ms: u64,
}

impl Fade {
    pub fn new(from: Rgb, to: Rgb, start_ms: u64, duration_ms: u64) -> Self {
        Self {
            from_rgb: from,
            to_rgb: to,
            from: from.into(),
            to: to.into(),
            start_ms,
            duration_ms,
        }
    }

    pub fn target(&self) -> Rgb {
        self.to_rgb
    }

    pub fn is_done(&self, now_ms: u64) -> bool {
        now_ms.saturating_sub(self.start_ms) >= self.duration_ms
    }

    /// Color to show at `now_ms`. The end points are exact.
    pub fn color_at(&self, now_ms: u64) -> Rgb {
        let elapsed = now_ms.saturating_sub(self.start_ms);
        if elapsed >= self.duration_ms {
            return self.to_rgb;
        }
        if elapsed == 0 {
            return self.from_rgb;
        }
        let t = elapsed as f32 / self.duration_ms as f32;
        self.from.lerp(self.to, t).into()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn lab_reference_points() {
        let white = Lab::from(Rgb::new(255, 255, 255));
        assert!((white.l - 100.0).abs() < 0.01, "{white:?}");
        assert!(white.a.abs() < 0.01 && white.b.abs() < 0.01, "{white:?}");
        assert_eq!(Lab::from(Rgb::BLACK), Lab { l: 0.0, a: 0.0, b: 0.0 });
    }

    #[test]
    fn round_trip_is_exact() {
        for r in (0..=255u8).step_by(3) {
            for g in (0..=255u8).step_by(3) {
                for b in (0..=255u8).step_by(3) {
                    let c = Rgb::new(r, g, b);
                    assert_eq!(Rgb::from(Lab::from(c)), c);
                }
            }
        }
    }

    #[test]
    fn end_points_are_exact() {
        let from = Rgb::new(10, 200, 30);
        let to = Rgb::new(250, 0, 128);
        let fade = Fade::new(from, to, 1000, 100);
        assert_eq!(fade.color_at(900), from);
        assert_eq!(fade.color_at(1000), from);
        assert_eq!(fade.color_at(1100), to);
        assert_eq!(fade.color_at(5000), to);
        assert!(!fade.is_done(1099));
        assert!(fade.is_done(1100));
        assert_eq!(fade.target(), to);
    }

    #[test]
    fn zero_duration_jumps() {
        let fade = Fade::new(Rgb::BLACK, Rgb::new(1, 2, 3), 7, 0);
        assert!(fade.is_done(7));
        assert_eq!(fade.color_at(7), Rgb::new(1, 2, 3));
    }

    #[test]
    fn black_to_white_is_linear_in_lightness() {
        let fade = Fade::new(Rgb::BLACK, Rgb::new(255, 255, 255), 0, 100);
        // L* = 50 is 18.4 % of the light: 47 of 255, not 128.
        assert_eq!(fade.color_at(50), Rgb::new(47, 47, 47));
        let mut prev = 0.0;
        for t in 1..100 {
            let l = Lab::from(fade.color_at(t)).l;
            assert!(l >= prev, "L* must not drop at {t} ms");
            // One u8 step near black is ~3.5 L*.
            assert!((l - t as f32).abs() < 3.6, "L* {l} at {t} ms");
            prev = l;
        }
    }

    #[test]
    fn red_to_blue_stays_in_gamut_and_moves() {
        let fade = Fade::new(Rgb::new(255, 0, 0), Rgb::new(0, 0, 255), 0, 100);
        let mid = fade.color_at(50);
        assert_ne!(mid, Rgb::new(255, 0, 0));
        assert_ne!(mid, Rgb::new(0, 0, 255));
        assert!(mid.r > 0 && mid.b > 0, "{mid:?}");
    }
}
